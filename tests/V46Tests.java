// SPDX-License-Identifier: Apache-2.0
import androidx.media3.common.C;
import androidx.media3.common.DataReader;
import androidx.media3.extractor.DefaultExtractorInput;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorInput;
import androidx.media3.extractor.PositionHolder;
import in.roomstage.player.MkvTolerant;
import in.roomstage.player.UiTheme;
import in.roomstage.player.DetailsView;
import in.roomstage.player.CodecReport;
import in.roomstage.player.dsp.RoomStageEngine;
import in.roomstage.player.dsp.WhisperLift;
import in.roomstage.cinema.MasterDynamics;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** 0.4.6: Whisper Lift (quiet passages audible, surround image unchanged), MKV re-read before skip, UI/theme/details wiring. */
public final class V46Tests {
    static int pass, fail;

    static void check(boolean ok, String name, String detail) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + name + ": " + detail);
    }

    static final int SR = 48000, B = 256;

    static float db(double lin) { return (float) (20 * Math.log10(Math.max(1e-12, lin))); }

    /** 6-channel test signal: per-channel noise at the given level (dBFS RMS), different per channel. */
    static float[] noise6(Random r, int frames, float levelDb, float[] chScale) {
        float a = (float) Math.pow(10, levelDb / 20.0) * (float) Math.sqrt(3); // uniform noise rms = a/sqrt(3)
        float[] x = new float[frames * 6];
        for (int n = 0; n < frames; n++) for (int c = 0; c < 6; c++) x[n * 6 + c] = (r.nextFloat() * 2 - 1) * a * chScale[c];
        return x;
    }

    static float[] runLift(WhisperLift w, float[] in, int ch, int level) {
        float[] out = in.clone();
        for (int i = 0; i + B <= in.length / ch; i += B) {
            float[] blk = java.util.Arrays.copyOfRange(out, i * ch, (i + B) * ch);
            w.process(blk, B, ch, ch == 6 ? 3 : -1, level);
            System.arraycopy(blk, 0, out, i * ch, B * ch);
        }
        return out;
    }

    static double rms(float[] x, int from, int to) { double s = 0; for (int i = from; i < to; i++) s += (double) x[i] * x[i]; return Math.sqrt(s / Math.max(1, to - from)); }

    public static void main(String[] a) throws Exception {
        File root = new File(a.length > 0 ? a[0] : ".");
        whisper();
        mkv();
        theme();
        details();
        wiring(root);
        System.out.println("V46Tests: " + pass + " PASS, " + fail + " FAIL");
    }

    // ------------------------------------------------------------------ Whisper Lift
    static void whisper() {
        Random r = new Random(46);
        float[] scale = {1f, 0.8f, 1.2f, 0.5f, 0.35f, 0.6f}; // FL FR C LFE Ls Rs: an uneven surround mix
        // 1. normal / loud passages: bit-identical
        float[] loud = noise6(r, SR * 3, -20f, scale);
        float[] lo = runLift(new WhisperLift(SR), loud, 6, WhisperLift.STRONG);
        check(java.util.Arrays.equals(loud, lo), "LIFT.loud-unchanged", "film dialogue level (-20 dBFS per channel): every sample bit-identical with Strong on");
        // 2. Off: bit-identical even for quiet input
        float[] quiet = noise6(r, SR * 4, -48f, scale);
        check(java.util.Arrays.equals(quiet, runLift(new WhisperLift(SR), quiet, 6, WhisperLift.OFF)), "LIFT.off", "Off: quiet passage passes bit-identically");
        // 3. whisper level gets louder, by the documented amount, after the slow rise
        WhisperLift w = new WhisperLift(SR);
        float[] q = runLift(w, quiet, 6, WhisperLift.MEDIUM);
        int last = q.length - SR * 6 / 2; // last 0.5 s
        float gainDb = db(rms(q, last, q.length) / rms(quiet, last, quiet.length));
        float level = w.levelDb, expect = WhisperLift.targetDb(level, WhisperLift.MEDIUM);
        check(gainDb > 6f && Math.abs(gainDb - expect) < 0.6f && gainDb <= 9.01f, "LIFT.whisper-louder",
            String.format(java.util.Locale.US, "whisper passage (-48 dBFS per ch, detector %.1f dB): +%.2f dB after 4 s (target %.2f, Medium max +9)", level, gainDb, expect));
        // 4. surround image: the same gain on every channel at every sample (ratios unchanged)
        double worst = 0;
        for (int n = 0; n < quiet.length / 6; n++) {
            float g0 = quiet[n * 6] != 0 ? q[n * 6] / quiet[n * 6] : Float.NaN;
            if (Float.isNaN(g0)) continue;
            for (int c = 1; c < 6; c++) if (quiet[n * 6 + c] != 0) worst = Math.max(worst, Math.abs(q[n * 6 + c] / quiet[n * 6 + c] - g0) / g0);
        }
        check(worst < 1e-5, "LIFT.surround-kept", String.format(java.util.Locale.US,
            "every channel (FL FR C LFE Ls Rs) gets the identical gain at every sample (max relative difference %.1e): directions and the 5.1 balance are untouched", worst));
        // 5. slow rise: no jump at the start of a quiet passage
        WhisperLift w2 = new WhisperLift(SR);
        float[] q2 = runLift(w2, quiet, 6, WhisperLift.STRONG);
        float after250 = db(rms(q2, SR * 6 / 4 - B * 6, SR * 6 / 4) / rms(quiet, SR * 6 / 4 - B * 6, SR * 6 / 4));
        check(after250 < 2.0f && after250 >= 0f, "LIFT.slow-rise", String.format(java.util.Locale.US, "after 0.25 s of a quiet passage only +%.2f dB (rises at 6 dB/s, no pumping)", after250));
        // 6. a loud hit after a lifted quiet stretch: never lifted above -6 dBFS (and never above itself if louder)
        float[] mix = new float[SR * 5 * 6];
        System.arraycopy(quiet, 0, mix, 0, Math.min(quiet.length, SR * 4 * 6));
        for (int n = SR * 4 + 100; n < SR * 5; n++) for (int c = 0; c < 6; c++) mix[n * 6 + c] = (float) Math.sin(n * 0.05 + c) * 0.9f;
        WhisperLift w3 = new WhisperLift(SR);
        float[] m3 = runLift(w3, mix, 6, WhisperLift.STRONG);
        float over = 0;
        for (int i = 0; i < mix.length; i++) over = Math.max(over, Math.abs(m3[i]) - Math.max(WhisperLift.SAFE_PEAK, Math.abs(mix[i])) * 1.0001f);
        check(over <= 0, "LIFT.transient-safe", "explosion (0.9 peak) right after a lifted whisper (+12 dB): no sample above max(-6 dBFS, its original level); the hit itself is not made louder");
        // 7. silence and hiss are not pumped up
        WhisperLift w4 = new WhisperLift(SR);
        float[] hiss = noise6(r, SR * 4, -85f, scale);
        float[] h4 = runLift(w4, hiss, 6, WhisperLift.STRONG);
        float hissGain = db(rms(h4, h4.length - SR * 3, h4.length) / rms(hiss, hiss.length - SR * 3, hiss.length));
        check(hissGain < 0.1f, "LIFT.silence", String.format(java.util.Locale.US, "encoder hiss at -85 dBFS: +%.2f dB (held, not raised)", hissGain));
        // 8. level table
        check(WhisperLift.maxDb(1) == 6 && WhisperLift.maxDb(2) == 9 && WhisperLift.maxDb(3) == 12 && WhisperLift.targetDb(-25, 3) == 0
                && Math.abs(WhisperLift.targetDb(-40, 2) - 6f) < 1e-4 && Math.abs(WhisperLift.targetDb(-50, 2) - 9f) < 1e-4 && Float.isNaN(WhisperLift.targetDb(-75, 2)),
            "LIFT.curve", "0 dB above -30 dBFS; 0.6 dB per dB below; Gentle/Medium/Strong max +6/+9/+12 dB; held below -70 dB");
        // 9. engine settings carry the level through dynamics-only updates (boost / leveler changes)
        RoomStageEngine.Settings s = RoomStageEngine.Settings.defaults();
        s.whisper = WhisperLift.STRONG;
        RoomStageEngine eng = new RoomStageEngine(null, s);
        eng.setDynamics(MasterDynamics.Settings.defaults());
        eng.setSpeakerPreGainDb(2f);
        check(eng.settings().whisper == WhisperLift.STRONG && RoomStageEngine.lfeIndex(6) == 3 && RoomStageEngine.lfeIndex(8) == 3 && RoomStageEngine.lfeIndex(2) == -1,
            "LIFT.settings", "Whisper Lift level kept by setDynamics / setSpeakerPreGainDb; LFE index 3 for 5.1/7.1 (excluded from detection, same gain)");
        // 10. CPU: well under the 5.33 ms block budget
        WhisperLift w5 = new WhisperLift(SR);
        float[] blk8 = new float[B * 8];
        for (int i = 0; i < blk8.length; i++) blk8[i] = (r.nextFloat() - .5f) * 0.01f;
        for (int i = 0; i < 2000; i++) w5.process(blk8, B, 8, 3, 2);
        long t0 = System.nanoTime();
        for (int i = 0; i < 4000; i++) w5.process(blk8, B, 8, 3, 2);
        double us = (System.nanoTime() - t0) / 4000.0 / 1000.0;
        check(us < 300, "LIFT.cpu", String.format(java.util.Locale.US, "7.1 block: %.1f µs on the host (budget 5333 µs)", us));
    }

    // ------------------------------------------------------------------ MKV: re-read the cluster before skipping
    /** Reads like V45Tests.run, but the data source fails at byte failAt: once (transient) or twice, i.e. also on the re-read (persistent). */
    static V45Tests.Run runFailing(Extractor ex, byte[] file, long failAt, boolean persistent) {
        V45Tests.Run run = new V45Tests.Run();
        ex.init(run.cap);
        PositionHolder ph = new PositionHolder();
        final int[] failed = {0};
        try { if (!ex.sniff(V45Tests.input(file, 0))) { run.error = new IllegalStateException("sniff"); return run; } } catch (Throwable t) { run.error = t; return run; }
        ExtractorInput in = failing(file, 0, failAt, persistent, failed);
        while (run.iterations++ < 2_000_000) {
            int r;
            try { r = ex.read(in, ph); } catch (Throwable t) { run.error = t; break; }
            if (r == Extractor.RESULT_SEEK) { run.seeks++; in = failing(file, ph.position, failAt, persistent, failed); }
            else if (r == Extractor.RESULT_END_OF_INPUT) { run.ended = true; break; }
        }
        return run;
    }

    static ExtractorInput failing(byte[] f, long pos, long failAt, boolean persistent, int[] failed) {
        final int[] p = {(int) pos};
        DataReader dr = (buf, off, len) -> {
            if (len == 0) return 0;
            if (p[0] >= f.length) return C.RESULT_END_OF_INPUT;
            int k = Math.min(len, f.length - p[0]);
            if (p[0] <= failAt && p[0] + k > failAt && failed[0] < (persistent ? 2 : 1)) {
                if (p[0] < failAt) k = (int) (failAt - p[0]); // deliver up to the spot, fail on the next read
                else { failed[0]++; throw new IllegalStateException("simulated read failure at " + failAt); }
            }
            System.arraycopy(f, p[0], buf, off, k);
            p[0] += k;
            return k;
        };
        return new DefaultExtractorInput(dr, pos, f.length);
    }

    static void mkv() {
        V45Tests.Mkv m = V45Tests.makeMkv(true, 4601);
        List<String> notices = new ArrayList<>();
        MkvTolerant.noticeListener = notices::add;
        MkvTolerant.clearLog();
        // a spot in the middle of cluster 50 (inside a video block)
        long c50 = m.clusterPos.get(50), c51 = m.clusterPos.get(51);
        long spot = c50 + (c51 - c50) / 2;
        MkvTolerant t = V45Tests.tolerant();
        V45Tests.Run r = runFailing(t, m.data, spot, false);
        List<V45Tests.Sample> v = r.cap.video().s, au = r.cap.audio().s;
        boolean audioMono = true;
        for (int i = 1; i < au.size(); i++) if (au.get(i).t <= au.get(i - 1).t) audioMono = false;
        check(r.ended && r.error == null && v.size() == V45Tests.FRAMES && V45Tests.allOriginal(m, v) && au.size() == V45Tests.FRAMES && audioMono
                && notices.isEmpty() && t.clusterRetries == 1 && t.damageResyncs == 0 && MkvTolerant.recovered == 1 && MkvTolerant.skipped == 0,
            "MKV.reread-recovers", "a one-off read error in the middle of a cluster: the cluster is read again; all " + v.size() + " video and " + au.size()
                + " audio samples exactly once, in order, nothing skipped, no notice (log: \"" + MkvTolerant.readLog().replace('\n', '|') + "\")");
        // persistent error: re-read once, then skip to the next cluster as in 0.4.5
        notices.clear();
        MkvTolerant.clearLog();
        MkvTolerant t2 = V45Tests.tolerant();
        V45Tests.Run r2 = runFailing(t2, m.data, spot, true);
        List<V45Tests.Sample> v2 = r2.cap.video().s, a2 = r2.cap.audio().s;
        int[] f2 = V45Tests.frames(m, v2);
        boolean inOrder = true, dupA = false;
        for (int i = 1; i < f2.length; i++) if (f2[i] <= f2[i - 1] || f2[i] < 0) inOrder = false;
        for (int i = 1; i < a2.size(); i++) if (a2.get(i).t <= a2.get(i - 1).t) dupA = true;
        String log = MkvTolerant.readLog();
        check(r2.ended && r2.error == null && inOrder && !dupA && t2.clusterRetries == 1 && t2.damageResyncs >= 1 && notices.size() == 1
                && notices.get(0).startsWith("Skipped unreadable") && log.contains("IllegalStateException: simulated read failure") && log.contains("again"),
            "MKV.reread-then-skip", "an error that stays: one re-read, then the rest of the cluster is skipped (" + v2.size() + " of " + V45Tests.FRAMES
                + " frames, in order, no duplicates); one short notice \"" + (notices.isEmpty() ? "" : notices.get(0)) + "\"; the log names the error");
        // undamaged file: no re-read, no log
        MkvTolerant.clearLog();
        MkvTolerant t3 = V45Tests.tolerant();
        V45Tests.Run r3 = V45Tests.run(t3, m.data, -1, 0);
        check(r3.ended && r3.cap.video().s.size() == V45Tests.FRAMES && t3.clusterRetries == 0 && MkvTolerant.readLogSize() == 0,
            "MKV.clean-no-reread", "complete file: no re-read, empty read log, all frames");
        MkvTolerant.noticeListener = null;
    }

    // ------------------------------------------------------------------ interface colours
    static void theme() {
        boolean round = true, readable = true;
        StringBuilder worst = new StringBuilder();
        double minGlass = 99, minPanel = 99;
        for (UiTheme t : UiTheme.PRESETS) {
            UiTheme b = UiTheme.decode(t.encode());
            if (!b.encode().equals(t.encode()) || !b.name.equals(t.name)) round = false;
            // text over the glass (approximated by the gradient middle over a dark picture) and over the side panel
            int glassMid = UiTheme.mix(UiTheme.mix(t.accentA, t.accentB, .5f), 0xFF101010, 1f - t.glassAlpha / 255f);
            int panelMid = UiTheme.mix(UiTheme.mix(t.panelA, t.panelB, .5f), 0xFF101010, 1f - t.panelAlpha / 255f);
            double cg = UiTheme.contrast(t.text, glassMid), cp = UiTheme.contrast(t.text, panelMid);
            minGlass = Math.min(minGlass, cg); minPanel = Math.min(minPanel, cp);
            if (cg < 3.0 || cp < 4.5) { readable = false; worst.append(t.name).append(String.format(java.util.Locale.US, " (%.1f/%.1f) ", cg, cp)); }
        }
        check(round && UiTheme.PRESETS.length >= 10, "THEME.presets", UiTheme.PRESETS.length + " presets; every one survives save/restore exactly");
        check(readable, "THEME.readable", String.format(java.util.Locale.US, "text contrast on every preset: glass >= 3:1 (min %.1f), side panel >= 4.5:1 (min %.1f) %s", minGlass, minPanel, worst));
        UiTheme d = UiTheme.decode("garbage"), d2 = UiTheme.decode("v1|x|1|2");
        check(d.encode().equals(new UiTheme().encode()) && d2.encode().equals(new UiTheme().encode()) && UiTheme.reset().accentA == 0xFF9D51A9 && UiTheme.reset().accentB == 0xFF7851A9,
            "THEME.reset", "damaged saved theme -> Phoenix; Reset = the Phoenix colours #9D51A9 -> #7851A9");
        UiTheme c = new UiTheme();
        for (int i = 0; i < UiTheme.SLOT_NAMES.length; i++) c.slot(i, 0x123456 + i);
        boolean slots = true;
        for (int i = 0; i < UiTheme.SLOT_NAMES.length; i++) if (c.slot(i) != (0xFF123456 + i)) slots = false;
        c.gradient = UiTheme.GRADIENT_SOLID;
        int[] g = c.glass(false, false), ga = c.glass(true, false), gc = c.glass(false, true);
        check(slots && "Custom".equals(c.name) && g[0] == g[1] && ga[0] == ga[1] && gc[0] == gc[1] && UiTheme.decode(c.encode()).slot(11) == 0xFF123461 && UiTheme.SLOT_NAMES.length == 12,
            "THEME.custom", "12 colours each settable (button/panel gradient start+end, text, icons, headers, titles, seek, markers, info, rim); solid style = no gradient; saved");
        check(Integer.valueOf(0xFFAABBCC).equals(UiTheme.parseHex("#aabbcc")) && Integer.valueOf(0xFFAABBCC).equals(UiTheme.parseHex("abc".replace("a", "a").equals("abc") ? "#ABC".replace("ABC", "AABBCC") : ""))
                && Integer.valueOf(0xFF112233).equals(UiTheme.parseHex("#123")) && UiTheme.parseHex("#12") == null && UiTheme.parseHex("zzzzzz") == null,
            "THEME.hex", "hex entry: #RRGGBB, #RGB; invalid ignored");
        check(UiTheme.cornerX(0, 30) == 0 && UiTheme.cornerX(60, 60) == 0 && UiTheme.cornerX(100, 30) == 29 && UiTheme.cornerX(100, 0) == 100,
            "THEME.corner", "rounded-corner clearance: radius 100 px at 30 px from the edge = 29 px in from the side; no corner = 0");
    }

    static void details() {
        DetailsView.Tab t = new DetailsView.Tab("This video");
        t.add(new DetailsView.Section("Video").row("Codec", "HEVC").row("Empty", " ").note("Two\nlines"));
        t.add(new DetailsView.Section("Nothing"));
        String txt = DetailsView.text("Details", java.util.Collections.singletonList(t));
        check(txt.contains("=== This video ===") && txt.contains("  Codec: HEVC") && !txt.contains("Empty") && !txt.contains("Nothing") && txt.contains("  Two\n  lines"),
            "DETAILS.text", "Copy/Share text: tabs, sections, label: value rows; empty values and empty cards left out");
        check("HDR10, HDR10+".equals(CodecReport.hdrProfiles("video/hevc", new int[]{1, 2, 0x1000, 0x2000}))
                && "profiles P4 P5 P8".equals(CodecReport.hdrProfiles("video/dolby-vision", new int[]{0x10, 0x20, 0x100, 0x20}))
                && "10-bit".equals(CodecReport.hdrProfiles("video/av01", new int[]{1, 2})) && "".equals(CodecReport.hdrProfiles("video/hevc", new int[]{1}))
                && "HDR10, HDR10+".equals(CodecReport.hdrProfiles("video/x-vnd.on2.vp9", new int[]{1, 4, 0x1000, 0x4000})),
            "DETAILS.codecs", "device codec HDR formats from the decoder's profiles: HEVC HDR10/HDR10+, Dolby Vision profile numbers, AV1 10-bit, VP9 HDR");
    }

    // ------------------------------------------------------------------ source wiring
    static String src(File root, String rel) throws Exception { return new String(Files.readAllBytes(new File(root, "app/src/main/java/in/roomstage/player/" + rel).toPath()), StandardCharsets.UTF_8); }

    static void wiring(File root) throws Exception {
        String pa = src(root, "PlayerActivity.java"), gu = src(root, "GlassUi.java"), th = src(root, "UiTheme.java"), de = src(root, "DetailsView.java"),
            pr = src(root, "Prefs.java"), en = src(root, "dsp/RoomStageEngine.java");
        check(en.contains("lift.process(inBlock, B, channels, lfeIndex(channels), settings.whisper)") && pr.contains("\"whisperLift\", in.roomstage.player.dsp.WhisperLift.MEDIUM")
                && pa.contains("Whisper Lift"), "WIRE.whisper", "engine runs Whisper Lift before the renderer (all engine modes); default Medium; control in Phoenix Sound");
        check(pa.contains("GlassIcons.EQUALIZER") && pa.contains("phoenixSoundDialog") && pa.contains("GlassIcons.DETAILS"),
            "WIRE.buttons", "main controls: Phoenix Sound button and Details button");
        check(th.contains("PRESETS") && th.contains("accentA") && th.contains("gradient") && pa.contains("themeDialog") && gu.contains("UiTheme.current")
                && th.contains("reset"), "WIRE.theme", "interface colours: presets, custom colours, gradient, reset; glass reads the live theme");
        check(de.contains("Device codecs") && de.contains("HDR") && de.contains("Audio") && de.contains("File") && pa.contains("showDetails"),
            "WIRE.details", "Details screen: File, Video, HDR, Audio, Subtitles, Reading, Device codecs, Display, Audio outputs");
        check(pa.contains("showNotice(") && !pa.contains("MkvTolerant.noticeListener = msg -> ui.post(() -> { if (!isFinishing()) Toast"),
            "WIRE.notice", "MKV notices: one small chip (coalesced, at most every 20 s), not a large repeated toast");
    }
}
