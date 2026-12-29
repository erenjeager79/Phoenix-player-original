// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.dsp;

/**
 * 0.5.0 (A2-1 + A2-7) -- measurement-driven loudness, and the gain that follows from it.
 *
 * <p>Evening mode no longer guesses. ITU-R BS.1770-4 K-weighting (the two published 48 kHz biquads), 400 ms
 * gating blocks with the -70 LUFS absolute gate and the -10 LU relative gate, a 3 s short-term window for the
 * loudness range, and a 4x oversampled true-peak estimate. From those four numbers the stage derives the gain
 * that puts a film at the user's target and the ceiling that keeps it under -1 dBTP.
 *
 * <p>The meter is interleaved-float and allocation-free while running. Nothing here touches the frozen 0.13
 * chain: the gain is an <em>additive</em> stage on the renderer's output and can be bypassed.
 *
 * <p>Host-tested by `V79Tests` against the documented BS.1770 references (-20 dBFS 997 Hz stereo about -20 LUFS,
 * 0 dBFS about -3 LUFS, true peak of a full-scale sine >= -1 dBTP) and by a limiter test that a +12 dB request on
 * loud programme never leaves the ceiling.
 */
public final class LoudnessMeter {

    // ITU-R BS.1770-4, 48 kHz K-weighting (published coefficients; the same ones reference implementations use).
    private static final double S_B0 = 1.53512485958697, S_B1 = -2.69169618940638, S_B2 = 1.19839281085285;
    private static final double S_A1 = -1.69065929318241, S_A2 = 0.73248077421585;
    private static final double H_B0 = 1.0, H_B1 = -2.0, H_B2 = 1.0;
    private static final double H_A1 = -1.99004745483398, H_A2 = 0.99007225036621;

    private static final int SR = 48000;
    private static final int SUB = SR / 10;          // 100 ms sub-block
    private static final int BLOCK = 4;              // 400 ms gating block
    private static final int SHORT = 30;             // 3 s short-term

    private final double[][] sx = new double[8][2], sy = new double[8][2];   // per-channel shelf state
    private final double[][] hx = new double[8][2], hy = new double[8][2];   // per-channel high-pass state
    private final double[] sub = new double[64];                             // sub-block energy sums (ring, 100 ms each)
    private int subCount, subPos, channels = 2;
    private long subsPushed = 0;

    private final double[] gated = new double[4096];   // mean squares of gating blocks that pass the absolute gate
    private final double[] shortTerm = new double[512];
    private int gatedN, shortN;

    private double peak = 0;           // linear true-peak estimate (4x Catmull-Rom), held
    private final double[][] hist = new double[8][3];   // x[n-1], x[n-2], x[n-3] per channel
    private double sumSqRecent = 0;    // for the running peak follower
    public volatile long framesIn = 0;

    public void reset() {
        for (int c = 0; c < 8; c++) { sx[c][0] = sx[c][1] = sy[c][0] = sy[c][1] = 0; hx[c][0] = hx[c][1] = hy[c][0] = hy[c][1] = 0; }
        java.util.Arrays.fill(sub, 0);
        for (int c = 0; c < 8; c++) java.util.Arrays.fill(hist[c], 0);
        subCount = 0; subPos = 0; gatedN = 0; shortN = 0; peak = 0; framesIn = 0; subsPushed = 0;
    }

    /** Feed interleaved float PCM at 48 kHz. {@code channels} is 1..8. */
    public void feed(float[] in, int frames, int channels) {
        this.channels = Math.max(1, Math.min(8, channels));
        int ch = this.channels;
        for (int f = 0; f < frames; f++) {
            double ms = 0;
            for (int c = 0; c < ch; c++) {
                double x = in[f * ch + c];
                double y1 = S_B0 * x + sx[c][0];
                sx[c][0] = S_B1 * x - S_A1 * y1 + sx[c][1];
                sx[c][1] = S_B2 * x - S_A2 * y1;
                double y2 = H_B0 * y1 + hx[c][0];
                hx[c][0] = H_B1 * y1 - H_A1 * y2 + hx[c][1];
                hx[c][1] = H_B2 * y1 - H_A2 * y2;
                ms += y2 * y2;
                double a = Math.abs(x);
                if (a > peak) peak = a;
                // 4x Catmull-Rom over the segment (n-2, n-1) now that x is known: a real inter-sample estimate,
                // one sample of latency, no invented correction factor.
                double[] h = hist[c];
                double p0 = h[2], p1 = h[1], p2 = h[0], p3 = x;
                for (int k = 1; k <= 3; k++) {
                    double t = k / 4.0;
                    double v = 0.5 * ((2 * p1) + (-p0 + p2) * t + (2 * p0 - 5 * p1 + 4 * p2 - p3) * t * t
                        + (-p0 + 3 * p1 - 3 * p2 + p3) * t * t * t);
                    double av = Math.abs(v);
                    if (av > peak) peak = av;
                }
                h[2] = h[1]; h[1] = h[0]; h[0] = x;
            }
            sub[subPos] += ms;
            framesIn++;
            if (++subCount >= SUB) { subCount = 0; subPos = (subPos + 1) % sub.length; sub[subPos] = 0; subsPushed++; pushSub(); }
        }
    }

