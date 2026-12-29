// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.dsp;

import in.roomstage.cinema.MasterDynamics;

/**
 * "Speaker stereo" output (0.2.1): a plain stereo downmix for loudspeakers, done in the app the way Kodi and VLC do it,
 * instead of handing 5.1/7.1 PCM to Android. Android's built-in AOSP downmix divides the folded sum by 2 (-6 dB) to avoid
 * clipping, which makes multichannel films quiet on the device speakers.
 *
 * No HRTF (binaural is meant for headphones), no reverb, no EQ, no delay. Fold-down matrix: front L/R at unity, centre and
 * every surround at -3 dB (ITU Lo/Ro, the same coefficients as Kodi/VLC and the RoomStage OFF fold-down). LFE: omitted by
 * default, as in ITU Lo/Ro and Kodi (tablet speakers barely reproduce it, and it only costs headroom); optionally added at
 * -3 dB, as Android does. Stereo passes straight through, mono goes to both speakers.
 *
 * Loudness and protection use the UNCHANGED RoomStage 0.13 MasterDynamics: the headroom estimate is the power sum of the
 * matrix (channels treated as independent, same "POWER" convention as the discrete renderer), the optional Leveler is
 * the 0.13 Leveler, the user boost is 0.13's own output volume (outputDb, max +6 dB), and the .944 knee and limiter stay
 * active on every sample. Allocation-free after construction.
 *
 * 0.2.2 "Speaker boost" up to +12 dB: the part above +6 dB is a plain pre-gain on the folded stereo signal, applied BEFORE
 * MasterDynamics (so before its knee and .944 limiter) and deliberately NOT included in the headroom estimate — it is meant
 * to drive the limiter harder. It glides (two cascaded 25 ms one-poles, click-free), and at 0 the code path is skipped
 * (bit-identical to 0.2.1).
 */
public final class SpeakerDownmix {
    public static final int B = RoomStageEngine.B;
    private static final float M3 = .70710677f;
    public final int count;
    private final int[] role;
    private final float[] curL = new float[8], curR = new float[8], tgtL = new float[8], tgtR = new float[8];
    private boolean lfeNow;
    public final MasterDynamics dynamics;
    public volatile MasterDynamics.Settings dynamicsSettings;
    public volatile boolean lfe;
    public float reductionDb = 0;
    public static final float PRE_MAX_DB = 6f;
    /** Extra speaker boost before the limiter, 0..+6 dB (the second half of the 0..+12 dB Speaker boost). */
    public volatile float preGainDb = 0f;

    /**
     * 0.13.1 corrections, found by measurement (see AUDIT-A-signal.md) and not by taste.
     *
     * <p>(1) The headroom estimate was a power sum — channels assumed independent. Measured: six channels of the same
     * signal peak 4.65 dB above what that estimate believes, so on coherent mixes the limiter works overtime and loud
     * passages flatten. The fold now keeps a slow envelope of the peak it actually produced and tells the dynamics
     * stage the larger of the two.</p>
     *
     * <p>(2) The LFE channel was folded at full bandwidth — measured flat from 50 Hz to 1 kHz. It is now low-passed at
     * 120 Hz (second order, Q 0.707) before it reaches the fold, which is where ITU/Dolby bass management puts it.</p>
     *
     * <p>{@code false} restores the 0.13 fold exactly, sample for sample; the switch is in Phoenix Sound.</p>
     */
    public static volatile boolean corrected = true;

    /** Diagnostics for Details: the gain the fold told the dynamics stage, and the gain it really applied. */
    public volatile float lastEstimate = 1f, lastRealGain = 0f;

