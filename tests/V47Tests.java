// SPDX-License-Identifier: Apache-2.0
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.exoplayer.mediacodec.MediaCodecDecoderException;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.text.SubtitleParser;
import in.roomstage.player.ControlsLayout;
import in.roomstage.player.DvCompat;
import in.roomstage.player.DvConvert;
import in.roomstage.player.DvInput;
import in.roomstage.player.DvRpu;
import in.roomstage.player.MkvTolerant;
import in.roomstage.player.RsExtractorsFactory;
import in.roomstage.player.UiTheme;
import in.roomstage.player.VideoPath;
import in.roomstage.player.VideoProbe;
import in.roomstage.player.WaterOrb;
import in.roomstage.player.audio.PlayerRenderersFactory;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 0.4.7: overlay cleanup, water-orb play button maths, Aqua Frost / Aqua Deep themes, Dolby Vision path counters + decoder-input
 * fix + automatic HDR10, frame-rate estimate, full controls customisation (model).
 */
public final class V47Tests {
    static int pass, fail;

    static void check(boolean ok, String name, String detail) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + name + ": " + detail);
    }

    public static void main(String[] a) throws Exception {
        File root = new File(a.length > 0 ? a[0] : ".");
        File tests = new File(root, "tests");
        dvInput(tests);
        dvDecide();
        codecError();
        chain();
        rereadSweep();
        fps();
        themes();
        controls();
        orb();
        wiring(root);
        System.out.println("V47Tests: " + pass + " PASS, " + fail + " FAIL");
    }

    // ------------------------------------------------------------------ helpers
    static byte[] read(File dir, String n) throws Exception { return Files.readAllBytes(new File(dir, n).toPath()); }

    static String src(File root, String rel) throws Exception { return new String(Files.readAllBytes(new File(root, rel).toPath()), StandardCharsets.UTF_8); }

    /** NAL units (without start code, trailing zeros trimmed) of an Annex B stream. */
    static List<byte[]> nals(byte[] b) {
        List<byte[]> r = new ArrayList<>();
        int p = next(b, 0);
        while (p >= 0) {
            int s = p + 3, nx = next(b, s), e = nx < 0 ? b.length : nx;
            while (e > s && b[e - 1] == 0) e--;
            r.add(Arrays.copyOfRange(b, s, e));
            p = nx;
        }
        return r;
    }

    /** Position of the next 00 00 01 start code at or after i, or -1. */
    static int next(byte[] b, int i) { for (int j = i; j + 2 < b.length; j++) if (b[j] == 0 && b[j + 1] == 0 && b[j + 2] == 1) return j; return -1; }

    static int type(byte[] n) { return (n[0] >> 1) & 0x3F; }

    // ------------------------------------------------------------------ item 4: decoder-input step
    static void dvInput(File dir) throws Exception {
        byte[] p81 = read(dir, "rpu/p81_ref.hevc");
        List<byte[]> rn = nals(p81);
        int rpus = 0; for (byte[] n : rn) if (type(n) == 62) rpus++;

        // L5 mode on a letterboxed picture == the extractor-side fix (which itself == dovi_tool --crop, V30 L5.p8-only)
        VideoPath.Counters k = new VideoPath.Counters();
        DvInput in = new DvInput();
        byte[] out = in.processArray(p81, p81.length, DvInput.MODE_L5, 640, 360, k);
        byte[] ref = DvConvert.transform(p81, 0, p81.length, null, false, DvRpu.L5_AUTO, 640, 360);
        check(out != null && ref != null && nals(out).size() == rn.size() && sameNals(nals(out), nals(ref)) && k.decRpu == rpus && k.decL5Wrong == 6
                && k.decL5Fixed == 6 && k.decL5Top >= 276 && k.decL5Bottom >= 277 && !in.unfixable && in.hadDv, "DVIN.l5-fix",
            "decoder input, 640x360 picture: the 6 RPUs whose letterbox bars do not fit are rewritten, byte-identical to the extractor fix "
                + "(== dovi_tool --crop); counters: " + k.decRpu + " RPUs seen, wrong " + k.decL5Wrong + ", fixed " + k.decL5Fixed + ", largest bars recorded for Details " + k.decL5Top + "/" + k.decL5Bottom + " on a " + k.decW + "x" + k.decH + " picture");
        boolean picturesSame = true;
        List<byte[]> on = out == null ? new ArrayList<>() : nals(out);
        for (int i = 0; i < Math.min(on.size(), rn.size()); i++) if (type(rn.get(i)) != 62 && !Arrays.equals(on.get(i), rn.get(i))) picturesSame = false;
        check(picturesSame && on.size() == rn.size(), "DVIN.l5-only-rpu", "only RPU NAL units change; every picture NAL unit is byte-identical");

        VideoPath.Counters k2 = new VideoPath.Counters();
        check(new DvInput().processArray(p81, p81.length, DvInput.MODE_L5, 3840, 2160, k2) == null && k2.decL5Wrong == 0 && k2.decRpu == rpus,
            "DVIN.l5-fits", "3840x2160 picture: bars fit, nothing changes (null = buffer untouched)");
        check(new DvInput().processArray(p81, p81.length, DvInput.MODE_OFF, 640, 360, null) == null, "DVIN.off", "mode OFF: never touches the data");

        // STRIP: plain HEVC decoder, the DV NAL units go, the HDR10 picture stays
        VideoPath.Counters k3 = new VideoPath.Counters();
        byte[] st = new DvInput().processArray(p81, p81.length, DvInput.MODE_STRIP, 640, 360, k3);
        List<byte[]> sn = st == null ? new ArrayList<>() : nals(st);
        List<byte[]> expect = new ArrayList<>();
        for (byte[] n : rn) if (type(n) != 62 && type(n) != 63) expect.add(n);
        check(st != null && sameNals(sn, expect) && k3.decStripped == rpus, "DVIN.strip",
            "HEVC decoder: all " + rpus + " RPU (62) / EL (63) NAL units removed, the " + expect.size() + " HDR10 NAL units byte-identical and in order");

        // ByteBuffer path == array path; no room -> reported, buffer unchanged
        ByteBuffer bb = ByteBuffer.allocate(p81.length + 64);
        bb.put(p81).flip();
        int r = new DvInput().process(bb, DvInput.MODE_L5, 640, 360, null);
        byte[] got = new byte[bb.remaining()];
        bb.get(got);
        check(r == DvInput.R_CHANGED && Arrays.equals(got, out), "DVIN.buffer", "MediaCodec input buffer rewritten in place: same bytes as the array path, limit = new size");
        boolean grows = out != null && out.length > p81.length;
        ByteBuffer tight = ByteBuffer.allocate(p81.length);
        tight.put(p81).flip();
        DvInput ti = new DvInput();
        VideoPath.Counters k4 = new VideoPath.Counters();
        int rt = ti.process(tight, DvInput.MODE_L5, 640, 360, k4);
        byte[] after = new byte[tight.remaining()];
        tight.duplicate().get(after);
        check(grows ? rt == DvInput.R_NO_ROOM && ti.unfixable && k4.decNoRoom == 1 && Arrays.equals(after, p81) : rt == DvInput.R_CHANGED, "DVIN.no-room",
            grows ? "fixed RPUs are " + (out.length - p81.length) + " bytes longer than the buffer allows: counted as 'no room', marked unfixable (-> automatic HDR10), data left as it was"
                  : "fixed unit fits the original buffer");
        // VideoPath summary
        VideoPath.reset();
        VideoPath.c.decIn = 10; VideoPath.c.decRpu = 10; VideoPath.c.decL5Wrong = 4; VideoPath.c.decL5Fixed = 4;
        String[][] rows = VideoPath.rows();
        check(rows != null && rows.length >= 3 && VideoPath.line() != null && !VideoPath.line().isEmpty(), "DVIN.counters-rows",
            "VideoPath gives Details rows (" + (rows == null ? 0 : rows.length) + ") and the one-line overlay summary: " + VideoPath.line());
        VideoPath.reset();
    }

    static boolean sameNals(List<byte[]> x, List<byte[]> y) {
        if (x.size() != y.size()) return false;
        for (int i = 0; i < x.size(); i++) if (!Arrays.equals(x.get(i), y.get(i))) return false;
        return true;
    }

    static void dvDecide() {
        String DV = MimeTypes.VIDEO_DOLBY_VISION, HEVC = MimeTypes.VIDEO_H265, AVC = MimeTypes.VIDEO_H264;
        int[][] got = {
            DvInput.decide(DV, DV, "dvhe.08.06", null, 1920, 804, false, -1, true),
            DvInput.decide(DV, DV, "dvhe.08.06", null, 3840, 2160, false, -1, true),
            DvInput.decide(DV, DV, "dvhe.08.06", null, 1920, 804, false, -1, false),
            DvInput.decide(HEVC, HEVC, "dvhe.08.06", null, 1920, 804, false, -1, true),
            DvInput.decide(HEVC, HEVC, "dvhe.05.06", null, 1920, 1080, false, -1, true),
            DvInput.decide(HEVC, HEVC, "hvc1.2.4.L153", null, 3840, 2160, false, -1, true),
            DvInput.decide(HEVC, HEVC, null, null, 3840, 1600, true, 8, true),
            DvInput.decide(AVC, AVC, "avc1.640028", null, 1920, 1080, false, -1, true),
            DvInput.decide(DV, DV, "dvav.09.05", null, 1920, 1080, false, -1, true),
        };
        int[][] want = {
            {DvInput.MODE_L5, 4}, {DvInput.MODE_OFF, 3}, {DvInput.MODE_OFF, 2}, {DvInput.MODE_STRIP, 6}, {DvInput.MODE_OFF, 5},
            {DvInput.MODE_OFF, 0}, {DvInput.MODE_STRIP, 6}, {DvInput.MODE_OFF, 0}, {DvInput.MODE_OFF, 1}};
        boolean ok = true;
        StringBuilder bad = new StringBuilder();
        for (int i = 0; i < want.length; i++) if (!Arrays.equals(got[i], want[i])) { ok = false; bad.append(" #").append(i).append('=').append(Arrays.toString(got[i])); }
        check(ok, "DVIN.decide", "1917 (P8, 1920x804) on c2.qti.dv.decoder -> letterbox check per frame; 2160p full height -> off; option off -> off; "
            + "P8 on OMX.qcom HEVC -> DV data removed (full HDR10); P5 on HEVC -> off (no HDR10 inside); plain HEVC / AVC -> off; "
            + "RPU found in the stream without DV signalling -> removed on HEVC; DV on AVC -> not handled" + bad);
    }

    static void codecError() {
        Format f = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).setCodecs("dvhe.08.06").setWidth(1920).setHeight(804).build();
        String s1 = "", s2 = "", s3;
        try {
            MediaCodecInfo ci = MediaCodecInfo.newInstance("c2.qti.dv.decoder", MimeTypes.VIDEO_DOLBY_VISION, MimeTypes.VIDEO_DOLBY_VISION, null, true, false, true, false, false);
            s1 = PlayerRenderersFactory.describeCodecError(new MediaCodecRenderer.DecoderInitializationException(f, new IllegalStateException("configure failed: 0x80001001"), false, ci));
            s2 = PlayerRenderersFactory.describeCodecError(new MediaCodecDecoderException(new IllegalStateException("dequeue"), ci));
        } catch (Throwable t) { s1 = "threw " + t; }
        s3 = PlayerRenderersFactory.describeCodecError(new RuntimeException("boom"));
        check(s1.startsWith("c2.qti.dv.decoder failed to start: IllegalStateException: configure failed") && s2.startsWith("c2.qti.dv.decoder failed while decoding: IllegalStateException")
                && s3.equals("RuntimeException: boom") && PlayerRenderersFactory.describeCodecError(null).isEmpty(), "DV.codec-error-text",
            "decoder failures named for Details: \"" + s1 + "\" / \"" + s2 + "\"");
    }

    // ------------------------------------------------------------------ item 4: the chain (counters through every stage)
    static void chain() throws Exception {
        int pad6 = DvCompat.profilesFromCodecBits(new int[]{32, 16, 256, 512});
        DvCompat.deviceDvProfiles = pad6; DvCompat.deviceCanP7 = false; DvCompat.enabled = false; DvCompat.fallbackActive = false;
        DvCompat.convert81 = true; DvCompat.rpuDetect = true; DvCompat.deviceDvMaxLevel = new int[11]; DvCompat.fixL5 = true; DvCompat.stripDv = false;
        byte[] full = DvChain.make(240);
        byte[] cut = Arrays.copyOf(full, full.length * 6 / 10);
        String[] names = {"complete with index", "resume seek to 0:30", "still downloading (index past the end)", "estimated seek to 0:20 without index", "read error + re-read"};
        Object[][] cases = {{full, -1, 0L}, {full, 20, 30_000_000L}, {cut, -1, 0L}, {cut, 20, 20_000_000L}, {full, -2, 0L}};
        StringBuilder d = new StringBuilder();
        boolean ok = true;
        for (int i = 0; i < cases.length; i++) {
            VideoProbe.reset();
            VideoPath.reset();
            MkvTolerant.status = null;
            MkvTolerant.clearLog();
            Extractor ex = VideoProbe.wrap(new MkvTolerant(RsExtractorsFactory.mkvFactory(SubtitleParser.Factory.UNSUPPORTED, true)));
            VideoPath.Counters after = new VideoPath.Counters();
            DvInput check = new DvInput();
            V45Tests.videoHook = smp -> check.processArray(smp, smp.length, DvInput.MODE_L5, 640, 360, after); // what leaves the extractor, checked against the track's 640x360 picture
            int mode = (Integer) cases[i][1];
            byte[] file = (byte[]) cases[i][0];
            V45Tests.Run r = mode == -2 ? runFailing(ex, file, file.length / 2) : V45Tests.run(ex, file, mode, (Long) cases[i][2]);
            V45Tests.videoHook = null;
            V45Tests.Trk v = r.cap.video();
            VideoPath.Counters c = VideoPath.c;
            int outN = v == null ? 0 : v.s.size();
            boolean every = outN > 0 && c.probeIn > 0 && c.dvIn == c.probeIn && c.probeOut >= outN && c.probeOut - outN <= 2 && c.dvMismatch == 0
                && c.dvTransformed >= outN && after.decRpu >= outN && after.decL5Wrong == 0;
            if (mode == -2) every &= r.error == null && MkvTolerant.recovered >= 1 && outN == 1440;
            if (i == 0) every &= outN == 1440 && c.dvIn == 1440 && c.dvTransformed == 1440;
            ok &= every;
            d.append(names[i]).append(": ").append(outN).append(" frames, probe ").append(c.probeIn).append(" -> DV step ").append(c.dvIn).append(", rewritten ").append(c.dvTransformed)
                .append(", RPUs whose bars still don't fit afterwards: ").append(after.decL5Wrong);
            if (mode == -2) d.append(" (re-read ").append(MkvTolerant.recovered).append(", skipped ").append(MkvTolerant.skipped).append(", error ").append(r.error).append(", ended ").append(r.ended).append(")");
            if (i < cases.length - 1) d.append("; ");
        }
        check(ok, "DV.chain-counters", "real Media3 MatroskaExtractor on a 60 s profile 8.1 file (640x360 picture, L5 bars 276/277 meant for 2160 rows, as in 1917): every video frame is counted at each stage, goes through the letterbox fix, and no frame leaves with L5 bars that don't fit — " + d);
    }

    /** 0.4.7 fix: a read error in the first block of a cluster no longer loses the previous cluster's last frame. */
    static void rereadSweep() throws Exception {
        byte[] full = DvChain.make(120);
        MkvTolerant.clearLog();
        VideoProbe.reset();
        V45Tests.Run clean = V45Tests.run(VideoProbe.wrap(new MkvTolerant(RsExtractorsFactory.mkvFactory(SubtitleParser.Factory.UNSUPPORTED, true))), full, -1, 0);
        List<V45Tests.Sample> ref = clean.cap.video().s;
        int spots = 0, perfect = 0;
        for (int i = 1; i < 40; i++) {
            long at = full.length * (long) i / 40;
            MkvTolerant.clearLog();
            VideoProbe.reset();
            V45Tests.Run r = runFailing(VideoProbe.wrap(new MkvTolerant(RsExtractorsFactory.mkvFactory(SubtitleParser.Factory.UNSUPPORTED, true))), full, at);
            List<V45Tests.Sample> v = r.cap.video().s;
            boolean same = r.error == null && v.size() == ref.size() && MkvTolerant.skipped == 0;
            for (int j = 0; same && j < v.size(); j++) same = v.get(j).t == ref.get(j).t && v.get(j).crc == ref.get(j).crc;
            spots++;
            if (same) perfect++;
        }
        check(perfect == spots, "MKV.reread-sweep", "one read error at " + spots + " spots across the file (in key frames, other frames, cluster headers): "
            + perfect + " give every frame exactly once, byte-identical and in order (0.4.6 lost the previous cluster's last frame when the error hit a cluster's first block)");
    }

    /** Like V45Tests.run, but the source throws once at byte failAt (MkvTolerant re-reads the cluster). */
    static V45Tests.Run runFailing(Extractor ex, byte[] file, long failAt) {
        V45Tests.Run run = new V45Tests.Run();
        ex.init(run.cap);
        androidx.media3.extractor.PositionHolder ph = new androidx.media3.extractor.PositionHolder();
        final int[] failed = {0};
        try { if (!ex.sniff(V45Tests.input(file, 0))) { run.error = new IllegalStateException("sniff"); return run; } } catch (Throwable t) { run.error = t; return run; }
        androidx.media3.extractor.ExtractorInput in = failing(file, 0, failAt, failed);
        while (run.iterations++ < 2_000_000) {
            int r;
            try { r = ex.read(in, ph); } catch (Throwable t) { run.error = t; break; }
            if (r == Extractor.RESULT_SEEK) { run.seeks++; in = failing(file, ph.position, failAt, failed); }
            else if (r == Extractor.RESULT_END_OF_INPUT) { run.ended = true; break; }
        }
        return run;
    }

    static androidx.media3.extractor.ExtractorInput failing(byte[] f, long pos, long failAt, int[] failed) {
        final int[] p = {(int) pos};
        androidx.media3.common.DataReader dr = (buf, off, len) -> {
            if (len == 0) return 0;
            if (p[0] >= f.length) return androidx.media3.common.C.RESULT_END_OF_INPUT;
            int k = Math.min(len, f.length - p[0]);
            if (p[0] <= failAt && p[0] + k > failAt && failed[0] < 1) {
                if (p[0] < failAt) k = (int) (failAt - p[0]);
                else { failed[0]++; throw new IllegalStateException("simulated read failure at " + failAt); }
            }
            System.arraycopy(f, p[0], buf, off, k);
            p[0] += k;
            return k;
        };
        return new androidx.media3.extractor.DefaultExtractorInput(dr, pos, f.length);
    }

    /** P8.1 MKV with many clusters built from the p81_dvcc.mkv fixture (two GOPs, alternating). */
    static final class DvChain {
        static long[] vint(byte[] b, int p, boolean mask) { int f = b[p] & 0xFF, l = 1, m = 0x80; while (l <= 8 && (f & m) == 0) { m >>= 1; l++; } long v = mask ? (f & (m - 1)) : f; for (int i = 1; i < l; i++) v = (v << 8) | (b[p + i] & 0xFF); return new long[]{v, l}; }
        static byte[] el(byte[] b, int p) { long[] i = vint(b, p, false), s = vint(b, p + (int) i[1], true); return Arrays.copyOfRange(b, p, p + (int) (i[1] + s[1] + s[0])); }
        static List<byte[]> blocks(byte[] b, int p) {
            long[] i = vint(b, p, false), s = vint(b, p + (int) i[1], true); int q = p + (int) (i[1] + s[1]), e = q + (int) s[0];
            List<byte[]> r = new ArrayList<>();
            while (q < e) { long[] i2 = vint(b, q, false), s2 = vint(b, q + (int) i2[1], true); int body = q + (int) (i2[1] + s2[1]); if (i2[0] == 0xA3) r.add(Arrays.copyOfRange(b, body, body + (int) s2[0])); q = body + (int) s2[0]; }
            return r;
        }
        static byte[] make(int clusters) throws Exception {
            byte[] d = Files.readAllBytes(new File("tests/rpu/p81_dvcc.mkv").toPath());
            byte[] ebml = el(d, 0), info = el(d, 144), tracks = el(d, 222);
            List<byte[]> g1 = blocks(d, 616), g2 = blocks(d, 26887);
            ByteArrayOutputStream cl = new ByteArrayOutputStream(); List<Integer> rel = new ArrayList<>(); List<Long> ms = new ArrayList<>();
            for (int c = 0; c < clusters; c++) {
                ByteArrayOutputStream body = new ByteArrayOutputStream();
                long t = c * 250L; body.write(0xE7); byte[] tc = V45Tests.uMin(t); body.write(0x80 | tc.length); body.write(tc, 0, tc.length);
                for (byte[] blk : (c % 2 == 0 ? g1 : g2)) V45Tests.el(body, 0xA3, blk);
                rel.add(cl.size()); ms.add(t);
                V45Tests.el(cl, 0x1F43B675, body.toByteArray());
            }
            int shLen = V45Tests.e(0x114D9B74, V45Tests.e(0x4DBB, V45Tests.cat(V45Tests.e(0x53AB, V45Tests.u(0x1C53BB6BL, 4)), V45Tests.e(0x53AC, V45Tests.u(0, 8))))).length;
            int clRel = shLen + info.length + tracks.length, cuesRel = clRel + cl.size();
            byte[] sh = V45Tests.e(0x114D9B74, V45Tests.e(0x4DBB, V45Tests.cat(V45Tests.e(0x53AB, V45Tests.u(0x1C53BB6BL, 4)), V45Tests.e(0x53AC, V45Tests.u(cuesRel, 8)))));
            ByteArrayOutputStream cp = new ByteArrayOutputStream();
            for (int c = 0; c < clusters; c++) V45Tests.el(cp, 0xBB, V45Tests.cat(V45Tests.e(0xB3, V45Tests.uMin(ms.get(c))), V45Tests.e(0xB7, V45Tests.cat(V45Tests.e(0xF7, V45Tests.uMin(1)), V45Tests.e(0xF1, V45Tests.uMin(clRel + rel.get(c)))))));
            byte[] seg = V45Tests.cat(sh, info, tracks, cl.toByteArray(), V45Tests.e(0x1C53BB6B, cp.toByteArray()));
            ByteArrayOutputStream all = new ByteArrayOutputStream(); all.write(ebml); V45Tests.id(all, 0x18538067); V45Tests.size8(all, seg.length); all.write(seg);
            return all.toByteArray();
        }
    }

    // ------------------------------------------------------------------ item 4: frame rate
    static void fps() {
        double[][] rates = {{24000 / 1001.0, 23.976}, {24, 24}, {25, 25}, {30000 / 1001.0, 29.97}, {60000 / 1001.0, 59.94}, {120000 / 1001.0, 119.88}, {30, 30}, {50, 50}, {60, 60}, {120, 120}, {48, 48}};
        int[] gop = {0, 3, 1, 2, 6, 4, 5, 9, 7, 8, 12, 10, 11}; // I P B B decode order
        int cases = 0, bad = 0;
        String firstBad = "";
        for (double[] r : rates) for (long start : new long[]{0, 145_020_000L, 3_600_123_000L}) for (int phase = 0; phase < 7; phase++) for (int trunc = 0; trunc < 2; trunc++) {
            int n = 720;
            long[] t = new long[n];
            for (int i = 0; i < n; i++) { int blk = i / 12, j = i % 12, kk = blk * 12 + gop[j] + phase; double us = start + kk * 1e6 / r[0]; long ms = trunc == 1 ? (long) Math.floor(us / 1000) : Math.round(us / 1000); t[i] = ms * 1000; }
            int nf = 0; long mn = Long.MAX_VALUE, mx = 0;
            while (nf < n) { mn = Math.min(mn, t[nf]); mx = Math.max(mx, t[nf]); nf++; if (nf >= 49 && mx - mn >= 2_000_000) break; }
            float e = VideoProbe.estimateFps(t, nf);
            cases++;
            if (Math.abs(e - r[1]) > 1e-3) { bad++; if (firstBad.isEmpty()) firstBad = " first wrong: " + r[1] + " -> " + e; }
        }
        check(bad == 0, "FPS.ms-timestamps", cases + " cases (23.976 / 24 / 25 / 29.97 / 48 / 50 / 59.94 / 60 / 119.88 / 120 fps; B-frame decode order; start 0 / 2:25 / 1:00:00; "
            + "times rounded or truncated to whole ms as MKV stores them): all estimated exactly" + firstBad);
        check(VideoProbe.snapStd(23.847f, 0.0005f) <= 0 && Math.abs(VideoProbe.snapStd(23.9762f, 0.0005f) - 23.976f) < 1e-3, "FPS.snap",
            "snapping only to standard rates within 0.05 %: 23.847 (the old cut + seek result) is not passed off as a standard rate; 23.9762 -> 23.976");
    }

    // ------------------------------------------------------------------ item 3: themes
    static void themes() {
        UiTheme fr = UiTheme.presetNamed("Aqua Frost"), dp = UiTheme.presetNamed("Aqua Deep");
        check(fr != null && dp != null && fr.ribbon() && dp.ribbon()
                && Arrays.equals(fr.stops, new int[]{0xFF97BFE6, 0xFFA2CAE7, 0xFFCFDDE9, 0xFFA9C2E7, 0xFF858DB6, 0xFF79A1BD})
                && Arrays.equals(fr.panelStops, new int[]{0xFFA9C2E7, 0xFFB5D3E9, 0xFF858DB6})
                && Arrays.equals(dp.stops, new int[]{0xFF3C4175, 0xFF89A7D1, 0xFF7B81A3, 0xFF595884, 0xFF203692, 0xFF0F1834})
                && Arrays.equals(dp.panelStops, new int[]{0xFF203692, 0xFF1E2C6B, 0xFF0F1834})
                && (fr.sheen & 0xFFFFFF) == 0xE6EEF5 && fr.sheenAlpha == 0x8C && (dp.sheen & 0xFFFFFF) == 0x89A7D1 && dp.sheenAlpha == 0x73
                && fr.text == 0xFF1B2440 && dp.text == 0xFFEEF3FA, "THEME.aqua-exact",
            "Aqua Frost / Aqua Deep: the 6 button stops, 3 panel stops, sheen and text colours sampled from the marked areas, exactly");
        check(UiTheme.MAX_STOPS == 6 && UiTheme.RIBBON_ANGLE == 20f && fr.stops.length <= UiTheme.MAX_STOPS && dp.stops.length <= UiTheme.MAX_STOPS
                && UiTheme.positions(6).length == 6 && UiTheme.positions(6)[0] == 0f && UiTheme.positions(6)[5] == 1f, "THEME.ribbon-shape",
            "ribbon: at most 6 stops, evenly spaced (0..1), drawn at ~20 degrees plus the sheen band");
        String code = dp.encode();
        UiTheme back = UiTheme.decode(code);
        check(code.contains("|s=") && code.contains("|p=") && code.contains("|h=") && back != null && Arrays.equals(back.stops, dp.stops)
                && Arrays.equals(back.panelStops, dp.panelStops) && back.sheen == dp.sheen && back.sheenAlpha == dp.sheenAlpha && back.gradient == UiTheme.GRADIENT_RIBBON,
            "THEME.code-roundtrip", "theme code keeps the stops (s=), panel stops (p=) and sheen (h=): " + code.length() + " chars, decodes to the same theme");
        String v1 = code.substring(0, code.indexOf("|s="));
        UiTheme old = UiTheme.decode(v1);
        UiTheme ocean = UiTheme.PRESETS[0];
        UiTheme oc = UiTheme.decode(ocean.encode());
        check(old != null && old.stops == null && old.text == dp.text && oc != null && oc.accentA == ocean.accentA && oc.stops == null, "THEME.v1-compatible",
            "a 0.4.6 (v1) code without the new parts still decodes (2-colour theme, same colours); existing presets unchanged");
        UiTheme ed = dp.copy();
        ed.slot(0, 0xFF112233); ed.slot(1, 0xFF445566); ed.slot(2, 0xFF778899); ed.slot(3, 0xFFAABBCC);
        check(ed.stops[0] == 0xFF112233 && ed.stops[5] == 0xFF445566 && ed.stops[1] == dp.stops[1] && ed.panelStops[0] == 0xFF778899 && ed.panelStops[2] == 0xFFAABBCC
                && dp.stops[0] == 0xFF3C4175, "THEME.slot-edits",
            "editing 'gradient start / end' changes the first / last ribbon stop (middle stops kept; the preset itself untouched)");
        double fb = UiTheme.minContrast(fr.text, fr.stops), fp = UiTheme.minContrast(fr.text, fr.panelStops), db = UiTheme.minContrast(dp.text, dp.stops), dpn = UiTheme.minContrast(dp.text, dp.panelStops);
        check(fb >= 3.0 && fp >= 4.5 && dpn >= 4.5 && !fr.textShadow() && dp.textShadow() && db < 3.0, "THEME.contrast",
            String.format(java.util.Locale.US, "Frost text on buttons min %.2f:1, on panel %.2f:1 (no shadow needed); Deep on panel %.2f:1; Deep on its light #89A7D1 stop %.2f:1 "
                + "-> colours kept exactly, text and icons get a soft dark shadow", fb, fp, dpn, db));
        boolean others = true;
        for (UiTheme t : UiTheme.PRESETS) if (t.stops == null && t.textShadow()) others = false;
        check(others && UiTheme.PRESETS.length == 14, "THEME.presets", "14 presets; the shadow applies only to ribbon themes that need it");
    }

    // ------------------------------------------------------------------ item 5: controls
    static void controls() {
        ControlsLayout.Layout d = ControlsLayout.defaults();
        String desc = ControlsLayout.describe(d).values().toString();
        check(d.zones.get(ControlsLayout.TOP_LEFT).equals(Arrays.asList("back", "title"))
                && d.zones.get(ControlsLayout.TOP_RIGHT).equals(Arrays.asList("chapter", "sound", "audio", "subs", "details", "more"))
                && d.zones.get(ControlsLayout.CENTER).equals(Arrays.asList("rew", "play", "fwd"))
                && d.zones.get(ControlsLayout.BOTTOM_LEFT).equals(Arrays.asList("mode", "lock", "rotate", "speed", "repeat", "ab"))
                && d.zones.get(ControlsLayout.BOTTOM_RIGHT).equals(Arrays.asList("camera", "sync", "zoom", "pip", "fit", "sparkle", "hz"))
                && d.removed().isEmpty() && d.playDp == 76 && d.scaleTop == 100 && d.spacing == ControlsLayout.SPACING_NORMAL && !d.centred, "CTRL.default-is-0.4.6",
            "default layout == the 0.4.6 bars, button for button: " + desc);
        check(ControlsLayout.BUTTONS.length == 24, "CTRL.buttons", "24 customisable controls");

        // edits
        ControlsLayout.Config c = new ControlsLayout.Config();
        ControlsLayout.Layout l = c.landscape;
        boolean rm = l.remove("camera"), keep = !l.remove("back") && !l.remove("play") && !l.remove("more");
        boolean mv = l.place("speed", ControlsLayout.TOP_RIGHT, 0), mvPlay = l.place("play", ControlsLayout.BOTTOM_LEFT, 0), bad = l.place("title", ControlsLayout.CENTER, 0);
        boolean add = l.add("camera");
        check(rm && keep && mv && l.zones.get(ControlsLayout.TOP_RIGHT).get(0).equals("speed") && l.zoneOf("speed") == ControlsLayout.TOP_RIGHT
                && add && l.zoneOf("camera") == ControlsLayout.BOTTOM_RIGHT && !l.removed().contains("camera"), "CTRL.edit",
            "remove (camera -> More), back again with + (to its home zone), move speed to the top bar; Back / Play / More cannot be removed");
        check(ControlsLayout.mustKeep("back") && ControlsLayout.mustKeep("play") && ControlsLayout.mustKeep("more") && !ControlsLayout.mustKeep("camera")
                && (mvPlay == ControlsLayout.allowedIn("play", ControlsLayout.BOTTOM_LEFT)) && (bad == ControlsLayout.allowedIn("title", ControlsLayout.CENTER)), "CTRL.must-keep",
            "must-keep buttons can move but never be removed; zone rules honoured (play -> bottom bar " + mvPlay + ", title -> centre " + bad + ")");

        // code round trip / damaged code / repair
        l.scaleTop = 85; l.scaleBottom = 120; l.playDp = 96; l.spacing = ControlsLayout.SPACING_WIDE; l.centred = true;
        c.setSamePortrait(false);
        c.portrait.remove("hz");
        String code = c.encode();
        ControlsLayout.Config back = ControlsLayout.decode(code);
        check(ControlsLayout.isCode(code) && back.equals(c) && back.encode().equals(code) && code.startsWith(ControlsLayout.CODE_PREFIX), "CTRL.code-roundtrip",
            "layout code (" + code.length() + " chars) decodes to the same portrait + landscape layouts, sizes, spacing and alignment");
        boolean damagedOk = ControlsLayout.decode("PL1|garbage").equals(new ControlsLayout.Config()) && ControlsLayout.decode("").equals(new ControlsLayout.Config())
            && ControlsLayout.decode(null).equals(new ControlsLayout.Config()) && !ControlsLayout.isCode("hello");
        check(damagedOk, "CTRL.damaged-code", "an unreadable code gives the default layout (never a broken screen)");
        String noMore = new ControlsLayout.Config().encode().replace(",more", "").replace("rew,play,fwd", "rew,fwd");
        ControlsLayout.Config rep = ControlsLayout.decode(noMore);
        ControlsLayout.Layout rl = rep.landscape;
        check(rl.zoneOf("more") >= 0 && rl.zoneOf("play") >= 0 && rl.zoneOf("back") >= 0, "CTRL.repair", "a code missing Play / More gets them put back (must-keep repair)");
        String dup = new ControlsLayout.Config().encode().replace("tl:back,title", "tl:back,title,sound,zzz");
        ControlsLayout.Layout dl = ControlsLayout.decode(dup).landscape;
        int sounds = 0; for (List<String> z : dl.zones) for (String s : z) if (s.equals("sound")) sounds++;
        check(sounds == 1 && dl.zoneOf("zzz") < 0, "CTRL.repair-duplicates", "duplicate or unknown ids in a code are dropped");

        // overflow to More by width
        ControlsLayout.Fit f9 = ControlsLayout.fit(d, 900), f7 = ControlsLayout.fit(d, 700), f6 = ControlsLayout.fit(d, 600), f46 = ControlsLayout.fit(d, 460), f36 = ControlsLayout.fit(d, 360);
        boolean mustShown = true;
        for (float w : new float[]{900, 700, 600, 460, 360, 300, 200, 120}) {
            ControlsLayout.Fit f = ControlsLayout.fit(d, w);
            for (String id : new String[]{"back", "play", "more"}) mustShown &= f.isShown(id) && !f.overflow.contains(id);
            int total = f.overflow.size(); for (List<String> z : f.shown) total += z.size();
            mustShown &= total == 24;
        }
        check(f9.overflow.isEmpty() && f7.overflow.equals(Arrays.asList("hz")) && f6.overflow.equals(Arrays.asList("sparkle", "hz")) && f46.overflow.contains("details")
                && !f46.isShown("details") && f36.overflow.size() > f46.overflow.size() && f9.titleDp >= ControlsLayout.TITLE_MIN_DP && mustShown, "CTRL.overflow",
            "900 dp: all shown; 700: " + f7.overflow + " -> More; 600: " + f6.overflow + "; 460: " + f46.overflow + "; 360: " + f36.overflow.size()
                + " in More; Back / Play / More always shown; every button is either on a bar or in More");
        ControlsLayout.Fit back9 = ControlsLayout.fit(d, 900);
        check(back9.overflow.isEmpty(), "CTRL.overflow-returns", "buttons come back when there is room again (fit is computed from the layout + width each time)");

        // sizes
        check(ControlsLayout.clampScale(3) == ControlsLayout.SCALE_MIN && ControlsLayout.clampScale(999) == ControlsLayout.SCALE_MAX && ControlsLayout.clampScale(77) == 75
                && ControlsLayout.SCALE_MIN == 70 && ControlsLayout.SCALE_MAX == 150 && ControlsLayout.clampPlay(10) == 56 && ControlsLayout.clampPlay(500) == 120, "CTRL.size-clamps",
            "zone sizes 70-150 % in steps of 5; play button 56-120 dp");
        float small = ControlsLayout.drawnDp(ControlsLayout.BAR_BUTTON_DP, 70);
        check(small < 44 && ControlsLayout.touchDp(small) == 44f && ControlsLayout.touchDp(ControlsLayout.drawnDp(ControlsLayout.BAR_BUTTON_DP, 150)) > 60, "CTRL.touch-44dp",
            "a 70 % bar button is drawn " + small + " dp but keeps a 44 dp touch area");
        ControlsLayout.Layout big = d.copy(); big.scaleBottom = 150;
        check(ControlsLayout.fit(big, 700).overflow.size() > ControlsLayout.fit(d, 700).overflow.size(), "CTRL.size-overflow", "bigger buttons -> more of them move to More at the same width");

        // portrait / landscape
        ControlsLayout.Config pc = new ControlsLayout.Config();
        boolean sameDefault = pc.samePortrait && pc.forOrientation(true) == pc.forOrientation(false);
        pc.setSamePortrait(false);
        pc.forOrientation(true).remove("zoom");
        boolean separate = pc.forOrientation(true).zoneOf("zoom") < 0 && pc.forOrientation(false).zoneOf("zoom") >= 0;
        pc.setSamePortrait(true);
        boolean sameAgain = pc.forOrientation(true).zoneOf("zoom") >= 0 && pc.forOrientation(true).equals(pc.forOrientation(false));
        check(sameDefault && separate && sameAgain, "CTRL.portrait", "one layout for both orientations by default; switching it off gives portrait its own layout; switching back uses the landscape one");

        // undo
        ControlsLayout.Undo u = new ControlsLayout.Undo();
        ControlsLayout.Config uc = new ControlsLayout.Config();
        String s0 = uc.encode();
        u.push(uc.encode()); uc.landscape.remove("pip");
        u.push(uc.encode()); uc.landscape.playDp = 110;
        ControlsLayout.Config u1 = ControlsLayout.decode(u.undo()), u0 = ControlsLayout.decode(u.undo());
        for (int i = 0; i < 25; i++) u.push("PL1|" + i);
        check(u1.landscape.zoneOf("pip") < 0 && u1.landscape.playDp == 76 && u0.encode().equals(s0) && u.undo() != null && u.size() == ControlsLayout.Undo.MAX - 1, "CTRL.undo",
            "undo steps back one change at a time (keeps the last " + ControlsLayout.Undo.MAX + ")");
    }

    // ------------------------------------------------------------------ item 2: water orb
    static void orb() {
        int[] t = WaterOrb.texture();
        int W = WaterOrb.TEX_W, H = WaterOrb.TEX_H;
        long seam = 0, nb = 0; int maxSeam = 0, maxNb = 0;
        for (int y = 0; y < H; y++) {
            int d0 = cdiff(t[y * W], t[y * W + W - 1]);
            seam += d0; maxSeam = Math.max(maxSeam, d0);
            for (int x = 1; x < W; x++) { int dd = cdiff(t[y * W + x], t[y * W + x - 1]); nb += dd; maxNb = Math.max(maxNb, dd); }
        }
        double seamAvg = seam / (double) H, nbAvg = nb / (double) (H * (W - 1));
        check(Integer.bitCount(W) == 1 && seamAvg <= nbAvg * 2.5 + 1 && maxSeam <= maxNb, "ORB.seamless",
            String.format(java.util.Locale.US, "the %dx%d surface wraps without a seam: last -> first column differs by %.1f on average (neighbouring columns: %.1f)", W, H, seamAvg, nbAvg));
        boolean per = WaterOrb.shift(0) == 0 && WaterOrb.shift(1) == 0 && WaterOrb.shift(0.25) == WaterOrb.shift(1.25) && WaterOrb.shift(0.25) == WaterOrb.shift(-0.75)
            && WaterOrb.shift(0.5) == W / 2;
        check(per, "ORB.shift", "rotation phase -> texture shift is periodic (1 turn = full wrap), half a turn = half the texture");
        boolean lonOk = WaterOrb.longitudeIndex(0, 1) == 0 && WaterOrb.longitudeIndex(1, 0) == W / 4 && WaterOrb.longitudeIndex(-1, 0) == 3 * W / 4
            && WaterOrb.latitudeIndex(-1) == 0 && WaterOrb.latitudeIndex(1) == H - 1 && WaterOrb.latitudeIndex(0) == Math.round((H - 1) / 2f);
        check(lonOk, "ORB.sphere-mapping", "sphere mapping: front centre = longitude 0, right limb = 1/4 turn, left = 3/4; top / middle / bottom rows by latitude (bands bend like a ball)");

        // colours: the reference orb is blue (blue > red) apart from the pale foam stripes
        int blue = 0;
        for (int px : t) if ((px & 0xFF) >= ((px >> 16) & 0xFF)) blue++;
        check(blue >= t.length * 0.97, "ORB.palette", String.format(java.util.Locale.US, "%.1f %% of the surface is in the reference's blue palette (#BBD0E1 .. #3A4A73)", 100.0 * blue / t.length));

        // spin: one turn ~6 s, eases to a stop in 0.6 s, no jump after a pause
        WaterOrb.Spin s = new WaterOrb.Spin();
        s.playing = true;
        for (int i = 0; i < 60 * 12; i++) s.step(1 / 60f);
        double phase12 = s.phase;
        double turnsPerS = phase12 / (12.0 - WaterOrb.EASE_S / 2); // the first 0.6 s ramp up linearly
        s.playing = false;
        double p0 = s.phase;
        int frames = 0;
        while (s.step(1 / 60f) && frames < 1000) frames++;
        double coast = s.phase - p0;
        WaterOrb.Spin j = new WaterOrb.Spin(); j.playing = true; j.speed = 1f; j.step(5f);
        check(WaterOrb.TURN_S == 6f && Math.abs(turnsPerS - 1 / 6.0) < 0.002 && frames >= 34 && frames <= 37 && coast > 0 && coast < 0.06 && !s.moving() && j.phase <= 0.1 / 6 + 1e-9,
            "ORB.spin", String.format(java.util.Locale.US, "playing: %.4f turns/s (1 turn per %.2f s); pause: eases to a stop in %d frames at 60 Hz (0.6 s), coasting %.3f turn; a 5 s gap in drawing moves it at most 0.1 s", turnsPerS, 1 / turnsPerS, frames, coast));

        // cost: one table lookup per pixel
        WaterOrb o = new WaterOrb(192);
        for (int i = 0; i < 50; i++) o.render(i * 0.003);
        long best = Long.MAX_VALUE;
        for (int r = 0; r < 5; r++) { long t0 = System.nanoTime(); for (int i = 0; i < 100; i++) o.render(i * 0.0021); best = Math.min(best, (System.nanoTime() - t0) / 100); }
        int inside = 0; for (int i = 0; i < o.pixels.length; i++) if ((o.pixels[i] >>> 24) != 0) inside++;
        double frac = inside / (double) (192 * 192);
        check(best / 1e6 <= 1.0 && Math.abs(frac - Math.PI / 4) < 0.01, "ORB.cost",
            String.format(java.util.Locale.US, "192x192 body (largest size used) renders in %.3f ms per frame on this host (budget 1 ms); %.1f %% of the square is the disc", best / 1e6, frac * 100));
    }

    static int cdiff(int a, int b) { return Math.abs(((a >> 16) & 0xFF) - ((b >> 16) & 0xFF)) + Math.abs(((a >> 8) & 0xFF) - ((b >> 8) & 0xFF)) + Math.abs((a & 0xFF) - (b & 0xFF)); }

    // ------------------------------------------------------------------ wiring (source)
    static void wiring(File root) throws Exception {
        String P = "app/src/main/java/in/roomstage/player/";
        String pa = src(root, P + "PlayerActivity.java"), view = src(root, P + "WaterOrbView.java"), ed = src(root, P + "ControlsEditor.java"), prefs = src(root, P + "Prefs.java");
        int di = pa.indexOf("private String diagnostics()");
        String diag = di < 0 ? "" : pa.substring(di, pa.indexOf("\n    }\n", di)).replaceAll("//[^\n]*", ""); // code only, not comments
        check(di > 0 && !diag.contains("\"DSP") && !diag.contains("\"Layout") && !diag.contains("\"Boost") && !diag.contains("Top ON") && !diag.contains("LFE"), "OVERLAY.cleanup",
            "info overlay no longer has the DSP / Layout / Boost / 'Top ON · LFE' lines");
        check(pa.contains("boostLine()") && src(root, P + "VideoInfoText.java").length() > 0, "OVERLAY.values-kept", "the boost / layout values are still shown in Details -> This video -> Audio");
        check(view.contains("onVisibilityAggregated") && view.contains("isShown()") && view.contains("postInvalidateOnAnimation") && pa.contains("((WaterOrbView) playBig).setPlaying(playing)")
                && prefs.contains("playButtonStyle") && pa.contains("\"Play button: \""), "ORB.wiring",
            "the orb spins while playing and eases out on pause, draws only while visible (no frames with the controls hidden / in background); Look -> Play button: Water orb / Classic glass");
        check(pa.contains("ControlsLayout.decode(prefs.str(\"controlsLayout\"))") && pa.contains("prefs.putString(\"controlsLayout\"") && pa.contains("\"Customise controls\"")
                && pa.contains("panelExtras") && ed.contains("startDragAndDrop") && ed.contains("\"Undo\"") && ed.contains("\"Reset\"") && ed.contains("\"Copy code\"")
                && ed.contains("\"Paste code\"") && ed.contains("Use the same layout in portrait") && ed.contains("44 dp"), "CTRL.wiring",
            "layout saved per device, editor (Look -> Customise controls or long-press a bar) with drag & drop, tray, sizes, spacing, alignment, portrait, undo, reset, copy / paste; removed + overflowed buttons listed in More");
        String chip = pa.contains("Try Dolby Vision again") ? "ok" : "";
        check(!chip.isEmpty() && prefs.contains("\"dvauto:\"") && pa.contains("onDvInputEvent"), "DV.auto-hdr10-wiring",
            "letterbox data that cannot be fixed -> this video re-opens as full HDR10 (remembered per video), chip shown once, Details -> 'Try Dolby Vision again'");
    }
}
