// SPDX-License-Identifier: Apache-2.0
import in.roomstage.player.dsp.CrosstalkCancel;
import in.roomstage.player.dsp.LiveSwitches;
import in.roomstage.player.dsp.LoudnessMeter;
import in.roomstage.player.dsp.SpatialUnmix;

import java.util.Locale;
import java.util.Random;

/**
 * 0.5.2 acceptance: the two defects a listener reported on 0.5.0/0.5.1 -- a stereo fold that was clean on the
 * dialogue but not on the background, and switches that did not act in real time.
 *
 * <p>The 0.5.1 fold passed every gate it had while it comb-filtered diffuse material, because all of those gates
 * measured azimuth and total energy on a *single* azimuth at a time. The grit lived in two places no test looked:
 * the surrounds were near-copies of the front (so they summed into a comb on anything diffuse), and band gains were
 * stepped per band instead of interpolated, which rings at the band edges. Both are measured here, band by band and
 * correlation by correlation, on programme-like material (pink noise plus a coherent centre) rather than a tone.</p>
 *
 * <p>The switch half is not a UI test: it asserts the audio-side contract that a flag written by a panel tap takes
 * effect on the very next block, which is what "works in real time" means. Before 0.5.2 that contract did not
 * exist at all -- the DSP objects re-read their flags only in {@code onFlush()}.</p>
 */
public final class V84Tests {

    static int pass, fail;
    static final int SR = 48000;

    static void check(boolean ok, String key, String detail) {
        if (ok) { pass++; System.out.println("PASS " + key + "  " + detail); }
        else { fail++; System.out.println("FAIL " + key + "  " + detail); }
    }

    static String f(double v) {
        return String.format(Locale.US, "%.2f", v);
    }