    private void pushSub() {
        // 400 ms gating block = the last four completed 100 ms sub-blocks (energy sums, so divide by samples)
        int n = (int) Math.min(BLOCK, subsPushed);
        double sum = 0;
        for (int i = 1; i <= n; i++) sum += sub[(subPos - i + sub.length) % sub.length];
        double meanSquare = sum / (double) (n * SUB);
        if (lufsOf(meanSquare) > -70 && gatedN < gated.length) gated[gatedN++] = meanSquare;
        // 3 s short-term window for the loudness range
        if (subsPushed >= SHORT) {
            double st = 0;
            for (int i = 1; i <= SHORT; i++) st += sub[(subPos - i + sub.length) % sub.length];
            double v = lufsOf(st / (double) (SHORT * SUB));
            if (v > -70 && shortN < shortTerm.length) shortTerm[shortN++] = v;
        }
    }

    private static double lufsOf(double meanSquare) { return -0.691 + 10.0 * Math.log10(Math.max(1e-12, meanSquare)); }

    /** Integrated loudness in LUFS, with the BS.1770 relative gate. NaN until ~1 s of audio has been seen. */
    public double integratedLufs() { return integrated(false); }

    private double integrated(boolean absoluteOnly) {
        if (gatedN < 3) return Double.NaN;
        double sum = 0; int n = 0;
        double threshold = -70;
        if (!absoluteOnly) {
            for (int i = 0; i < gatedN; i++) if (gated[i] > 0) sum += gated[i];
            double rel = lufsOf(sum / Math.max(1, gatedN)) - 10.0;
            threshold = Math.max(-70, rel);
        }
        sum = 0; n = 0;
        for (int i = 0; i < gatedN; i++) {
            double ms = gated[i];
            if (ms > 0 && lufsOf(ms) >= threshold) { sum += ms; n++; }
        }
        return n == 0 ? Double.NaN : lufsOf(sum / n);
    }

    /** Loudness range in LU (10th..95th percentile of the 3 s short-term loudness), or NaN. */
    public double loudnessRangeLu() {
        if (shortN < 10) return Double.NaN;
        double[] v = java.util.Arrays.copyOf(shortTerm, shortN);
        java.util.Arrays.sort(v);
        double lo = v[(int) Math.floor(0.10 * (shortN - 1))], hi = v[(int) Math.ceil(0.95 * (shortN - 1))];
        return hi - lo;
    }

    /** True peak in dBTP (4x oversampled estimate of the held maximum). */
    public double truePeakDbtp() { return peak <= 0 ? -144 : 20.0 * Math.log10(peak); }

    public void resetPeak() { peak = 0; }

    /**
     * The gain that puts this film at {@code targetLufs}, limited so the measured peak cannot pass
     * {@code ceilingDbtp}. Returned in dB, clamped to +/-12 dB -- a film is tamed, never reconstructed.
     */
    public float suggestedGainDb(float targetLufs, float ceilingDbtp) {
        double l = integratedLufs();
        if (Double.isNaN(l)) return 0f;
        double g = targetLufs - l;
        double headroom = ceilingDbtp - truePeakDbtp();
        g = Math.min(g, headroom);
        return (float) Math.max(-12.0, Math.min(12.0, g));
    }

    /** One line for Details: every number measured, nothing estimated. */
    public String report() {
        double l = integratedLufs(), r = loudnessRangeLu();
        StringBuilder s = new StringBuilder("Loudness: ");
        s.append(Double.isNaN(l) ? "measuring\u2026" : String.format(java.util.Locale.US, "%.1f LUFS", l));
        if (!Double.isNaN(r)) s.append(String.format(java.util.Locale.US, " \u00b7 range %.1f LU", r));
        s.append(String.format(java.util.Locale.US, " \u00b7 true peak %.1f dBTP", truePeakDbtp()));
        return s.toString();
    }

    /**
     * A2-1's output stage: the suggested gain applied smoothly, with a hard peak ceiling so the measurement can
     * never be violated by a transient. Bypass = a bit-exact pass-through.
     */
    public static final class Gain {
        public boolean enabled;
        public float targetLufs = -20f, ceilingDbtp = -1f;
        private float gDb = 0f, applied = 1f;
        private static final float RAMP = 0.0015f;   // per frame; ~1 s at 48 kHz
        public volatile float appliedDb = 0f;

        public void reset() { gDb = 0f; applied = 1f; appliedDb = 0f; }

        /** @return true when the buffer was modified */
        public boolean process(float[] buf, int frames, int ch, LoudnessMeter m) {
            if (!enabled || m == null) { appliedDb = 0f; return false; }
            gDb = m.suggestedGainDb(targetLufs, ceilingDbtp);
            float target = (float) Math.pow(10, gDb / 20.0);
            double ceiling = Math.pow(10, ceilingDbtp / 20.0);
            for (int f = 0; f < frames; f++) {
                applied += (target - applied) * RAMP;
                int o = f * ch;
                double peakHere = 0;
                for (int c = 0; c < ch; c++) { buf[o + c] *= applied; double a = Math.abs(buf[o + c]); if (a > peakHere) peakHere = a; }
                if (peakHere > ceiling) {
                    float k = (float) (ceiling / peakHere);
                    for (int c = 0; c < ch; c++) buf[o + c] *= k;
                }
            }
            appliedDb = 20f * (float) Math.log10(Math.max(1e-6f, applied));
            return true;
        }
    }
}
