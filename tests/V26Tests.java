import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.mkv.MatroskaExtractor;
import androidx.media3.extractor.text.DefaultSubtitleParserFactory;
import androidx.media3.extractor.ts.TsExtractor;
import androidx.media3.extractor.ts.TsPayloadReader;
import com.sun.net.httpserver.HttpServer;
import in.roomstage.player.BdTs;
import in.roomstage.player.Bluray;
import in.roomstage.player.Chapters;
import in.roomstage.player.DvCompat;
import in.roomstage.player.HttpSource;
import in.roomstage.player.M2tsStrip;
import in.roomstage.player.NaturalSort;
import in.roomstage.player.RsExtractorsFactory;
import in.roomstage.player.StreamLink;
import in.roomstage.player.VideoInfoText;
import in.roomstage.player.VideoProbe;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 0.2.6 host tests: Dolby Vision profile 7 relabel (real Media3 1.9.0 MatroskaExtractor), HDR10+/RPU scan, info lines,
 * Blu-ray MPLS/CLPI (fixtures written by tsMuxeR 2.7.0, an independent BD authoring tool), stream link helpers,
 * HTTP range source, natural sort.
 * Usage: V26Tests TESTS_DIR
 */
public class V26Tests {
    static int pass, fail;

    static void check(boolean ok, String name, String detail) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + name + ": " + detail);
    }

    static String md5(byte[] b) throws Exception {
        StringBuilder s = new StringBuilder();
        for (byte x : MessageDigest.getInstance("MD5").digest(b)) s.append(String.format("%02x", x));
        return s.toString();
    }

    static M2tsTests.Out runMkv(byte[] file, boolean wrapped) {
        Extractor ex = new MatroskaExtractor(new DefaultSubtitleParserFactory());
        if (wrapped) ex = VideoProbe.wrap(ex);
        M2tsTests.Out o = new M2tsTests.Out();
        String r = M2tsTests.run(ex, M2tsTests.bytes(file), file.length, o, 20000);
        if (!"ok".equals(r)) throw new RuntimeException(r);
        return o;
    }

    static M2tsTests.Track video(M2tsTests.Out o) {
        for (M2tsTests.Track t : o.tracks.values()) if (t.last != null && MimeTypes.isVideo(t.last.sampleMimeType)) return t;
        return null;
    }

    public static void main(String[] a) throws Exception {
        File dir = new File(a[0]);
        dv(dir);
        scan();
        info(dir);
        bluray(dir);
        stream();
        http(dir);
        sort();
        System.out.println("V26Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }

    // ------------------------------------------------------------------ Dolby Vision
    static void dv(File dir) throws Exception {
        int[] p7 = DvCompat.parse("dvhe.07.06"), p8 = DvCompat.parse("dvh1.08.09"), p10 = DvCompat.parse("dav1.10.01");
        check(p7 != null && p7[0] == 7 && p7[1] == 6 && p8[0] == 8 && p8[1] == 9 && p10[0] == 10 && DvCompat.parse("hvc1.2.4.L153.B0") == null && DvCompat.parse(null) == null
            && DvCompat.parse("dvhe.xx") == null, "DV.parse", "dvhe.07.06 -> 7/6, dvh1.08.09 -> 8/9, dav1.10.01 -> 10/1; hvc1/null/garbage -> none");

        byte[] f7 = Files.readAllBytes(new File(dir, "dv/dv7.mkv").toPath());
        DvCompat.enabled = true; DvCompat.deviceCanP7 = false;
        M2tsTests.Track raw = video(runMkv(f7, false));
        check(raw != null && MimeTypes.VIDEO_DOLBY_VISION.equals(raw.last.sampleMimeType) && "dvhe.07.06".equals(raw.last.codecs), "DV.media3-alone",
            "Media3 1.9.0 alone reports " + raw.last.sampleMimeType + " " + raw.last.codecs + " (no fallback for profile 7 -> sound only on phones without DV)");
        VideoProbe.reset();
        M2tsTests.Out wo = runMkv(f7, true);
        M2tsTests.Track w = video(wo);
        Format wf = w.last;
        boolean relabel = MimeTypes.VIDEO_H265.equals(wf.sampleMimeType) && wf.codecs == null && wf.customData instanceof DvCompat.Info
            && ((DvCompat.Info) wf.customData).profile == 7 && ((DvCompat.Info) wf.customData).level == 6
            && wf.colorInfo != null && wf.colorInfo.colorTransfer == C.COLOR_TRANSFER_ST2084 && wf.colorInfo.colorSpace == C.COLOR_SPACE_BT2020
            && wf.width == raw.last.width && wf.initializationData.size() == raw.last.initializationData.size()
            && Arrays.equals(wf.initializationData.get(0), raw.last.initializationData.get(0));
        check(relabel, "DV.p7-relabel", "with VideoProbe: " + wf.sampleMimeType + ", codecs " + wf.codecs + ", " + wf.customData + ", HDR10 colour info "
            + (wf.colorInfo == null ? "missing" : VideoInfoText.colorSpace(wf.colorInfo.colorSpace) + "/" + VideoInfoText.transfer(wf.colorInfo.colorTransfer))
            + ", hvcC unchanged (" + wf.initializationData.get(0).length + " B)");
        check(md5(raw.data.toByteArray()).equals(md5(w.data.toByteArray())) && raw.sizes.equals(w.sizes) && raw.times.equals(w.times), "DV.samples-untouched",
            raw.sizes.size() + " samples, data md5 " + md5(w.data.toByteArray()).substring(0, 12) + " identical with and without the probe (sizes + times too)");
        check(VideoProbe.current.scanned == Math.min(VideoProbe.SCAN_SAMPLES, raw.sizes.size()) && !VideoProbe.current.hdr10plus, "DV.scan-count",
            "probe looked at the first " + VideoProbe.current.scanned + " frames (no HDR10+ in this file -> none reported)");

        DvCompat.deviceCanP7 = true;
        Format keepDev = video(runMkv(f7, true)).last;
        DvCompat.deviceCanP7 = false; DvCompat.enabled = false;
        Format keepOff = video(runMkv(f7, true)).last;
        DvCompat.enabled = true;
        check(MimeTypes.VIDEO_DOLBY_VISION.equals(keepDev.sampleMimeType) && MimeTypes.VIDEO_DOLBY_VISION.equals(keepOff.sampleMimeType), "DV.p7-guards",
            "unchanged when the phone has a profile 7 DV decoder (" + keepDev.sampleMimeType + ") and when the option is off (" + keepOff.sampleMimeType + ")");

        Format f5 = video(runMkv(Files.readAllBytes(new File(dir, "dv/dv5.mkv").toPath()), true)).last;
        Format f8 = video(runMkv(Files.readAllBytes(new File(dir, "dv/dv8.mkv").toPath()), true)).last;
        check(MimeTypes.VIDEO_DOLBY_VISION.equals(f5.sampleMimeType) && "dvhe.05.06".equals(f5.codecs) && MimeTypes.VIDEO_DOLBY_VISION.equals(f8.sampleMimeType) && "dvhe.08.06".equals(f8.codecs),
            "DV.p5-p8-untouched", "profile 5 stays " + f5.codecs + " (IPT base layer: never sent to HEVC), profile 8 stays " + f8.codecs + " (Media3's own fallback)");
        String m5 = DvCompat.unsupportedMessage(f5);
        check(m5.contains("profile 5") && m5.contains("Dolby Vision decoder") && DvCompat.describe(wf).contains("HDR10 base layer"), "DV.messages",
            "P5: \"" + m5.substring(0, 60) + "…\"; P7: \"" + DvCompat.describe(wf) + "\"");

        // Blu-ray DOVI descriptor (PMT): EL PID skipped, BL kept
        byte[] el = {(byte) 0xB0, 5, 1, 0, (byte) 0x0E, (byte) 0x36, 0x10}; // profile 7 level 6 rpu 1 el 1 bl 0
        byte[] bl = {(byte) 0xB0, 5, 1, 0, (byte) 0x0E, (byte) 0x37, 0x60}; // ... bl 1
        int[] de = BdTs.dovi(el), db = BdTs.dovi(bl);
        VideoProbe.reset();
        BdTs.PayloadReaderFactory pf = new BdTs.PayloadReaderFactory();
        TsPayloadReader rEl = pf.createPayloadReader(TsExtractor.TS_STREAM_TYPE_H265, new TsPayloadReader.EsInfo(TsExtractor.TS_STREAM_TYPE_H265, null, 0, null, el));
        TsPayloadReader rBl = pf.createPayloadReader(TsExtractor.TS_STREAM_TYPE_H265, new TsPayloadReader.EsInfo(TsExtractor.TS_STREAM_TYPE_H265, null, 0, null, bl));
        TsPayloadReader rPlain = pf.createPayloadReader(TsExtractor.TS_STREAM_TYPE_H265, new TsPayloadReader.EsInfo(TsExtractor.TS_STREAM_TYPE_H265, null, 0, null, new byte[0]));
        check(de != null && de[0] == 7 && de[1] == 6 && de[4] == 0 && db[4] == 1 && rEl == null && rBl != null && rPlain != null && VideoProbe.current.bdDovi != null
            && VideoProbe.current.bdDovi.contains("skipped"), "DV.bd-descriptor",
            "DOVI descriptor parsed (profile " + de[0] + " level " + de[1] + "); enhancement-layer PID gets no reader, base layer and plain HEVC do; info: " + VideoProbe.current.bdDovi);
    }

    // ------------------------------------------------------------------ HDR10+ / RPU scan (synthetic access units)
    static byte[] nal(int type, byte[] payload) {
        byte[] n = new byte[2 + payload.length];
        n[0] = (byte) (type << 1); n[1] = 1;
        System.arraycopy(payload, 0, n, 2, payload.length);
        return n;
    }

    static byte[] lp(byte[]... nals) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] n : nals) { o.write(n.length >>> 24); o.write(n.length >>> 16); o.write(n.length >>> 8); o.write(n.length); o.write(n, 0, n.length); }
        return o.toByteArray();
    }

    static byte[] annexB(byte[]... nals) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] n : nals) { o.write(0); o.write(0); o.write(0); o.write(1); o.write(n, 0, n.length); }
        return o.toByteArray();
    }

    static void scan() {
        byte[] t35 = {(byte) 0xB5, 0x00, 0x3C, 0x00, 0x01, 0x04, 0x01, 0x40, 0x00, 0x0C, (byte) 0x80};
        byte[] sei = new byte[2 + t35.length + 1];
        sei[0] = 4; sei[1] = (byte) t35.length; System.arraycopy(t35, 0, sei, 2, t35.length); sei[sei.length - 1] = (byte) 0x80;
        byte[] slice = nal(1, new byte[]{0x55, 0x66, 0x77});
        VideoProbe.Result r1 = new VideoProbe.Result();
        VideoProbe.scanHevc(lp(nal(35, new byte[]{0x10}), nal(39, sei), slice), 999, r1);
        // same, with an emulation-prevention byte inside the SEI (00 00 03) and a leading user-data SEI (payload 5)
        byte[] sei2 = {5, 3, 0, 0, 3, 1, 4, (byte) t35.length, (byte) 0xB5, 0x00, 0x3C, 0x00, 0x01, 0x04, 0x01, 0x40, 0x00, 0x0C, (byte) 0x80, (byte) 0x80};
        VideoProbe.Result r2 = new VideoProbe.Result();
        byte[] au2 = annexB(nal(39, sei2), slice);
        VideoProbe.scanHevc(au2, au2.length, r2);
        byte[] other = t35.clone(); other[2] = 0x31; // provider 0x0031 (not Samsung) -> not HDR10+
        byte[] sei3 = sei.clone(); System.arraycopy(other, 0, sei3, 2, other.length);
        VideoProbe.Result r3 = new VideoProbe.Result();
        byte[] au3 = lp(nal(39, sei3), nal(62, new byte[]{1, 2}), nal(63, new byte[]{3}));
        VideoProbe.scanHevc(au3, au3.length, r3);
        byte[] au1 = lp(nal(35, new byte[]{0x10}), nal(39, sei), slice);
        VideoProbe.Result r1b = new VideoProbe.Result(); VideoProbe.scanHevc(au1, au1.length, r1b);
        check(r1b.hdr10plus && r2.hdr10plus && !r3.hdr10plus && r3.dvRpu && r3.dvEl && !r1b.dvRpu, "SCAN.hevc",
            "HDR10+ SEI found (length-prefixed, and Annex B with 00 00 03 + a preceding SEI); other T.35 provider ignored; DV RPU (NAL 62) / EL (NAL 63) seen");
        // AV1: temporal delimiter + metadata OBU (type 5, has_size) with metadata_type 4 (ITU-T T.35)
        byte[] md = new byte[1 + t35.length];
        md[0] = 4; System.arraycopy(t35, 0, md, 1, t35.length);
        ByteArrayOutputStream av = new ByteArrayOutputStream();
        av.write(0x12); av.write(0); // OBU_TEMPORAL_DELIMITER, size 0
        av.write((5 << 3) | 2); av.write(md.length); av.write(md, 0, md.length);
        av.write((6 << 3) | 2); av.write(2); av.write(9); av.write(9); // frame OBU
        byte[] tu = av.toByteArray();
        VideoProbe.Result ra = new VideoProbe.Result(); VideoProbe.scanAv1(tu, tu.length, ra);
        byte[] tu2 = tu.clone(); tu2[5] = 0x26; // break the provider code
        VideoProbe.Result rb = new VideoProbe.Result(); VideoProbe.scanAv1(tu2, tu2.length, rb);
        check(ra.hdr10plus && !rb.hdr10plus, "SCAN.av1", "HDR10+ metadata OBU found in an AV1 temporal unit; a broken provider code is not reported");
    }

    // ------------------------------------------------------------------ info lines
    static void info(File dir) throws Exception {
        VideoProbe.reset();
        M2tsTests.Track t = video(runMkv(Files.readAllBytes(new File(dir, "dv/hdr.mkv").toPath()), true));
        Format f = t.last;
        String s = VideoInfoText.lines(f, VideoProbe.current, "HDR10 HLG", "yes (2.1× headroom)");
        boolean ok = s.contains("10-bit (Main 10)") && s.contains("BT.2020") && s.contains("limited range") /* 0.2.6.1: range from the SPS VUI (was "range not signalled") */ && s.contains("PQ (HDR10)")
            && s.contains("HDR10+: no") && s.contains("Display: HDR HDR10 HLG") && s.contains("showing HDR now: yes") && !s.contains("Blu-ray");
        check(ok, "INFO.hdr10", s.replace("\n", " | "));
        // Media3's 25-byte static HDR info (little endian): mastering 1000 nits, MaxCLL 1000, MaxFALL 400
        java.nio.ByteBuffer hb = java.nio.ByteBuffer.allocate(25).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        hb.put((byte) 0); for (int i = 0; i < 8; i++) hb.putShort((short) 1000); hb.putShort((short) 1000).putShort((short) 50).putShort((short) 1000).putShort((short) 400);
        String st = VideoInfoText.staticHdr(hb.array());
        check(st.equals("mastering 1000 nits · MaxCLL 1000 · MaxFALL 400") && VideoInfoText.staticHdr(new byte[3]).isEmpty(), "INFO.static-hdr", st);
        Format sdr = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).setCodecs("avc1.640028").build();
        String s2 = VideoInfoText.lines(sdr, new VideoProbe.Result(), "", "no");
        check(s2.contains("8-bit (High)") && s2.contains("not signalled") && s2.contains("SDR only") && !s2.contains("showing HDR"), "INFO.sdr", s2.replace("\n", " | "));
        Format av1 = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_AV1).setCodecs("av01.0.08M.10").build();
        check(VideoInfoText.bitDepth(av1) == 10 && VideoInfoText.profile(new Format.Builder().setCodecs("avc1.6E0028").build()).equals("High 10"), "INFO.codecs",
            "av01.0.08M.10 -> 10-bit; avc1.6E -> High 10");
    }

    // ------------------------------------------------------------------ Blu-ray
    static byte[] read(File f) throws Exception { return Files.readAllBytes(f.toPath()); }

    static void bluray(File dir) throws Exception {
        File bd = new File(dir, "bluray/multi/BDMV");
        Bluray.Playlist pl = Bluray.parseMpls("00800.mpls", read(new File(bd, "PLAYLIST/00800.mpls")));
        StringBuilder d = new StringBuilder();
        for (Bluray.PlayItem p : pl.items) d.append(p.clip).append(' ').append(p.durationMs()).append(" ms; ");
        boolean items = pl.items.size() == 3 && pl.items.get(0).clip.equals("00800") && pl.items.get(2).clip.equals("00802") && Math.abs(pl.durationMs() - 30030) < 300;
        check(items, "BD.mpls-items", "tsMuxeR playlist split every 12 s: " + d + "total " + Bluray.fmt(pl.durationMs()));
        List<Chapters.Chapter> ch = pl.chapters();
        long[] want = {0, 5000, 14500, 27000};
        boolean chOk = ch.size() == want.length;
        StringBuilder cs = new StringBuilder();
        for (int i = 0; i < ch.size(); i++) { cs.append(ch.get(i).startMs).append(' '); if (chOk && Math.abs(ch.get(i).startMs - want[i]) > 50) chOk = false; }
        check(chOk, "BD.chapters", "marks -> chapters at " + cs + "ms (authored 0 / 5 / 14.5 / 27 s), across play items");
        // clip times from CLPI, against what Media3's TsExtractor actually delivers from each .m2ts
        StringBuilder ct = new StringBuilder();
        boolean timesOk = true;
        for (Bluray.PlayItem p : pl.items) {
            long[] t = Bluray.clipTimes(read(new File(bd, "CLIPINF/" + p.clip + ".clpi")));
            if (t == null) { timesOk = false; ct.append(p.clip).append(" no clpi; "); continue; }
            File m2 = new File(bd, "STREAM/" + p.clip + ".m2ts");
            RandomAccessFile rf = new RandomAccessFile(m2, "r");
            long logical = M2tsStrip.logicalOf(rf.length());
            TsExtractor ex = RsExtractorsFactory.createBdTsExtractor(new DefaultSubtitleParserFactory(), true);
            M2tsTests.Out o = new M2tsTests.Out();
            String r = M2tsTests.run(ex, pos -> new M2tsTests.StrippedFile(rf, pos), logical, o, 30000);
            M2tsTests.Track v = o.byMime(MimeTypes.VIDEO_H264);
            long first = v == null ? -1 : Collections.min(v.times), last = v == null ? -1 : Collections.max(v.times);
            long clipMs = (t[1] - t[0]) / 45, mediaMs = (last - first) / 1000 + 42;
            long[] clip = Bluray.clipping(p, t);
            boolean ok = "ok".equals(r) && v != null && p.in == t[0] && Math.abs(clipMs - mediaMs) <= 60 && clip == null && Math.abs(p.durationMs() - clipMs) <= 60;
            timesOk &= ok;
            ct.append(String.format(Locale.US, "%s: CLPI %d ms, extracted %d ms, IN=start %b, clipping %s; ", p.clip, clipMs, mediaMs, p.in == t[0], clip == null ? "none" : Arrays.toString(clip)));
            rf.close();
        }
        check(timesOk, "BD.clip-times", ct.toString());
        // clipping math (play item using part of a clip)
        Bluray.PlayItem part = Bluray.parseMpls("x", read(new File(bd, "PLAYLIST/00800.mpls"))).items.get(0);
        long[] clipT = {part.in - 45 * 10_000, part.out + 45 * 20_000};
        long[] c = Bluray.clipping(part, clipT);
        check(c != null && c[0] == 10_000 && c[1] == 10_000 + part.durationMs(), "BD.clipping",
            "item starting 10 s into its clip and ending 20 s before its end -> clip " + Arrays.toString(c) + " ms");
        // single-clip disc: chapters for the .m2ts opened directly, title list
        File sd = new File(dir, "bluray/single/BDMV");
        Bluray.Playlist sp = Bluray.parseMpls("00000.mpls", read(new File(sd, "PLAYLIST/00000.mpls")));
        Bluray.Playlist found = Bluray.forSingleClip(Arrays.asList(pl, sp), Bluray.clipId("00000.m2ts"));
        List<Chapters.Chapter> sc = found == null ? Collections.emptyList() : found.chapters();
        check(found == sp && sc.size() == 3 && Math.abs(sc.get(1).startMs - 7000) < 50 && Math.abs(sc.get(2).startMs - 21000) < 50 && Bluray.clipId("00800.m2ts").equals("00800") && Bluray.clipId("movie.mkv") == null,
            "BD.single-clip", "00000.m2ts -> playlist " + (found == null ? "none" : found.name) + " with chapters " + sc);
        List<Bluray.Playlist> titles = Bluray.titles(Arrays.asList(sp, pl, Bluray.parseMpls("00801.mpls", read(new File(bd, "PLAYLIST/00800.mpls")))), 10_000);
        List<String> tn = new ArrayList<>(); for (Bluray.Playlist x : titles) tn.add(x.name);
        check(titles.size() == 2 && titles.get(0).durationMs() >= titles.get(1).durationMs() && tn.contains("00000.mpls") && (tn.contains("00800.mpls") ^ tn.contains("00801.mpls")), "BD.titles",
            "longest first, the identical copy (00801 = 00800) merged: " + tn + " " + Bluray.fmt(titles.get(0).durationMs()));
        boolean bad = false;
        try { Bluray.parseMpls("bad", new byte[100]); } catch (IllegalArgumentException e) { bad = true; }
        byte[] trunc = Arrays.copyOf(read(new File(bd, "PLAYLIST/00800.mpls")), 90);
        boolean badT = false;
        try { Bluray.parseMpls("t", trunc); } catch (IllegalArgumentException e) { badT = true; }
        check(bad && badT && Bluray.clipTimes(new byte[50]) == null, "BD.guards", "garbage / truncated playlists rejected with IllegalArgumentException, bad clpi -> null");
    }

    // ------------------------------------------------------------------ stream links
    static void stream() {
        String tor = "http://127.0.0.1:11470/6366e0a6d44d49c8fa09c04669375c024e42bf7e/3";
        String deb = "https://abc.download.real-debrid.com/d/TOKEN123/Some.Movie.2019.2160p.UHD.mkv?x=1";
        boolean keys = StreamLink.resumeKey(tor, "Movie").equals(tor)
            && StreamLink.resumeKey(deb, "Some Movie (2019)").equals("stream:some movie (2019)")
            && StreamLink.resumeKey(deb, null).equals("stream-file:some.movie.2019.2160p.uhd.mkv")
            && StreamLink.resumeKey("https://cdn.x/play?id=5&tok=9", null).equals("https://cdn.x/play")
            && StreamLink.resumeKey("content://a/b", null).equals("content://a/b");
        check(keys, "STREAM.resume-key", "torrent link kept as is; debrid -> title, else file name, else link without query; local files unchanged");
        check(StreamLink.displayTitle(deb, null).equals("Some.Movie.2019.2160p.UHD.mkv") && StreamLink.displayTitle(tor, null).startsWith("Stremio stream")
            && StreamLink.displayTitle(tor, " Dune ").equals("Dune") && StreamLink.fileName("https://h/a%20b.mkv").equals("a b.mkv"), "STREAM.title",
            "\"" + StreamLink.displayTitle(deb, null) + "\", \"" + StreamLink.displayTitle(tor, null) + "\", decoded %20");
        check("text/vtt".equals(StreamLink.subtitleMime("http://127.0.0.1:11470/subtitles.vtt?from=http://x/y.srt")) && "application/x-subrip".equals(StreamLink.subtitleMime("a.SRT"))
            && "text/x-ssa".equals(StreamLink.subtitleMime("b.ass")) && StreamLink.subtitleMime("http://h/sub/123") == null, "STREAM.sub-mime", "vtt (Stremio proxy), srt, ass; unknown -> null");
        Map<String, String> h = StreamLink.headers(new String[]{"Referer", "https://x/", "Bad\nName", "v", "Cookie", "a=b\r\nX: y", "Odd"});
        check(h.size() == 1 && "https://x/".equals(h.get("Referer")), "STREAM.headers", "header pairs taken, CR/LF injection and odd entries dropped: " + h);
        check(StreamLink.position(65000) == 65000 && StreamLink.position(65000L) == 65000 && StreamLink.position("12") == 12 && StreamLink.position(-5) == 0 && StreamLink.position(null) == 0
            && StreamLink.isHttp("HTTPS://x") && !StreamLink.isHttp("content://x") && StreamLink.isLocalServer(tor) && !StreamLink.isLocalServer(deb), "STREAM.extras",
            "position int/long/string, negatives -> 0; http/local-server detection");
    }

    // ------------------------------------------------------------------ http range source (chapters of a stream)
    static void http(File dir) throws Exception {
        File mkv = new File(dir, "chapters/chapters.mkv");
        if (!mkv.exists()) { File[] l = new File(dir, "chapters").listFiles((x, n) -> n.endsWith(".mkv")); mkv = l[0]; }
        final byte[] body = read(mkv);
        final AtomicLong served = new AtomicLong();
        HttpServer srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        srv.createContext("/range", ex -> {
            String r = ex.getRequestHeaders().getFirst("Range");
            long s = 0, e = body.length - 1;
            if (r != null && r.startsWith("bytes=")) { String[] p = r.substring(6).split("-"); s = Long.parseLong(p[0]); if (p.length > 1 && !p[1].isEmpty()) e = Math.min(e, Long.parseLong(p[1])); }
            int n = (int) (e - s + 1);
            ex.getResponseHeaders().add("Content-Range", "bytes " + s + "-" + e + "/" + body.length);
            ex.sendResponseHeaders(206, n);
            try (OutputStream o = ex.getResponseBody()) { o.write(body, (int) s, n); }
            served.addAndGet(n);
        });
        srv.createContext("/norange", ex -> {
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream o = ex.getResponseBody()) { o.write(body); } catch (Exception ignored) { }
        });
        srv.start();
        try {
            String base = "http://127.0.0.1:" + srv.getAddress().getPort();
            List<Chapters.Chapter> local = Chapters.read(new Chapters.Source() {
                public long length() { return body.length; }
                public int read(long pos, byte[] b, int off, int len) { if (pos >= body.length) return -1; int k = (int) Math.min(len, body.length - pos); System.arraycopy(body, (int) pos, b, off, k); return k; }
            });
            HttpSource hs = new HttpSource(base + "/range", null, 5000);
            List<Chapters.Chapter> remote = Chapters.read(hs);
            check(!local.isEmpty() && local.toString().equals(remote.toString()) && hs.requests() <= HttpSource.MAX_REQUESTS, "HTTP.chapters",
                remote.size() + " chapters over HTTP Range identical to the local read, " + hs.requests() + " requests, " + served.get() + " of " + body.length + " bytes");
            HttpSource nr = new HttpSource(base + "/norange", null, 5000);
            List<Chapters.Chapter> none = Chapters.read(nr);
            check(none.isEmpty(), "HTTP.no-range", "server without Range support -> no chapters, nothing more requested (" + nr.requests() + " request)");
        } finally { srv.stop(0); }
    }

    // ------------------------------------------------------------------ natural sort
    static void sort() {
        List<String> l = new ArrayList<>(Arrays.asList("Show S01E10.mkv", "show s01e2.mkv", "Show S01E01.mkv", "Show S01E1.mkv", "Show S02E01.mkv", "Extras", "show s01e03.mkv", "10 Things.mkv", "9 Songs.mkv"));
        l.sort(NaturalSort.INSTANCE);
        List<String> want = Arrays.asList("9 Songs.mkv", "10 Things.mkv", "Extras", "Show S01E1.mkv", "Show S01E01.mkv", "show s01e2.mkv", "show s01e03.mkv", "Show S01E10.mkv", "Show S02E01.mkv");
        check(l.equals(want), "SORT.natural", l.toString());
        long big = 0; // numbers longer than a long must not overflow
        List<String> b = new ArrayList<>(Arrays.asList("a99999999999999999999b", "a100000000000000000000b", "a5b"));
        b.sort(NaturalSort.INSTANCE);
        check(b.get(0).equals("a5b") && b.get(2).equals("a100000000000000000000b") && big == 0, "SORT.long-numbers", b.toString());
    }
}
