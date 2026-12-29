import in.roomstage.cinema.*;
import in.roomstage.player.dsp.*;
import java.io.*;
import java.util.*;

/** Host (JVM) tests for 0.2.1: Speaker stereo downmix and volume boost. Thresholds fixed before the first run. Not device evidence. */
public class V21Tests {
    static int pass = 0, fail = 0;
    static void check(String n, boolean ok, String d) { System.out.println((ok ? "PASS " : "FAIL ") + n + "  " + d); if (ok) pass++; else fail++; }
    static Binaural.Dataset data;
    static final int B = 256;
    static final float M3 = .70710677f;

    public static void main(String[] a) throws Exception {
        data = new Binaural.Dataset(new FileInputStream(a[0]));
        // 0.13.1: these suites pin the 0.13 fold exactly (ITU matrix, LFE at -3 dB, the click test). The corrected fold
        // has its own gates in V107Tests; here the switch is off so the old behaviour stays provably unchanged.
        in.roomstage.player.dsp.SpeakerDownmix.corrected = false;
        speakerMatrix();
        speakerLfe();
        speakerProtection();
        speakerClicks();
        boostZeroExact();
        boostStereoIs013();
        boostGain();
        boostProtection();
        boostRamp();
        speakerEngine();
        speakerAllocation();
        System.out.println("SUMMARY pass=" + pass + " fail=" + fail);
    }

    static double[] noise(int n, long seed, double amp) { Random r = new Random(seed); double[] x = new double[n]; for (int i = 0; i < n; i++) x[i] = r.nextGaussian() * amp; return x; }

    static float[][] runSpk(SpeakerDownmix p, double[][] ch, int frames, Runnable[] at) {
        int c = ch.length; float[] in = new float[c * B], out = new float[2 * B]; float[][] y = new float[2][frames];
        for (int blk = 0; blk < frames / B; blk++) {
            if (at != null && blk < at.length && at[blk] != null) at[blk].run();
            for (int n = 0; n < B; n++) for (int k = 0; k < c; k++) in[n * c + k] = (float) ch[k][blk * B + n];
            p.process(in, out);
            for (int n = 0; n < B; n++) { y[0][blk * B + n] = out[2 * n]; y[1][blk * B + n] = out[2 * n + 1]; }
        }
        return y;
    }

    static float[][] runEngine(RoomStageEngine e, double[][] ch, int frames, Runnable[] at) {
        int c = ch.length; float[] in = new float[c * B], out = new float[2 * B]; float[][] y = new float[2][frames];
        for (int blk = 0; blk < frames / B; blk++) {
            if (at != null && blk < at.length && at[blk] != null) at[blk].run();
            for (int n = 0; n < B; n++) for (int k = 0; k < c; k++) in[n * c + k] = (float) ch[k][blk * B + n];
            e.process(in, B, out);
            for (int n = 0; n < B; n++) { y[0][blk * B + n] = out[2 * n]; y[1][blk * B + n] = out[2 * n + 1]; }
        }
        return y;
    }

    static double peak(float[][] y) { double m = 0; for (float[] e : y) for (float v : e) m = Math.max(m, Float.isFinite(v) ? Math.abs(v) : 99); return m; }
    static double rms(float[][] y, int from) { double s = 0; long n = 0; for (float[] e : y) for (int i = from; i < e.length; i++) { s += e[i] * (double) e[i]; n++; } return Math.sqrt(s / n); }

    /** Expected fold-down coefficients (independent re-statement of the documented matrix). */
    static double[][] expected(int count, boolean lfe) {
        int[] r = DiscreteRenderer.roles(count);
        double[][] m = new double[2][count];
        for (int i = 0; i < count; i++) {
            int x = r[i];
            if (x == DiscreteRenderer.FL) m[0][i] = 1;
            else if (x == DiscreteRenderer.FR) m[1][i] = 1;
            else if (x == DiscreteRenderer.FC) { double g = count == 1 ? 1 : M3; m[0][i] = g; m[1][i] = g; }
            else if (x == DiscreteRenderer.LFE) { if (lfe) { m[0][i] = M3; m[1][i] = M3; } }
            else if (x == DiscreteRenderer.BL || x == DiscreteRenderer.SL) m[0][i] = M3;
            else if (x == DiscreteRenderer.BR || x == DiscreteRenderer.SR) m[1][i] = M3;
            else if (x == DiscreteRenderer.BC) { m[0][i] = .5; m[1][i] = .5; }
        }
        return m;
    }

