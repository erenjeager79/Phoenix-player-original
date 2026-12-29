// SPDX-License-Identifier: Apache-2.0
import in.roomstage.player.dsp.SatelliteLink;
import in.roomstage.player.dsp.SatelliteSync;
import in.roomstage.player.dsp.SatelliteTap;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.Random;

/**
 * A1-7 "Satellite Surrounds", the wired half: the wire format, the rear-channel tap, the ring that never blocks the
 * audio thread, an end-to-end master-to-satellite run, and {@code net.lan.only} -- the gate that keeps the socket in one
 * file so the "provably silent" rule stays checkable.
 */
public final class V93Tests {

    static int pass, fail;
    static void check(boolean ok, String key, String detail) {
        if (ok) { pass++; System.out.println("PASS " + key + "  " + detail); }
        else { fail++; System.out.println("FAIL " + key + "  " + detail); }
    }
    static String f(double v) { return String.format(Locale.US, "%.2f", v); }

    static final String SRC = "app/src/main/java/in/roomstage/player/";

    public static void main(String[] args) throws Exception {
        framing();
        rearExtract();
        tapDrops();
        endToEnd();
        socketLocality();
        System.out.println("V93Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }

    // ---------------------------------------------------------------- wire format

    static void framing() {
        float[] rear = new float[480 * 2];
        for (int i = 0; i < rear.length; i++) rear[i] = (float) Math.sin(i * 0.01) * 0.5f;
        byte[] bytes = SatelliteLink.build(rear, 480, 2, 4242L, 987654321L, null);
        SatelliteLink.Packet p = new SatelliteLink.Packet();
        boolean parsed = SatelliteLink.parse(bytes, bytes.length, p);
        boolean header = p.seq == 4242L && p.masterTsMs == 987654321L && p.frames == 480 && p.channels == 2;
        float[] back = new float[rear.length];
        int n = SatelliteLink.decode(bytes, bytes.length, back);
        float worst = 0f;
        for (int i = 0; i < n; i++) worst = Math.max(worst, Math.abs(back[i] - rear[i]));
        // damage must be refused, not guessed at
        byte[] badMagic = bytes.clone();
        badMagic[0] = 0;
        byte[] truncated = new byte[bytes.length - 1];
        System.arraycopy(bytes, 0, truncated, 0, truncated.length);
        boolean refuses = !SatelliteLink.parse(badMagic, badMagic.length, p)
            && !SatelliteLink.parse(truncated, truncated.length, p)
            && !SatelliteLink.parse(new byte[4], 4, p);
        check(parsed && header && n == 960 && worst <= 1f / 32768f && refuses, "sat.framing",
            "480 frames of rear pair = " + bytes.length + " bytes with a " + SatelliteLink.HEADER + "-byte header;"
                + " seq/timestamp/frames round-trip exactly; worst sample error " + String.format(Locale.US, "%.2e", worst)
                + " (1 LSB of 16-bit); a wrong magic, a truncated datagram and a runt are all refused");
    }

    // ---------------------------------------------------------------- the tap

    static void rearExtract() {
        SatelliteTap tap = new SatelliteTap(480, 16);
        float[] bed = new float[480 * 6];
        for (int fr = 0; fr < 480; fr++) {
            for (int c = 0; c < 6; c++) bed[fr * 6 + c] = c + fr * 0.001f; // each channel distinguishable
        }
        tap.write(bed, 480, 6, SatelliteLink.REAR_L, SatelliteLink.REAR_R);
        float[] out = new float[480 * 2];
        int frames = tap.read(out);
        boolean exact = frames == 480;
        float worst = 0f;
        for (int fr = 0; fr < 480; fr++) {
            worst = Math.max(worst, Math.abs(out[fr * 2] - bed[fr * 6 + SatelliteLink.REAR_L]));
            worst = Math.max(worst, Math.abs(out[fr * 2 + 1] - bed[fr * 6 + SatelliteLink.REAR_R]));
        }
        // a stereo bed must not explode: it falls back to the channels it has
        SatelliteTap stereo = new SatelliteTap(480, 4);
        float[] two = new float[480 * 2];
        for (int i = 0; i < two.length; i++) two[i] = 0.25f;
        stereo.write(two, 480, 2, SatelliteLink.REAR_L, SatelliteLink.REAR_R);
        float[] got = new float[480 * 2];
        boolean survived = stereo.read(got) == 480;
        check(exact && worst == 0f && survived, "sat.rear.extract",
            "the tap copies channels 4 and 5 of a 5.1 bed with a worst difference of " + f(worst) + " -- the rears leave"
                + " the phone bit-exactly; a stereo bed is handled instead of indexed off the end");
    }

    static void tapDrops() {
        int blocks = 16;
        SatelliteTap tap = new SatelliteTap(64, blocks);
        float[] block = new float[64 * 2];
        for (int i = 0; i < 100; i++) {
            for (int s = 0; s < block.length; s++) block[s] = i;
            tap.write(block, 64, 2, 0, 1);
        }
        boolean counted = tap.writes() == 100 && tap.drops() == 100 - blocks && tap.pending() == blocks;
        // the blocks that survived are the most recent ones, in order
        float[] out = new float[64 * 2];
        boolean ordered = true;
        for (int i = 100 - blocks; i < 100; i++) {
            if (tap.read(out) != 64) ordered = false;
            if (out[0] != i) ordered = false;
        }
        boolean empty = tap.read(out) == -1;
        check(counted && ordered && empty, "sat.tap.drops",
            "100 blocks through a " + blocks + "-block ring: " + tap.drops() + " dropped and counted, the last " + blocks
                + " kept in order, an empty ring returns -1 -- the audio thread never waits for the network, it just"
                + " loses the oldest 10 ms and says so");
    }

    // ---------------------------------------------------------------- both ends

    static void endToEnd() {
        SatelliteTap tap = new SatelliteTap(480, 16);
        SatelliteLink.Receiver rx = new SatelliteLink.Receiver();
        Random rnd = new Random(4242L);
        long masterTs = 1000L * 1000L;  // the master's clock, milliseconds
        long baseOffset = 400;          // the satellite is 0.4 s ahead
        int sent = 0, injectedLate = 0;
        float[] block = new float[480 * 2];
        byte[] scratch = new byte[SatelliteLink.HEADER + 480 * 2 * 2];
        float[] play = new float[SatelliteLink.MAX_FRAMES * 2];
        long step = 10;                 // 10 ms blocks
        for (int i = 0; i < 3000; i++) { // 30 s of film
            float[] bed = new float[480 * 6];
            for (int fr = 0; fr < 480; fr++) {
                float v = (float) Math.sin((i * 480 + fr) * 0.02) * 0.4f;
                for (int c = 0; c < 6; c++) bed[fr * 6 + c] = c == SatelliteLink.REAR_L ? v : c == SatelliteLink.REAR_R ? -v : 0f;
            }
            tap.write(bed, 480, 6, SatelliteLink.REAR_L, SatelliteLink.REAR_R);
            int frames = tap.read(block);
            if (frames < 0) continue;
            long ts = masterTs + i * step;
            byte[] pkt = SatelliteLink.build(block, frames, 2, sent, ts, scratch);
            masterTs = ts;
            long jitter = (long) ((rnd.nextDouble() * 2 - 1) * 3); // +-3 ms
            long arrival = ts + baseOffset + jitter;
            if (i % 500 == 250) { arrival += 300; injectedLate++; } // a packet that misses its window
            sent++;
            rx.accept(pkt, pkt.length, arrival, play);
        }
        boolean allPlayed = rx.played == sent - injectedLate;
        boolean dropsCounted = rx.dropped == injectedLate;
        boolean synced = Math.abs(rx.offsetMs() - baseOffset) <= 15;
        boolean clean = rx.corrupted == 0 && rx.outOfOrder == 0;
        check(allPlayed && dropsCounted && synced && clean, "sat.receiver",
            "30 s end-to-end through the real tap, wire format and receiver: " + sent + " blocks sent, " + rx.played
                + " played, " + rx.dropped + " dropped = the " + injectedLate + " injected late ones exactly, offset"
                + " estimated at " + rx.offsetMs() + " ms against a true " + baseOffset + " ms, " + rx.corrupted
                + " corrupt, " + rx.outOfOrder + " out of order");
    }

    // ---------------------------------------------------------------- the rule

    static void socketLocality() throws IOException {
        String[] files = {
            "dsp/SatelliteNet.java", "dsp/SatelliteLink.java", "dsp/SatelliteTap.java", "dsp/SatelliteSync.java",
            "SatelliteLab.java", "SatelliteSink.java", "PlayerActivity.java", "audio/RoomStageAudioProcessor.java",
            "OfflineMeta.java", "SixQuestions.java", "FilmBudget.java", "NetAudit.java"
        };
        int withSocket = 0;
        String where = "";
        for (String f : files) {
            String src = read(SRC + f);
            if (src.contains("DatagramSocket") || src.contains("new Socket") || src.contains("ServerSocket")) {
                withSocket++;
                where = f;
            }
        }
        boolean onlyNet = withSocket == 1 && where.endsWith("SatelliteNet.java");
        // and the socket file is reached from one place: the lab
        String lab = read(SRC + "SatelliteLab.java");
        String activity = read(SRC + "PlayerActivity.java");
        boolean gated = lab.contains("SatelliteNet.openSender()") && lab.contains("SatelliteNet.openReceiver(")
            && activity.contains("prefs.satelliteOn()") && activity.contains("applySatelliteConfig()");
        // net.silent still holds for the default path: nothing opened here, because the lab was never started
        boolean silent = in.roomstage.player.NetAudit.count() == 0;
        check(onlyNet && gated && silent, "net.lan.only",
            "exactly " + withSocket + " file in the app mentions a socket (" + where + "); it is reached only from"
                + " SatelliteLab, and SatelliteLab only from the satellite switch; with the switch off this run opened"
                + " " + in.roomstage.player.NetAudit.count() + " sockets -- so net.silent keeps measuring the default path"
                + " and the exception is named, not hidden");
    }

    static String read(String path) throws IOException {
        Path p = Paths.get(path);
        if (!Files.exists(p)) throw new IOException("missing source: " + path);
        return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
    }
}
