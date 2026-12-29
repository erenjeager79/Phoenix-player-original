// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.dsp;

import in.roomstage.cinema.Binaural;
import in.roomstage.cinema.DialogueClarity;
import in.roomstage.cinema.MasterDynamics;
import in.roomstage.cinema.Scene;

/**
 * Android-free audio core used by the Media3 processor (and by host tests).
 * - Stereo input: the UNCHANGED RoomStage 0.13 Binaural.Processor (5.1-style or 7.1-style movie).
 * - Mono and 3..8 channel input: DiscreteRenderer (each real channel to its own virtual speaker).
 * Input is interleaved float at 48 kHz in any chunk size; output is interleaved stereo float,
 * produced in whole 256-frame blocks (one block of buffering = 5.33 ms, as in 0.13).
 * configure() and setSettings() may allocate (they run off the per-block path); process() does not.
 */
public final class RoomStageEngine {
    public static final int B = Binaural.B;

    public static final class Settings {
        public final boolean enabled;     // RoomStage ON, or plain fold-down / dry (OFF)
        public final int stereoMode;      // Scene.MOVIE_51 or Scene.MOVIE_71 for stereo sources
        public final boolean top;         // optional Top Center (default OFF)
        public final boolean lfe;         // LFE "Standard" (true) or "Off"
        public final DialogueClarity.Settings clarity;
        public final MasterDynamics.Settings dynamics;
        public boolean maxHeadroom = false; // discrete only: 0.13 linear worst-case estimate instead of power-sum
        /** Discrete only: opt-in content-aware power-headroom correction; false preserves the original estimate. */
        public boolean correctedDiscrete = false;
        public DiscreteRenderer.Layout layout = DiscreteRenderer.Layout.DEFAULT; // discrete only: speaker positions and level trims
        /** 0.2.1 "Speaker stereo" output: plain stereo downmix for loudspeakers (no HRTF), see SpeakerDownmix. Fixed per engine. */
        public boolean speaker = false;
        /** Speaker stereo only: add LFE at -3 dB (Android style) instead of omitting it (ITU Lo/Ro, Kodi). */
        public boolean speakerLfe = false;
        /** Speaker stereo only (0.2.2): Speaker boost above +6 dB, applied as pre-gain into the limiter (0..+6 dB). */
        public float speakerPreDb = 0f;
        /** 0.4.6 Whisper Lift level (WhisperLift.OFF..STRONG): linked upward compression of quiet passages before the renderer. */
        public int whisper = WhisperLift.OFF;

        public Settings(boolean enabled, int stereoMode, boolean top, boolean lfe, DialogueClarity.Settings clarity, MasterDynamics.Settings dynamics) {
            this.enabled = enabled;
            this.stereoMode = stereoMode == Scene.MOVIE_71 ? Scene.MOVIE_71 : Scene.MOVIE_51;
            this.top = top;
            this.lfe = lfe;
            this.clarity = clarity == null ? DialogueClarity.Settings.defaults() : clarity;
            this.dynamics = dynamics == null ? MasterDynamics.Settings.defaults() : dynamics;
        }

        public static Settings defaults() {
            return new Settings(true, Scene.MOVIE_51, false, true, DialogueClarity.Settings.defaults(), MasterDynamics.Settings.defaults());
        }
    }

    private final Binaural.Dataset data;
    private volatile Settings settings;
    private volatile int channels = 0;
    private volatile Binaural.Processor stereo;
    private volatile DiscreteRenderer.Processor discrete;
    private volatile SpeakerDownmix speakerMix;

    /** 0.13.1: the speaker fold of the current stream, or null when this mode is not a speaker fold. */
    public SpeakerDownmix speakerFold() { return speakerMix; }
    /** The active discrete processor, or null for stereo/speaker routes; used for truthful Details diagnostics. */
    public DiscreteRenderer.Processor discreteRenderer() { return discrete; }
    private float[] inBlock = new float[0];
    private final float[] outBlock = new float[2 * B];
    private final WhisperLift lift = new WhisperLift(48000);
    private int filled = 0;

    // Diagnostics (read by UI; written by audio thread).
    public volatile int diagChannels = 0;
    public volatile float diagAvgUs = 0, diagMaxUs = 0, diagChainPeak = 0;
    public volatile long diagBlocks = 0, diagSlowBlocks = 0; // slow = over half of the 5.33 ms block budget
    private long timeSum = 0;
    private int timeCount = 0;
    private float windowMax = 0;