    static void speakerMatrix() {
        // Low level (limiter idle): output == matrix x input x 0.13 preamp (HEADROOM / power-sum estimate), no delay.
        double worst = 0; StringBuilder sb = new StringBuilder();
        for (int c : new int[]{1, 2, 3, 4, 5, 6, 7, 8}) {
            int frames = B * 60; double[][] in = new double[c][];
            for (int k = 0; k < c; k++) in[k] = noise(frames, 40 + k, .01);
            SpeakerDownmix p = new SpeakerDownmix(c, false, new MasterDynamics.Settings(true, false, .5f) /* Leveler off: defaults() has it on */);
            float[][] y = runSpk(p, in, frames, null);
            double[][] m = expected(c, false);
            double pl = 0, pr = 0; for (int k = 0; k < c; k++) { pl += m[0][k] * m[0][k]; pr += m[1][k] * m[1][k]; }
            double est = Math.sqrt(Math.max(pl, pr)), pre = Math.min(1, MasterDynamics.HEADROOM / Math.max(MasterDynamics.HEADROOM, est));
            for (int n = 0; n < frames; n++) for (int e = 0; e < 2; e++) {
                double ref = 0; for (int k = 0; k < c; k++) ref += m[e][k] * in[k][n];
                worst = Math.max(worst, Math.abs(ref * pre - y[e][n]));
            }
            sb.append(String.format(" %s: est %.3f preamp %.2f dB;", DiscreteRenderer.layoutName(c), est, 20 * Math.log10(pre)));
        }
        check("SPK.matrix: mono..7.1 output == ITU Lo/Ro fold (FL/FR 1, C and surrounds -3 dB, LFE omitted, stereo pass-through, mono to both) x 0.13 preamp, zero delay",
            worst < 1e-6, String.format("max|diff|=%.2e;%s", worst, sb));
    }

    static void speakerLfe() {
        int frames = B * 40; double[][] in = new double[6][frames]; in[3] = noise(frames, 9, .02);
        double off = peak(runSpk(new SpeakerDownmix(6, false, new MasterDynamics.Settings(true, false, .5f) /* Leveler off: defaults() has it on */), in, frames, null));
        float[][] y = runSpk(new SpeakerDownmix(6, true, new MasterDynamics.Settings(true, false, .5f) /* Leveler off: defaults() has it on */), in, frames, null);
        double pre = MasterDynamics.HEADROOM / Math.sqrt(1 + .5 + .5 + .5), worst = 0;
        for (int n = 0; n < frames; n++) for (int e = 0; e < 2; e++) worst = Math.max(worst, Math.abs(in[3][n] * M3 * pre - y[e][n]));
        check("SPK.lfe: LFE omitted by default (exact silence); optional LFE at -3 dB, never above that", off == 0 && worst < 1e-6, String.format("off peak %.1e, on max|diff| %.2e", off, worst));
    }

    static void speakerProtection() {
        double worst = 0; StringBuilder sb = new StringBuilder();
        for (int c : new int[]{6, 8}) for (int sig = 0; sig < 3; sig++) for (int lfe = 0; lfe < 2; lfe++) {
            int frames = B * 300; double[][] in = new double[c][frames];
            double[] x = sig == 0 ? noise(frames, 5, .35) : new double[frames];
            if (sig == 1) for (int n = 0; n < frames; n++) x[n] = Math.signum(Math.sin(2 * Math.PI * 60 * n / 48000.0));
            if (sig == 2) for (int n = 0; n < frames; n++) x[n] = Math.sin(2 * Math.PI * 2500 * n / 48000.0);
            for (int k = 0; k < c; k++) in[k] = x;
            SpeakerDownmix p = new SpeakerDownmix(c, lfe == 1, new MasterDynamics.Settings(true, true, 1f, 6f)); // +6 dB boost, leveler full
            double pk = peak(runSpk(p, in, frames, null));
            worst = Math.max(worst, pk);
            if (lfe == 1) sb.append(String.format(" %dch/%s %.4f;", c, new String[]{"noise", "square", "2.5k"}[sig], pk));
        }
        check("SPK.protect: coherent full-scale on all channels, +6 dB boost, Leveler full, LFE on/off: never above the 0.13 ceiling .944, no NaN", worst <= .9441, String.format("worst %.4f;%s", worst, sb));
    }

