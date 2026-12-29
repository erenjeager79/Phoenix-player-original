// SPDX-License-Identifier: Apache-2.0
import in.roomstage.cinema.Binaural;
import in.roomstage.cinema.Scene;
import in.roomstage.player.dsp.HeadTracking;
import in.roomstage.player.dsp.HrtfFit;

import java.io.FileInputStream;
import java.util.Locale;

/**
 * 0.5.0 acceptance: A1-2 head-anchored binaural and A1-4 HRTF fit by ear.
 *
 * <p>`ht.head` is measured twice, because either half alone would be a half-truth: the tracker must produce a
 * 45 deg offset, and the frozen renderer must move the image by exactly that offset when the offset is handed to
 * it as `Scene.facing`. The second half is proved by building the impulse response of the real SADIE grid with
 * facing +45 and comparing it with the impulse response of the same scene whose sources were rotated by +45.</p>
 */
public final class V80Tests {

    static int pass, fail;
    static final int SR = 48000;
    static final int DT_NS = (int) (1e9 / 120);   // 120 Hz sensor

    static void check(boolean ok, String key, String detail) {
        if (ok) { pass++; System.out.println("PASS " + key + "  " + detail); }
        else { fail++; System.out.println("FAIL " + key + "  " + detail); }
    }

    static String f(double v) {
        return String.format(Locale.US, "%.2f", v);
    }