    public RoomStageEngine(Binaural.Dataset data, Settings initial) {
        this.data = data;
        this.settings = initial == null ? Settings.defaults() : initial;
    }

    public static boolean supports(int channelCount) {
        return channelCount >= 1 && channelCount <= 8;
    }

    public int channels() { return channels; }

    public Settings settings() { return settings; }

    /** Allocate processors for a new channel count. Not called per block. */
    public void configure(int channelCount) {
        if (!supports(channelCount)) throw new IllegalArgumentException("Unsupported channel count " + channelCount);
        Settings s = settings;
        channels = channelCount;
        inBlock = new float[channelCount * B];
        filled = 0;
        stereo = null;
        discrete = null;
        speakerMix = null;
        if (s.speaker) { speakerMix = new SpeakerDownmix(channelCount, s.speakerLfe, s.dynamics); speakerMix.preGainDb = s.speakerPreDb; speakerMix.reset(); }
        else if (channelCount == 2) stereo = new Binaural.Processor(stereoBank(s), s.dynamics, s.clarity);
        else {
            discrete = new DiscreteRenderer.Processor(discreteBank(s, channelCount), s.dynamics, s.clarity);
            discrete.headroomMode = s.maxHeadroom ? DiscreteRenderer.Bank.HEADROOM_LINEAR : DiscreteRenderer.Bank.HEADROOM_POWER;
            discrete.corrected = s.correctedDiscrete;
        }
        diagChannels = channelCount;
        diagChainPeak = currentPeak();
        lift.reset();
        resetFitGain();
    }

    // ---- 0.5.0 A1-2 / A1-4: head anchoring and the by-ear fit are scene parameters, so the frozen Binaural
    // maths is not touched. The bank is rebuilt only when the quantised facing step or the profile changes, on
    // whatever thread calls refreshHead(), never on the audio thread.
    private volatile float headFacingDeg;
    private volatile HrtfFit.Preset headFit = HrtfFit.neutral();
    private volatile float builtFacing = Float.NaN;
    private volatile String builtFit = "";
    /** The modern master path bypasses the scene's legacy trim. This gain is applied only to a real stereo input. */
    private volatile float fitGainRequested = 1f;
    private float fitGain = 1f, fitGainFrom = 1f, fitGainTo = 1f;
    private int fitGainBlocks;

    /** Quantised facing step, the only resolution the tracker has (15 deg, cross-faded between neighbours). */
    public static float quantiseFacing(float deg) {
        float d = Float.isFinite(deg) ? deg : 0f;
        d = Math.max(-180f, Math.min(180f, d));
        return Math.round(d / 15f) * 15f;
    }

    public void setHead(float facingDeg, HrtfFit.Preset fit) {
        headFacingDeg = facingDeg;
        if (fit != null) {
            headFit = fit;
            float db = Float.isFinite(fit.trimDb) ? Math.max(-6f, Math.min(6f, fit.trimDb)) : 0f;
            fitGainRequested = (float) Math.pow(10, db / 20.0);
        }
    }

    public float headFacingDeg() {
        return headFacingDeg;
    }

    public HrtfFit.Preset headFit() {
        return headFit;
    }

    /** Rebuilds the pending bank when the head moved a whole step or the profile changed. Prepare off the audio thread. */
    public boolean refreshHead() {
        float q = quantiseFacing(headFacingDeg);
        String fit = HrtfFit.encode(headFit);
        if (q == builtFacing && fit.equals(builtFit)) return false;
        builtFacing = q;
        builtFit = fit;
        Settings s = settings;
        Binaural.Processor st = stereo;
        if (st != null) st.pending = stereoBank(s);
        return true;
    }

    private Binaural.Bank stereoBank(Settings s) {
        Scene scene = Scene.movie(s.stereoMode);
        scene.topEnabled = s.top;
        scene.enabled = s.enabled;
        scene.facing = quantiseFacing(headFacingDeg);
        HrtfFit.apply(scene, headFit);
        builtFacing = quantiseFacing(headFacingDeg);
        builtFit = HrtfFit.encode(headFit);
        return Binaural.Bank.prepare(data, scene);
    }

    private DiscreteRenderer.Bank discreteBank(Settings s, int count) {
        return DiscreteRenderer.Bank.prepare(data, count, s.enabled, s.top, s.lfe, s.layout);
    }