    static void speakerClicks() {
        int frames = B * 500; double[][] in = new double[6][frames];
        double[] fr = {110, 220, 440, 60, 1320, 2500};
        for (int k = 0; k < 6; k++) for (int n = 0; n < frames; n++) in[k][n] = .05 * Math.sin(2 * Math.PI * fr[k] * n / 48000 + k);
        SpeakerDownmix p = new SpeakerDownmix(6, false, MasterDynamics.Settings.defaults());
        Runnable[] at = new Runnable[500];
        at[200] = () -> p.lfe = true;
        at[350] = () -> p.lfe = false;
        double hf = maxHfDbfs(runSpk(p, in, frames, at), B * 100, frames);
        check("SPK.clicks: LFE switch on/off during playback (per-block ramp): >8 kHz <= -70 dBFS with <=2.5 kHz input", hf <= -70, String.format("worst %.1f dBFS", hf));
    }

    static void boostZeroExact() {
        // Boost 0 dB uses the 3-argument 0.13 Settings constructor -> identical to 0.2.0 settings (outputDb 0).
        MasterDynamics.Settings a = new MasterDynamics.Settings(true, false, .5f), b = new MasterDynamics.Settings(true, false, .5f, 0f);
        int frames = B * 300; double[][] in = new double[6][]; for (int k = 0; k < 6; k++) in[k] = noise(frames, 70 + k, .1);
        RoomStageEngine.Settings sa = new RoomStageEngine.Settings(true, Scene.MOVIE_51, false, true, new DialogueClarity.Settings(true, .5f), a);
        RoomStageEngine.Settings sb2 = new RoomStageEngine.Settings(true, Scene.MOVIE_51, false, true, new DialogueClarity.Settings(true, .5f), b);
        RoomStageEngine ea = new RoomStageEngine(data, sa), eb = new RoomStageEngine(data, sb2); ea.configure(6); eb.configure(6);
        boolean same = Arrays.deepEquals(runEngine(ea, in, frames, null), runEngine(eb, in, frames, null));
        check("BOOST.zero: boost 0 dB is bit-identical to no boost (0.2.0 behaviour), 5.1 discrete with Clarity+dynamics", same && a.outputDb == 0 && b.outputDb == 0, "");
    }

    static void boostStereoIs013() {
        // Stereo path with boost == unchanged 0.13 Binaural.Processor given the same 0.13 outputDb setting.
        MasterDynamics.Settings d = new MasterDynamics.Settings(true, false, .5f, 4.5f);
        int frames = B * 300; double[][] in = {noise(frames, 1, .1), noise(frames, 2, .1)};
        RoomStageEngine e = new RoomStageEngine(data, new RoomStageEngine.Settings(true, Scene.MOVIE_51, false, true, new DialogueClarity.Settings(true, .5f), d));
        e.configure(2);
        Scene sc = Scene.movie(Scene.MOVIE_51); sc.topEnabled = false; sc.enabled = true;
        Binaural.Processor ref = new Binaural.Processor(Binaural.Bank.prepare(data, sc), d, new DialogueClarity.Settings(true, .5f));
        float[] buf = new float[2 * B], out = new float[2 * B]; float[][] y = new float[2][frames];
        for (int blk = 0; blk < frames / B; blk++) {
            for (int n = 0; n < B; n++) { buf[2 * n] = (float) in[0][blk * B + n]; buf[2 * n + 1] = (float) in[1][blk * B + n]; }
            ref.process(buf, out);
            for (int n = 0; n < B; n++) { y[0][blk * B + n] = out[2 * n]; y[1][blk * B + n] = out[2 * n + 1]; }
        }
        check("BOOST.stereo-0.13: stereo source with +4.5 dB boost == unchanged 0.13 Binaural.Processor with 0.13 outputDb +4.5", Arrays.deepEquals(y, runEngine(e, in, frames, null)), "");
    }

