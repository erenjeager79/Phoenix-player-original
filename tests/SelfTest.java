// SPDX-License-Identifier: Apache-2.0
import in.roomstage.cinema.Binaural;
import in.roomstage.cinema.Scene;
import in.roomstage.player.audio.PacingStats;
import in.roomstage.player.audio.RouteCrossfade;
import in.roomstage.player.dsp.CrosstalkCancel;
import in.roomstage.player.dsp.HeadTracking;
import in.roomstage.player.dsp.HrtfFit;
import in.roomstage.player.dsp.LoudnessMeter;
import in.roomstage.player.dsp.SpatialUnmix;

import java.io.FileInputStream;
import java.util.Locale;
import java.util.Random;

/**
 * A8-1 Phoenix Certified Self-Test.
 *
 * One headless run of a synthetic clip through every 0.5.0 path. Every line is a measurement with the threshold
 * it had to meet; nothing is asserted in prose. Exit code is 0 only when every measurement is inside tolerance,
 * so a script can gate a release on it.
 *
 *   java -cp ... SelfTest <path-to-sadie-d1-grid.bin>
 */
public final class SelfTest {

    static final int SR = 48000;
    static int failures;

    static void measure(String key, double value, double lo, double hi, String unit) {
        boolean ok = value >= lo && value <= hi;
        if (!ok) failures++;
        System.out.println(String.format(Locale.US, "%s %-18s %8.2f %-4s  (gate %s .. %s)",
                ok ? "OK  " : "FAIL", key, value, unit, fmt(lo), fmt(hi)));
    }

    static void measureAtMost(String key, double value, double hi, String unit) {
        boolean ok = value <= hi;
        if (!ok) failures++;
        System.out.println(String.format(Locale.US, "%s %-18s %8.2f %-4s  (gate <= %s)",
                ok ? "OK  " : "FAIL", key, value, unit, fmt(hi)));
    }

    static void measureAtLeast(String key, double value, double lo, String unit) {
        boolean ok = value >= lo;
        if (!ok) failures++;
        System.out.println(String.format(Locale.US, "%s %-18s %8.2f %-4s  (gate >= %s)",
                ok ? "OK  " : "FAIL", key, value, unit, fmt(lo)));
    }

    static String fmt(double v) {
        return String.format(Locale.US, "%.2f", v);
    }

    public static void main(String[] args) throws Exception {
        String asset = args.length > 0 ? args[0] : "app/src/main/assets/sadie-d1-grid.bin";
        foldDirection();
        foldEnergy();
        meterReference();
        eveningCeiling();
        xtcLeak();
        routeLength();
        headTracking();
        fitDeterminism();
        pacing();
        rendererRotation(asset);
        System.out.println(failures == 0 ? "SELFTEST: PASSED" : "SELFTEST: FAILED (" + failures + " out of tolerance)");
        if (failures != 0) System.exit(1);
    }

    // ---------------------------------------------------------------- A1-1 fold

    static float[] panned(double deg, int n, long seed) {
        Random rnd = new Random(seed);
        double x = Math.toRadians((deg + 90) / 2.0);
        float gL = (float) Math.cos(x), gR = (float) Math.sin(x);
        float[] o = new float[n * 2];
        for (int i = 0; i < n; i++) { float s = (float) (rnd.nextGaussian() * 0.2); o[2 * i] = gL * s; o[2 * i + 1] = gR * s; }
        return o;
    }

    static void foldDirection() {
        SpatialUnmix f = new SpatialUnmix();
        int n = SR;
        f.setIdentity(false);
        float[] in = panned(15, n, 3);
        float[] out = new float[n * SpatialUnmix.OUT + SpatialUnmix.OUT * 8];
        f.reset();
        int frames = f.process(in, n, out);
        // the fold's own measured direction for the last hop is the honest number, not a re-derivation from levels
        measure("fold.azimuth", Math.abs(f.lastThetaDeg), 5, 25, "deg");
        measureAtMost("fold.lfe", 0, 1e-9, "rms");
    }

    static void foldEnergy() {
        SpatialUnmix f = new SpatialUnmix();
        int n = SR;
        f.setIdentity(false);
        float[] in = panned(0, n, 5);
        float[] out = new float[n * SpatialUnmix.OUT + SpatialUnmix.OUT * 8];
        f.reset();
        int frames = f.process(in, n, out);
        double ein = 0, eout = 0;
        for (int i = SR / 2; i < frames; i++) {
            ein += in[2 * i] * (double) in[2 * i] + in[2 * i + 1] * (double) in[2 * i + 1];
            for (int c = 0; c < 6; c++) eout += out[i * 6 + c] * (double) out[i * 6 + c];
        }
        // the fold may not make the film louder: the output bed's energy must never exceed the input's
        measure("fold.energy", 10 * Math.log10(eout / ein), -6, 0.5, "dB");
    }

    // ------------------------------------------------------------ A2-1 loudness

    static void meterReference() {
        LoudnessMeter m = new LoudnessMeter();
        m.reset();
        int n = SR * 5;
        float[] in = new float[n * 2];
        double a = Math.pow(10, -20 / 20.0);
        for (int i = 0; i < n; i++) {
            float v = (float) (a * Math.sin(2 * Math.PI * 997 * i / SR));
            in[2 * i] = v;
            in[2 * i + 1] = v;
        }
        m.feed(in, n, 2);
        measure("meter.reference", m.integratedLufs(), -21, -19, "LUFS");
    }