    /** Prepares the filter bank on the calling thread, then hands it to the audio thread (cross-faded). */
    public void setSettings(Settings s) {
        settings = s;
        Binaural.Processor st = stereo;
        DiscreteRenderer.Processor di = discrete;
        SpeakerDownmix sp = speakerMix;
        if (sp != null) {
            sp.dynamicsSettings = s.dynamics;
            sp.lfe = s.speakerLfe;
            sp.preGainDb = s.speakerPreDb;
        } else if (st != null) {
            st.dialogueSettings = s.clarity;
            st.dynamicsSettings = s.dynamics;
            st.pending = stereoBank(s);
        } else if (di != null) {
            di.dialogueSettings = s.clarity;
            di.dynamicsSettings = s.dynamics;
            di.headroomMode = s.maxHeadroom ? DiscreteRenderer.Bank.HEADROOM_LINEAR : DiscreteRenderer.Bank.HEADROOM_POWER;
            di.corrected = s.correctedDiscrete;
            di.pending = discreteBank(s, di.count);
        }
        diagChainPeak = currentPeak();
    }

    /** Dynamics-only change (boost, leveler): no filter-bank preparation. MasterDynamics ramps its volume (0.12 s). */
    public void setDynamics(MasterDynamics.Settings d) {
        Settings s = settings;
        Settings n = new Settings(s.enabled, s.stereoMode, s.top, s.lfe, s.clarity, d);
        n.maxHeadroom = s.maxHeadroom;
        n.correctedDiscrete = s.correctedDiscrete;
        n.layout = s.layout;
        n.speaker = s.speaker;
        n.speakerLfe = s.speakerLfe;
        n.speakerPreDb = s.speakerPreDb;
        n.whisper = s.whisper;
        settings = n;
        SpeakerDownmix sp = speakerMix;
        Binaural.Processor st = stereo;
        DiscreteRenderer.Processor di = discrete;
        if (sp != null) sp.dynamicsSettings = d;
        else if (st != null) st.dynamicsSettings = d;
        else if (di != null) { di.dynamicsSettings = d; di.corrected = n.correctedDiscrete; }
    }

    /** Speaker boost above +6 dB (pre-gain into the limiter); glides, no bank work. */
    public void setSpeakerPreGainDb(float db) {
        Settings s = settings;
        Settings n = new Settings(s.enabled, s.stereoMode, s.top, s.lfe, s.clarity, s.dynamics);
        n.maxHeadroom = s.maxHeadroom;
        n.correctedDiscrete = s.correctedDiscrete;
        n.layout = s.layout;
        n.speaker = s.speaker;
        n.speakerLfe = s.speakerLfe;
        n.speakerPreDb = db;
        n.whisper = s.whisper;
        settings = n;
        SpeakerDownmix sp = speakerMix;
        if (sp != null) sp.preGainDb = db;
    }

    public boolean speakerMode() { return speakerMix != null; }

    private float currentPeak() {
        if (speakerMix != null) return speakerMix.estimate();
        if (stereo != null) return stereo.pending.chainPeak;
        if (discrete != null) return discrete.pending.peak(0, discrete.headroomMode); // OFF bank reports its fold-down estimate
        return 0;
    }

    /** Clears signal history (seek / flush). Keeps the configured layout and settings. */
    public void reset() {
        filled = 0;
        lift.reset();
        resetFitGain();
        if (speakerMix != null) speakerMix.reset();
        if (stereo != null) stereo.reset();
        if (discrete != null) discrete.reset();
    }

    /** Frames of output that process() can produce for {@code frames} more input frames. */
    public int outputFramesFor(int frames) {
        return ((filled + frames) / B) * B;
    }

    /**
     * @param in interleaved input, {@code frames * channels} samples starting at 0
     * @param out interleaved stereo output; capacity >= 2 * outputFramesFor(frames)
     * @return output frames written
     */
    public int process(float[] in, int frames, float[] out) {
        int written = 0, pos = 0, ch = channels;
        while (pos < frames) {
            int take = Math.min(B - filled, frames - pos);
            System.arraycopy(in, pos * ch, inBlock, filled * ch, take * ch);
            filled += take;
            pos += take;
            if (filled == B) {
                runBlock();
                System.arraycopy(outBlock, 0, out, written * 2, 2 * B);
                written += B;
                filled = 0;
            }
        }
        return written;
    }

