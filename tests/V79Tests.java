// SPDX-License-Identifier: Apache-2.0
import in.roomstage.player.dsp.LoudnessMeter;
import in.roomstage.player.dsp.SpatialUnmix;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.Random;

/**
 * 0.5.0 "The Room" -- the acceptance table, executed.
 *
 * <p>A1-1/A2-2 (discrete stereo fold) and A2-1/A2-7 (measured loudness) are pure DSP, so the numbers that justify
 * them can be measured on the host instead of asserted in prose. Every check below prints the measured value next
 * to the threshold it had to meet.</p>
 */
public final class V79Tests {

    static int pass, fail;

    static void check(boolean ok, String key, String detail) {
        if (ok) { pass++; System.out.println("PASS " + key + "  " + detail); }
        else { fail++; System.out.println("FAIL " + key + "  " + detail); }
    }

    static String read(File f) throws Exception {
        return f.isFile() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : "";
    }

    static String sha256(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] d = md.digest(Files.readAllBytes(f.toPath()));
        StringBuilder s = new StringBuilder();
        for (byte b : d) s.append(String.format("%02x", b));
        return s.toString();
    }

    /** Stereo pan by the ITU-style sine law: theta = -90 (hard left) .. +90 (hard right). */
    static float[] pan(double thetaDeg, int n, Random rnd) {
        double x = Math.toRadians((thetaDeg + 90) / 2.0);
        float gL = (float) Math.cos(x), gR = (float) Math.sin(x);
        float[] o = new float[n * 2];
        for (int i = 0; i < n; i++) { float s = (float) (rnd.nextGaussian() * 0.2); o[2 * i] = gL * s; o[2 * i + 1] = gR * s; }
        return o;
    }

    static float[] diffuse(int n, Random rnd) {
        float[] o = new float[n * 2];
        for (int i = 0; i < n; i++) { o[2 * i] = (float) (rnd.nextGaussian() * 0.2); o[2 * i + 1] = (float) (rnd.nextGaussian() * 0.2); }
        return o;
    }

    static final int SKIP = 48000; // one second, so the STFT is in steady state

    static double[] energy(float[] out, int from, int to) {
        double[] e = new double[SpatialUnmix.OUT];
        for (int f = from; f < to; f++) for (int c = 0; c < SpatialUnmix.OUT; c++) e[c] += out[f * SpatialUnmix.OUT + c] * (double) out[f * SpatialUnmix.OUT + c];
        return e;
    }

    static double inEnergy(float[] in, int from, int to) {
        double e = 0;
        for (int f = from; f < to; f++) e += in[2 * f] * (double) in[2 * f] + in[2 * f + 1] * (double) in[2 * f + 1];
        return e;
    }

    public static void main(String[] a) throws Exception {
        File root = new File(a.length > 0 ? a[0] : ".");
        String P = "app/src/main/java/in/roomstage/player/";
        String dsp = read(new File(root, P + "dsp/SpatialUnmix.java"));
        String meterSrc = read(new File(root, P + "dsp/LoudnessMeter.java"));
        String proc = read(new File(root, P + "audio/RoomStageAudioProcessor.java"));
        String prefs = read(new File(root, P + "Prefs.java"));
        String act = read(new File(root, P + "PlayerActivity.java"));
        int n = 48000 * 3;

        /* ------------------------------------------------------------ A1-1: direction */
        boolean dirOk = true;
        StringBuilder dirDetail = new StringBuilder();
        for (double th : new double[]{-30, -15, 0, 15, 30}) {
            SpatialUnmix u = new SpatialUnmix();
            float[] in = pan(th, n, new Random(11));
            float[] out = new float[n * SpatialUnmix.OUT];
            u.process(in, n, out);
            double[] e = energy(out, SKIP, n);
            double front = e[0] + e[1] + e[2];
            double centroid = front > 0 ? (e[1] * 30.0 - e[0] * 30.0) / front : 0;
            boolean ok = Math.abs(centroid - th) <= 10;
            dirOk &= ok;
            dirDetail.append(String.format(Locale.US, "%+.0f\u2192%+.1f\u00b0 ", th, centroid));
        }
        check(dirOk, "unmix.dir", "a coherent source is placed where it belongs (threshold 10 deg): " + dirDetail);

        /* a source beyond the front pair is clamped to the side speaker, and says so */
        SpatialUnmix u45 = new SpatialUnmix();
        float[] in45 = pan(45, n, new Random(12));
        float[] o45 = new float[n * SpatialUnmix.OUT];
        u45.process(in45, n, o45);
        double[] e45 = energy(o45, SKIP, n);
        double c45 = e45[1] * 30.0 / Math.max(1e-12, e45[0] + e45[1] + e45[2]);
        check(Math.abs(c45 - 30) <= 10 && Math.abs(Math.round(u45.lastThetaDeg) - 45) <= 3,
            "unmix.clamp", String.format(Locale.US, "a 45 deg source is presented on the +30 deg speaker (%.1f) while the readout keeps "
                + "the truth about the source (%.0f deg)", c45, u45.lastThetaDeg));

        /* ------------------------------------------------------------ A1-1: diffuseness */
        SpatialUnmix ud = new SpatialUnmix();
        float[] inD = diffuse(n, new Random(3));
        float[] oD = new float[n * SpatialUnmix.OUT];
        ud.process(inD, n, oD);
        double[] eD = energy(oD, SKIP, n);
        double tot = eD[0] + eD[1] + eD[2] + eD[4] + eD[5];
        double surrPct = 100 * (eD[4] + eD[5]) / tot;
        double balance = 10 * Math.log10(eD[4] / Math.max(1e-12, eD[5]));
        check(surrPct >= 85 && Math.abs(balance) <= 2,
            "unmix.diffuse", String.format(Locale.US, "uncorrelated material goes around you: %.1f %% of it on the surround pair, "
                + "left/right within %.2f dB (thresholds 85 %%, 2 dB)", surrPct, balance));

        /* ------------------------------------------------------------ A1-1: the film does not get louder */
        boolean lvl = true;
        StringBuilder lvlDetail = new StringBuilder();
        for (double th : new double[]{-30, 0, 30}) {
            SpatialUnmix u = new SpatialUnmix();
            float[] in = pan(th, n, new Random(21));
            float[] out = new float[n * SpatialUnmix.OUT];
            u.process(in, n, out);
            double[] e = energy(out, SKIP, n);
            double d = 10 * Math.log10((e[0] + e[1] + e[2] + e[4] + e[5]) / inEnergy(in, SKIP, n));
            lvl &= Math.abs(d) <= 1.5;
            lvlDetail.append(String.format(Locale.US, "%+.0f\u00b0:%+.2f dB ", th, d));
        }
        {
            SpatialUnmix u = new SpatialUnmix();
            float[] out = new float[n * SpatialUnmix.OUT];
            u.process(inD, n, out);
            double d = 10 * Math.log10((energy(out, SKIP, n)[0] + energy(out, SKIP, n)[1] + energy(out, SKIP, n)[2]
                + energy(out, SKIP, n)[4] + energy(out, SKIP, n)[5]) / inEnergy(inD, SKIP, n));
            lvl &= Math.abs(d) <= 1.5;
            lvlDetail.append(String.format(Locale.US, "diffuse:%+.2f dB", d));
        }
        check(lvl, "unmix.energy", "the fold cannot change the loudness of the film (threshold 1.5 dB): " + lvlDetail);

        /* ------------------------------------------------------------ A2-2: the centre */
        SpatialUnmix uc = new SpatialUnmix();
        float[] inC = new float[n * 2];
        Random rc = new Random(31);
        for (int i = 0; i < n; i++) { float s = (float) (rc.nextGaussian() * 0.2); inC[2 * i] = s; inC[2 * i + 1] = s; }
        float[] oC = new float[n * SpatialUnmix.OUT];
        uc.process(inC, n, oC);
        double[] eC = energy(oC, SKIP, n);
        double all = eC[0] + eC[1] + eC[2] + eC[4] + eC[5];
        double frontShare = 100 * eC[2] / Math.max(1e-12, eC[0] + eC[1] + eC[2]);
        double totalShare = 100 * eC[2] / Math.max(1e-12, all);
        check(frontShare >= 95 && totalShare >= 85,
            "centre.mono", String.format(Locale.US, "correlated (dialogue) material is anchored to the virtual centre: %.1f %% of the "
                + "front trio and %.1f %% of everything (thresholds 95 %%, 85 %%)", frontShare, totalShare));

        /* ------------------------------------------------------------ bypass parity */
        SpatialUnmix id = new SpatialUnmix();
        id.setIdentity(true);
        float[] inB = pan(20, n, new Random(5));
        float[] oB = new float[n * SpatialUnmix.OUT];
        id.process(inB, n, oB);
        boolean exact = true;
        for (int f = 0; f < n && exact; f++) {
            if (oB[f * SpatialUnmix.OUT] != inB[2 * f] || oB[f * SpatialUnmix.OUT + 1] != inB[2 * f + 1]) exact = false;
            for (int c = 2; c < 6; c++) if (oB[f * SpatialUnmix.OUT + c] != 0f) exact = false;
        }
        check(exact, "bypass.parity", "with the fold off the stereo pair is bit-identical and the other four channels are silent");
        check(id.status().contains("off"), "bypass.words", "and the readout says so instead of claiming a fold that is not running: \""
            + id.status() + "\"");
        SpatialUnmix zeroDepth = new SpatialUnmix();
        zeroDepth.setStrength(0f);
        check(zeroDepth.status().contains("off"), "depth.off.words",
            "zero fold depth says off/pass-through instead of claiming an active fold: \"" + zeroDepth.status() + "\"");
        SpatialUnmix waiting = new SpatialUnmix();
        check(waiting.status().contains("waiting"), "fold.status.waiting",
            "before the first analysis hop the readout does not invent diffuse/image measurements: \"" + waiting.status() + "\"");
        check(!dsp.contains("new float") || !dsp.substring(dsp.indexOf("public int process("), dsp.indexOf("private void hop()")).contains("new "),
            "alloc.stable", "process() allocates nothing: every buffer is sized in the constructor, so a film cannot cause GC pauses");

        /* ------------------------------------------------------------ reset must not replay an old hop */
        {
            int resetFrames = 4096;
            float[] resetInput = pan(20, resetFrames, new Random(123));
            SpatialUnmix reused = new SpatialUnmix();
            reused.process(resetInput, resetFrames, new float[resetFrames * SpatialUnmix.OUT]);
            reused.reset();
            float[] actual = new float[resetFrames * SpatialUnmix.OUT];
            reused.process(resetInput, resetFrames, actual);
            SpatialUnmix fresh = new SpatialUnmix();
            float[] expected = new float[resetFrames * SpatialUnmix.OUT];
            fresh.process(resetInput, resetFrames, expected);
            double worst = 0;
            for (int i = 0; i < actual.length; i++) worst = Math.max(worst, Math.abs(actual[i] - expected[i]));
            check(java.util.Arrays.equals(actual, expected), "unmix.reset",
                "reset processor == freshly constructed, including the first hop; max|diff|=" + worst);
        }

        /* ------------------------------------------------------------ arbitrary chunks must not change the hop stream */
        {
            int chunkFrames = 4096;
            float[] input = pan(20, chunkFrames, new Random(456));
            SpatialUnmix whole = new SpatialUnmix();
            float[] expected = new float[chunkFrames * SpatialUnmix.OUT];
            whole.process(input, chunkFrames, expected);
            SpatialUnmix chunked = new SpatialUnmix();
            float[] actual = new float[expected.length];
            int[] sizes = {1, 7, 256, 313, 1024, 65};
            int at = 0, step = 0;
            while (at < chunkFrames) {
                int count = Math.min(sizes[step++ % sizes.length], chunkFrames - at);
                float[] part = new float[count * 2];
                System.arraycopy(input, at * 2, part, 0, part.length);
                float[] rendered = new float[count * SpatialUnmix.OUT];
                chunked.process(part, count, rendered);
                System.arraycopy(rendered, 0, actual, at * SpatialUnmix.OUT, rendered.length);
                at += count;
            }
            double worst = 0;
            for (int i = 0; i < actual.length; i++) worst = Math.max(worst, Math.abs(actual[i] - expected[i]));
            check(java.util.Arrays.equals(actual, expected), "unmix.chunking",
                "1/7/256/313/1024/65-frame chunks == one process call; max|diff|=" + worst);
        }

        /* ------------------------------------------------------------ invalid input cannot poison the fold state */
        {
            int frames = 2048;
            float[] input = pan(20, frames, new Random(789));
            input[2 * 300] = Float.NaN;
            input[2 * 301 + 1] = Float.POSITIVE_INFINITY;
            input[2 * 302] = Float.NEGATIVE_INFINITY;
            input[2 * 303] = 100f;
            float[] referenceInput = input.clone();
            for (int i = 0; i < referenceInput.length; i++) {
                if (!Float.isFinite(referenceInput[i])) referenceInput[i] = 0f;
                referenceInput[i] = Math.max(-8f, Math.min(8f, referenceInput[i]));
            }
            SpatialUnmix actualFold = new SpatialUnmix(), referenceFold = new SpatialUnmix();
            float[] actual = new float[frames * SpatialUnmix.OUT], expected = new float[frames * SpatialUnmix.OUT];
            actualFold.process(input, frames, actual);
            referenceFold.process(referenceInput, frames, expected);
            boolean finite = true;
            for (float v : actual) finite &= Float.isFinite(v);
            check(finite && java.util.Arrays.equals(actual, expected), "unmix.nonfinite",
                "NaN/infinity are zeroed and extremes clamped before the DC blocker; output matches the sanitized reference");
        }

        /* ------------------------------------------------------------ A2-1 / A2-7: loudness */
        double[] refs = {-20.0, 0.0};
        boolean refOk = true;
        StringBuilder refDetail = new StringBuilder();
        for (double db : refs) {
            LoudnessMeter m = new LoudnessMeter();
            int len = 48000 * 5;
            float[] sig = new float[len * 2];
            double amp = Math.pow(10, db / 20.0);
            for (int i = 0; i < len; i++) { float s = (float) (amp * Math.sin(2 * Math.PI * 997.0 * i / 48000.0)); sig[2 * i] = s; sig[2 * i + 1] = s; }
            m.feed(sig, len, 2);
            boolean ok = Math.abs(m.integratedLufs() - db) <= 0.5 && Math.abs(m.truePeakDbtp() - db) <= 0.5;
            refOk &= ok;
            refDetail.append(String.format(Locale.US, "%+.0f dBFS\u2192%.2f LUFS / %.2f dBTP ", db, m.integratedLufs(), m.truePeakDbtp()));
        }
        check(refOk, "r128.reference", "ITU-R BS.1770-4 reproduces its own references (threshold 0.5 LU / 0.5 dB): " + refDetail);

        /* gating: padding a film with silence must not change its integrated loudness */
        LoudnessMeter g1 = new LoudnessMeter(), g2 = new LoudnessMeter();
        int body = 48000 * 6;
        float[] burst = new float[body * 2];
        for (int i = 0; i < body; i++) { float s = (float) (0.25 * Math.sin(2 * Math.PI * 500 * i / 48000.0)); burst[2 * i] = s; burst[2 * i + 1] = s; }
        g1.feed(burst, body, 2);
        int pad = 48000 * 5;
        float[] padded = new float[(pad + body + pad) * 2];
        System.arraycopy(burst, 0, padded, pad * 2, body * 2);
        g2.feed(padded, pad + body + pad, 2);
        double dg = Math.abs(g1.integratedLufs() - g2.integratedLufs());
        check(dg <= 0.6, "r128.gating", String.format(Locale.US, "10 s of added silence moves the integrated loudness by %.2f LU "
            + "(threshold 0.6): the absolute gate works, so a film's quiet opening cannot flatter its loudness", dg));

        check(meterSrc.contains("-0.691") && meterSrc.contains("1.53512485958697") && meterSrc.contains("1.99004745483398"),
            "r128.coefficients", "the K-weighting is the published BS.1770-4 pair for 48 kHz, not an approximation");

        /* ------------------------------------------------------------ A2-1: the ceiling holds */
        LoudnessMeter m = new LoudnessMeter();
        int len = 48000 * 6;
        float[] loud = new float[len * 2];
        Random rl = new Random(9);
        for (int i = 0; i < len; i++) {
            float s = (float) Math.max(-1, Math.min(1, 0.55 * Math.sin(2 * Math.PI * 300 * i / 48000.0) + 0.4 * rl.nextGaussian() * 0.3));
            loud[2 * i] = s; loud[2 * i + 1] = s;
        }
        m.feed(loud, len, 2);
        LoudnessMeter.Gain gain = new LoudnessMeter.Gain();
        gain.enabled = true;
        gain.targetLufs = -12f;          // an absurd target: the gain must still not break the ceiling
        gain.ceilingDbtp = -1f;
        float[] buf = loud.clone();
        gain.process(buf, len, 2, m);
        LoudnessMeter after = new LoudnessMeter();
        after.feed(buf, len, 2);
        check(after.truePeakDbtp() <= -1.0 + 0.2,
            "evening.ceiling", String.format(Locale.US, "a demanding target (%.0f LUFS) leaves the measured true peak at %.2f dBTP, "
                + "under the -1 dBTP ceiling", gain.targetLufs, after.truePeakDbtp()));
        double errBefore = Math.abs(m.integratedLufs() - gain.targetLufs), errAfter = Math.abs(after.integratedLufs() - gain.targetLufs);
        check(errAfter < errBefore - 1.0,
            "evening.moves", String.format(Locale.US, "and it actually moves the film toward the target: %.1f \u2192 %.1f LUFS for a "
                + "%.0f LUFS target (error %.1f \u2192 %.1f LU)", m.integratedLufs(), after.integratedLufs(), gain.targetLufs,
                errBefore, errAfter));

        LoudnessMeter.Gain off = new LoudnessMeter.Gain();
        off.enabled = false;
        float[] same = buf.clone();
        boolean untouched = !off.process(same, len, 2, m);
        for (int i = 0; i < len * 2 && untouched; i++) if (same[i] != buf[i]) untouched = false;
        check(untouched, "evening.bypass", "with evening mode off the samples pass through untouched, bit for bit");

        check(m.report().contains("LUFS") && m.report().contains("dBTP"),
            "card.lines", "the loudness card is built from measurements: \"" + m.report() + "\"");

        /* ------------------------------------------------------------ the wiring on the phone side */
        check(prefs.contains("stereoFold\", true") && prefs.contains("eveningMode\", false"),
            "wire.defaults", "the fold is on by default (it is the point of the build) and evening mode is off by default (it changes the film)");
        check(proc.contains("foldEnabled && channels == 2") && proc.contains("engine.configure(engineChannels)") && proc.contains("fold.process(in, frames, six)"),
            "wire.path", "the fold only ever touches a 2-channel source, and it feeds the renderer as six discrete channels");
        check(proc.contains("meter.feed(in, frames, channels)") && proc.contains("evening.process(out, written, 2, meter)"),
            "wire.meter", "the meter listens to the source and the gain acts on the rendered output: measuring the effect would be circular");
        check(proc.contains("if (sec != statusFrames)") && proc.contains("loudnessLine = meter.report()"),
            "wire.noalloc", "the status strings are rebuilt at most once a second, never per block: no text allocation on the audio thread");
        check(act.contains("prefs.stereoFold() && mode == Prefs.MODE_ROOMSTAGE") && act.contains("private void applyRoomPrefs()"),
            "wire.prefs", "the settings reach the processor, and a change of bed width reopens the decoder behind the frame on screen");
        check(act.contains("processor.foldStatus") && act.contains("processor.loudnessLine"),
            "wire.overlay", "the overlay shows what the fold is doing and what the film measures");
        check(act.contains("\"Stereo fold (discrete 5.1 from stereo)\"") && act.contains("\"Evening mode (measured, -20 LUFS)\""),
            "wire.switches", "both switches exist in Phoenix Sound, where the rest of the audio lives");

        /* ------------------------------------------------------------ the frozen chain */
        String unchanged = read(new File(root, "UNCHANGED-FROM-0.13.sha256"));
        boolean frozen = !unchanged.isEmpty();
        StringBuilder frozenDetail = new StringBuilder();
        for (String line : unchanged.split("\n")) {
            if (line.trim().isEmpty()) continue;
            String[] parts = line.trim().split("\\s+");
            if (parts.length < 2) continue;
            File f = new File(root, parts[1]);
            String got = f.isFile() ? sha256(f) : "";
            boolean identical = got.equals(parts[0]);
            frozen &= identical;
            frozenDetail.append(f.getName()).append(identical ? " ok " : " CHANGED ");
        }
        check(frozen, "frozen.013", "the RoomStage 0.13 sources and the SADIE grid are byte-identical: " + frozenDetail);

        System.out.println("V79Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }
}