    // LFE low-pass state (only used when the LFE channel is folded in and {@link #corrected} is on)
    private float lfeX1, lfeX2, lfeY1, lfeY2;
    private static final float LFE_B0, LFE_B1, LFE_B2, LFE_A1, LFE_A2;
    static {
        double w0 = 2 * Math.PI * 120.0 / 48000.0, cw = Math.cos(w0), alpha = Math.sin(w0) / (2 * 0.7071067811865476);
        double a0 = 1 + alpha;
        LFE_B0 = (float) ((1 - cw) / 2 / a0);
        LFE_B1 = (float) ((1 - cw) / a0);
        LFE_B2 = LFE_B0;
        LFE_A1 = (float) (-2 * cw / a0);
        LFE_A2 = (float) ((1 - alpha) / a0);
    }

    /** Second-order low-pass at 120 Hz on one LFE sample. */
    private float lfeLowPass(float x) {
        float y = LFE_B0 * x + lfeX1;
        lfeX1 = LFE_B1 * x - LFE_A1 * y + lfeX2;
        lfeX2 = LFE_B2 * x - LFE_A2 * y;
        return y;
    }
    private float preNow = 1f, preMid = 1f;
    // two cascaded 25 ms one-poles: the glide starts with zero slope (a single one-pole starts with a kink -> HF splatter)
    private static final float PRE_COEF = (float) (1 - Math.exp(-1.0 / (0.025 * 48000)));

    static float preTarget(float db) { return db <= 0 ? 1f : (float) Math.pow(10, Math.min(PRE_MAX_DB, db) / 20.0); }

    public SpeakerDownmix(int count, boolean lfe, MasterDynamics.Settings dyn) {
        int[] r = DiscreteRenderer.roles(count);
        if (r == null) throw new IllegalArgumentException("Unsupported layout " + count);
        this.count = count;
        this.role = r;
        this.lfe = lfe;
        this.lfeNow = lfe;
        dynamicsSettings = dyn == null ? MasterDynamics.Settings.defaults() : dyn;
        dynamics = new MasterDynamics(48000, 2, dynamicsSettings);
        matrix(lfe, curL, curR);
    }

    /** Fold-down coefficients for this layout. */
    void matrix(boolean withLfe, float[] l, float[] r) {
        for (int i = 0; i < count; i++) {
            float a = 0, b = 0;
            switch (role[i]) {
                case DiscreteRenderer.FL: a = 1; break;
                case DiscreteRenderer.FR: b = 1; break;
                case DiscreteRenderer.FC: if (count == 1) { a = 1; b = 1; } else { a = M3; b = M3; } break;
                case DiscreteRenderer.LFE: if (withLfe) { a = M3; b = M3; } break;
                case DiscreteRenderer.BL: case DiscreteRenderer.SL: a = M3; break;
                case DiscreteRenderer.BR: case DiscreteRenderer.SR: b = M3; break;
                case DiscreteRenderer.BC: a = .5f; b = .5f; break;
                default: break;
            }
            l[i] = a;
            r[i] = b;
        }
    }

    /** Power-sum headroom estimate of a matrix (largest output side). */
    public static float powerPeak(float[] l, float[] r, int count) {
        double pl = 0, pr = 0;
        for (int i = 0; i < count; i++) { pl += l[i] * l[i]; pr += r[i] * r[i]; }
        return (float) Math.sqrt(Math.max(pl, pr));
    }

    public float estimate() {
        float[] l = new float[8], r = new float[8];
        matrix(lfe, l, r);
        return powerPeak(l, r, count);
    }

    public void reset() {
        dynamics.reset();
        matrix(lfe, curL, curR);
        lfeNow = lfe;
        preNow = preMid = preTarget(preGainDb);
        lfeX1 = lfeX2 = lfeY1 = lfeY2 = 0f;                 // 0.13.1
        gainEnv = 0f;
    }

    /** 0.13.1: slow envelope of the gain the fold really applied (2 s to fall back). */
    private float gainEnv = 0f;
    private static final float PEAK_DECAY = (float) Math.exp(-1.0 / (2.0 * 48000 / B));