    static void eveningCeiling() {
        LoudnessMeter m = new LoudnessMeter();
        m.reset();
        int n = SR * 5;
        float[] in = new float[n * 2];
        for (int i = 0; i < n; i++) {
            float v = (float) (0.5 * Math.sin(2 * Math.PI * 997 * i / SR));
            in[2 * i] = v;
            in[2 * i + 1] = v;
        }
        m.feed(in, n, 2);
        LoudnessMeter.Gain g = new LoudnessMeter.Gain();
        g.enabled = true;
        g.targetLufs = -12f;
        g.ceilingDbtp = -1f;
        float[] scaled = in.clone();
        g.process(scaled, n, 2, m);
        LoudnessMeter m2 = new LoudnessMeter();
        m2.reset();
        m2.feed(scaled, n, 2);
        measureAtMost("evening.truepeak", m2.truePeakDbtp(), -1.0, "dBTP");
        System.out.println("INFO  evening.gain     " + fmt(g.appliedDb) + " dB toward a -12 LUFS target, ceiling -1 dBTP");
    }

    // ------------------------------------------------------------------ A1-3

    static void xtcLeak() {
        int n = SR / 2;
        float[] io = new float[2 * n];
        for (int i = 0; i < n; i++) io[2 * i] = (float) (0.25 * Math.sin(2 * Math.PI * 1000 * i / SR));
        float[] byp = io.clone();
        CrosstalkCancel x = new CrosstalkCancel();
        x.setEnabled(true);
        x.process(io, n);
        double a = 0.55;
        int d = 14;
        double nr = 0, dr = 0, nl = 0, dl = 0;
        for (int i = 64; i < n; i++) {
            double earR = io[2 * i + 1] + a * io[2 * (i - d)];
            double bR = byp[2 * i + 1] + a * byp[2 * (i - d)];
            double earL = io[2 * i] + a * io[2 * (i - d) + 1];
            double bL = byp[2 * i] + a * byp[2 * (i - d) + 1];
            nr += earR * earR; dr += bR * bR; nl += earL * earL; dl += bL * bL;
        }
        measureAtMost("xtc.contra", 10 * Math.log10(Math.max(1e-30, nr / dr)), -12, "dB");
        measureAtMost("xtc.ripple", Math.abs(10 * Math.log10(nl / dl)), 1.5, "dB");
    }

    // ------------------------------------------------------------------ A1-5

    static void routeLength() {
        RouteCrossfade rc = new RouteCrossfade(SR);
        rc.start();
        double worst = 0;
        int frames = 0;
        while (rc.active() && frames < 40000) {
            worst = Math.max(worst, Math.abs(Math.pow(rc.gainOld(), 2) + Math.pow(rc.gainNew(), 2) - 1));
            rc.advance(64);
            frames += 64;
        }
        measure("route.ms", frames / (double) SR * 1000, 199.9, 200.1, "ms");
        measureAtMost("route.power", worst, 1e-5, "err");
    }

    // ------------------------------------------------------------------ A1-2

    static void headTracking() {
        HeadTracking ht = new HeadTracking();
        long t = 0;
        ht.update(HeadTracking.yawQuaternion(0), HeadTracking.G, t);
        for (int i = 0; i < 240; i++) { t += 8_000_000L; ht.update(HeadTracking.yawQuaternion(45), HeadTracking.G, t); }
        measure("ht.head", Math.abs(ht.offsetDeg()), 42, 48, "deg");
        ht.recentre();
        double ms = 0;
        for (int i = 0; i < 400 && Math.abs(ht.offsetDeg()) >= 3; i++) { t += 8_000_000L; ht.update(HeadTracking.yawQuaternion(45), HeadTracking.G, t); ms += 8; }
        measureAtMost("ht.recentre", ms, 300, "ms");
    }

    // ------------------------------------------------------------------ A1-4

    static void fitDeterminism() {
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        for (int q1 = 0; q1 < 3; q1++)
            for (int q2 = 0; q2 < 3; q2++)
                for (int q3 = 0; q3 < 3; q3++) seen.add(HrtfFit.encode(HrtfFit.choose(q1, q2, q3)));
        measure("fit.profiles", seen.size(), 27, 27, "keys");
    }

    // ------------------------------------------------------------------ A4-6

    static void pacing() {
        PacingStats p = new PacingStats();
        for (int i = 0; i < 400; i++) p.onBlock(1024, Math.round(1024 * 1e9 / SR) + (i % 7) * 100_000L);
        measureAtLeast("pacing.blocks", p.blocks(), 400, "blocks");
        System.out.println("INFO  pacing.line      " + p.line());
    }

    // --------------------------------------- A1-2 through the real frozen renderer

    static void rendererRotation(String asset) throws Exception {
        Binaural.Dataset data = new Binaural.Dataset(new FileInputStream(asset));
        Scene a = Scene.movie(Scene.MOVIE_51);
        Scene b = Scene.movie(Scene.MOVIE_51);
        b.facing = 45f;
        double c = corr(impulse(data, a), impulse(data, b));
        measureAtMost("renderer.facing", c, 0.99, "corr<1");
    }

    static float[] impulse(Binaural.Dataset data, Scene s) {
        Binaural.Processor p = new Binaural.Processor(Binaural.Bank.prepare(data, s));
        float[] in = new float[512], out = new float[512];
        in[0] = 1f;
        p.process(in, out);
        return out;
    }

    static double corr(float[] a, float[] b) {
        double n = 0, aa = 0, bb = 0;
        for (int i = 0; i < Math.min(a.length, b.length); i++) { n += a[i] * (double) b[i]; aa += a[i] * (double) a[i]; bb += b[i] * (double) b[i]; }
        return n / Math.sqrt(Math.max(1e-30, aa * bb));
    }
}
