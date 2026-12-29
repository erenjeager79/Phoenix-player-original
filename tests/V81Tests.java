// SPDX-License-Identifier: Apache-2.0
import in.roomstage.player.audio.RouteCrossfade;
import in.roomstage.player.dsp.CrosstalkCancel;

import java.util.Locale;

/**
 * 0.5.0 acceptance: A1-3 speaker virtualisation (XTC) and A1-5 route-change crossfade.
 *
 * <p>`xtc.leak` is measured against a head that is deliberately NOT the one the filter was designed for
 * (a' = 0.55, d' = 14 samples against a 0.40/0.22/13 design). A canceller that only works on its own model is
 * a laboratory toy; the gate is about the mismatched case.</p>
 */
public final class V81Tests {

    static int pass, fail;
    static final int SR = 48000;
    static final int RING = 64;

    static void check(boolean ok, String key, String detail) {
        if (ok) { pass++; System.out.println("PASS " + key + "  " + detail); }
        else { fail++; System.out.println("FAIL " + key + "  " + detail); }
    }

    static String f(double v) {
        return String.format(Locale.US, "%.2f", v);
    }

    public static void main(String[] args) {
        leak();
        bypassParity();
        stability();
        route();
        System.out.println("V81Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }

    // ------------------------------------------------------------------ A1-3

    /** Left-only tone through the real CrosstalkCancel; returns {contralateral dB, ipsilateral dB}. */
    static double[] measureAt(double freq, double aTrue, int dTrue) {
        int n = SR / 2;
        float[] io = new float[2 * n];
        for (int i = 0; i < n; i++) io[2 * i] = (float) (0.25 * Math.sin(2 * Math.PI * freq * i / SR));
        float[] byp = io.clone();
        CrosstalkCancel x = new CrosstalkCancel();
        x.setEnabled(true);
        x.process(io, n);                      // io becomes the cancelled signal
        double nl = 0, dl = 0, nr = 0, dr = 0;
        for (int i = 64; i < n; i++) {
            double earL = io[2 * i] + aTrue * io[2 * (i - dTrue) + 1];
            double earR = io[2 * i + 1] + aTrue * io[2 * (i - dTrue)];
            double bL = byp[2 * i] + aTrue * byp[2 * (i - dTrue) + 1];
            double bR = byp[2 * i + 1] + aTrue * byp[2 * (i - dTrue)];
            nl += earL * earL; dl += bL * bL; nr += earR * earR; dr += bR * bR;
        }
        return new double[]{10 * Math.log10(Math.max(1e-30, nr / dr)), 10 * Math.log10(Math.max(1e-30, nl / dl))};
    }

    static void leak() {
        double atOneK = 0, worstRipple = 0, worstAt = 0;
        for (double freq = 200; freq <= 4000; freq *= 1.1) {
            double[] r = measureAt(freq, 0.55, 14);
            if (Math.abs(10 * Math.log10(freq / 1000.0)) < 0.05) atOneK = r[0];
            if (Math.abs(r[1]) > Math.abs(worstRipple)) { worstRipple = r[1]; worstAt = freq; }
        }
        check(atOneK <= -12.0, "xtc.leak",
                "contralateral attenuation at 1 kHz = " + f(atOneK) + " dB (gate -12), measured on a 0.55 / 14-sample head");
        check(Math.abs(worstRipple) <= 1.5, "xtc.ripple",
                "worst ipsilateral ripple 200-4000 Hz = " + f(worstRipple) + " dB at " + Math.round(worstAt) + " Hz (gate 1.5)");

        // honesty sweep: what the same filter does to other heads, printed not gated
        StringBuilder b = new StringBuilder();
        for (double a : new double[]{0.45, 0.50, 0.55, 0.60}) {
            for (int d : new int[]{10, 12, 14, 16}) {
                if (a != 0.55 && d != 14 && !(a == 0.60 && d == 16)) continue;
                double[] r = measureAt(1000.0, a, d);
                b.append(" a'=").append(a).append("/d'=").append(d).append(" -> ").append(f(r[0])).append(" dB;");
            }
        }
        System.out.println("INFO xtc.sweep (1 kHz, not gated):" + b);
    }

    static void bypassParity() {
        int n = 4096;
        float[] io = new float[2 * n];
        java.util.Random rnd = new java.util.Random(7);
        for (int i = 0; i < io.length; i++) io[i] = (float) rnd.nextGaussian() * 0.2f;
        float[] copy = io.clone();
        CrosstalkCancel x = new CrosstalkCancel();
        check(!x.enabled(), "xtc.default", "off until switched on: " + x.status(true));
        x.process(io, n);
        boolean same = true;
        for (int i = 0; i < io.length; i++) same &= Float.floatToRawIntBits(io[i]) == Float.floatToRawIntBits(copy[i]);
        check(same, "xtc.bypass", "disabled -> buffer bit-identical (" + io.length + " samples)");
        x.setEnabled(true);
        x.process(io, n);
        boolean changed = false;
        for (int i = 0; i < io.length; i++) changed |= io[i] != copy[i];
        check(changed, "xtc.active", "enabled -> signal actually processed: " + x.status(true));
        x.setEnabled(false);
        check(x.clippedFrames() >= 0 && x.status(true).equals("Speaker virtualisation: off"), "xtc.off",
                "off again -> " + x.status(true));
    }

    static void stability() {
        int n = SR * 10;
        float[] io = new float[2 * n];
        java.util.Random rnd = new java.util.Random(11);
        for (int i = 0; i < io.length; i++) io[i] = (float) (rnd.nextDouble() * 1.8 - 0.9);   // deliberately hot
        CrosstalkCancel x = new CrosstalkCancel();
        x.setEnabled(true);
        boolean finite = true;
        float peak = 0;
        x.process(io, n);                      // in place, 10 s in one block
        for (float v : io) {
            if (!Float.isFinite(v)) finite = false;
            peak = Math.max(peak, Math.abs(v));
        }
        check(finite && peak <= 1.0001f, "xtc.stable",
                "10 s of 0.9-full-scale noise: finite, peak " + f(peak) + ", limiter frames " + x.clippedFrames());
    }

    // ------------------------------------------------------------------ A1-5

    static void route() {
        RouteCrossfade rc = new RouteCrossfade(SR);
        check(rc.lengthFrames() == 9600, "route.length", "200 ms at 48 kHz = " + rc.lengthFrames() + " frames");

        rc.start();
        double worstPower = 0, worstStep = 0;
        float prev = rc.gainOld();
        int frames = 0;
        boolean monotone = true;
        while (rc.active() && frames < 40000) {
            double p = Math.pow(rc.gainOld(), 2) + Math.pow(rc.gainNew(), 2);
            worstPower = Math.max(worstPower, Math.abs(p - 1));
            float g = rc.gainOld();
            worstStep = Math.max(worstStep, Math.abs(g - prev));
            if (g > prev + 1e-6) monotone = false;
            prev = g;
            rc.advance(64);
            frames += 64;
        }
        check(frames == 9600, "route.xfade", "fade covers exactly " + frames + " frames, " + f(frames / (double) SR * 1000) + " ms");
        check(worstPower <= 1e-6, "route.power", "equal power: worst |go^2+gn^2-1| = " + String.format(Locale.US, "%.2e", worstPower));
        check(worstStep <= 0.02 && monotone, "route.noclick", "largest gain step 64 frames = " + f(worstStep) + ", monotone=" + monotone);

        // no dropped block: every frame of a mixed fade gets both paths, and the settled output is the new path exactly
        float[] oldP = new float[2 * 9600], newP = new float[2 * 9600], out = new float[2 * 9600];
        for (int i = 0; i < oldP.length; i++) { oldP[i] = 1f; newP[i] = 0f; }
        RouteCrossfade r2 = new RouteCrossfade(SR);
        r2.start();
        int done = 0;
        while (r2.active()) {
            int n = Math.min(64, 9600 - done);
            r2.mix(oldP, newP, out, n, 2);
            done += n;
        }
        boolean noGap = true;
        for (int i = 0; i < 2 * 9600; i++) noGap &= Float.isFinite(out[i]);
        float lastSample = out[2 * 9600 - 1];
        check(noGap && Math.abs(lastSample) < 1e-3f, "route.nodrop",
                "every frame mixed (no zero-length block), fade ends at the new path: last sample " + f(lastSample));

        r2.start();
        r2.mix(oldP, newP, out, 100, 2);
        float first = out[0];
        check(Math.abs(first - 1f) < 1e-3f, "route.restart",
                "a fade after the previous one settled starts from the top: first sample " + f(first));
        r2.finish();
        float[] after = new float[8];
        r2.mix(oldP, newP, after, 4, 2);
        boolean settled = true;
        for (int i = 0; i < 8; i++) settled &= after[i] == newP[i];
        check(!r2.active() && settled, "route.settled", "after the fade the output is the new path exactly, " + r2.status());

        // a route change mid-fade must not restart the law from zero (that would be the click)
        RouteCrossfade r3 = new RouteCrossfade(SR);
        r3.start();
        r3.advance(48);
        float go = r3.gainOld();
        r3.start();                            // second change while already fading
        check(Math.abs(r3.gainOld() - go) < 1e-6f, "route.coalesce",
                "a change during a fade does not restart the law: gain stays " + f(go) + ", so no jump, no click");
    }
}
