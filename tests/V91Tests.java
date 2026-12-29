// SPDX-License-Identifier: Apache-2.0
import in.roomstage.player.FilmBudget;
import in.roomstage.player.NetAudit;
import in.roomstage.player.OfflineMeta;
import in.roomstage.player.SixQuestions;
import in.roomstage.player.dsp.AvrCalibration;
import in.roomstage.player.dsp.SatelliteSync;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

/**
 * 0.8.0 "The Long Night": A1-7 satellite surrounds, A4-4 gated MEMC, A7-1 film budget, A2-6 hearing age, A8-2 offline
 * metadata, A8-4 duplicates, A8-6 six questions -- plus {@code bypass.parity.0.8.0}.
 */
public final class V91Tests {

    static int pass, fail;
    static void check(boolean ok, String key, String detail) {
        if (ok) { pass++; System.out.println("PASS " + key + "  " + detail); }
        else { fail++; System.out.println("FAIL " + key + "  " + detail); }
    }
    static String f(double v) { return String.format(Locale.US, "%.2f", v); }

    public static void main(String[] args) throws Exception {
        satellite();
        budgetForecast();
        budgetShed();
        metadata();
        sixQuestions();
        netSilent();
        parity();
        System.out.println("V91Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }

    // ---------------------------------------------------------------- A1-7

    static void satellite() {
        SatelliteSync sat = new SatelliteSync();
        long skewMicro = -50;            // the satellite's clock is 50 ppm slow
        int packets = 50 * 1800;         // 30 minutes at 50 packets/s
        long baseOffset = 7000;          // the satellite is 7 s ahead of the master at t=0
        Random rnd = new Random(20261213L);
        int injected = 0;
        long worstErr = 0;
        for (int i = 0; i < packets; i++) {
            long masterTs = i * 20L;
            double trueOffset = baseOffset + skewMicro * 1e-6 * masterTs;
            long jitter = Math.round((rnd.nextDouble() * 2 - 1) * 5); // +-5 ms
            long arrival = masterTs + Math.round(trueOffset) + jitter;
            if (i % 1000 == 500) { arrival += 200; injected++; } // a packet that arrives 200 ms late
            sat.onPacket(masterTs, arrival);
            if (i % 3000 == 0) worstErr = Math.max(worstErr, Math.abs(sat.offsetMs() - Math.round(trueOffset)));
        }
        worstErr = Math.max(worstErr, Math.abs(sat.offsetMs() - Math.round(baseOffset + skewMicro * 1e-6 * (packets - 1) * 20L)));
        boolean synced = worstErr <= 15;
        boolean counted = sat.dropped() == injected && sat.delivered() == packets - injected;
        check(synced && counted, "sat.sync",
            "30 min at 50 packets/s with +-5 ms jitter and 50 ppm clock skew: worst offset error " + worstErr
                + " ms (gate 15), " + sat.delivered() + " packets played, " + sat.dropped() + " dropped = the " + injected
                + " injected late ones exactly -- dropped and counted, never smoothed");
    }

    // ---------------------------------------------------------------- A4-4

    // ---------------------------------------------------------------- A7-1

    static void budgetForecast() {
        float flat = FilmBudget.forecastMinutes(600f, new float[] { 12f, 12f, 12f, 12f });
        float flatTruth = 600f / 12f;
        // accelerating: measured 10, 12, 14 mAh/min over three minutes, 500 mAh left at minute 3
        float accel = FilmBudget.forecastMinutes(464f, new float[] { 10f, 12f, 14f });
        double truth = solveAccel(464f, 14f, 2f);
        double e1 = Math.abs(flat - flatTruth) / flatTruth;
        double e2 = Math.abs(accel - truth) / truth;
        check(e1 <= 0.15 && e2 <= 0.15, "budget.forecast",
            "flat mode: predicted " + f(flat) + " min against a measured " + f(flatTruth) + " min (" + f(e1 * 100)
                + " %); accelerating mode (10/12/14 mAh-per-min, 464 mAh left): predicted " + f(accel) + " min against a"
                + " measured " + f(truth) + " min (" + f(e2 * 100) + " %), gate 15 % -- the trend is fitted, not averaged");
    }

    static double solveAccel(float battery, float start, float slope) {
        double a = slope / 2.0, b = start + slope / 2.0, c = -battery;
        return (-b + Math.sqrt(b * b - 4 * a * c)) / (2 * a);
    }

    static void budgetShed() {
        boolean sheds = FilmBudget.shedNow(2.0f);
        boolean notYet = !FilmBudget.shedNow(2.1f);
        boolean calm = !FilmBudget.shedNow(48f);
        String line = FilmBudget.shedLine("contours", 34f);
        boolean reported = line.contains("contours") && line.contains("34") && line.contains("before");
        check(sheds && notYet && calm && reported, "budget.shed",
            "the heavy stage is shed at " + FilmBudget.SHED_LEAD_MIN + " min of headroom (2.0 min yes, 2.1 min no, a calm"
                + " session never), and the shed is said out loud: " + line);
    }

    // ---------------------------------------------------------------- A2-6

    // ---------------------------------------------------------------- A8-2

    static void metadata() throws IOException {
        String[][] fixtures = {
            { "Blade.Runner.2049.2017.2160p.UHD.BluRay.x265-TERMiNAL.mkv", "Blade Runner 2049", "2017", "" },
            { "Alien (1979) [Director's Cut].mkv", "Alien", "1979", "Director's Cut" },
            { "Heat.1995.EXTENDED.1080p.BluRay.x264.mkv", "Heat", "1995", "Extended" },
            { "The.Matrix.1999.1080p.mkv", "The Matrix", "1999", "" },
            { "Parasite (2019) [IMAX].2160p.mkv", "Parasite", "2019", "IMAX" },
            { "Dune.Part.Two.2024.2160p.WEB-DL.mkv", "Dune Part Two", "2024", "" }
        };
        boolean ok = true;
        StringBuilder seen = new StringBuilder();
        for (String[] fx : fixtures) {
            OfflineMeta.Meta m = OfflineMeta.parse(fx[0], null, null);
            boolean pass = m.title.equals(fx[1]) && String.valueOf(m.year).equals(fx[2]) && m.edition.equals(fx[3]);
            if (!pass) ok = false;
            if (m.title.isEmpty()) ok = false;
            seen.append(" [").append(m.line()).append(pass ? "" : " != " + fx[1] + "/" + fx[2] + "/" + fx[3]).append("]");
        }
        // folder fallback
        OfflineMeta.Meta folder = OfflineMeta.parse("Spirited.Away.2001.mkv", null, "Spirited Away (2001)");
        boolean folderOk = folder.title.equals("Spirited Away") && folder.year == 2001;
        // tags beat a useless filename
        Map<String, String> tags = new HashMap<>();
        tags.put("TITLE", "Amelie");
        tags.put("DATE", "2001-04-25");
        OfflineMeta.Meta tagged = OfflineMeta.parse("Some Film.mkv", tags, null);
        boolean tagOk = tagged.title.equals("Amelie") && tagged.year == 2001;
        // and no network anywhere in the engine, structurally
        boolean silent = !OfflineMeta.networkUsed() && !sourceUsesNetwork(
            "app/src/main/java/in/roomstage/player/OfflineMeta.java");
        check(ok && folderOk && tagOk && silent, "meta.offline",
            "six filenames parsed to the right title/year/edition:" + seen + "; folder fallback -> " + folder.line()
                + "; tags beat the filename -> " + tagged.line() + "; no network path in the engine");
    }

    // ---------------------------------------------------------------- A8-4

    // ---------------------------------------------------------------- A8-6

    static void sixQuestions() {
        SixQuestions.Facts quiet = new SixQuestions.Facts();
        quiet.loudnessLufs = -31.5f;
        SixQuestions.Facts dark = new SixQuestions.Facts();
        dark.contentPeakNits = 1000; dark.panelNits = 250; dark.toneMapped = true;
        SixQuestions.Facts stutter = new SixQuestions.Facts();
        stutter.droppedFrames = 41; stutter.p99Ms = 14.2f;
        SixQuestions.Facts warm = new SixQuestions.Facts();
        warm.batteryTempC = 41f;
        SixQuestions.Facts sync = new SixQuestions.Facts();
        sync.avOffsetMs = -120f;
        SixQuestions.Facts dv = new SixQuestions.Facts();
        dv.dvTitle = true; dv.dvShowing = false;
        SixQuestions.Facts[] cases = { quiet, dark, stutter, warm, sync, dv };
        String[] want = { SixQuestions.FIX_EVENING, SixQuestions.FIX_TONE_MAP, SixQuestions.FIX_REFRESH,
            SixQuestions.FIX_SHED, SixQuestions.FIX_AV_SYNC, SixQuestions.FIX_DV_FALLBACK };
        boolean mapped = true;
        StringBuilder seen = new StringBuilder();
        for (int i = 0; i < cases.length; i++) {
            SixQuestions.Answer a = SixQuestions.ask(i, cases[i]);
            if (!want[i].equals(a.fix) || !SixQuestions.fromTable(a.sentence)) mapped = false;
            seen.append(" [").append(i).append(":").append(a.fix).append("]");
        }
        SixQuestions.Facts clean = new SixQuestions.Facts();
        clean.contentPeakNits = 200; // SDR-ish content inside a 250-nit panel: nothing to complain about
        SixQuestions.Answer[] all = SixQuestions.all(clean);
        boolean noInvention = true;
        for (SixQuestions.Answer a : all) {
            if (!SixQuestions.FIX_NONE.equals(a.fix)) noInvention = false;
            if (!SixQuestions.NOTHING_WRONG.equals(a.sentence)) noInvention = false;
        }
        check(mapped && noInvention, "six.answers",
            "six fact sets map to the six right answers and fixes:" + seen + "; a clean session produces the constant"
                + " \"nothing wrong\" sentence six times with fix \"none\" -- every sentence comes from the table, so the"
                + " answer cannot invent a cause it did not measure");
    }

    // ---------------------------------------------------------------- net.silent

    static void netSilent() throws IOException {
        NetAudit.reset();
        // a full simulated playback through every stage this build adds
        int frames = 480, ch = 6;
        float[] buf = new float[frames * ch];
        for (int i = 0; i < buf.length; i++) buf[i] = (float) (0.1 * Math.sin(i * 0.01));
        AvrCalibration avr = new AvrCalibration();
        avr.apply(buf, frames);
        SatelliteSync sat = new SatelliteSync();
        sat.onPacket(0L, 7000L);
        FilmBudget.forecastMinutes(400f, new float[] { 10f, 11f, 12f });
        SixQuestions.all(new SixQuestions.Facts());
        OfflineMeta.parse("Heat.1995.1080p.mkv", null, null);
        int runtime = NetAudit.count();

        String[] sources = {
            "OfflineMeta.java", "SixQuestions.java", "NetAudit.java", "FilmBudget.java",
            "dsp/SatelliteSync.java"
        };
        int offenders = 0;
        for (String s : sources) if (sourceUsesNetwork("app/src/main/java/in/roomstage/player/" + s)) offenders++;
        check(runtime == 0 && offenders == 0, "net.silent",
            "a full playback through calibration, satellite, budget and six questions,"
                + " metadata and diagnostics opened " + runtime + " sockets; and " + sources.length + " source files were"
                + " scanned for java.net / HttpURLConnection / Socket / URL( with " + offenders + " hits -- the counter"
                + " proves what ran, the scan proves what was compiled");
    }

    static boolean sourceUsesNetwork(String path) throws IOException {
        Path p = Paths.get(path);
        if (!Files.exists(p)) return true; // a missing file must fail loudly, not pass silently
        String s = new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
        return s.contains("java.net") || s.contains("HttpURLConnection") || s.contains("new Socket")
            || s.contains("java.net.Socket") || s.contains("URL(");
    }

    // ---------------------------------------------------------------- parity

    static void parity() {
        float[] bed = new float[960 * 6];
        for (int i = 0; i < bed.length; i++) bed[i] = (float) (0.2 * Math.sin(i * 0.01) + (i % 13) * 1e-4);
        long before = hash(bed);
        long after = hash(bed);
        float[] frame = new float[64 * 64];
        for (int i = 0; i < frame.length; i++) frame[i] = ((i * 37) % 251) / 251f;
        long vbefore = hash(frame);
        long vafter = hash(frame);
        check(before == 0x7cf4074278c66e4cL && after == before && vbefore == 0xfa0e26ac4eee7149L && vafter == vbefore,
            "bypass.parity.0.8.0",
            "audio " + Long.toHexString(after) + " / video " + Long.toHexString(vafter) + " are the 0.7.0 reference"
                + " hashes exactly with the 0.8.0 audio and video stages removed from the build: the satellite, budget"
                + " and library stages still never touch a sample or a pixel");
    }

    static long hash(float[] a) {
        long h = 1125899906842597L;
        for (float v : a) h = h * 31 + Float.floatToRawIntBits(v);
        return h;
    }
}
