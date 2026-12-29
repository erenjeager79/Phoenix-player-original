// SPDX-License-Identifier: Apache-2.0
import in.roomstage.cinema.Binaural;
import in.roomstage.cinema.Scene;
import in.roomstage.player.dsp.HrtfFit;
import in.roomstage.player.dsp.SpatialUnmix;

import java.io.FileInputStream;
import java.util.Locale;

/**
 * 0.5.1 acceptance: the three defects a listener found and the measurement that should have caught each.
 *
 * <p>0.5.0 passed its own table and still sounded wrong, because every test measured a *steady* state and none
 * measured a *change*. These four checks are the missing ones: what happens to hard-panned material, what happens
 * at the hop rate when the image moves, and whether the by-ear fit moves anything a listener can hear.</p>
 */
public final class V83Tests {

    static int pass, fail;
    static final int SR = 48000;

    static void check(boolean ok, String key, String detail) {
        if (ok) { pass++; System.out.println("PASS " + key + "  " + detail); }
        else { fail++; System.out.println("FAIL " + key + "  " + detail); }
    }

    static String f(double v) {
        return String.format(Locale.US, "%.2f", v);
    }

    public static void main(String[] args) throws Exception {
        String asset = args.length > 0 ? args[0] : "app/src/main/assets/sadie-d1-grid.bin";
        hardPan();
        hopRate();
        fitFold();
        fitBinaural(asset);
        System.out.println("V83Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }

    /** A source with no energy on the other channel is a point source, not a diffuse field. */
    static void hardPan() {
        int n = SR;
        float[] in = new float[2 * n];
        for (int i = 0; i < n; i++) in[2 * i] = (float) (0.4 * Math.sin(2 * Math.PI * 220 * i / SR));
        float[] out = new float[n * 6];
        SpatialUnmix fx = new SpatialUnmix();
        fx.setIdentity(false);
        fx.reset();
        fx.process(in, n, out);
        double[] e = new double[6];
        for (int i = SR / 2; i < n; i++) for (int c = 0; c < 6; c++) e[c] += out[i * 6 + c] * (double) out[i * 6 + c];
        double tot = 1e-30;
        for (double v : e) tot += v;
        double front = 100 * e[0] / tot, surround = 100 * (e[4] + e[5]) / tot;
        check(front >= 90, "fold.hardpan", "a hard-left source lands " + f(front) + " % in FL (gate 90); surrounds "
                + f(surround) + " % (gate <= 5)");
        check(surround <= 5, "fold.hardpan.surround", "surround leakage for a hard-panned source: " + f(surround) + " %");
    }

    /** Per-hop steering without smoothing modulates every channel at 187.5 Hz: that is the roughness. */
    static void hopRate() {
        int n = SR * 2;
        // image flips between correlated and anti-correlated every 5 ms, the way real mixes flip
        float[] in = new float[2 * n];
        for (int i = 0; i < n; i++) {
            double v = 0.25 * Math.sin(2 * Math.PI * 1000 * i / SR);
            in[2 * i] = (float) v;
            in[2 * i + 1] = (float) (((i / 240) % 2 == 0) ? v : -v);
        }
        float[] out = new float[n * 6];
        SpatialUnmix fx = new SpatialUnmix();
        fx.setIdentity(false);
        fx.reset();
        fx.process(in, n, out);

        double carrier = 0, sidebands = 0;
        for (int c = 0; c < 6; c++) {
            float[] ch = new float[n];
            for (int i = 0; i < n; i++) ch[i] = out[i * 6 + c];
            carrier += Math.pow(dft(ch, SR / 2, SR, 1000), 2);
            sidebands += Math.pow(dft(ch, SR / 2, SR, 1000 + 187.5), 2) + Math.pow(dft(ch, SR / 2, SR, 1000 - 187.5), 2);
        }
        double db = 10 * Math.log10(sidebands / Math.max(1e-30, carrier));
        check(db <= -25, "fold.sidebands", "hop-rate sidebands on a flipping image: " + f(db) + " dB (gate -25, 0.5.0 measured -17)");

        // A stationary source must stay stationary: on uncorrelated noise the only thing that can make the bed
        // level move between hops is the steering itself. Transients are excluded on purpose, because a hi-hat
        // legitimately moves a channel by 10 dB and calling that distortion would be a lie.
        float[] noise = new float[2 * n];
        java.util.Random r = new java.util.Random(9);
        for (int i = 0; i < 2 * n; i++) noise[i] = (float) r.nextGaussian() * 0.08f;
        float[] po = new float[n * 6];
        SpatialUnmix f2 = new SpatialUnmix();
        f2.setIdentity(false);
        f2.reset();
        f2.process(noise, n, po);
        double[] mean = new double[6];
        for (int c = 0; c < 6; c++) {
            double s = 0;
            for (int i = 0; i < n; i++) s += po[i * 6 + c] * (double) po[i * 6 + c];
            mean[c] = s;
        }
        double mAll = 1e-30;
        for (double v : mean) mAll += v;
        double bed = 0, chan = 0;
        double prevBed = 0, prevCh = 0;
        boolean has = false;
        // 2048-sample windows (~43 ms): long enough that the surround decorrelators' dispersion averages out,
        // short enough to still see modulation at the 5.3 ms steering rate.
        final int WIN = 2048;
        for (int b = WIN; b + WIN <= n; b += WIN) {
            double tot = 0;
            double worstCh = 0;
            for (int c = 0; c < 6; c++) {
                double s = 0;
                for (int i = b; i < b + WIN; i++) s += po[i * 6 + c] * (double) po[i * 6 + c];
                double dbc = 20 * Math.log10(Math.max(1e-9, Math.sqrt(s / WIN)));
                tot += s;
                if (mean[c] / mAll >= 0.05) {
                    if (has) worstCh = Math.max(worstCh, Math.abs(dbc - prevCh));
                    prevCh = dbc;
                }
            }
            double dbb = 20 * Math.log10(Math.max(1e-9, Math.sqrt(tot / (6 * WIN))));
            if (has) { bed = Math.max(bed, Math.abs(dbb - prevBed)); chan = Math.max(chan, worstCh); }
            prevBed = dbb;
            has = true;
        }
        check(bed <= 2.0 && chan <= 6.0, "fold.smooth",
                "stationary noise, hop-to-hop: bed " + f(bed) + " dB (gate 2), channels carrying >= 5 %: " + f(chan)
                        + " dB (gate 6); 0.5.0 measured 28 dB on a channel before smoothing");
    }

    /** The by-ear fit has to move something a listener can hear, in the path the listener is actually using. */
    static void fitFold() {
        int n = SR * 2;
        // A mixed programme, because width is a front-versus-surround balance: with nothing coherent in front
        // there is nothing for it to move, and a test on pure decorrelated noise would be measuring nothing.
        float[] prog = new float[2 * n];
        java.util.Random r = new java.util.Random(3);
        for (int i = 0; i < n; i++) {
            double t = i / (double) SR;
            double guitar = 0.15 * Math.sin(2 * Math.PI * 220 * t);
            double voice = 0.20 * Math.sin(2 * Math.PI * 440 * t);
            prog[2 * i] = (float) (guitar + voice + 0.04 * r.nextGaussian());
            prog[2 * i + 1] = (float) (voice + 0.04 * r.nextGaussian());
        }
        double narrow = surroundShare(prog, n, HrtfFit.width(0));
        double wide = surroundShare(prog, n, HrtfFit.width(2));
        check(20 * Math.log10(wide / narrow) >= 1.0, "fit.width",
                "width 0.72 -> " + f(100 * narrow) + " % on the surrounds, width 1.28 -> " + f(100 * wide)
                        + " % (" + f(20 * Math.log10(wide / narrow)) + " dB, gate 1)");

        double neutral = bedLevel(prog, n, 0f);
        double quiet = bedLevel(prog, n, HrtfFit.trim(2));
        check(Math.abs((neutral - quiet) - 3.0) <= 0.3, "fit.trim",
                "the \"front too loud\" answer (-3 dB) moves the bed by " + f(neutral - quiet) + " dB (expected 3.00 +/- 0.30)");
    }

    static double surroundShare(float[] prog, int n, float width) {
        SpatialUnmix fx = new SpatialUnmix();
        fx.setIdentity(false);
        fx.setFit(width, 0f);
        fx.reset();
        float[] out = new float[n * 6];
        fx.process(prog.clone(), n, out);
        double sur = 0, all = 1e-30;
        for (int i = SR / 2; i < n; i++) {
            for (int c = 0; c < 6; c++) all += out[i * 6 + c] * (double) out[i * 6 + c];
            sur += out[i * 6 + 4] * (double) out[i * 6 + 4] + out[i * 6 + 5] * (double) out[i * 6 + 5];
        }
        return sur / all;
    }

    static double bedLevel(float[] prog, int n, float trim) {
        SpatialUnmix fx = new SpatialUnmix();
        fx.setIdentity(false);
        fx.setFit(1f, trim);
        fx.reset();
        float[] out = new float[n * 6];
        fx.process(prog.clone(), n, out);
        double all = 1e-30;
        for (int i = SR / 2; i < n; i++) for (int c = 0; c < 6; c++) all += out[i * 6 + c] * (double) out[i * 6 + c];
        return 10 * Math.log10(all);
    }

    /** In the binaural path the fit is a scene parameter; different answers must give different ears. */
    static void fitBinaural(String asset) throws Exception {
        Binaural.Dataset data = new Binaural.Dataset(new FileInputStream(asset));
        float[][] irs = new float[3][];
        int[] ids = {13, 5, 21};       // neutral, high/narrow/quiet, low/wide/loud
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < ids.length; i++) {
            Scene sc = Scene.movie(Scene.MOVIE_51);
            HrtfFit.apply(sc, HrtfFit.byId(ids[i]));
            Binaural.Processor pr = new Binaural.Processor(Binaural.Bank.prepare(data, sc));
            float[] in = new float[512], out = new float[512];
            in[0] = 1f;
            pr.process(in, out);
            irs[i] = out;
            b.append(" id").append(ids[i]).append(" ").append(f(10 * Math.log10(energy(out)))).append(" dB;");
        }
        double d01 = Math.abs(10 * Math.log10(energy(irs[1]) / energy(irs[0])));
        double corr = corr(irs[0], irs[2]);
        check(d01 >= 2.0, "fit.audible.level", "a profile 3 dB quieter than neutral changes the binaural level by "
                + f(d01) + " dB (gate 2):" + b);
        check(corr <= 0.999, "fit.audible.shape", "a different elevation changes the impulse response shape: correlation "
                + f(corr) + " (gate <= 0.999)");
    }

    static double energy(float[] a) {
        double e = 0;
        for (float v : a) e += v * (double) v;
        return e;
    }

    static double corr(float[] a, float[] b) {
        double n = 0, aa = 0, bb = 0;
        for (int i = 0; i < Math.min(a.length, b.length); i++) { n += a[i] * (double) b[i]; aa += a[i] * (double) a[i]; bb += b[i] * (double) b[i]; }
        return n / Math.sqrt(Math.max(1e-30, aa * bb));
    }

    /** One DFT frequency, Hann-windowed: enough to see a sideband, and no dependency. */
    static double dft(float[] x, int from, int len, double freq) {
        double s = 0, c = 0;
        for (int i = 0; i < len; i++) {
            double w = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / len);
            double v = x[from + i] * w;
            double ph = 2 * Math.PI * freq * i / SR;
            s += v * Math.sin(ph);
            c += v * Math.cos(ph);
        }
        return Math.sqrt(s * s + c * c) / len;
    }
}
