// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.dsp;

/**
 * 0.4.6 Whisper Lift: a gentle, slow <b>upward</b> compressor for quiet passages (whispers, breathing, room tone, distant
 * ambience) that sits <b>before</b> the surround renderer.
 *
 * <p><b>Surround is untouched.</b> One gain is computed for the whole frame and applied identically to every channel
 * (FL, FR, C, LFE, surrounds, backs). The ratios between the channels, which carry the direction of every sound, stay exactly
 * the same, and because the renderer is linear the binaural image after the HRTFs is the same too, only louder in quiet scenes.
 * Nothing is mixed between channels and no channel is boosted more than another.
 *
 * <p><b>How it decides.</b> The detector measures the summed power of all channels except LFE after a 150 Hz high-pass (so
 * rumble does not count as "loud"), smoothed over about 0.4 s. Below the threshold (-30 dBFS, about normal film dialogue) the
 * lift grows with 0.6 dB per dB of quietness up to the level's maximum (Gentle +6, Medium +9, Strong +12 dB). Normal and loud
 * passages get exactly 0 dB: the samples pass bit-identically.
 *
 * <p><b>Never makes loud things louder.</b> The gain is capped per block so no sample is lifted above -6 dBFS (a sample already
 * above that keeps gain 1). When a loud sound starts after a quiet stretch the gain is lowered before the first loud sample of
 * that block (no overshoot), and only rises again slowly (6 dB/s), so there is no pumping or "breathing".
 *
 * <p><b>Silence and hiss are not pumped up.</b> Below -70 dB (digital silence, encoder noise) the lift is held, not raised;
 * between -70 and -60 dB it is scaled down.
 *
 * <p>Allocation-free per block; state only (no look-ahead, no added latency).
 */
public final class WhisperLift {
    public static final int OFF = 0, GENTLE = 1, MEDIUM = 2, STRONG = 3;
    public static final String[] NAMES = {"Off", "Gentle (+6 dB max)", "Medium (+9 dB max)", "Strong (+12 dB max)"};
    public static final String[] SHORT = {"Off", "Gentle", "Medium", "Strong"};
    static final float[] MAX_DB = {0f, 6f, 9f, 12f};
    public static final float THRESHOLD_DB = -30f, SLOPE = 0.6f, GATE_LO_DB = -70f, GATE_HI_DB = -60f, SAFE_PEAK = 0.5f;
    static final float RISE_DB_PER_S = 6f, FALL_SECONDS = 0.04f, ATTACK_SECONDS = 0.05f, RELEASE_SECONDS = 0.4f, HOLD_DECAY_SECONDS = 8f;

    private final float sampleRate;
    private final float hpA;
    private final float[] hpX = new float[8], hpY = new float[8];
    private double power = 0;
    private boolean ready = false;
    private float liftDb = 0f;     // smoothed target-follower (dB)
    private float gain = 1f;       // gain applied at the end of the last block (linear)

    /** Current lift for the info overlay / settings (dB, >= 0). Written by the audio thread. */
    public volatile float currentDb = 0f;
    /** Detector level (dBFS, summed power), for diagnostics. */
    public volatile float levelDb = -120f;

    /**
     * A2-5: the most this lift is allowed to rise, in dB, set from the measured noise floor by
     * {@link WhisperGuard#allowedDb}. 99 means "no cap", which is what an unknown floor gives, so a clean film
     * behaves exactly as it did before the guard existed.
     */
    public volatile float capDb = 99f;

    public WhisperLift(float sampleRate) {
        this.sampleRate = sampleRate;
        this.hpA = (float) Math.exp(-2 * Math.PI * 150.0 / sampleRate);
    }

    public void reset() {
        java.util.Arrays.fill(hpX, 0);
        java.util.Arrays.fill(hpY, 0);
        power = 0;
        ready = false;
        liftDb = 0;
        gain = 1;
        currentDb = 0;
        levelDb = -120;
    }

    /** Target lift in dB for a detector level (pure; host-tested). */
    public static float targetDb(float levelDb, int level) {
        if (level <= OFF || level > STRONG) return 0f;
        float lift = Math.max(0f, Math.min(MAX_DB[level], (THRESHOLD_DB - levelDb) * SLOPE));
        if (levelDb <= GATE_LO_DB) return Float.NaN; // hold
        if (levelDb < GATE_HI_DB) lift *= (levelDb - GATE_LO_DB) / (GATE_HI_DB - GATE_LO_DB);
        return lift;
    }

    public static float maxDb(int level) { return level <= OFF || level > STRONG ? 0f : MAX_DB[level]; }