    public static void main(String[] args) {
        int n = SR * 2;
        float[] in = programme(n);
        float[] out = fold(in, n);
        fidelity(in, out, n);
        decorrelation(out, n);
        lowEnd(in, out, n);
        transientSmear(n);
        live();
        System.out.println("V84Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }

    // ---------------------------------------------------------------- fold: spectrum

    /**
     * Band-by-band energy of the folded bed against the source, 1/3 octave, 31 Hz .. 1.3 kHz. A fold that changes
     * the tone of the film is audible as "not clean" no matter how correct its azimuths are; 0.5.1 measured 2.36 dB
     * mean deviation and 12.7 dB at 60 Hz here.
     */
    static void fidelity(float[] in, float[] out, int n) {
        double[] src = new double[18];
        float[] lCh = new float[n], rCh = new float[n];
        for (int i = 0; i < n; i++) { lCh[i] = in[2 * i]; rCh[i] = in[2 * i + 1]; }
        add(src, bandEnergy(lCh, n, -1));
        add(src, bandEnergy(rCh, n, -1));
        double[] bed = new double[18];
        for (int c = 0; c < 6; c++) add(bed, bandEnergy(out, n, c));
        double sum = 0, worst = 0, worstF = 0, bass = 0;
        int cnt = 0;
        StringBuilder sb = new StringBuilder();
        for (int b = 0; b < bed.length; b++) {
            double f0 = 100 * Math.pow(2, (b - 6) / 3.0);
            if (src[b] < 1e-6 || f0 > 1300) continue;
            double d = 10 * Math.log10(bed[b] / src[b]);
            sum += Math.abs(d);
            cnt++;
            if (Math.abs(d) > worst) { worst = Math.abs(d); worstF = f0; }
            if (f0 < 40) bass = d;
            if (f0 >= 200 && f0 <= 320) sb.append(String.format(Locale.US, " %.0fHz:%+.2f", f0, d));
        }
        double mean = sum / Math.max(1, cnt);
        check(mean <= 1.5, "fold.fidelity.mean",
            "programme, 1/3-octave bed-vs-source: mean |dev| " + f(mean) + " dB (gate 1.5; 0.5.1 measured 2.36)");
        check(worst <= 3.0, "fold.fidelity.worst",
            "worst band " + f(worst) + " dB at " + f(worstF) + " Hz (gate 3.0; 0.5.1 measured 12.72 at 60 Hz)");
        check(Math.abs(bass) <= 2.0, "fold.fidelity.bass",
            "31.5 Hz band " + f(bass) + " dB (gate 2.0; zeroing FFT bin 0 read -9.0 here)");
    }

    // ---------------------------------------------------------------- fold: coherence

    /**
     * How much of a surround channel is a delayed copy of the front. Above ~0.4 the two sum into a comb on any
     * diffuse background -- which is precisely the "front vocals are fine, the background is not clean" report:
     * a centred voice leaves nothing for the surrounds, a diffuse bed does.
     */
    static void decorrelation(float[] out, int n) {
        float[] fl = chan(out, 0, n), fr = chan(out, 1, n), sl = chan(out, 4, n), sr = chan(out, 5, n);
        double cl = corr(sl, fl), cr = corr(sr, fr), cs = corr(sl, sr);
        check(Math.abs(cl) <= 0.35 && Math.abs(cr) <= 0.35, "fold.decorr.front",
            "corr(SL,FL) " + f(cl) + ", corr(SR,FR) " + f(cr) + " (gate 0.35; 0.5.1 measured 0.46 / 0.50)");
        check(Math.abs(cs) <= 0.15, "fold.decorr.sides",
            "corr(SL,SR) " + f(cs) + " (gate 0.15; a wide, non-mono surround pair)");
    }

    // ---------------------------------------------------------------- fold: low end

    /** Bass below the analysis resolution must stay in front and stay put; a smeared 40-60 Hz blur reads as rumble. */
    static void lowEnd(float[] in, float[] out, int n) {
        float[] bass = new float[2 * n];
        for (int i = 0; i < n; i++) {
            float v = (float) (0.4 * Math.sin(2 * Math.PI * 45 * i / SR));
            bass[2 * i] = v;
            bass[2 * i + 1] = v;
        }
        float[] bo = fold(bass, n);
        double front = 0, sur = 0;
        for (int i = SR / 2; i < n; i++) {
            for (int c = 0; c < 3; c++) front += bo[i * 6 + c] * (double) bo[i * 6 + c];
            for (int c = 4; c < 6; c++) sur += bo[i * 6 + c] * (double) bo[i * 6 + c];
        }
        double share = 100 * sur / Math.max(1e-30, front + sur);
        check(share <= 5.0, "fold.bass.frontonly",
            "45 Hz tone, surround share " + f(share) + " % (gate 5; bass belongs in front, LFE stays empty by design)");
    }

    // ---------------------------------------------------------------- fold: transients

    /**
     * A hard left noise burst must arrive whole and must not be preceded by surround energy: the decorrelators are
     * allpasses, so they may smear what follows the transient but must never ring before it.
     */
    static void transientSmear(int n) {
        float[] in = new float[2 * n];
        int at = n / 2;
        Random r = new Random(11);
        // decorrelated noise in the two channels: that is what a diffuse background is, and hard-panned material
        // is a point source that never reaches the surrounds, so it could not test them at all.
        for (int i = at; i < at + 4800; i++) {
            in[2 * i] = (float) (0.5 * r.nextGaussian());
            in[2 * i + 1] = (float) (0.5 * r.nextGaussian());
        }
        float[] out = fold(in, n);
        float[] sl = chan(out, 4, n);
        double pre = 0, post = 0;
        for (int i = at - 4096; i < at; i++) pre += sl[i] * (double) sl[i];
        for (int i = at; i < at + 4096; i++) post += sl[i] * (double) sl[i];
        double db = post > 0 ? 10 * Math.log10(Math.max(1e-30, pre) / post) : 0;
        check(post > 1e-6 && db <= -40, "fold.transient.nopre",
            "surround pre-burst energy " + f(db) + " dB relative to the burst, burst level "
                + f(10 * Math.log10(Math.max(1e-30, post))) + " dB (gate -40; needs a non-empty burst to mean anything)");
    }

    // ---------------------------------------------------------------- switches

    /**
     * The audio-side switch contract: a flag written by a panel tap is honoured on the next block. Each case starts
     * from the "off at flush, tapped on now" state that used to be a no-op.
     */
    static void live() {
        LoudnessMeter.Gain evening = new LoudnessMeter.Gain();
        CrosstalkCancel xtc = new CrosstalkCancel();
        SpatialUnmix fold = new SpatialUnmix();

        evening.enabled = false;
        evening.targetLufs = 0f;
        xtc.setEnabled(false);
        boolean on = LiveSwitches.sync(true, -20f, evening, true, xtc, 1.25f, 2f, fold);
        check(on && evening.enabled, "switch.evening.live",
            "evening mode tapped on mid-stream: enabled " + evening.enabled + ", target " + f(evening.targetLufs)
                + " LUFS on the same block (was: only on the next flush)");
        check(Math.abs(evening.targetLufs + 20f) < 0.01, "switch.evening.target",
            "target follows the panel: " + f(evening.targetLufs) + " LUFS");

        check(xtc.enabled(), "switch.xtc.live",
            "speaker virtualisation tapped on mid-stream: enabled " + xtc.enabled() + " on the same block");

        boolean off = LiveSwitches.sync(false, -20f, evening, false, xtc, 1f, 0f, fold);
        check(!off && !evening.enabled && !xtc.enabled(), "switch.off.live",
            "both tapped off: evening " + evening.enabled + ", xtc " + xtc.enabled() + " on the same block");

        // the fit is part of the same contract: the by-ear width must apply without a rebuild
        LiveSwitches.sync(false, -20f, evening, false, xtc, 9f, -40f, fold);
        float w = fold.fitWidth(), t = fold.fitTrimDb();
        check(w <= 1.5f && w >= 0.5f && Math.abs(t) <= 6f, "switch.fit.clamped",
            "by-ear fit applied live and clamped: width " + f(w) + ", trim " + f(t) + " dB (0.5-1.5, +/-6)");

        LiveSwitches.sync(false, -20f, evening, false, xtc, 1f, 0f, .5f, fold);
        check(Math.abs(fold.strength() - .5f) < 1e-6f, "switch.fold.depth.live",
            "fold depth tapped mid-stream: strength " + f(fold.strength()) + " on the same sync, without a flush");
    }

    // ---------------------------------------------------------------- helpers

    static float[] programme(int n) {
        float[] in = new float[2 * n];
        Random r = new Random(7);
        double b0 = 0, b1 = 0, b2 = 0;
        for (int i = 0; i < n; i++) {
            double w = r.nextGaussian() * 0.12;
            b0 = 0.98 * b0 + 0.02 * w;
            b1 = 0.9 * b1 + 0.1 * w;
            b2 = 0.6 * b2 + 0.4 * w;
            float common = (float) (0.25 * (b0 + b1 + b2) + 0.05 * r.nextGaussian());
            in[2 * i] = (float) (common + 0.10 * r.nextGaussian());
            in[2 * i + 1] = (float) (common + 0.10 * r.nextGaussian());
        }
        return in;
    }

    static float[] fold(float[] in, int n) {
        SpatialUnmix f = new SpatialUnmix();
        f.setIdentity(false);
        f.reset();
        float[] out = new float[n * 6];
        f.process(in, n, out);
        return out;
    }

    static void add(double[] a, double[] b) {
        for (int i = 0; i < a.length; i++) a[i] += b[i];
    }

    static float[] chan(float[] out, int ch, int n) {
        float[] c = new float[n];
        for (int i = 0; i < n; i++) c[i] = out[i * 6 + ch];
        return c;
    }

    /**
     * Welch-averaged 1/3-octave band power (8192/4096). Averaging is the point: a single frame of noise swings
     * more than the deviation being measured, which is how a 12 dB error stayed invisible for a whole release.
     */
    static double[] bandEnergy(float[] x, int len, int ch) {
        final int F = 8192, HOP = 4096;
        double[] p = new double[F / 2];
        double[] re = new double[F], im = new double[F];
        int frames = Math.max(1, (len - F) / HOP);
        for (int fr = 0; fr < frames; fr++) {
            int off = fr * HOP;
            for (int i = 0; i < F; i++) {
                double w = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / F);
                re[i] = (ch < 0 ? x[off + i] : x[(off + i) * 6 + ch]) * w;
                im[i] = 0;
            }
            fft(re, im);
            for (int k = 0; k < F / 2; k++) p[k] += re[k] * re[k] + im[k] * im[k];
        }
        double[] bands = new double[18];
        for (int b = 0; b < bands.length; b++) {
            double f0 = 100 * Math.pow(2, (b - 6) / 3.0);
            double lo = f0 / Math.pow(2, 1 / 6.0), hi = f0 * Math.pow(2, 1 / 6.0);
            int k0 = (int) Math.ceil(lo * F / SR), k1 = (int) Math.floor(hi * F / SR);
            if (k1 <= k0) continue;
            double acc = 0;
            for (int k = k0; k <= k1; k++) acc += p[k];
            bands[b] = acc / frames;
        }
        return bands;
    }

    static void fft(double[] re, double[] im) {
        int n = re.length;
        for (int i = 1, j = 0; i < n; i++) {
            int bit = n >> 1;
            for (; (j & bit) != 0; bit >>= 1) j ^= bit;
            j ^= bit;
            if (i < j) {
                double t = re[i]; re[i] = re[j]; re[j] = t;
                t = im[i]; im[i] = im[j]; im[j] = t;
            }
        }
        for (int len = 2; len <= n; len <<= 1) {
            double ang = -2 * Math.PI / len;
            double wr = Math.cos(ang), wi = Math.sin(ang);
            for (int i = 0; i < n; i += len) {
                double cr = 1, ci = 0;
                for (int j = 0; j < len / 2; j++) {
                    double ur = re[i + j], ui = im[i + j];
                    double vr = re[i + j + len / 2] * cr - im[i + j + len / 2] * ci;
                    double vi = re[i + j + len / 2] * ci + im[i + j + len / 2] * cr;
                    re[i + j] = ur + vr; im[i + j] = ui + vi;
                    re[i + j + len / 2] = ur - vr; im[i + j + len / 2] = ui - vi;
                    double ncr = cr * wr - ci * wi;
                    ci = cr * wi + ci * wr;
                    cr = ncr;
                }
            }
        }
    }

    static double corr(float[] a, float[] b) {
        double n = 0, aa = 0, bb = 0;
        for (int i = SR / 2; i < Math.min(a.length, b.length); i++) {
            n += a[i] * (double) b[i];
            aa += a[i] * (double) a[i];
            bb += b[i] * (double) b[i];
        }
        return n / Math.sqrt(Math.max(1e-30, aa * bb));
    }
}
