import in.roomstage.cinema.*;
import in.roomstage.player.dsp.*;
import java.io.*;
import java.util.*;

/** Host (JVM) tests for 0.2.2: Speaker boost 0..+12 dB (above +6 dB = pre-gain into the unchanged 0.13 limiter).
 *  Thresholds fixed before the first run. Not device evidence. Reuses the helpers of V21Tests. */
public class V22Tests {
    static int pass = 0, fail = 0;
    static void check(String n, boolean ok, String d) { System.out.println((ok ? "PASS " : "FAIL ") + n + "  " + d); if (ok) pass++; else fail++; }
    static final int B = 256;

    static RoomStageEngine speaker(int c, float boost, boolean leveler, boolean lfe) {
        RoomStageEngine.Settings s = new RoomStageEngine.Settings(true, Scene.MOVIE_51, false, true, new DialogueClarity.Settings(false, .5f),
            new MasterDynamics.Settings(true, leveler, leveler ? 1f : .5f, Math.min(6f, boost)));
        s.speaker = true;
        s.speakerLfe = lfe;
        s.speakerPreDb = Math.max(0f, boost - 6f); // same split as Prefs
        RoomStageEngine e = new RoomStageEngine(V21Tests.data, s);
        e.configure(c);
        return e;
    }

    public static void main(String[] a) throws Exception {
        V21Tests.data = new Binaural.Dataset(new FileInputStream(a[0]));

        // 1 gain: quiet material, limiter idle -> exact +12 dB (and +9 dB)
        StringBuilder sb = new StringBuilder(); double worst = 0;
        for (int c : new int[]{2, 6, 8}) {
            int frames = B * 400; double[][] in = new double[c][]; for (int k = 0; k < c; k++) in[k] = V21Tests.noise(frames, 300 + k, .002);
            double r0 = V21Tests.rms(V21Tests.runEngine(speaker(c, 0, false, false), in, frames, null), B * 100);
            for (float b : new float[]{9f, 12f}) {
                double db = 20 * Math.log10(V21Tests.rms(V21Tests.runEngine(speaker(c, b, false, false), in, frames, null), B * 100) / r0);
                worst = Math.max(worst, Math.abs(db - b));
                sb.append(String.format(" %dch +%.0f: %+.3f dB;", c, b, db));
            }
        }
        check("SPK12.gain: Speaker boost +9 / +12 dB on quiet material = +9.0 / +12.0 dB +-0.05 (stereo, 5.1, 7.1)", worst < .05, sb.toString());

        // 2 protection at +12 with everything maxed
        worst = 0; sb = new StringBuilder();
        for (int c : new int[]{2, 6, 8}) for (int sig = 0; sig < 3; sig++) {
            int frames = B * 300; double[][] in = new double[c][frames];
            double[] x = sig == 0 ? V21Tests.noise(frames, 5, .35) : new double[frames];
            if (sig == 1) for (int n = 0; n < frames; n++) x[n] = Math.signum(Math.sin(2 * Math.PI * 60 * n / 48000.0));
            if (sig == 2) for (int n = 0; n < frames; n++) x[n] = 2.0 * Math.sin(2 * Math.PI * 2500 * n / 48000.0); // +6 dBFS overload
            for (int k = 0; k < c; k++) in[k] = x;
            double pk = V21Tests.peak(V21Tests.runEngine(speaker(c, 12, true, true), in, frames, null));
            worst = Math.max(worst, pk);
            sb.append(String.format(" %dch/%s %.4f;", c, new String[]{"noise", "square", "+6dBFS sine"}[sig], pk));
        }
        check("SPK12.protect: +12 dB, Leveler full, LFE on, coherent full scale and +6 dBFS overload on every channel: never above the 0.13 ceiling .944, no NaN",
            worst <= .9441, String.format("worst %.4f;%s", worst, sb));

        // 3 slider moves during playback are click-free (0 -> 12 -> 6.5 -> 9 -> 0).
        // Note: with the V21 test tone (0.05 per channel) the 2.5 kHz tone itself leaks through the >8 kHz measuring filter at
        // -79.5 dBFS at 0 dB boost, i.e. -67.5 dBFS at a CONSTANT +12 dB with no slider move at all. So (a) uses the input
        // 12 dB lower (same output level as V21's test) with the unchanged absolute limit, and (b) keeps the full input level
        // and checks that slider moves add no HF over the steady state at the same boost.
        float[][] steps = {{150, 12}, {300, 6.5f}, {450, 9}, {600, 0}};
        double[] fr = {110, 220, 440, 60, 1320, 2500};
        int frames = B * 800;
        double hfA = 0, excess = -99; String exDetail = "";
        for (int variant = 0; variant < 2; variant++) {
            double amp = variant == 0 ? .05 / 4 : .05;
            double[][] in = new double[6][frames];
            for (int k = 0; k < 6; k++) for (int n = 0; n < frames; n++) in[k][n] = amp * Math.sin(2 * Math.PI * fr[k] * n / 48000 + k);
            final RoomStageEngine e = speaker(6, 0, false, false);
            Runnable[] at = new Runnable[800];
            for (float[] st : steps) { final float b = st[1]; at[(int) st[0]] = () -> { e.setDynamics(new MasterDynamics.Settings(true, false, .5f, Math.min(6f, b))); e.setSpeakerPreGainDb(Math.max(0f, b - 6f)); }; }
            float[][] y = V21Tests.runEngine(e, in, frames, at);
            if (variant == 0) hfA = V21Tests.maxHfDbfs(y, B * 100, frames);
            else {
                float prev = 0;
                for (float[] st : steps) {
                    int s0 = (int) st[0] * B;
                    double ramp = V21Tests.maxHfDbfs(y, s0 - B * 10, s0 + B * 60);
                    float hi = Math.max(prev, st[1]);
                    double steady = V21Tests.maxHfDbfs(V21Tests.runEngine(speaker(6, hi, false, false), in, B * 300, null), B * 100, B * 300);
                    excess = Math.max(excess, ramp - steady);
                    exDetail += String.format(" %.1f->%.1f: %.1f vs steady %.1f;", prev, st[1], ramp, steady);
                    prev = st[1];
                }
            }
        }
        check("SPK12.ramp: Speaker boost moved 0 -> +12 -> +6.5 -> +9 -> 0 dB during playback, same output level as the V21 click test: >8 kHz <= -70 dBFS",
            hfA <= -70, String.format("worst %.1f dBFS", hfA));
        check("SPK12.ramp-excess: at full test level, slider moves add <= 0.5 dB of >8 kHz energy over the steady state at the higher of the two boosts",
            excess <= .5, String.format("max excess %+.2f dB;%s", excess, exDetail));

        // 4 headphones can't get the extra gain: speakerPreDb is ignored outside Speaker stereo
        int fr2 = B * 200; double[][] in6 = new double[6][]; for (int k = 0; k < 6; k++) in6[k] = V21Tests.noise(fr2, 500 + k, .05);
        RoomStageEngine.Settings hs = new RoomStageEngine.Settings(true, Scene.MOVIE_51, false, true, new DialogueClarity.Settings(true, .5f), new MasterDynamics.Settings(true, false, .5f, 6f));
        RoomStageEngine.Settings hs2 = new RoomStageEngine.Settings(true, Scene.MOVIE_51, false, true, new DialogueClarity.Settings(true, .5f), new MasterDynamics.Settings(true, false, .5f, 6f));
        hs2.speakerPreDb = 6f;
        RoomStageEngine h1 = new RoomStageEngine(V21Tests.data, hs), h2 = new RoomStageEngine(V21Tests.data, hs2); h1.configure(6); h2.configure(6);
        check("SPK12.hp-cap: RoomStage (headphones) ignores the speaker pre-gain — headphone boost stays capped at +6 dB (bit-identical output)",
            Arrays.deepEquals(V21Tests.runEngine(h1, in6, fr2, null), V21Tests.runEngine(h2, in6, fr2, null)), "");

        // 5 up to +6 dB the 0.2.1 code path is used unchanged (pre-gain 0 -> no extra multiply at all)
        RoomStageEngine.Settings s0 = new RoomStageEngine.Settings(true, Scene.MOVIE_51, false, true, new DialogueClarity.Settings(false, .5f), new MasterDynamics.Settings(true, false, .5f, 4f));
        s0.speaker = true;
        SpeakerDownmix ref = new SpeakerDownmix(6, false, new MasterDynamics.Settings(true, false, .5f, 4f)); // 0.2.1 object, preGainDb default 0
        RoomStageEngine e0 = new RoomStageEngine(V21Tests.data, s0); e0.configure(6);
        check("SPK12.compat: Speaker boost <= +6 dB is bit-identical to the 0.2.1 speaker path", Arrays.deepEquals(V21Tests.runSpk(ref, in6, fr2, null), V21Tests.runEngine(e0, in6, fr2, null)), "");

        // 6 the pre-gain is deliberately NOT part of the headroom estimate (it is meant to drive the limiter)
        RoomStageEngine p0 = speaker(6, 6, false, false), p1 = speaker(6, 12, false, false);
        check("SPK12.estimate: headroom estimate / 0.13 preamp unchanged by the extra boost (boost goes into the limiter, not cancelled by the preamp)",
            p0.diagChainPeak == p1.diagChainPeak && p0.diagChainPeak > 0, String.format("estimate %.3f / %.3f", p0.diagChainPeak, p1.diagChainPeak));

        // 7 no allocation at +12
        com.sun.management.ThreadMXBean mx = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        long tid = Thread.currentThread().getId();
        RoomStageEngine ea = speaker(8, 12, true, true);
        Random r = new Random(1); float[][] pre = new float[32][8 * B]; for (float[] xx : pre) for (int i = 0; i < xx.length; i++) xx[i] = (float) (r.nextGaussian() * .2);
        float[] out = new float[2 * B];
        for (int k = 0; k < 6000; k++) ea.process(pre[k & 31], B, out);
        long al = 0; double best = 1e9;
        for (int round = 0; round < 5; round++) {
            long a0 = mx.getThreadAllocatedBytes(tid), t0 = System.nanoTime();
            for (int k = 0; k < 4000; k++) ea.process(pre[k & 31], B, out);
            best = Math.min(best, (System.nanoTime() - t0) / 4000e3);
            al = mx.getThreadAllocatedBytes(tid) - a0;
        }
        check("SPK12.rt: no allocation in steady state at +12 dB (7.1 speaker downmix + pre-gain + Leveler + limiter)", al <= 1024, String.format("%.1f us/block on host JVM, alloc %d B", best, al));

        System.out.println("SUMMARY pass=" + pass + " fail=" + fail);
    }
}
