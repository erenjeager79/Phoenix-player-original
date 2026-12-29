// SPDX-License-Identifier: Apache-2.0
import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor;
import in.roomstage.cinema.Binaural;
import in.roomstage.player.audio.PacingStats;
import in.roomstage.player.audio.RoomStageAudioProcessor;
import in.roomstage.player.dsp.RoomStageEngine;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * 0.5.0 acceptance: A8-1 self-test, A4-6 pacing, A2-7 card, the stored-reference bypass parity (prompt section
 * 2.4), allocation stability, and the frozen 0.13 chain.
 */
public final class V82Tests {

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
        Binaural.Dataset data = new Binaural.Dataset(new FileInputStream(asset));
        bypassParity(data);
        card(data);
        pacing();
        allocStable(data);
        selfTest(asset);
        frozen();
        System.out.println("V82Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }

    // ------------------------------------------------------------------ platform

    static float[] signal(int frames, int channels, long seed) {
        Random r = new Random(seed);
        float[] o = new float[frames * channels];
        for (int i = 0; i < o.length; i++) o[i] = (float) (0.3 * Math.sin(i * 0.0021) + r.nextGaussian() * 0.02);
        return o;
    }

    static ByteBuffer floats(float[] a) {
        ByteBuffer b = ByteBuffer.allocateDirect(a.length * 4).order(ByteOrder.nativeOrder());
        for (float v : a) b.putFloat(v);
        b.flip();
        return b;
    }

    static String hash(float[] a) throws Exception {
        ByteBuffer b = ByteBuffer.allocate(a.length * 4).order(ByteOrder.nativeOrder());
        for (float v : a) b.putFloat(v);
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] d = md.digest(b.array());
        StringBuilder s = new StringBuilder();
        for (byte x : d) s.append(String.format("%02x", x));
        return s.toString();
    }

    // ------------------------------------------------- prompt 2.4 bypass parity

    /** The 0.4.54 path is the engine alone. With every 0.5.0 stage off, the processor must reproduce it exactly. */
    static void bypassParity(Binaural.Dataset data) throws Exception {
        for (int ch : new int[]{2, 6}) {
            int blocks = 40, frames = 1024;
            float[] in = signal(blocks * frames, ch, 11 + ch);
            // reference: the frozen chain on its own, block by block, exactly as 0.4.54 drove it
            RoomStageEngine e1 = new RoomStageEngine(data, RoomStageEngine.Settings.defaults());
            e1.configure(ch);
            float[] tmp = new float[2 * (frames + RoomStageEngine.B)];
            float[] ref = new float[2 * (blocks * frames + 8 * RoomStageEngine.B)];
            int rn = 0;
            for (int b = 0; b < blocks; b++) {
                float[] src = java.util.Arrays.copyOfRange(in, b * frames * ch, (b + 1) * frames * ch);
                int w = e1.process(src, frames, tmp);
                System.arraycopy(tmp, 0, ref, rn, 2 * w);
                rn += 2 * w;
            }
            // the same audio through the real Media3 AudioProcessor with every new stage off
            RoomStageEngine e2 = new RoomStageEngine(data, RoomStageEngine.Settings.defaults());
            RoomStageAudioProcessor p = new RoomStageAudioProcessor(e2);
            p.foldEnabled = false;
            p.eveningEnabled = false;
            p.xtcEnabled = false;
            p.configure(new AudioProcessor.AudioFormat(SR, ch, C.ENCODING_PCM_FLOAT));
            p.flush(AudioProcessor.StreamMetadata.DEFAULT);
            float[] got = new float[ref.length * 2];
            int n = 0;
            for (int b = 0; b < blocks; b++) {
                float[] src = java.util.Arrays.copyOfRange(in, b * frames * ch, (b + 1) * frames * ch);
                p.queueInput(floats(src));
                ByteBuffer out;
                while ((out = p.getOutput()).hasRemaining()) {
                    int c = out.remaining() / 4;
                    if (n + c > got.length) got = java.util.Arrays.copyOf(got, n + c);
                    for (int k = 0; k < c; k++) got[n++] = out.getFloat();
                }
            }
            float[] reference = java.util.Arrays.copyOf(ref, rn);
            float[] actual = java.util.Arrays.copyOf(got, n);
            String h1 = hash(reference), h2 = hash(actual);
            boolean same = n == rn && h1.equals(h2);
            check(same, "bypass.parity." + ch + "ch",
                    "0.4.54 engine path vs processor with every 0.5.0 stage off: " + (same ? "bit-identical" : "DIFFERENT")
                            + " sha256 " + h1.substring(0, 16) + " / " + h2.substring(0, 16) + ", " + rn + " vs " + n + " samples");
        }
    }

    // ------------------------------------------------------------------ A2-7 card

    static void card(Binaural.Dataset data) throws Exception {
        RoomStageEngine e = new RoomStageEngine(data, RoomStageEngine.Settings.defaults());
        RoomStageAudioProcessor p = new RoomStageAudioProcessor(e);
        p.foldEnabled = true;
        p.xtcEnabled = true;
        p.configure(new AudioProcessor.AudioFormat(SR, 2, C.ENCODING_PCM_FLOAT));
        p.flush(AudioProcessor.StreamMetadata.DEFAULT);
        int block = 1024;
        for (int i = 0; i < 80; i++) p.queueInput(floats(signal(block, 2, i)));
        boolean loudness = p.loudnessLine.contains("LUFS") && p.loudnessLine.contains("true peak");
        boolean activity = p.activityLine.startsWith("Activity: ") && p.activityLine.contains("LFE");
        boolean pace = p.pacingLine.startsWith("Pacing: ");
        boolean xtc = p.xtcLine.contains("Speaker virtualisation");
        boolean fold = p.foldStatus.contains("Stereo fold");
        check(loudness && activity && pace && xtc && fold, "card.lines",
                "\"" + p.loudnessLine + "\" | \"" + p.activityLine + "\" | \"" + p.pacingLine + "\" | \"" + p.xtcLine + "\"");
        check(p.activityLine.contains("LFE 0%"), "card.lfe", "the folded bed's LFE really is empty: " + p.activityLine);
    }