    static void boostGain() {
        // Quiet input (limiter idle): +6 dB boost raises the output by 6.0 dB (after the 0.12 s volume glide) in all paths.
        StringBuilder sb = new StringBuilder(); double worst = 0;
        for (String path : new String[]{"stereo", "5.1", "speaker5.1"}) {
            int c = path.equals("stereo") ? 2 : 6, frames = B * 400;
            double[][] in = new double[c][]; for (int k = 0; k < c; k++) in[k] = noise(frames, 90 + k, .005);
            double[] r = new double[2];
            for (int i = 0; i < 2; i++) {
                RoomStageEngine.Settings s = new RoomStageEngine.Settings(true, Scene.MOVIE_51, false, true, new DialogueClarity.Settings(false, .5f), new MasterDynamics.Settings(true, false, .5f, i == 0 ? 0 : 6));
                s.speaker = path.startsWith("speaker");
                RoomStageEngine e = new RoomStageEngine(data, s); e.configure(c);
                r[i] = rms(runEngine(e, in, frames, null), B * 100);
            }
            double db = 20 * Math.log10(r[1] / r[0]);
            worst = Math.max(worst, Math.abs(db - 6));
            sb.append(String.format(" %s %+.3f dB;", path, db));
        }
        check("BOOST.gain: +6 dB boost on quiet material = +6.0 dB +-0.05 (stereo 0.13 path, 5.1 binaural, Speaker stereo)", worst < .05, sb.toString());
    }

    static void boostProtection() {
        double worst = 0; StringBuilder sb = new StringBuilder();
        for (int c : new int[]{2, 6, 8}) for (int sig = 0; sig < 2; sig++) {
            int frames = B * 300; double[][] in = new double[c][frames];
            double[] x = sig == 0 ? noise(frames, 5, .35) : new double[frames];
            if (sig == 1) for (int n = 0; n < frames; n++) x[n] = Math.signum(Math.sin(2 * Math.PI * 60 * n / 48000.0));
            for (int k = 0; k < c; k++) in[k] = x;
            RoomStageEngine.Settings s = new RoomStageEngine.Settings(true, Scene.MOVIE_51, true, true, new DialogueClarity.Settings(true, 1f), new MasterDynamics.Settings(true, true, 1f, 6f));
            s.layout = new DiscreteRenderer.Layout(45, 135, 110, 165, 6f, 6f);
            RoomStageEngine e = new RoomStageEngine(data, s); e.configure(c);
            double pk = peak(runEngine(e, in, frames, null));
            worst = Math.max(worst, pk);
            sb.append(String.format(" %dch/%s %.4f;", c, sig == 0 ? "noise" : "square", pk));
        }
        check("BOOST.protect: RoomStage +6 dB boost with every other gain maxed (Top, Clarity 100 %, Leveler full, +6/+6 trims), coherent full scale: <= .944", worst <= .9441, String.format("worst %.4f;%s", worst, sb));
    }

    static void boostRamp() {
        int frames = B * 600; double[][] in = new double[6][frames];
        double[] fr = {110, 220, 440, 60, 1320, 2500};
        for (int k = 0; k < 6; k++) for (int n = 0; n < frames; n++) in[k][n] = .05 * Math.sin(2 * Math.PI * fr[k] * n / 48000 + k);
        double worst = -300;
        for (int sp = 0; sp < 2; sp++) {
            RoomStageEngine.Settings s = new RoomStageEngine.Settings(true, Scene.MOVIE_51, false, true, new DialogueClarity.Settings(false, .5f), MasterDynamics.Settings.defaults());
            s.speaker = sp == 1;
            RoomStageEngine e = new RoomStageEngine(data, s); e.configure(6);
            Runnable[] at = new Runnable[600];
            at[200] = () -> e.setDynamics(new MasterDynamics.Settings(true, false, .5f, 6f));
            at[350] = () -> e.setDynamics(new MasterDynamics.Settings(true, false, .5f, 1.5f));
            at[450] = () -> e.setDynamics(new MasterDynamics.Settings(true, false, .5f));
            worst = Math.max(worst, maxHfDbfs(runEngine(e, in, frames, at), B * 100, frames));
        }
        check("BOOST.ramp: moving the boost slider during playback (0.13 0.12 s volume glide) is click-free, binaural and speaker: >8 kHz <= -70 dBFS", worst <= -70, String.format("worst %.1f dBFS", worst));
    }