    /** End of stream: pads the partial block with silence and returns only the real frames. */
    public int drain(float[] out) {
        if (filled == 0) return 0;
        int real = filled;
        java.util.Arrays.fill(inBlock, filled * channels, B * channels, 0f);
        runBlock();
        System.arraycopy(outBlock, 0, out, 0, 2 * real);
        filled = 0;
        return real;
    }

    private float fitGainTarget() {
        return settings.enabled ? fitGainRequested : 1f;
    }

    private void resetFitGain() {
        fitGain = fitGainTarget();
        fitGainFrom = fitGainTo = fitGain;
        fitGainBlocks = 0;
    }

    /** The modern processor bypasses Scene.trim; apply the same trim as a smoothed stereo-input gain. */
    private void applyFitGain() {
        float requested = fitGainTarget();
        if (fitGainBlocks == 0) {
            if (fitGain == requested) {
                if (fitGain != 1f) for (int i = 0; i < inBlock.length; i++) inBlock[i] *= fitGain;
                return;
            }
            fitGainFrom = fitGain;
            fitGainTo = requested;
            fitGainBlocks = 8;
        }
        float start = fitGain;
        fitGainBlocks--;
        float end = fitGainFrom + (fitGainTo - fitGainFrom) * (8 - fitGainBlocks) / 8f;
        if (fitGainBlocks == 0) end = fitGainTo;
        for (int n = 0; n < B; n++) {
            float gain = start + (end - start) * (n + 1) / (float) B;
            inBlock[2 * n] *= gain;
            inBlock[2 * n + 1] *= gain;
        }
        fitGain = end;
    }

    private void runBlock() {
        long t0 = System.nanoTime();
        lift.process(inBlock, B, channels, lfeIndex(channels), settings.whisper); // 0.4.6: same gain on every channel
        SpeakerDownmix sp = speakerMix;
        if (sp != null) sp.process(inBlock, outBlock);
        else if (stereo != null) {
            applyFitGain();
            stereo.process(inBlock, outBlock);
        } else discrete.process(inBlock, outBlock);
        long dt = System.nanoTime() - t0;
        timeSum += dt;
        timeCount++;
        float us = dt / 1000f;
        if (us > windowMax) windowMax = us;
        if (us > 2666f) diagSlowBlocks++;
        if (timeCount >= 188) { // about once per second
            diagAvgUs = timeSum / 1000f / timeCount;
            diagMaxUs = windowMax;
            timeSum = 0;
            timeCount = 0;
            windowMax = 0;
        }
        diagBlocks++;
    }

    /** LFE position in Media3/Android channel order (5.1, 6.1, 7.1: index 3), or -1. */
    public static int lfeIndex(int channels) { return channels == 6 || channels == 7 || channels == 8 ? 3 : -1; }

    /** A2-5: the guard's cap on the lift, in dB. 99 = uncapped. */
    public void setWhisperCap(float db) { lift.capDb = db; }

    /** 0.4.6: Whisper Lift applied right now (dB) and its detector level (dBFS). */
    public float whisperLiftDb() { return lift.currentDb; }
    public float whisperLevelDb() { return lift.levelDb; }

    public MasterDynamics dynamics() {
        if (speakerMix != null) return speakerMix.dynamics;
        if (stereo != null) return stereo.dynamics;
        if (discrete != null) return discrete.dynamics;
        return null;
    }

    public float limiterReductionDb() {
        if (speakerMix != null) return speakerMix.reductionDb;
        if (stereo != null) return stereo.reductionDb;
        if (discrete != null) return discrete.reductionDb;
        return 0;
    }

    public String layoutLabel() {
        if (speakerMix != null) return (channels == 2 ? "Stereo" : channels == 1 ? "Mono" : DiscreteRenderer.layoutName(channels) + " → stereo downmix") + " for speakers (no HRTF)";
        if (channels == 2) {
            if (!settings.enabled) return "Stereo → dry/fold-down (spatial off)";
            return "Stereo → " + (settings.stereoMode == Scene.MOVIE_71 ? "7.1-style" : "5.1-style") + " (from stereo)";
        }
        if (channels == 0) return "—";
        if (!settings.enabled) return DiscreteRenderer.layoutName(channels) + " fold-down → stereo (spatial off)";
        return DiscreteRenderer.layoutName(channels) + " discrete → " + channels + " real channels";
    }
}
