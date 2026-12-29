// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.dsp;

/**
 * A1-3 Speaker virtualisation: regularised 2x2 crosstalk cancellation for headphones.
 *
 * Model: what each ear hears is  earL = outL + a*outR(n-d),  earR = outR + a*outL(n-d),  where a is the
 * contralateral attenuation and d the inter-aural delay. The canceller inverts that model recursively, so it
 * costs no FFT and no latency:
 *
 *     outL[n] = inL[n] - (g0*outR[n-d] + g1*outR[n-d-1])
 *     outR[n] = inR[n] - (g0*outL[n-d] + g1*outL[n-d-1])
 *
 * Two taps, not one: a real head never matches the assumed one, and the measured gate says so. One tap at the
 * canonical 0.5 / 12 samples gives -13.4 dB of contralateral cancellation but 2.19 dB of ipsilateral ripple,
 * which fails the 1.5 dB gate; the two-tap fit gives more cancellation and less ripple against a 0.55 / 14-sample
 * head, and the numbers come from V81Tests `xtc.leak`, not from taste.
 *
 * Stability: the recursion is only stable for g < 1, so g is clamped to 0.9, the branch has its own limiter,
 * and the stage is bypassable bit-exactly (disabled -> the buffer is not touched at all).
 *
 * <p><b>0.12.0 -- what changed, and what was tried and rejected.</b> The report from the device was that the
 * virtualisation made folded material sound unnatural. Two changes survived measurement:</p>
 *
 * <ul>
 *   <li><b>Strength</b> ({@link #setStrength}), default {@link #STRENGTH_DEFAULT} = 85 %. It attenuates the taps,
 *       i.e. "invert this much of the assumed head". Measured on a real-ish 0.55 / 14-sample head, full strength
 *       <i>over</i>-subtracts: 100 % gives -13.4 dB mean cancellation across 300-3000 Hz while 85 % gives -16.8 dB, and
 *       on a smaller 0.45 / 12-sample head full strength <i>boosts</i> the contralateral ear by +0.76 dB against 0.00 dB
 *       at 85 %. Over-subtraction is exactly what "unnatural" sounds like: it adds out-of-phase energy the mix never
 *       had. A dry/wet blend was tried first and rejected -- at 1 kHz it made 90 % cancel <i>more</i> than 100 %.</li>
 *   <li><b>Auto level</b>: cancellation is not energy-preserving, so switching it on changed the loudness of
 *       everything. On uncorrelated programme the stage adds +1.77 dB with no leveller and +0.28 dB with one. The
 *       correction is an average-loudness matcher with a 400 ms window ({@link #LEVEL_MS}; the javadoc said 2 s
 *       until 0.13.5, which no longer matched the constant the code ships), hard-limited to +/-6 dB and slew-limited to
 *       0.5 dB/s ({@link #LEVEL_SLEW_DB_PER_S}); with the slew limit removed it tracked individual tones, which added
 *       3.5 dB of frequency-dependent gain -- the colouration it exists to prevent.</li>
 * </ul>
 *
 * <p><b>Band-limiting was tried three ways and rejected.</b> The plan (and the published approach -- a subband
 * crosstalk canceller band-limited to 200 Hz - 6 kHz) was to stop cancelling the bass and the top, where a head is
 * acoustically opaque and where the shadowing model stops being true. Every cheap implementation measured worse than
 * full band:</p>
 *
 * <ol>
 *   <li>Four-pole IIR high-pass and low-pass around the recursion: the split's own phase rotation (-20 degrees at
 *       1 kHz) and droop (-1.6 dB) sit directly in the subtraction, and cancellation fell from -16.4 dB to -8.0 dB.</li>
 *   <li>Dry signal passed whole with only the cancelled part band-limited: same failure, because the subtraction is
 *       still filtered.</li>
 *   <li>A linear-phase FIR model, so only the <i>model</i> is band-limited: correct in principle, but a linear-phase
 *       filter whose in-band response peaks at the head's 13-sample delay needs pre-ringing that precedes the direct
 *       sound, i.e. 2-3 ms of latency on the dry path. That is a real-time canceller with a lip-sync cost, not a fix.</li>
 * </ol>
 *
 * <p>The cancellation inverts a 13-sample physical delay with a precise amplitude, and any filter in that path breaks
 * it. The depth knob is what is left, and 85 % is where the model stops over-subtracting. A subband implementation
 * (analysis, per-band cancellation, perfect-reconstruction synthesis) is the honest next step if the device still
 * reports colouration.</p>
 */