    /** input: interleaved count*B samples; output: interleaved stereo 2*B samples. */
    public void process(float[] input, float[] output) {
        final boolean fix = corrected;                       // read once per block: the switch cannot change mid-block
        // The LFE filter is fed on every block whether or not LFE is in the mix, so its state is already settled
        // when the channel is switched in. Zeroing it there caused a step response — SPK.clicks measured it.
        boolean want = lfe;
        boolean ramp = want != lfeNow;
        if (ramp) matrix(want, tgtL, tgtR);
        float estimate = 0;
        double sqIn = 0, sqOut = 0;         // 0.13.1: what the fold was given, and what it made of it
        for (int n = 0; n < B; n++) {
            float l = 0, r = 0, t = ramp ? (n + 1) / (float) B : 0f;
            int at = n * count;
            for (int ch = 0; ch < count; ch++) {
                float v = input[at + ch];
                if (!Float.isFinite(v)) v = 0;
                v = Math.max(-8, Math.min(8, v));
                sqIn += (double) v * v;
                // 0.13.1: the LFE channel is band-limited before it is folded, when LFE is in the mix at all
                if (fix && role[ch] == DiscreteRenderer.LFE) v = lfeLowPass(v);
                float gl = curL[ch], gr = curR[ch];
                if (ramp) { gl += (tgtL[ch] - gl) * t; gr += (tgtR[ch] - gr) * t; }
                l += gl * v;
                r += gr * v;
            }
            output[2 * n] = l;
            output[2 * n + 1] = r;
            sqOut += (double) l * l + (double) r * r;
        }
        if (ramp) {
            float before = powerPeak(curL, curR, count), after = powerPeak(tgtL, tgtR, count);
            estimate = Math.max(before, after);
            System.arraycopy(tgtL, 0, curL, 0, count);
            System.arraycopy(tgtR, 0, curR, 0, count);
            lfeNow = want;
        } else estimate = powerPeak(curL, curR, count);
        float tgt = preTarget(preGainDb);
        if (preNow != 1f || preMid != 1f || tgt != 1f) {
            float m = preMid, g = preNow;
            for (int n = 0; n < B; n++) {
                m += (tgt - m) * PRE_COEF;
                g += (m - g) * PRE_COEF;
                output[2 * n] *= g;
                output[2 * n + 1] *= g;
            }
            boolean settled = Math.abs(g - tgt) < 1e-6f && Math.abs(m - tgt) < 1e-6f;
            preMid = settled ? tgt : m;
            preNow = settled ? tgt : g;
        }
        // 0.13.1: the truth about this block. A power sum assumes the channels are independent; a film mix often is
        // not, and the measured error on fully coherent content is 4.65 dB in the optimistic direction. The larger of
        // the matrix estimate and a slow envelope of the peak actually produced is what the dynamics stage is told.
        if (fix) {
            // The estimate is a GAIN (MasterDynamics divides HEADROOM by it), so the correction must be a gain too:
            // how much this block was really multiplied by. Measured BEFORE the user boost, which stays outside the
            // estimate on purpose (0.2.2: the boost is meant to drive the limiter).
            // RMS gain, not peak ratio: a peak ratio measures the worst instant in the block and blames even
            // independent channels (measured 2.17 for six unrelated signals). The RMS gain is 1.414 for independent
            // content — exactly what the power-sum estimate already says, so nothing is punished — and 2.414 for a
            // fully coherent mix, which is the 4.65 dB the power sum cannot see.
            double rmsIn = Math.sqrt(sqIn / (double) (B * count)), rmsOut = Math.sqrt(sqOut / (double) (2 * B));
            if (rmsIn > 1e-4) {
                float gainNow = (float) (rmsOut / rmsIn);
                gainEnv = Math.max(gainNow, gainEnv * PEAK_DECAY);
                lastRealGain = gainNow;
                if (gainEnv > estimate) estimate = gainEnv;
            }
        } else {
            lastRealGain = 0f;
        }
        lastEstimate = estimate;
        dynamics.process(output, 0, B, estimate, dynamicsSettings);
        reductionDb = dynamics.limiterReductionDb;
    }
}