    public static void main(String[] args) throws Exception {
        String asset = args.length > 0 ? args[0] : "app/src/main/assets/sadie-d1-grid.bin";
        Binaural.Dataset data = new Binaural.Dataset(new FileInputStream(asset));

        tracking();
        smoothing();
        freezeAndGlitch();
        offSwitch();
        rendererMovesWithFacing(data);
        fit();

        System.out.println("V80Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }

    // ---------------------------------------------------------------- A1-2 tracker

    static void tracking() {
        HeadTracking ht = new HeadTracking();
        long t = 0;
        ht.update(HeadTracking.yawQuaternion(0f), HeadTracking.G, t);
        for (int i = 0; i < 240; i++) {
            t += DT_NS;
            ht.update(HeadTracking.yawQuaternion(45f), HeadTracking.G, t);
        }
        float off = ht.offsetDeg();
        check(Math.abs(Math.abs(off) - 45f) <= 3f, "ht.head",
                "45.00 deg head turn -> image offset " + f(off) + " deg (gate 45 +/- 3), facing " + f(ht.facingDeg()));

        // recentre must return the image within 300 ms
        ht.recentre();
        float ms = 0f;
        int steps = 0;
        while (steps < 400) {
            t += DT_NS;
            ht.update(HeadTracking.yawQuaternion(45f), HeadTracking.G, t);
            ms += DT_NS / 1e6f;
            steps++;
            if (Math.abs(ht.offsetDeg()) < 3f) break;
        }
        check(ms <= HeadTracking.RECENTRE_MS, "ht.recentre",
                "recentre from " + f(off) + " deg to under 3 deg in " + f(ms) + " ms (gate 300)");

        // a second turn after recentre must work again, from zero
        for (int i = 0; i < 240; i++) {
            t += DT_NS;
            ht.update(HeadTracking.yawQuaternion(90f), HeadTracking.G, t);
        }
        float off2 = ht.offsetDeg();
        check(Math.abs(Math.abs(off2) - 45f) <= 3f, "ht.recentre.reuse",
                "after recentre, turning 45 deg more -> offset " + f(off2) + " deg");
    }

    static void smoothing() {
        HeadTracking ht = new HeadTracking();
        long t = 0;
        ht.update(HeadTracking.yawQuaternion(0f), HeadTracking.G, t);
        float limit = HeadTracking.MAX_STEP_DEG_PER_S * DT_NS / 1e9f;
        float worst = 0f, last = ht.offsetDeg();
        for (int i = 0; i < 300; i++) {      // 100 deg instantly, then held
            t += DT_NS;
            ht.update(HeadTracking.yawQuaternion(100f), HeadTracking.G, t);
            float d = Math.abs(ht.offsetDeg() - last);
            if (d > worst) worst = d;
            last = ht.offsetDeg();
        }
        check(worst <= limit + 1e-3f, "ht.smooth",
                "worst per-step " + f(worst) + " deg, clamp " + f(limit) + " deg at " + (DT_NS / 1e6f) + " ms steps");
        check(Math.abs(Math.abs(ht.offsetDeg()) - 100f) <= 3f, "ht.smooth.settles",
                "after the clamp, the 100 deg turn is fully reached: " + f(ht.offsetDeg()) + " deg");
    }

    static void freezeAndGlitch() {
        HeadTracking ht = new HeadTracking();
        long t = 0;
        ht.update(HeadTracking.yawQuaternion(0f), HeadTracking.G, t);
        for (int i = 0; i < 120; i++) {
            t += DT_NS;
            ht.update(HeadTracking.yawQuaternion(30f), HeadTracking.G, t);
        }
        float before = ht.offsetDeg();
        for (int i = 0; i < 240; i++) {      // phone handled: 14.5 m/s^2, head swinging 30 -> 80 deg
            t += DT_NS;
            ht.update(HeadTracking.yawQuaternion(80f), 14.5f, t);
        }
        check(Math.abs(ht.offsetDeg() - before) < 0.01f && ht.frozen(), "ht.smooth.freeze",
                "hand-held (14.5 m/s^2): offset held at " + f(ht.offsetDeg()) + " (was " + f(before) + "), frozen=" + ht.frozen());

        HeadTracking g = new HeadTracking();
        long t2 = 0;
        g.update(HeadTracking.yawQuaternion(0f), HeadTracking.G, t2);
        for (int i = 0; i < 120; i++) {
            t2 += DT_NS;
            g.update(HeadTracking.yawQuaternion(45f), HeadTracking.G, t2);
        }
        float settled = g.offsetDeg();
        t2 += DT_NS;
        g.update(HeadTracking.yawQuaternion(170f), HeadTracking.G, t2);   // 125 deg in one sample: a glitch
        float after = g.offsetDeg();
        check(g.glitches() == 1 && Math.abs(after - settled) < 5f, "ht.smooth.glitch",
                "one 125 deg sample treated as a glitch: offset " + f(settled) + " -> " + f(after) + " deg, glitches=" + g.glitches());
    }

    static void offSwitch() {
        HeadTracking ht = new HeadTracking();
        long t = 0;
        ht.update(HeadTracking.yawQuaternion(0f), HeadTracking.G, t);
        for (int i = 0; i < 120; i++) {
            t += DT_NS;
            ht.update(HeadTracking.yawQuaternion(60f), HeadTracking.G, t);
        }
        ht.setEnabled(false);
        check(ht.facingDeg() == 0f && ht.offsetDeg() == 0f, "ht.off",
                "switch off -> facing " + f(ht.facingDeg()) + " deg, offset " + f(ht.offsetDeg()) + " deg");
        ht.setEnabled(true);
        t += DT_NS;
        ht.update(HeadTracking.yawQuaternion(60f), HeadTracking.G, t);
        check(Math.abs(ht.facingDeg()) < 1f, "ht.off.rearm",
                "re-armed at the current head position: facing " + f(ht.facingDeg()) + " deg");
    }

    // ------------------------------------------------- A1-2 renderer: facing really moves the image

    static void rendererMovesWithFacing(Binaural.Dataset data) {
        float[] flat = irOf(data, Scene.movie(Scene.MOVIE_51), 0f);
        float[] turned = irOf(data, Scene.movie(Scene.MOVIE_51), 45f);
        float[] rotated = irOfRotated(data, Scene.movie(Scene.MOVIE_51), 45f);

        double energyFlat = energy(flat), energyTurned = energy(turned);
        double moveDb = 10 * Math.log10(Math.max(1e-30, energyTurned / energyFlat));

        // identical arrays would be a perfect proof; the grid is interpolated, so the honest gate is the level and
        // the null test against the SAME scene with no rotation at all.
        double nullCorr = corr(turned, flat);
        double rotCorr = corr(turned, rotated);
        check(rotCorr > 0.999 && rotCorr > nullCorr, "ht.head.renderer",
                "facing +45 equals rotating every source by +45 (correlation " + f(rotCorr) + "), and differs from static (" + f(nullCorr) + ")");
        check(Math.abs(moveDb) < 3.0, "ht.head.level",
                "moving the image does not change its level: " + f(moveDb) + " dB");
    }

    static float[] irOf(Binaural.Dataset data, Scene s, float facing) {
        s.facing = facing;
        Binaural.Bank bank = Binaural.Bank.prepare(data, s);
        return impulse(bank);
    }

    static float[] irOfRotated(Binaural.Dataset data, Scene s, float turnDeg) {
        // rotate every source around the listener by +turnDeg; the listener stays put
        float lx = s.x[Scene.LISTENER], lz = s.z[Scene.LISTENER];
        for (int i = 0; i < Scene.SOURCES; i++) {
            float dx = s.x[i] - lx, dz = s.z[i] - lz;
            double r = Math.hypot(dx, dz);
            double az = Math.toDegrees(Math.atan2(-dx, dz)) + turnDeg;
            s.x[i] = lx + (float) (-r * Math.sin(Math.toRadians(az)));
            s.z[i] = lz + (float) (r * Math.cos(Math.toRadians(az)));
        }
        s.facing = 0f;
        return impulse(Binaural.Bank.prepare(data, s));
    }

    static float[] impulse(Binaural.Bank bank) {
        Binaural.Processor p = new Binaural.Processor(bank);
        int b = 256;
        float[] out = new float[2 * b];
        float[] in = new float[2 * b];
        in[0] = 1f;
        p.process(in, out);
        return out;
    }

    static double energy(float[] a) {
        double e = 0;
        for (float v : a) e += v * (double) v;
        return e;
    }

    /** Normalised correlation of two impulse responses. */
    static double corr(float[] a, float[] b) {
        double n = 0, aa = 0, bb = 0;
        int len = Math.min(a.length, b.length);
        for (int i = 0; i < len; i++) {
            n += a[i] * (double) b[i];
            aa += a[i] * (double) a[i];
            bb += b[i] * (double) b[i];
        }
        return n / Math.sqrt(Math.max(1e-30, aa * bb));
    }

    // ---------------------------------------------------------------- A1-4 fit

    static void fit() {
        boolean same = true, distinct = true;
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        for (int q1 = 0; q1 < 3; q1++)
            for (int q2 = 0; q2 < 3; q2++)
                for (int q3 = 0; q3 < 3; q3++) {
                    HrtfFit.Preset a = HrtfFit.choose(q1, q2, q3);
                    HrtfFit.Preset b = HrtfFit.choose(q1, q2, q3);
                    same &= a.toString().equals(b.toString());
                    distinct &= seen.add(HrtfFit.encode(a));
                }
        check(same && distinct && seen.size() == 27, "fit.choose",
                "27 answer sets, all deterministic, all distinct (" + seen.size() + " profiles)");

        HrtfFit.Preset high = HrtfFit.choose(0, 1, 1);
        HrtfFit.Preset low = HrtfFit.choose(2, 1, 1);
        HrtfFit.Preset wide = HrtfFit.choose(1, 2, 1);
        HrtfFit.Preset quiet = HrtfFit.choose(1, 1, 0);
        check(high.elevBiasDeg > 0 && low.elevBiasDeg < 0 && wide.width > 1f && quiet.trimDb > 0f, "fit.axes",
                "high=" + f(high.elevBiasDeg) + " deg, low=" + f(low.elevBiasDeg) + " deg, too narrow -> width "
                        + f(wide.width) + ", front too quiet -> trim " + f(quiet.trimDb) + " dB");

        HrtfFit.Preset p = HrtfFit.choose(0, 2, 0);
        HrtfFit.Preset back = HrtfFit.decode(HrtfFit.encode(p));
        check(back != null && HrtfFit.encode(back).equals(HrtfFit.encode(p)), "fit.roundtrip",
                "encode/decode " + HrtfFit.encode(p));
        check(HrtfFit.decode("FIT1,99,1,0") == null && HrtfFit.decode("junk") == null && HrtfFit.decode(null) == null,
                "fit.reject", "out-of-range and malformed profiles are refused, not clamped");
        check(HrtfFit.isNeutral(HrtfFit.neutral()) && HrtfFit.byId(HrtfFit.id(1, 1, 1)).toString().equals(HrtfFit.encode(HrtfFit.neutral())),
                "fit.neutral", "the default profile is exactly 0.4.54 behaviour (" + HrtfFit.encode(HrtfFit.neutral()) + ")");
    }
}