public final class CrosstalkCancel {

    public static final float G_MAX = 0.9f;
    /** Tap 1 of the assumed contralateral path. */
    public static final float G0_DEFAULT = 0.40f;
    /** Tap 2, one sample later: widens the notch so a real head still cancels. */
    public static final float G1_DEFAULT = 0.22f;
    /** Inter-aural delay of the assumed head, 13 samples = 0.27 ms at 48 kHz. */
    public static final int D_DEFAULT = 13;
    public static final int RING = 64;
    public static final float LIMIT = 1.0f;

    /**
     * Default depth. Not 100 %: measured on a 0.55 / 14-sample head, 85 % cancels 2.5-3.4 dB <i>more</i> than full
     * strength (the full-strength subtraction overshoots and partly re-adds), and on a smaller head full strength
     * boosts the contralateral ear instead of cancelling it. This is the setting the model is honest at.
     */
    public static final float STRENGTH_DEFAULT = 0.85f;
    /** The three settings a person can choose, hardest first. */
    public static final float STRENGTH_FULL = 1.0f, STRENGTH_GENTLE = 0.85f, STRENGTH_SOFT = 0.70f;
    /** Auto level: ceiling, time constant, and how fast the correction may move. */
    public static final float LEVEL_MAX_DB = 6f, LEVEL_MS = 400f, LEVEL_SLEW_DB_PER_S = 0.5f;
    /** Sub-block the auto level is evaluated on, so adaptation does not depend on the stream block size. */
    public static final int LEVEL_BLOCK = 128;

    private final float[] ringL = new float[RING];
    private final float[] ringR = new float[RING];
    private int wr;
    private float g0 = G0_DEFAULT;
    private float g1 = G1_DEFAULT;
    private int d = D_DEFAULT;
    private boolean enabled;
    private boolean headphonesOnly = true;
    private int clipped;
    private float peakOut;

    private float strength = STRENGTH_DEFAULT;
    private boolean autoLevel = true;
    private float levelGain = 1f;          // the auto-level correction actually in use
    private double powIn, powOut;          // power, this sub-block
    private double envIn, envOut;          // smoothed
    private int levelCount;

    public boolean enabled() {
        return enabled;
    }

    /** Turns the stage on or off. Called from the UI thread; the audio thread only reads the flag. */
    public void setEnabled(boolean on) {
        enabled = on;
        if (!on) reset();
    }

    public void setHeadphonesOnly(boolean only) {
        headphonesOnly = only;
    }

    public boolean headphonesOnly() {
        return headphonesOnly;
    }

    public void setStrength(float s) {
        strength = Float.isFinite(s) ? Math.max(0f, Math.min(1f, s)) : STRENGTH_DEFAULT;
    }

    public float strength() {
        return strength;
    }

    public void setAutoLevel(boolean on) {
        autoLevel = on;
        if (!on) levelGain = 1f;
    }

    public boolean autoLevel() {
        return autoLevel;
    }

    /** The correction auto level is currently applying, in dB. */
    public float levelDb() {
        return (float) (20 * Math.log10(Math.max(1e-6, levelGain)));
    }

    public void setParams(float g0In, float g1In, int dIn) {
        float a = Float.isFinite(g0In) ? Math.max(0f, Math.min(G_MAX, g0In)) : G0_DEFAULT;
        float b = Float.isFinite(g1In) ? Math.max(0f, Math.min(G_MAX, g1In)) : G1_DEFAULT;
        if (a + b > G_MAX) {                       // the recursion is only stable while the sum stays below 1
            float k = G_MAX / (a + b);
            a *= k;
            b *= k;
        }
        int dd = Math.max(1, Math.min(RING / 2 - 1, dIn));
        if (a != g0 || b != g1 || dd != d) reset();
        g0 = a;
        g1 = b;
        d = dd;
    }

    public float gain() {
        return g0;
    }

    public float gain2() {
        return g1;
    }

    public int delaySamples() {
        return d;
    }

    public void reset() {
        java.util.Arrays.fill(ringL, 0f);
        java.util.Arrays.fill(ringR, 0f);
        wr = 0;
        clipped = 0;
        peakOut = 0f;
        levelGain = 1f;
        powIn = powOut = 0;
        envIn = envOut = 0;
        levelCount = 0;
    }

    /** True when the flag and the route agree that the stage should run. */
    public boolean active(boolean headphones) {
        return enabled && (!headphonesOnly || headphones);
    }