    /**
     * Processes one interleaved block in place.
     * @param lfeIndex channel index of LFE (excluded from detection, but gets the same gain), or -1
     */
    public void process(float[] buf, int frames, int channels, int lfeIndex, int level) {
        if (frames <= 0 || channels <= 0) return;
        if (level <= OFF) { // switching off: glide back to unity over this block, then bypass
            if (gain != 1f) { applyRamp(buf, frames, channels, gain, 1f, 0, frames); gain = 1f; }
            liftDb = 0; currentDb = 0; ready = false; power = 0;
            return;
        }
        // --- detector: summed power of the high-passed non-LFE channels, block peak of all channels
        double blockPower = 0;
        float peak = 0;
        int chs = Math.min(channels, 8);
        for (int ch = 0; ch < chs; ch++) {
            boolean detect = ch != lfeIndex;
            float x1 = hpX[ch], y1 = hpY[ch];
            double acc = 0;
            for (int n = 0; n < frames; n++) {
                float v = buf[n * channels + ch];
                if (!Float.isFinite(v)) v = 0;
                float a = Math.abs(v);
                if (a > peak) peak = a;
                if (detect) {
                    float y = hpA * (y1 + v - x1);
                    x1 = v; y1 = y;
                    acc += (double) y * y;
                }
            }
            hpX[ch] = x1; hpY[ch] = Math.abs(y1) < 1e-20f ? 0f : y1;
            if (detect) blockPower += acc / frames;
        }
        float dt = frames / sampleRate;
        if (!ready) { power = blockPower; ready = true; }
        else {
            float tau = blockPower > power ? ATTACK_SECONDS : RELEASE_SECONDS;
            power += (blockPower - power) * (1 - Math.exp(-dt / tau));
        }
        float level_ = power > 1e-14 ? (float) (10 * Math.log10(power)) : -140f;
        levelDb = level_;
        // --- target follower: slow rise, quick fall, hold in silence
        float target = targetDb(level_, level);
        if (Float.isNaN(target)) liftDb *= (float) Math.exp(-dt / HOLD_DECAY_SECONDS);
        else if (target > liftDb) liftDb = Math.min(target, liftDb + RISE_DB_PER_S * dt);
        else liftDb += (target - liftDb) * (float) (1 - Math.exp(-dt / FALL_SECONDS));
        float cap = capDb;
        if (liftDb > cap) liftDb = cap;               // A2-5: the refusal, in the signal path, not in a dialog
        if (liftDb < 1e-3f) liftDb = 0f;
        float want = liftDb == 0f ? 1f : (float) Math.pow(10, liftDb / 20.0);
        // --- peak safety: never lift a sample above SAFE_PEAK (gain 1 for anything already louder)
        float safe = peak > 0 ? Math.max(1f, SAFE_PEAK / peak) : want;
        float end = Math.min(want, safe);
        if (end < want) liftDb = (float) (20 * Math.log10(end)); // recover from here at the slow rise rate
        float start = gain;
        if (start == 1f && end == 1f) { currentDb = 0; return; } // bit-exact bypass
        if (end >= start) applyRamp(buf, frames, channels, start, end, 0, frames);
        else {
            // falling: reach `end` no later than the first frame that would exceed SAFE_PEAK at the old gain
            int first = frames;
            for (int n = 0; n < frames && first == frames; n++)
                for (int ch = 0; ch < channels; ch++) if (Math.abs(buf[n * channels + ch]) * start > SAFE_PEAK) { first = n; break; }
            int rampFrom = first == frames ? 0 : Math.max(0, first - 32), rampTo = first == frames ? frames : first;
            if (rampFrom > 0) scale(buf, 0, rampFrom, channels, start);
            applyRamp(buf, frames, channels, start, end, rampFrom, rampTo);
            if (rampTo < frames) scale(buf, rampTo, frames, channels, end);
        }
        gain = end;
        currentDb = end <= 1f ? 0f : (float) (20 * Math.log10(end));
    }

    private static void scale(float[] buf, int from, int to, int channels, float g) {
        if (g == 1f) return;
        for (int i = from * channels; i < to * channels; i++) buf[i] *= g;
    }

    /** Linear gain ramp g0 -> g1 over frames [from, to); frames >= to get g1. */
    private static void applyRamp(float[] buf, int frames, int channels, float g0, float g1, int from, int to) {
        int len = Math.max(1, to - from);
        float dg = (g1 - g0) / len;
        for (int n = from; n < to; n++) {
            float g = g0 + dg * (n - from + 1);
            int o = n * channels;
            for (int ch = 0; ch < channels; ch++) buf[o + ch] *= g;
        }
    }
}
