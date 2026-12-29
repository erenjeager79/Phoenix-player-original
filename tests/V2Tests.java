import in.roomstage.cinema.*;
import in.roomstage.player.dsp.*;
import java.io.*;
import java.util.*;

/**
 * Host (JVM) tests for the 0.2.0 renderer changes: faster FFT path, speaker-layout controls, level trims.
 * Thresholds were fixed before the first run. Not Android-device evidence.
 */
public class V2Tests {
    static int pass = 0, fail = 0;
    static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "PASS " : "FAIL ") + name + "  " + detail);
        if (ok) pass++; else fail++;
    }
    static Binaural.Dataset data;
    static final int B = 256;

    public static void main(String[] a) throws Exception {
        data = new Binaural.Dataset(new FileInputStream(a[0]));
        fftEquivalence();
        v1Equivalence();
        layoutReference();
        trimReference();
        trimProtection();
        layoutTransitions();
        layoutDefaults();
        if (a.length < 2) perf();
        System.out.println("SUMMARY pass=" + pass + " fail=" + fail);
    }

    // ---------- helpers ----------
    static double[] hrir(double az, int ear) {
        float[] l = new float[256], r = new float[256];
        data.interpolate(az, 0, l, r);
        double[] h = new double[256];
        for (int i = 0; i < 256; i++) h[i] = ear == 0 ? l[i] : r[i];
        return h;
    }
    static double[] conv(double[] x, double[] h) {
        double[] y = new double[x.length];
        for (int n = 0; n < x.length; n++) { double s = 0; for (int k = 0; k < h.length && k <= n; k++) s += h[k] * x[n - k]; y[n] = s; }
        return y;
    }
    static double[] lp(double[] x) { double a = 0; double[] y = new double[x.length]; for (int n = 0; n < x.length; n++) { a += DiscreteRenderer.LP * (x[n] - a); y[n] = a; } return y; }
    static double[] add(double[] p, double[] q, double g) { double[] y = p.clone(); for (int i = 0; i < y.length; i++) y[i] += g * q[i]; return y; }
    static double[] noise(int n, long seed, double amp) { Random r = new Random(seed); double[] x = new double[n]; for (int i = 0; i < n; i++) x[i] = r.nextGaussian() * amp; return x; }

    interface Proc { void process(float[] in, float[] out); }

    static float[][] run(Proc p, double[][] chans, int frames, Runnable[] atBlock) {
        int c = chans.length; float[] in = new float[c * B], out = new float[2 * B];
        float[][] y = new float[2][frames];
        for (int blk = 0; blk < frames / B; blk++) {
            if (atBlock != null && blk < atBlock.length && atBlock[blk] != null) atBlock[blk].run();
            for (int n = 0; n < B; n++) for (int ch = 0; ch < c; ch++) in[n * c + ch] = (float) chans[ch][blk * B + n];
            p.process(in, out);
            for (int n = 0; n < B; n++) { y[0][blk * B + n] = out[2 * n]; y[1][blk * B + n] = out[2 * n + 1]; }
        }
        return y;
    }

    static double maxDiff(float[][] x, float[][] y) {
        double m = 0;
        for (int e = 0; e < 2; e++) for (int i = 0; i < x[e].length; i++) m = Math.max(m, Math.abs(x[e][i] - y[e][i]));
        return m;
    }
    static double peak(float[][] y) { double m = 0; for (float[] e : y) for (float v : e) m = Math.max(m, Float.isFinite(v) ? Math.abs(v) : 99); return m; }

    // ---------- tests ----------
    static void fftEquivalence() {
        Random r = new Random(7);
        Binaural.FFT ref = new Binaural.FFT();
        FastFft f = new FastFft();
        double worstF = 0, worstI = 0;
        for (int t = 0; t < 200; t++) {
            float[] ar = new float[512], ai = new float[512];
            for (int i = 0; i < 512; i++) { ar[i] = (float) r.nextGaussian(); ai[i] = t % 2 == 0 ? 0 : (float) r.nextGaussian(); }
            float[] br = ar.clone(), bi = ai.clone();
            ref.run(ar, ai, false);
            f.run(br, bi, false);
            double mx = 0, d = 0;
            for (int i = 0; i < 512; i++) { mx = Math.max(mx, Math.hypot(ar[i], ai[i])); d = Math.max(d, Math.hypot(ar[i] - br[i], ai[i] - bi[i])); }
            worstF = Math.max(worstF, d / mx);
            // inverse: FastFft is unscaled, 0.13 FFT divides by N
            float[] cr = ar.clone(), ci = ai.clone();
            ref.run(ar, ai, true);
            f.run(cr, ci, true);
            mx = 0; d = 0;
            for (int i = 0; i < 512; i++) { mx = Math.max(mx, Math.hypot(ar[i], ai[i])); d = Math.max(d, Math.hypot(ar[i] - cr[i] / 512, ai[i] - ci[i] / 512)); }
            worstI = Math.max(worstI, d / mx);
        }
        check("FFT.equivalence: FastFft == 0.13 Binaural.FFT (forward and inverse, 200 random frames)", worstF < 1e-5 && worstI < 1e-5,
            String.format("max relative diff forward %.2e, inverse %.2e", worstF, worstI));
    }

    /** New renderer vs the frozen Phase 0 renderer, default layout, many configurations incl. bank switches. */
    static void v1Equivalence() {
        int frames = B * 400;
        double worst = 0; StringBuilder sb = new StringBuilder(); int cases = 0;
        for (int c : new int[]{1, 3, 4, 5, 6, 7, 8}) for (int cfg = 0; cfg < 5; cfg++) {
            if (c != 6 && c != 8 && cfg > 1) continue;
            boolean en = cfg != 2, top = cfg == 1 || cfg == 4, lfe = cfg != 3, clar = cfg >= 1;
            MasterDynamics.Settings dyn = cfg == 4 ? MasterDynamics.Settings.defaults() : null;
            double[][] in = new double[c][];
            for (int ch = 0; ch < c; ch++) in[ch] = noise(frames, 100 + ch * 7 + c, .08);
            DiscreteRenderer.Processor n = new DiscreteRenderer.Processor(DiscreteRenderer.Bank.prepare(data, c, en, top, lfe), dyn, new DialogueClarity.Settings(clar, .8f));
            ref.DiscreteRendererV1.Processor o = new ref.DiscreteRendererV1.Processor(ref.DiscreteRendererV1.Bank.prepare(data, c, en, top, lfe), dyn, new DialogueClarity.Settings(clar, .8f));
            // Separate switch schedules per processor (each run must only touch its own processor).
            Runnable[] swN = new Runnable[400], swO = new Runnable[400];
            if (c >= 6 && cfg == 4) { // switch ON->OFF->Top-off mid-stream on both
                swN[150] = () -> n.pending = DiscreteRenderer.Bank.prepare(data, c, false, true, true);
                swO[150] = () -> o.pending = ref.DiscreteRendererV1.Bank.prepare(data, c, false, true, true);
                swN[260] = () -> n.pending = DiscreteRenderer.Bank.prepare(data, c, true, false, true);
                swO[260] = () -> o.pending = ref.DiscreteRendererV1.Bank.prepare(data, c, true, false, true);
            }
            float[][] yn = run(n::process, in, frames, swN), yo = run(o::process, in, frames, swO);
            double d = maxDiff(yn, yo); if (d > 1e-5) { int fb = -1; outer: for (int i = 0; i < frames; i++) for (int e = 0; e < 2; e++) if (Math.abs(yn[e][i] - yo[e][i]) > 1e-5) { fb = i / B; break outer; } System.out.println(String.format("   case %dch cfg%d diff %.2e first bad block %d", c, cfg, d, fb)); }
            worst = Math.max(worst, d);
            cases++;
        }
        check("EQUIV.phase0: new fast renderer == frozen Phase 0 renderer at default layout (" + cases + " cases: all layouts; Top, LFE off, OFF fold-down, Clarity, dynamics, mid-stream switches)",
            worst < 1e-5, String.format("max|diff| = %.2e (float rounding of the reordered FFT only)", worst));
    }

    static void layoutReference() {
        DiscreteRenderer.Layout lay = new DiscreteRenderer.Layout(40, 125, 75, 140, 0, 0);
        double worst = 0; StringBuilder sb = new StringBuilder();
        for (int count : new int[]{6, 8}) {
            int[] roles = DiscreteRenderer.roles(count);
            int frames = B * 24;
            double[] hb0 = hrir(0, 0), hb1 = hrir(0, 1);
            for (int ch = 0; ch < count; ch++) {
                double[][] in = new double[count][frames];
                in[ch] = noise(frames, 11 + ch, .1);
                DiscreteRenderer.Processor p = new DiscreteRenderer.Processor(DiscreteRenderer.Bank.prepare(data, count, true, false, true, lay), null, new DialogueClarity.Settings(false, .5f));
                float[][] y = run(p::process, in, frames, null);
                double[] x = in[ch], low = lp(x);
                double az = DiscreteRenderer.azimuth(roles[ch], count, lay);
                for (int ear = 0; ear < 2; ear++) {
                    double[] hb = ear == 0 ? hb0 : hb1, refY;
                    if (roles[ch] == DiscreteRenderer.LFE) refY = conv(lp(low), hb);
                    else refY = add(conv(add(x, low, -.15), hrir(az, ear)), conv(low, hb), .15);
                    for (int n = 0; n < frames; n++) worst = Math.max(worst, Math.abs(refY[n] - y[ear][n]));
                }
                if (roles[ch] != DiscreteRenderer.LFE) sb.append(String.format(" %d:%s@%+.0f", count, DiscreteRenderer.ROLE_NAMES[roles[ch]], az));
            }
        }
        check("LAYOUT.reference: custom positions (front 40, 5.1 surround 125, 7.1 side 75 / back 140) == direct convolution with the SADIE HRIR at those azimuths",
            worst < 2e-5, String.format("max|diff|=%.2e;%s", worst, sb));
    }

    static void trimReference() {
        DiscreteRenderer.Layout lay = new DiscreteRenderer.Layout(30, 110, 90, 150, 4.5f, -6f);
        int count = 8, frames = B * 200;
        double[][] in = new double[count][], scaled = new double[count][];
        int[] roles = DiscreteRenderer.roles(count);
        for (int ch = 0; ch < count; ch++) {
            in[ch] = noise(frames, 300 + ch, .05);
            double g = roles[ch] == DiscreteRenderer.FC ? Math.pow(10, 4.5 / 20) : (roles[ch] >= DiscreteRenderer.BL && roles[ch] != DiscreteRenderer.LFE) ? Math.pow(10, -6 / 20.0) : 1;
            scaled[ch] = in[ch].clone();
            for (int n = 0; n < frames; n++) scaled[ch][n] *= g;
        }
        // Trimmed renderer vs default renderer fed with pre-scaled channels (Clarity ON so the centre path is included).
        DiscreteRenderer.Processor t = new DiscreteRenderer.Processor(DiscreteRenderer.Bank.prepare(data, count, true, true, true, lay), null, new DialogueClarity.Settings(true, .7f));
        DiscreteRenderer.Processor d = new DiscreteRenderer.Processor(DiscreteRenderer.Bank.prepare(data, count, true, true, true), null, new DialogueClarity.Settings(true, .7f));
        double diff = maxDiff(run(t::process, in, frames, null), run(d::process, scaled, frames, null));
        // Fold-down (OFF) also honours the trims.
        DiscreteRenderer.Processor to = new DiscreteRenderer.Processor(DiscreteRenderer.Bank.prepare(data, count, false, false, true, lay), null, new DialogueClarity.Settings(false, .7f));
        DiscreteRenderer.Processor dd = new DiscreteRenderer.Processor(DiscreteRenderer.Bank.prepare(data, count, false, false, true), null, new DialogueClarity.Settings(false, .7f));
        double diffOff = maxDiff(run(to::process, in, frames, null), run(dd::process, scaled, frames, null));
        check("TRIM.reference: Centre +4.5 dB / Surround -6 dB == the same channels pre-scaled at the input (ON incl. Top+Clarity, and OFF fold-down)",
            diff < 1e-5 && diffOff < 1e-6, String.format("max|diff| ON %.2e, OFF %.2e", diff, diffOff));
    }

    static void trimProtection() {
        DiscreteRenderer.Layout lay = new DiscreteRenderer.Layout(45, 135, 110, 165, 6f, 6f);
        double worst = 0; StringBuilder sb = new StringBuilder();
        for (int c : new int[]{6, 8}) for (int sig = 0; sig < 3; sig++) for (int hm = 0; hm < 2; hm++) {
            int frames = B * 300; double[][] in = new double[c][frames];
            double[] x = sig == 0 ? noise(frames, 5, .35) : new double[frames];
            if (sig == 1) for (int n = 0; n < frames; n++) x[n] = Math.signum(Math.sin(2 * Math.PI * 60 * n / 48000.0));
            if (sig == 2) for (int n = 0; n < frames; n++) x[n] = Math.sin(2 * Math.PI * 2500 * n / 48000.0);
            for (int ch = 0; ch < c; ch++) in[ch] = x;
            DiscreteRenderer.Processor p = new DiscreteRenderer.Processor(DiscreteRenderer.Bank.prepare(data, c, true, true, true, lay), MasterDynamics.Settings.defaults(), new DialogueClarity.Settings(true, 1f));
            p.headroomMode = hm == 0 ? DiscreteRenderer.Bank.HEADROOM_POWER : DiscreteRenderer.Bank.HEADROOM_LINEAR;
            double pk = peak(run(p::process, in, frames, null));
            worst = Math.max(worst, pk);
            if (hm == 0) sb.append(String.format(" %dch/%s %.3f;", c, new String[]{"noise", "square", "2.5k"}[sig], pk));
        }
        check("PROTECT.trims: +6 dB Centre and Surround, widest positions, Top+Clarity ON, coherent full-scale input: never above the 0.13 ceiling .944 (POWER and LINEAR)",
            worst <= .9441, String.format("worst %.4f;%s", worst, sb));
    }

    static void layoutTransitions() {
        int frames = B * 700; double[][] in = new double[8][frames];
        double[] fr = {110, 220, 440, 880, 1320, 1760, 2500, 3300};
        for (int ch = 0; ch < 8; ch++) for (int n = 0; n < frames; n++) in[ch][n] = .02 * Math.sin(2 * Math.PI * fr[ch] * n / 48000 + ch);
        DiscreteRenderer.Bank base = DiscreteRenderer.Bank.prepare(data, 8, true, false, true);
        DiscreteRenderer.Bank wide = DiscreteRenderer.Bank.prepare(data, 8, true, false, true, new DiscreteRenderer.Layout(45, 135, 70, 165, 0, 0));
        DiscreteRenderer.Bank trims = DiscreteRenderer.Bank.prepare(data, 8, true, false, true, new DiscreteRenderer.Layout(30, 110, 90, 150, 6f, -10f));
        DiscreteRenderer.Processor p = new DiscreteRenderer.Processor(base, MasterDynamics.Settings.defaults(), new DialogueClarity.Settings(true, .5f));
        Runnable[] sw = new Runnable[700];
        sw[200] = () -> p.pending = wide;
        sw[350] = () -> p.pending = trims;
        sw[500] = () -> p.pending = base;
        float[][] y = run(p::process, in, frames, sw);
        double hf = maxHfDbfs(y, B * 100, frames);
        check("TRANS.layout: no clicks (>8 kHz <= -70 dBFS, <=3.3 kHz input) when moving speakers (8-block cross-fade) and changing trims (per-block gain ramp)",
            hf <= -70, String.format("worst %.1f dBFS", hf));
    }

    static void layoutDefaults() {
        DiscreteRenderer.Layout d = DiscreteRenderer.Layout.DEFAULT;
        boolean ok = d.isDefault() && d.gain(DiscreteRenderer.FC) == 1f && d.gain(DiscreteRenderer.BL) == 1f
            && DiscreteRenderer.azimuth(DiscreteRenderer.FL, 6) == 30 && DiscreteRenderer.azimuth(DiscreteRenderer.BR, 6) == -110
            && DiscreteRenderer.azimuth(DiscreteRenderer.BL, 8) == 150 && DiscreteRenderer.azimuth(DiscreteRenderer.SR, 8) == -90;
        DiscreteRenderer.Layout wild = new DiscreteRenderer.Layout(0, 500, Double.NaN, -3, 99, -99);
        boolean clamped = wild.frontAz == 20 && wild.surroundAz == 135 && wild.sideAz == 60 && wild.backAz == 120 && wild.centreDb == 6 && wild.surroundDb == -10;
        check("LAYOUT.defaults: default = 0.13 positions (±30, 5.1 ±110, 7.1 ±90/±150) with exact unity gains; out-of-range values clamped", ok && clamped, d.toString());
    }

    static void perf() {
        Random r = new Random(1);
        StringBuilder sb = new StringBuilder();
        double worstRatio = 0;
        for (int c : new int[]{6, 8}) {
            DiscreteRenderer.Processor n = new DiscreteRenderer.Processor(DiscreteRenderer.Bank.prepare(data, c, true, false, true), MasterDynamics.Settings.defaults(), new DialogueClarity.Settings(true, .5f));
            ref.DiscreteRendererV1.Processor o = new ref.DiscreteRendererV1.Processor(ref.DiscreteRendererV1.Bank.prepare(data, c, true, false, true), MasterDynamics.Settings.defaults(), new DialogueClarity.Settings(true, .5f));
            float[][] pre = new float[32][c * B]; for (float[] x : pre) for (int i = 0; i < x.length; i++) x[i] = (float) (r.nextGaussian() * .05);
            float[] out = new float[2 * B];
            for (int k = 0; k < 6000; k++) { n.process(pre[k & 31], out); o.process(pre[k & 31], out); }
            double bn = 1e9, bo = 1e9;
            for (int round = 0; round < 7; round++) { // interleaved min-of-rounds
                long t0 = System.nanoTime(); for (int k = 0; k < 3000; k++) o.process(pre[k & 31], out); bo = Math.min(bo, (System.nanoTime() - t0) / 3000e3);
                t0 = System.nanoTime(); for (int k = 0; k < 3000; k++) n.process(pre[k & 31], out); bn = Math.min(bn, (System.nanoTime() - t0) / 3000e3);
            }
            worstRatio = Math.max(worstRatio, bn / bo);
            sb.append(String.format(" %dch: Phase0 %.1f -> 0.2.0 %.1f us/block (%.2fx faster);", c, bo, bn, bo / bn));
        }
        check("PERF: new renderer is faster than Phase 0 on the host JVM (Clarity+dynamics ON)", worstRatio < 1, sb.toString());
        System.out.println("INFO PERF host JVM, not Android:" + sb);
    }

    static double maxHfDbfs(float[][] y, int from, int to) {
        double worst = -300;
        for (int ear = 0; ear < 2; ear++) {
            double[][] co = {biquadHp(8000, .5412), biquadHp(8000, 1.3066)};
            double[] x = new double[y[ear].length]; for (int i = 0; i < x.length; i++) x[i] = y[ear][i];
            for (double[] c : co) { double z1 = 0, z2 = 0; for (int i = 0; i < x.length; i++) { double in = x[i], out = c[0] * in + z1; z1 = c[1] * in - c[3] * out + z2; z2 = c[2] * in - c[4] * out; x[i] = out; } }
            int w = 960; for (int st = from; st + w <= to; st += w / 2) { double e = 0; for (int i = st; i < st + w; i++) e += x[i] * x[i]; worst = Math.max(worst, 10 * Math.log10(e / w + 1e-30)); }
        }
        return worst;
    }
    static double[] biquadHp(double f, double q) {
        double w = 2 * Math.PI * f / 48000, al = Math.sin(w) / (2 * q), c = Math.cos(w), a0 = 1 + al;
        return new double[]{(1 + c) / 2 / a0, -(1 + c) / a0, (1 + c) / 2 / a0, -2 * c / a0, (1 - al) / a0};
    }
}
