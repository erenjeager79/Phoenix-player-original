// SPDX-License-Identifier: Apache-2.0
import in.roomstage.player.audio.RoomStageAudioProcessor;
import in.roomstage.cinema.Binaural;
import in.roomstage.player.dsp.RoomStageEngine;
import in.roomstage.player.dsp.LoudnessMeter;
import in.roomstage.cinema.MasterDynamics;

import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor;

import java.io.FileInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Locale;

/**
 * 0.13.6 -- GOAL H, G1: the AGC cascade, measured on the REAL chain
 * (Leveler inside the engine [MasterDynamics, frozen] -> engine -> XTC auto-level -> Evening).
 *
 * <p>GATES, written before the first measurement (protocol, GOAL H rev 2 §1):</p>
 * <ol>
 *   <li><b>peak</b> -- max |sample| of the chain output &le; 1.0001 on every program (the Leveler's 0.944
 *       ceiling and Evening's &minus;1 dBTP ceiling hold in series).</li>
 *   <li><b>target</b> -- the chain output's own integrated loudness (a second LoudnessMeter on the OUTPUT)
 *       must land within 4 LU of Evening's target on every steady passage, plus the stage's own documented
 *       clamp deficit where &plusmn;12 dB cannot reach (a film is tamed, never reconstructed). This is the
 *       cascade gate: each stage alone is correct by its own spec; the gate says the SERIES must land the
 *       program at the target once, not twice.</li>
 *   <li><b>overshoot/hunting</b> -- after a passage change, the 1 s-averaged total gain approaches its new
 *       level without diving below it by more than 1.5 dB, with at most 2 direction changes (no pumping).</li>
 *   <li><b>xtc non-chase</b> -- within 1 s of a passage change the XTC auto-level moves &le; 0.5 dB: upstream
 *       gains are common-mode to its in/out ratio and must not be chased.</li>
 *   <li><b>stack bound</b> -- the summed stage gain stays within &plusmn;20 dB at all times.</li>
 * </ol>
 *
 * <p>VERDICT (measured, tests/pre-fix-g1.txt): the predicted double-count did NOT materialise -- the prediction
 * was falsified by the run, and the mechanism is now understood. Two properties the open-loop model missed make
 * the cascade self-correcting: (1) Evening's true-peak headroom clause ties its gain to the SOURCE peak, so on a
 * hot passage (source +12.8 dBTP) its gain is forced to the clamp exactly when the Leveler also cuts; (2) the
 * engine's protection pre-gain (chainGain 2.46 on this layout) tames hot input before the Leveler's detector, so
 * the Leveler's own travel stays small (measured &minus;9.6 dB where the naive model predicted its &minus;15 dB
 * clamp). Measured on the 36 dB bimodal stress program: output integrated tracked &minus;18.3 &rarr; &minus;19.9
 * &rarr; &minus;20.2 LUFS against the &minus;20 target, zero pumping, XTC moved 0.02 dB, and the hot-step
 * transient peaked at exactly &minus;1 dBTP (0.891 -- Evening's ceiling engaged). No code change; the gates
 * below are the pin.</p>
 */
public final class V274Tests {

    static int pass, fail;
    static Binaural.Dataset data;
    static final int FRAMES = 480;                       // 10 ms blocks, as the sink delivers

    static void check(boolean ok, String key, String detail) {
        if (ok) { pass++; System.out.println("PASS " + key + "  " + detail); }
        else { fail++; System.out.println("FAIL " + key + "  " + detail); }
    }