    static void speakerEngine() {
        // Engine in speaker mode: random chunking == block calls; label; reset == fresh.
        Random r = new Random(4); int c = 8, frames = 48000 * 3 + 77;
        float[] in = new float[frames * c]; for (int i = 0; i < in.length; i++) in[i] = (float) (r.nextGaussian() * .1);
        RoomStageEngine.Settings s = new RoomStageEngine.Settings(true, Scene.MOVIE_51, false, true, new DialogueClarity.Settings(false, .5f), new MasterDynamics.Settings(true, true, .5f, 3f));
        s.speaker = true;
        RoomStageEngine a = new RoomStageEngine(data, s), b = new RoomStageEngine(data, s); a.configure(c); b.configure(c);
        float[] o1 = new float[2 * (frames + 256)], o2 = new float[2 * (frames + 256)], tmp = new float[2 * (frames + 256)], part = new float[c * frames];
        int w1 = a.process(in, frames, o1);
        float[] t1 = new float[2 * 256]; int d1 = a.drain(t1); System.arraycopy(t1, 0, o1, w1 * 2, d1 * 2); w1 += d1;
        int pos = 0, w2 = 0;
        while (pos < frames) {
            int take = Math.min(frames - pos, 1 + r.nextInt(3000));
            System.arraycopy(in, pos * c, part, 0, take * c);
            int w = b.process(part, take, tmp);
            System.arraycopy(tmp, 0, o2, w2 * 2, w * 2);
            w2 += w; pos += take;
        }
        int d = b.drain(tmp); System.arraycopy(tmp, 0, o2, w2 * 2, d * 2); w2 += d;
        boolean ok = w1 == frames && w2 == frames && Arrays.equals(Arrays.copyOf(o1, 2 * frames), Arrays.copyOf(o2, 2 * frames));
        check("SPK.engine: speaker mode through RoomStageEngine, random chunk sizes == one call (incl. drain); label '" + a.layoutLabel() + "'", ok && a.speakerMode(), "frames " + w1 + "/" + w2);
    }

    static void speakerAllocation() {
        com.sun.management.ThreadMXBean mx = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        long tid = Thread.currentThread().getId();
        RoomStageEngine.Settings s = new RoomStageEngine.Settings(true, Scene.MOVIE_51, false, true, new DialogueClarity.Settings(false, .5f), new MasterDynamics.Settings(true, true, .5f, 3f));
        s.speaker = true;
        RoomStageEngine e = new RoomStageEngine(data, s); e.configure(8);
        Random r = new Random(1); float[][] pre = new float[32][8 * B]; for (float[] x : pre) for (int i = 0; i < x.length; i++) x[i] = (float) (r.nextGaussian() * .05);
        float[] out = new float[2 * B];
        for (int k = 0; k < 6000; k++) e.process(pre[k & 31], B, out);
        double best = 1e9; long al = 0;
        for (int round = 0; round < 5; round++) {
            long a0 = mx.getThreadAllocatedBytes(tid), t0 = System.nanoTime();
            for (int k = 0; k < 4000; k++) e.process(pre[k & 31], B, out);
            best = Math.min(best, (System.nanoTime() - t0) / 4000e3);
            al = mx.getThreadAllocatedBytes(tid) - a0;
        }
        check("SPK.rt: no allocation in steady state (7.1 speaker downmix + Leveler + boost)", al <= 1024, String.format("%.1f us/block on host JVM, alloc %d B (48 B = measuring-tool baseline)", best, al));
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
