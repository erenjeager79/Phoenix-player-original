// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.audio;

import in.roomstage.player.dsp.WhisperGuard;
import in.roomstage.player.dsp.WhisperLift;

import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.BaseAudioProcessor;
import in.roomstage.player.dsp.CrosstalkCancel;
import in.roomstage.player.dsp.SatelliteLink;
import in.roomstage.player.dsp.SatelliteTap;
import in.roomstage.player.dsp.LiveSwitches;
import in.roomstage.player.dsp.LoudnessMeter;
import in.roomstage.player.dsp.RoomStageEngine;
import in.roomstage.player.dsp.SpatialUnmix;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Media3 audio processor: real decoded channels (1..8 at 48 kHz, 16-bit or float) -> RoomStage
 * binaural stereo, float output. Sits after Media3's ToInt16 stage and a 48 kHz Sonic resampler.
 * Unsupported formats (other rates, more than 8 channels) are passed through untouched and the
 * reason is published in {@link #status} so the UI never claims processing that is not happening.
 */
public final class RoomStageAudioProcessor extends BaseAudioProcessor {
    public final RoomStageEngine engine;
    private float[] in = new float[0], out = new float[0];
    private int channels, encoding;

    // ---- 0.5.0 "The Room": the discrete stereo fold (A1-1 + A2-2) and measured evening mode (A2-1 + A2-7).
    /** A1-1/A2-2: stereo -> 5.1 by per-band direction and diffuseness, before the discrete renderer. */
    public final SpatialUnmix fold = new SpatialUnmix();
    /** A2-7: the loudness card's meter, fed from the decoded source. */
    public final LoudnessMeter meter = new LoudnessMeter();
    /** A2-1: the gain that follows from the measurement (additive, bypassable, ceiling-limited). */
    public final LoudnessMeter.Gain evening = new LoudnessMeter.Gain();
    public volatile boolean foldEnabled = true, eveningEnabled = false;
    /** 0.12.0 A1-1: fold depth, 1 = the full fold. */
    public volatile float foldStrength = 1f;
    public volatile float eveningTargetLufs = -20f;
    public volatile String foldStatus = "", loudnessLine = "";
    private float[] six = new float[0];
    private int engineChannels = 2;

    /** 0.13.3: what the input actually is, for the fold self-heal (false before the first flush). */
    public boolean stereoInput() { return channels == 2; }

    /**
     * 0.13.3: true when a flush has <em>actually</em> configured the six-channel fold bed — the graph's state, not
     * the switch's. The switch can be on while this is false (the rebuild that performs the reconfiguration was
     * swallowed); that difference is exactly what the Phoenix Sound panel's self-heal watches for.
     */
    public boolean foldBedActive() { return engineChannels == 6 && channels == 2; }

    // ---- 0.5.0 A1-3 / A1-5 / A4-6: speaker virtualisation, route tail, pacing truth.
    /** A1-3: 2x2 crosstalk cancellation, headphones only, after the renderer and before the evening gain. */
    public final CrosstalkCancel xtc = new CrosstalkCancel();
    /** A4-6: p99 block-delivery jitter, one increment per block, no allocation. */
    public final PacingStats pacing = new PacingStats();
    /** A1-5: the equal-power law for a route change. */
    public final RouteCrossfade routeFade = new RouteCrossfade(48000);
    public volatile boolean xtcEnabled;
    /** A1-4: the by-ear profile, in the only two axes a discrete bed can express. */
    public volatile float fitWidth = 1f;
    public volatile float fitTrimDb = 0f;
    public volatile boolean headphones = true;
    public volatile String xtcLine = "";
    /** 0.12.0: A1-3 depth, 0.7-1.0. Read per block; setStrength does not reset the rings. */
    public volatile float xtcStrength = 1.0f;
    public volatile String pacingLine = "";
    /** A2-7 channel activity, measured on the bed that actually reaches the renderer. */
    public volatile String activityLine = "";
    private final float[] actAcc = new float[6];
    private float[] tail = new float[2 * 9600];
    private int tailFrames;
    private long lastBlockNanos;
    private long statusFrames;

    /** Optional timing hook (Android side: CPU performance hint). Called on the playback thread; must not block. */
    public interface WorkListener { void onWork(long nanos, int blocks); }
    public volatile WorkListener workListener;

    public volatile String status = "Surround: waiting for audio";
    public volatile boolean processing = false;
    public volatile long framesIn = 0, framesOut = 0;

    public RoomStageAudioProcessor(RoomStageEngine engine) {
        this.engine = engine;
    }

    @Override
    protected AudioFormat onConfigure(AudioFormat f) throws UnhandledAudioFormatException {
        if (f.encoding != C.ENCODING_PCM_16BIT && f.encoding != C.ENCODING_PCM_FLOAT) {
            status = "Surround: NOT processing (encoding " + f.encoding + ")";
            return AudioFormat.NOT_SET;
        }
        if (f.sampleRate != 48000) {
            status = "Surround: NOT processing (" + f.sampleRate + " Hz, resampler inactive)";
            return AudioFormat.NOT_SET;
        }
        if (!RoomStageEngine.supports(f.channelCount)) {
            status = "Surround: NOT processing (" + f.channelCount + " channels unsupported)";
            return AudioFormat.NOT_SET;
        }
        return new AudioFormat(48000, 2, C.ENCODING_PCM_FLOAT);
    }

    @Override
    protected void onFlush(StreamMetadata metadata) {
        if (inputAudioFormat == AudioFormat.NOT_SET || outputAudioFormat == AudioFormat.NOT_SET) {
            processing = false;
            return;
        }
        // Format becomes active here (not in onConfigure). Allocation is fine: flush is not the per-block path.
        channels = inputAudioFormat.channelCount;
        encoding = inputAudioFormat.encoding;
        // 0.5.0: a stereo source with the fold on is presented as six discrete channels, so the renderer places
        // five of them around the head instead of running the stereo matrix.
        boolean foldHere = foldEnabled && channels == 2;
        fold.setIdentity(!foldHere);
        fold.setStrength(foldStrength);
        fold.setFit(fitWidth, fitTrimDb);
        fold.reset();
        meter.reset();
        evening.reset();
        evening.enabled = eveningEnabled;
        evening.targetLufs = eveningTargetLufs;
        if (tail.length < 2 * 9600) tail = new float[2 * 9600];
        engineChannels = foldHere ? 6 : channels;
        if (engine.channels() != engineChannels) engine.configure(engineChannels);
        else engine.reset();
        statusFrames = 0;
        pacing.setSampleRate(48000);
        lastBlockNanos = 0L;
        xtc.setEnabled(xtcEnabled);
        if (xtcEnabled) xtc.reset();
        java.util.Arrays.fill(actAcc, 0f);
        activityLine = "";
        foldStatus = foldHere ? fold.status() : "";
        loudnessLine = "";
        processing = true;
        status = "Surround: processing " + engine.layoutLabel() + (foldHere ? " (stereo fold)" : "");
    }

    /** A1-7: set only while the satellite prototype is sending. Null means the tap costs one comparison per block. */
    public volatile SatelliteTap satelliteTap;

    /**
     * A1-6: real-speaker calibration. Neutral by default, and neutral is not "close enough": the whole stage is
     * skipped by one boolean test, so a phone with no calibration is bit-identical to 0.10.0.
     */
    public final in.roomstage.player.dsp.AvrCalibration avr = new in.roomstage.player.dsp.AvrCalibration();
    /** 12 m at 48 kHz is 1679 samples; the ring is the next power of two above that, allocated once. */
    private final float[][] avrRing = new float[6][2048];
    private int avrPos;

    /** A2-5: 1 dB histogram of the scene level, so the noise floor costs ~100 comparisons per block, not a sort. */
    private final int[] levelHist = new int[98];
    private int histTick;
    /** Measured 5th-percentile floor, and the lift the guard currently allows. Both read by the UI. */
    public volatile float noiseFloorDb = -120f;
    public volatile float whisperAllowedDb = 0f;

    /** Trims and distances, in place. Delay is real samples, read from a ring so no sample is ever negative-time. */
    private void applyAvr(float[] bed, int frames, int channels) {
        int n = Math.min(6, channels);
        int len = avrRing[0].length;
        for (int c = 0; c < n; c++) {
            float db = avr.trimDb[c];
            int d = avr.delaySamples(c, 48000);
            if (db == 0f && d == 0) continue;
            float g = db == 0f ? 1f : (float) Math.pow(10, db / 20.0);
            if (d >= len) d = len - 1;
            float[] ring = avrRing[c];
            int p = avrPos;
            for (int f = 0; f < frames; f++) {
                int i = f * channels + c;
                ring[p] = bed[i] * g;
                int r = p - d;
                if (r < 0) r += len;
                bed[i] = ring[r];
                p++;
                if (p == len) p = 0;
            }
        }
        avrPos = (avrPos + frames) % len;
    }

    /** A2-5: feed the histogram one level per block; recompute the floor and the cap about once a second. */
    private void trackFloor(float levelDb) {
        if (levelDb <= -119f) return;
        int bin = (int) Math.floor(levelDb) + 96;
        if (bin < 0) bin = 0;
        if (bin > 97) bin = 97;
        levelHist[bin]++;
        if (++histTick < 100) return;                 // ~1 s of 10 ms blocks
        histTick = 0;
        for (int i = 0; i < levelHist.length; i++) levelHist[i] >>= 1;   // forget: a 10 s memory
        int total = 0;
        for (int v : levelHist) total += v;
        if (total < 50) return;
        int want = Math.max(1, total / 20);           // the 5th percentile, same rule as WhisperGuard
        int acc = 0;
        for (int i = 0; i < levelHist.length; i++) {
            acc += levelHist[i];
            if (acc >= want) { noiseFloorDb = i - 96; break; }
        }
        whisperAllowedDb = WhisperGuard.allowedDb(
                WhisperLift.maxDb(3), noiseFloorDb);
        engine.setWhisperCap(noiseFloorDb <= -119f ? 99f : whisperAllowedDb);
    }

    @Override
    public void queueInput(ByteBuffer buffer) {
        int bytes = encoding == C.ENCODING_PCM_16BIT ? 2 : 4;
        int frames = buffer.remaining() / (bytes * channels);
        if (frames == 0) { buffer.position(buffer.limit()); return; }
        int need = frames * channels;
        if (in.length < need) in = new float[need];                       // grows to the largest chunk once
        if (out.length < 2 * (frames + RoomStageEngine.B)) out = new float[2 * (frames + RoomStageEngine.B)];
        buffer.order(ByteOrder.nativeOrder());
        int pos = buffer.position();
        if (encoding == C.ENCODING_PCM_16BIT) {
            for (int i = 0; i < need; i++) in[i] = buffer.getShort(pos + 2 * i) * (1f / 32768f);
        } else {
            for (int i = 0; i < need; i++) in[i] = buffer.getFloat(pos + 4 * i);
        }
        buffer.position(pos + need * bytes);
        if (!avr.neutral()) applyAvr(in, frames, channels);
        // A1-7: the rear pair goes to the satellite ring. Nothing here waits, allocates or throws.
        SatelliteTap tap = satelliteTap;
        if (tap != null && channels >= 6) tap.write(in, frames, channels, SatelliteLink.REAR_L, SatelliteLink.REAR_R);
        // 0.5.2: every switch has to act on the next block, not on the next flush. Before this, turning evening
        // mode or speaker virtualisation on mid-playback did nothing at all, because the Gain and the XTC only
        // re-read their flag in onFlush() -- which is why the switches felt dead.
        boolean eveningOn = LiveSwitches.sync(eveningEnabled, eveningTargetLufs, evening,
                                     xtcEnabled, xtc, fitWidth, fitTrimDb, foldStrength, fold);
        boolean xtcOn = xtcEnabled;
        WorkListener wl = workListener;
        long t0 = wl != null ? System.nanoTime() : 0;
        float[] bed = in;
        if (engineChannels == 6 && channels == 2) {
            int need6 = frames * 6;
            if (six.length < need6) six = new float[need6];     // grows once, then never again
            fold.process(in, frames, six);
            for (int f = 0, i = 0; f < frames; f++) {
                for (int c = 0; c < 6; c++, i++) {
                    float v = six[i];
                    actAcc[c] += v * v;
                }
            }
            bed = six;
        }
        long nowNs = System.nanoTime();
        if (lastBlockNanos != 0L) pacing.onBlock(frames, nowNs - lastBlockNanos);
        lastBlockNanos = nowNs;
        meter.feed(in, frames, channels);                        // A2-7: measure the source, not the effect
        int written = engine.process(bed, frames, out);
        trackFloor(engine.whisperLevelDb());          // A2-5: the floor the guard reasons about, measured live
        if (written > 0 && xtcOn && xtc.active(headphones)) {
            xtc.setStrength(xtcStrength);                                                     // A1-3
            xtc.process(out, written);
        }
        if (written > 0 && routeFade.active()) crossfadeTail(out, written);                  // A1-5
        if (eveningOn && written > 0) evening.process(out, written, 2, meter);
        if (written > 0) rememberTail(out, written);
        if (wl != null && written > 0) wl.onWork(System.nanoTime() - t0, written / RoomStageEngine.B);
        framesIn += frames;
        // One string every second at most: building text per block would allocate on the audio thread.
        long sec = framesIn / 48000;
        if (sec != statusFrames) {
            statusFrames = sec;
            foldStatus = foldEnabled && channels == 2 ? fold.status() : "";
            loudnessLine = meter.report();
            xtcLine = xtc.status(headphones);
            pacingLine = pacing.line();
            activityLine = activityReport();
            java.util.Arrays.fill(actAcc, 0f);
        }
        emit(written);
    }

    private void emit(int frames) {
        if (frames == 0) return;
        ByteBuffer o = replaceOutputBuffer(frames * 8);
        for (int i = 0; i < frames * 2; i++) o.putFloat(out[i]);
        o.flip();
        framesOut += frames;
    }

    @Override
    protected void onQueueEndOfStream() {
        if (!processing) return;
        if (out.length < 2 * RoomStageEngine.B) out = new float[2 * RoomStageEngine.B];
        emit(engine.drain(out));
    }

    @Override
    protected void onReset() {
        // A1-5: a reset is a route change (sink reconfigure). The last 200 ms are kept and faded out with the
        // equal-power law while the new path fades in, so nothing is cut mid-waveform.
        if (tailFrames > 0) routeFade.start();

        engine.reset();
        fold.reset();
        meter.reset();
        evening.reset();
        foldStatus = "";
        loudnessLine = "";
        processing = false;
        status = "Surround: idle";
    }

    /** Per-channel share of the bed's energy, so "channel activity" is a measurement and not a claim. */
    private String activityReport() {
        if (!(engineChannels == 6 && channels == 2)) return "Activity: n/a (not a folded stereo bed)";
        float total = 0f;
        for (float v : actAcc) total += v;
        if (total <= 0f) return "Activity: silent";
        String[] names = {"FL", "FR", "FC", "LFE", "BL", "BR"};
        StringBuilder b = new StringBuilder("Activity: ");
        for (int c = 0; c < 6; c++) {
            float pct = 100f * actAcc[c] / total;
            if (c > 0) b.append(" \u00b7 ");
            b.append(names[c]).append(' ').append(Math.round(pct)).append('%');
        }
        return b.toString();
    }

    /** Mixes the retained pre-reset tail under the new output with the equal-power law, frame by frame. */
    private void crossfadeTail(float[] out, int frames) {
        int avail = Math.min(tailFrames, frames);
        for (int f = 0; f < frames; f++) {
            float go = routeFade.gainOld(), gn = routeFade.gainNew();
            int i = 2 * f;
            if (f < avail) {
                out[i] = tail[2 * f] * go + out[i] * gn;
                out[i + 1] = tail[2 * f + 1] * go + out[i + 1] * gn;
            } else {
                out[i] *= gn;
                out[i + 1] *= gn;
            }
            routeFade.advance(1);
            if (!routeFade.active()) break;
        }
    }

    /** Keeps the most recent 200 ms of output, so the next reset has something to fade from. */
    private void rememberTail(float[] out, int frames) {
        int keep = Math.min(frames, 9600);
        int src = 2 * (frames - keep);
        if (keep == 9600) {
            System.arraycopy(out, src, tail, 0, 2 * 9600);
            tailFrames = 9600;
            return;
        }
        if (tailFrames < 9600) {
            // H4 (0.13.6): the shift must drop only the overflow, not make room when there is room. The old
            // min(tailFrames, 9600 - keep) shifted the WHOLE tail whenever the new block still fit (the length-0
            // arraycopy then let the append overwrite it), so the tail never grew past the first emitted block
            // (~5-10 ms) and the A1-5 route crossfade faded out over a repeating snippet instead of the retained
            // 200 ms. max() keeps everything that fits and drops only what overflows; the full branch below is
            // the tailFrames == 9600 case of the same rule.
            int shift = Math.max(0, tailFrames + keep - 9600);
            if (shift > 0) System.arraycopy(tail, 2 * shift, tail, 0, 2 * (tailFrames - shift));
            System.arraycopy(out, src, tail, 2 * (tailFrames - shift), 2 * keep);
            tailFrames = Math.min(9600, tailFrames - shift + keep);
        } else {
            System.arraycopy(tail, 2 * keep, tail, 0, 2 * (9600 - keep));
            System.arraycopy(out, src, tail, 2 * (9600 - keep), 2 * keep);
        }
    }
}