    public static void main(String[] args) throws Exception {
        data = new Binaural.Dataset(new FileInputStream(args[0]));
        programA();
        programB();
        levelerHalf();
        System.out.println("V274Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }

    static RoomStageAudioProcessor proc() {
        RoomStageAudioProcessor p = new RoomStageAudioProcessor(new RoomStageEngine(data, RoomStageEngine.Settings.defaults()));
        p.foldEnabled = false;                            // stereo path: the engine's own MasterDynamics rides it
        p.eveningEnabled = true;
        p.eveningTargetLufs = -20f;
        p.xtcEnabled = true;
        p.xtcStrength = 0.85f;
        p.headphones = true;
        return p;
    }

    static void start(RoomStageAudioProcessor p) throws AudioProcessor.UnhandledAudioFormatException {
        p.configure(new AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_FLOAT));
        p.flush(AudioProcessor.StreamMetadata.DEFAULT);
    }

    /** Runs the program; returns per-block readings. src scale = linear RMS target of the passage. */
    static Run run(RoomStageAudioProcessor p, float[] scale) {
        Run r = new Run(scale.length);
        LoudnessMeter outMeter = new LoudnessMeter();     // gate 2 measures the OUTPUT program, independently
        ByteBuffer buf = ByteBuffer.allocate(FRAMES * 2 * 4).order(ByteOrder.nativeOrder());
        java.util.Random rnd = new java.util.Random(7);
        for (int k = 0; k < scale.length; k++) {
            buf.clear();
            float a = scale[k];
            for (int i = 0; i < FRAMES * 2; i++) buf.putFloat(a * (float) rnd.nextGaussian());
            buf.position(0);
            r.mdDb[k] = (float) (20 * Math.log10(Math.max(1e-6, p.engine.dynamics().levelerGain)));
            r.xtcDb[k] = p.xtc.levelDb();
            r.eveDb[k] = p.evening.appliedDb;
            r.totalDb[k] = r.mdDb[k] + r.xtcDb[k] + r.eveDb[k];
            p.queueInput(buf);
            ByteBuffer o = p.getOutput();
            float peak = 0;
            int frames = 0;
            float[] acc = new float[FRAMES * 8];
            while (o.hasRemaining()) {
                float v = o.getFloat();
                acc[frames++] = v;
                peak = Math.max(peak, Math.abs(v));
            }
            if (frames > 0 && frames % 2 == 0) {
                outMeter.feed(acc, frames / 2, 2);
                r.peak = Math.max(r.peak, peak);
            }
            r.finite &= Float.isFinite(peak) || frames == 0;
            r.outLufs[k] = (float) outMeter.integratedLufs();
        }
        return r;
    }

    static class Run {
        final float[] mdDb, xtcDb, eveDb, totalDb, outLufs;
        float peak;
        boolean finite = true;
        Run(int n) { mdDb = new float[n]; xtcDb = new float[n]; eveDb = new float[n]; totalDb = new float[n]; outLufs = new float[n]; }
    }

    /** 1 s average of a per-block series. */
    static float avg(float[] v, int fromBlock, int toBlock) {
        float s = 0; int n = 0;
        for (int k = Math.max(0, fromBlock); k < Math.min(v.length, toBlock); k++) { s += v[k]; n++; }
        return n == 0 ? 0 : s / n;
    }

    /** Direction changes of the 1 s-averaged curve, ignoring moves under tol dB. */
    static int turns(float[] v, int from, int to, float tol) {
        int turns = 0; float prevSlope = 0;
        for (int k = from + 100; k < to; k += 100) {
            float slope = avg(v, k - 100, k) - avg(v, k - 200, k - 100);
            if (Math.abs(slope) < tol) continue;
            if (prevSlope != 0 && Math.signum(slope) != Math.signum(prevSlope)) turns++;
            prevSlope = slope;
        }
        return turns;
    }

    /** Evening's documented clamp deficit at block k: how far beyond +/-12 dB the ideal gain would be. */
    static float clampDeficit(RoomStageAudioProcessor p, Run r, int k, float target) {
        double srcLufs = p.meter.integratedLufs();
        if (Double.isNaN(srcLufs)) return 0f;
        double ideal = target - r.mdDb[k] - srcLufs;      // target offset by the Leveler's live gain
        return (float) Math.max(0, Math.abs(ideal) - 12.0);
    }

    // ------------------------------------------------------------------ Program A: realistic passages

    static void programA() throws Exception {
        RoomStageAudioProcessor p = proc();
        start(p);
        int blocks = 5000;                                // 50 s
        float[] scale = new float[blocks];                // linear RMS targets
        for (int k = 0; k < blocks; k++) {
            float t = k / 100f;                           // seconds
            float db;
            if (t < 15) db = -38;
            else if (t < 17) db = -38 + (t - 15) * 3f;    // 2 s ramp, no hard step
            else if (t < 35) db = -32;
            else if (t < 37) db = -32 + (t - 35) * 1.5f;
            else db = -29;
            scale[k] = (float) Math.pow(10, db / 20.0);
        }
        Run r = run(p, scale);
        float target = -20f;
        boolean finite = r.finite;
        check(r.peak <= 1.0001f && finite, "casA.peak",
            "max |sample| " + String.format(Locale.US, "%.3f", r.peak) + " (gate 1.0001; both ceilings hold in series)");
        float stackMin = Float.MAX_VALUE, stackMax = -Float.MAX_VALUE;
        for (float v : r.totalDb) { stackMin = Math.min(stackMin, v); stackMax = Math.max(stackMax, v); }
        check(stackMin >= -20f && stackMax <= 20f, "casA.stack",
            "total stage gain stayed in [" + String.format(Locale.US, "%.1f", stackMin) + ", " + String.format(Locale.US, "%.1f", stackMax) + "] dB (gate +/-20)");

        // gate 2 on every steady passage (measured on the OUTPUT, clamp deficit allowed)
        float err1 = Math.abs(avg(r.outLufs, 1200, 1490) - target);          // 12-15 s, quiet
        float err2 = Math.abs(avg(r.outLufs, 2400, 3490) - target);          // 24-35 s, mid
        float err3 = Math.abs(avg(r.outLufs, 4000, 4990) - target);          // 40-50 s, hot
        float cd1 = clampDeficit(p, r, 1300, target), cd2 = clampDeficit(p, r, 3000, target), cd3 = clampDeficit(p, r, 4500, target);
        check(err1 <= 4f + cd1 && err2 <= 4f + cd2 && err3 <= 4f + cd3, "casA.target",
            String.format(Locale.US, "output integrated vs target: quiet %.1f LU, mid %.1f LU, hot %.1f LU (gate 4 + clamp deficit %.1f/%.1f/%.1f)",
                err1, err2, err3, cd1, cd2, cd3));

        // gate 3 after the 15-17 s ramp
        float postSteady = avg(r.totalDb, 3800, 4200);
        float worstDip = Float.MAX_VALUE;
        for (int k = 1700; k < 3700; k += 100) worstDip = Math.min(worstDip, avg(r.totalDb, k, k + 100) - postSteady);
        check(worstDip >= -1.5f, "casA.overshoot",
            "total gain never dove below its 38-42 s level by more than 1.5 dB: worst " + String.format(Locale.US, "%.2f", worstDip) + " dB");
        int t = turns(r.totalDb, 1700, 3700, 0.15f);
        check(t <= 2, "casA.hunting", "direction changes of the 1 s-averaged gain after the ramp: " + t + " (gate 2)");

        // gate 4: XTC must not chase the passage change
        float xtcAt = r.xtcDb[1700], worstChase = 0;
        for (int k = 1700; k < 1800; k++) worstChase = Math.max(worstChase, Math.abs(r.xtcDb[k] - xtcAt));
        check(worstChase <= 0.5f, "casA.xtcNonChase",
            "XTC auto-level moved " + String.format(Locale.US, "%.3f", worstChase) + " dB in the 1 s after the passage change (gate 0.5)");
    }

    // ------------------------------------------------------------------ Program B: the stress program

    static void programB() throws Exception {
        RoomStageAudioProcessor p = proc();
        start(p);
        int blocks = 4000;                                // 40 s: quiet 0-12, hot 12-30, quiet 30-40
        float[] scale = new float[blocks];
        for (int k = 0; k < blocks; k++) {
            float t = k / 100f;
            scale[k] = (float) Math.pow(10, (t < 12 || t >= 30 ? -38 : -1.4) / 20.0);
        }
        Run r = run(p, scale);
        float target = -20f;
        check(r.peak <= 1.0001f && r.finite, "casB.peak",
            "bimodal 36 dB program: max |sample| " + String.format(Locale.US, "%.3f", r.peak) + ", all samples finite");
        int t = turns(r.totalDb, 1300, 2900, 0.15f);
        check(t <= 2, "casB.hunting", "direction changes after the hot step: " + t + " (gate 2; no pumping oscillation)");

        // gate 2 on the hot passage: the cascade must land the program at the target ONCE
        float err = Math.abs(avg(r.outLufs, 2400, 2990) - target);
        float cd = clampDeficit(p, r, 2700, target);
        check(err <= 4f + cd, "casB.target",
            "hot passage output integrated " + String.format(Locale.US, "%.1f", avg(r.outLufs, 2400, 2990))
                + " LUFS vs target " + String.format(Locale.US, "%.0f", target) + ": error "
                + String.format(Locale.US, "%.1f", err) + " LU (gate 4 + clamp deficit " + String.format(Locale.US, "%.1f", cd) + ")"
                + " -- the predicted double-count did not materialise (see the class verdict note)");
    }

    // ------------------------------------------------------------------ Leveler at half strength

    static void levelerHalf() throws Exception {
        RoomStageAudioProcessor p = proc();
        p.engine.setDynamics(new MasterDynamics.Settings(true, true, 0.5f));
        start(p);
        int blocks = 3000;                                // 30 s: quiet 0-10, hot 10-30
        float[] scale = new float[blocks];
        for (int k = 0; k < blocks; k++) scale[k] = (float) Math.pow(10, (k < 1000 ? -38 : -3) / 20.0);
        Run r = run(p, scale);
        float target = -20f;
        check(r.peak <= 1.0001f && r.finite, "casHalf.peak", "half-strength Leveler: max |sample| " + String.format(Locale.US, "%.3f", r.peak));
        float err = Math.abs(avg(r.outLufs, 1400, 2990) - target);
        float cd = clampDeficit(p, r, 2000, target);
        check(err <= 4f + cd, "casHalf.target",
            "hot passage output integrated error " + String.format(Locale.US, "%.1f", err) + " LU (gate 4 + clamp deficit "
                + String.format(Locale.US, "%.1f", cd) + "); the compensation follows the measured Leveler gain, not its setting");
    }
}