    // ------------------------------------------------------------------ A4-6

    static void pacing() {
        PacingStats steady = new PacingStats();
        long expected = Math.round(1024 * 1e9 / SR);
        for (int i = 0; i < 400; i++) steady.onBlock(1024, expected + (i % 3) * 200_000L);
        check(steady.stable(), "pace.report.stable",
                "delivery within 1.5 ms of nominal -> " + steady.line() + " (p99 " + steady.p99Ms() + " ms)");

        PacingStats bad = new PacingStats();
        for (int i = 0; i < 400; i++) bad.onBlock(1024, expected + (i % 2 == 0 ? 0 : 45_000_000L));
        check(!bad.stable(), "pace.report.jittery",
                "half the blocks 45 ms late -> " + bad.line() + " (p99 " + bad.p99Ms() + " ms)");
    }

    // ------------------------------------------------------------------ resources

    static void allocStable(Binaural.Dataset data) throws Exception {
        System.out.println("INFO alloc.stable: warm-up");
        RoomStageEngine e = new RoomStageEngine(data, RoomStageEngine.Settings.defaults());
        RoomStageAudioProcessor p = new RoomStageAudioProcessor(e);
        p.foldEnabled = true;
        p.eveningEnabled = true;
        p.xtcEnabled = true;
        p.configure(new AudioProcessor.AudioFormat(SR, 2, C.ENCODING_PCM_FLOAT));
        p.flush(AudioProcessor.StreamMetadata.DEFAULT);
        float[] block = signal(1024, 2, 99);
        for (int i = 0; i < 300; i++) { p.queueInput(floats(block)); while (p.getOutput().hasRemaining()) { } }
        System.gc();
        try { Thread.sleep(200); } catch (InterruptedException ignored) { }
        long before = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();

        // ten minutes of stereo at 48 kHz through the fold, the meter, the evening gain, the XTC and the renderer
        int blocks = (int) Math.round(600.0 * SR / 1024);
        long t0 = System.nanoTime();
        for (int i = 0; i < blocks; i++) {
            p.queueInput(floats(block));
            while (p.getOutput().hasRemaining()) { }
        }
        double seconds = (System.nanoTime() - t0) / 1e9;
        System.gc();
        try { Thread.sleep(200); } catch (InterruptedException ignored) { }
        long after = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
        long growthKb = (after - before) / 1024;
        check(growthKb <= 4096, "alloc.stable",
                "10 min (" + blocks + " blocks, " + f(600.0) + " s of audio in " + f(seconds) + " s wall): heap after warm-up "
                        + growthKb + " kB growth (gate 4096 kB)");
        check(p.pacingLine.startsWith("Pacing: "), "alloc.pacing", "pacing survived the run: " + p.pacingLine);
    }

    // ------------------------------------------------------------------ A8-1

    static void selfTest(String asset) {
        List<String> lines = new ArrayList<>();
        int exit = -1;
        try {
            String java = System.getProperty("java.home") + "/bin/java";
            String cp = System.getProperty("java.class.path");
            ProcessBuilder pb = new ProcessBuilder(java, "-Dfile.encoding=UTF-8", "-Xmx700m", "-cp", cp, "SelfTest", asset);
            pb.redirectErrorStream(true);
            Process proc = pb.start();
            BufferedReader r = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8));
            String line;
            while ((line = r.readLine()) != null) lines.add(line);
            exit = proc.waitFor();
        } catch (Exception e) {
            lines.add("could not run: " + e);
        }
        int ok = 0, bad = 0;
        for (String l : lines) {
            if (l.startsWith("OK  ")) ok++;
            if (l.startsWith("FAIL")) bad++;
        }
        check(exit == 0 && ok >= 8 && bad == 0, "cert.selftest",
                "headless self-test exit " + exit + ", " + ok + " measurements in tolerance, " + bad + " out");
        for (String l : lines) if (l.startsWith("OK  ") || l.startsWith("FAIL")) System.out.println("  | " + l);
    }

    // ------------------------------------------------------------------ frozen

    static void frozen() throws Exception {
        File list = new File("UNCHANGED-FROM-0.13.sha256");
        if (!list.isFile()) { check(false, "frozen.013", "UNCHANGED-FROM-0.13.sha256 missing"); return; }
        int checked = 0, bad = 0;
        StringBuilder detail = new StringBuilder();
        for (String line : Files.readAllLines(list.toPath(), StandardCharsets.UTF_8)) {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] a = line.split("\\s+");
            if (a.length < 2) continue;
            File f = new File(a[1]);
            if (!f.isFile()) f = new File("app/src/main/" + a[1]);
            if (!f.isFile()) f = new File("app/src/main/java/" + a[1]);
            if (!f.isFile()) { bad++; detail.append(" missing:").append(a[1]); continue; }
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(Files.readAllBytes(f.toPath()));
            StringBuilder s = new StringBuilder();
            for (byte b : d) s.append(String.format("%02x", b));
            checked++;
            if (!s.toString().equals(a[0])) { bad++; detail.append(" changed:").append(a[1]); }
        }
        check(bad == 0 && checked >= 5, "frozen.013", checked + " frozen files verified byte-identical to 0.13" + detail);
    }
}