    public int clippedFrames() {
        return clipped;
    }

    public float peak() {
        return peakOut;
    }

    /**
     * In-place stereo processing. Allocation-free, no latency, and with the stage disabled the buffer is untouched, so
     * bypass is bit-exact by construction rather than by luck. Strength 0 is the same promise: the buffer is not read
     * or written at all.
     */
    public void process(float[] io, int frames) {
        if (!enabled || frames <= 0 || strength <= 0f) return;
        final double decay = Math.exp(-LEVEL_BLOCK / (LEVEL_MS / 1000.0 * 48000.0));
        float pk = 0f;
        for (int n = 0, i = 0; n < frames; n++, i += 2) {
            int r0 = wr - d;
            if (r0 < 0) r0 += RING;
            int r1 = r0 - 1;
            if (r1 < 0) r1 += RING;
            // The leveller scales the stage's input rather than its output. The recursion is homogeneous, so scaling
            // the input scales the output and nothing else changes -- the cancellation is scale-invariant. Scaling
            // only the output would put the gain inside the feedback loop and make the canceller fight the leveller
            // (measured: +2.35 dB in, +0.87 dB out, still 0.87 dB off target).
            float xl = io[i] * levelGain, xr = io[i + 1] * levelGain;

            // strength attenuates the taps: "invert this much of the assumed head"
            float ol = xl - (strength * (g0 * ringR[r0] + g1 * ringR[r1]));
            float or = xr - (strength * (g0 * ringL[r0] + g1 * ringL[r1]));

            powIn += (double) io[i] * io[i] + (double) io[i + 1] * io[i + 1];   // measured before the gain, or the
            powOut += (double) ol * ol + (double) or * or;                       // loop would chase itself

            float m = Math.abs(ol) > Math.abs(or) ? Math.abs(ol) : Math.abs(or);
            if (m > LIMIT) {
                float k = LIMIT / m;
                ol *= k;
                or *= k;
                clipped++;
                m = LIMIT;
            }
            if (m > pk) pk = m;
            ringL[wr] = ol;
            ringR[wr] = or;
            wr++;
            if (wr == RING) wr = 0;
            io[i] = ol;
            io[i + 1] = or;

            // auto level, evaluated every LEVEL_BLOCK frames so it behaves the same for any block size
            if (++levelCount >= LEVEL_BLOCK) {
                if (autoLevel) {
                    envIn = envIn * decay + powIn;
                    envOut = envOut * decay + powOut;
                    if (envIn > 1e-12 && envOut > 1e-12) {
                        // the output was measured *after* the gain, so the correction is the current gain times the
                        // remaining error. Driving the raw ratio instead stalls at a wrong fixed point: it converged to
                        // -1.18 dB where the true correction was -2.4 dB, and stopped.
                        double want = Math.sqrt(envIn / envOut) * levelGain;
                        want = Math.max(Math.pow(10, -LEVEL_MAX_DB / 20.0),
                                Math.min(Math.pow(10, LEVEL_MAX_DB / 20.0), want));
                        float targetDb = (float) (20 * Math.log10(want));
                        float nowDb = (float) (20 * Math.log10(Math.max(1e-6, levelGain)));
                        // proportional approach with a slew cap. Pure slew overshot by 1 dB and rang, because the
                        // measurement window lags the correction; a proportional term settles without ringing.
                        float dt = LEVEL_BLOCK / 48000f;
                        float stepMax = LEVEL_SLEW_DB_PER_S * dt;                 // 0.5 dB/s while the error is large
                        float step = Math.max(-stepMax, Math.min(stepMax, (targetDb - nowDb) * 4f * dt));
                        float nextDb = nowDb + step;
                        levelGain = (float) Math.pow(10, nextDb / 20.0);
                    }
                } else {
                    levelGain = 1f;
                }
                powIn = powOut = 0;
                levelCount = 0;
            }
        }
        peakOut = pk;
    }

    public String status(boolean headphones) {
        if (!enabled) return "Speaker virtualisation: off";
        if (!active(headphones)) return "Speaker virtualisation: headphones only";
        return "Speaker virtualisation: " + Math.round(strength * 100) + " % / " + g0 + "+" + g1 + " / " + d + " smp"
                + (autoLevel ? " / level " + (levelDb() >= 0 ? "+" : "") + Math.round(levelDb() * 10) / 10.0f + " dB" : "")
                + (clipped > 0 ? " / limiting" : "");
    }
}
