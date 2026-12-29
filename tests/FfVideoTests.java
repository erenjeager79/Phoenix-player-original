import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.decoder.VideoDecoderOutputBuffer;
import androidx.media3.extractor.text.DefaultSubtitleParserFactory;
import androidx.media3.extractor.ts.TsExtractor;

import in.roomstage.player.M2tsStrip;
import in.roomstage.player.RsExtractorsFactory;
import in.roomstage.player.video.FfVideo;
import in.roomstage.player.video.FfVideoDecoder;
import in.roomstage.player.video.FfVideoRenderer;
import in.roomstage.player.video.FfVideoTestHooks;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 0.2.7 host tests of the player's own FFmpeg video decoder: the REAL libroomstageVideo glue (rs_video.c) built for x86_64
 * against the same FFmpeg 7.1.1 configuration as the APK, driven through the REAL FfVideoDecoder (Media3 Decoder API,
 * worker thread, flush). Every decoded picture is compared (md5 of the planes, as FFmpeg's framemd5) with the ffmpeg CLI:
 *  - VC-1 1080i Blu-ray excerpt, access units cut by the app's own BD TS reader (Media3 TsExtractor + BdTs.Vc1Reader)
 *  - MPEG-2 1080i, H.264 1080i (PAFF/MBAFF by x264, 2 frame threads), MPEG-2 720p
 *  - with bwdif (send_field, interlaced frames only) against "ffmpeg -vf bwdif=mode=send_field:parity=auto:deint=interlaced"
 * Usage: FfVideoTests <tests-dir> <ffmpeg> <generated-samples-dir>
 */
public class FfVideoTests {
    static int pass, fail;

    static void check(boolean ok, String name, String detail) {
        System.out.println((ok ? "PASS " : "FAIL ") + name + ": " + detail);
        if (ok) pass++; else fail++;
    }

    static final class Au { byte[] b; long t; boolean key; Au(byte[] b, long t, boolean key) { this.b = b; this.t = t; this.key = key; } }

    static final class Result { List<String> md5 = new ArrayList<>(); List<Long> pts = new ArrayList<>(); boolean eos; String err; long ms; }

    /** Feeds access units through FfVideoDecoder exactly like Media3's DecoderVideoRenderer does (dequeue/queue/dequeue). */
    static Result decode(Format f, String codec, List<Au> aus, int threads, boolean deint, int flushAt, int resumeAt) throws Exception {
        Result r = new Result();
        long t0 = System.nanoTime();
        FfVideoDecoder d = new FfVideoDecoder(f, codec, threads, deint, 4 << 20);
        try {
            int i = 0;
            boolean eosQueued = false;
            long idle = 0;
            while (!r.eos) {
                boolean progress = false;
                if (!eosQueued) {
                    DecoderInputBuffer in = d.dequeueInputBuffer();
                    if (in != null) {
                        if (i == flushAt && flushAt >= 0) { // seek: flush, continue at resumeAt
                            d.flush();
                            i = resumeAt;
                            flushAt = -1;
                            r.md5.add("FLUSH");
                            r.pts.add(-1L);
                            in = d.dequeueInputBuffer();
                            if (in == null) continue;
                        }
                        if (i < aus.size()) {
                            Au a = aus.get(i++);
                            in.ensureSpaceForWrite(a.b.length);
                            in.data.put(a.b);
                            in.timeUs = a.t;
                            if (a.key) in.addFlag(C.BUFFER_FLAG_KEY_FRAME);
                            in.flip();
                        } else { in.addFlag(C.BUFFER_FLAG_END_OF_STREAM); eosQueued = true; }
                        d.queueInputBuffer(in);
                        progress = true;
                    }
                }
                VideoDecoderOutputBuffer o = d.dequeueOutputBuffer();
                if (o != null) {
                    progress = true;
                    if (o.isEndOfStream()) r.eos = true;
                    else if (!o.shouldBeSkipped) { r.md5.add(md5(d.planes(o))); r.pts.add(o.timeUs); if (peek != null) peek.accept(d, o); }
                    o.release();
                }
                if (!progress) { Thread.sleep(1); if (++idle > 20000) { r.err = "stalled"; break; } } else idle = 0;
            }
        } catch (Exception e) {
            r.err = String.valueOf(e);
        } finally {
            d.release();
        }
        r.ms = (System.nanoTime() - t0) / 1_000_000;
        return r;
    }

    /** 0.3.0: look at each picture before it is released (YV12 conversion checks). */
    static java.util.function.BiConsumer<FfVideoDecoder, VideoDecoderOutputBuffer> peek;

    static String md5(byte[] b) throws Exception {
        byte[] h = MessageDigest.getInstance("MD5").digest(b);
        StringBuilder s = new StringBuilder();
        for (byte x : h) s.append(String.format("%02x", x));
        return s.toString();
    }

    static String refPixFmt = "yuv420p";

    static List<String> ref(String ff, String file, boolean deint) throws Exception {
        List<String> cmd = new ArrayList<>(List.of(ff, "-v", "error", "-i", file, "-map", "0:v:0", "-fps_mode", "passthrough"));
        if (deint) cmd.addAll(List.of("-vf", "bwdif=mode=send_field:parity=auto:deint=interlaced"));
        cmd.addAll(List.of("-pix_fmt", refPixFmt, "-f", "framemd5", "-"));
        Process p = new ProcessBuilder(cmd).start();
        List<String> out = new ArrayList<>();
        try (java.io.BufferedReader br = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()))) {
            for (String l; (l = br.readLine()) != null; ) if (!l.startsWith("#")) out.add(l.substring(l.lastIndexOf(',') + 1).trim());
        }
        p.waitFor();
        return out;
    }

    static boolean increasing(List<Long> p) { for (int i = 1; i < p.size(); i++) if (p.get(i) <= p.get(i - 1)) return false; return true; }

    static void compare(String name, Result mine, List<String> ref, int threads, boolean deint) { compare(name, mine, ref, threads, deint, 0); }

    /** tail: pictures ffmpeg may have beyond ours (the TS reader emits an access unit when the next one starts, so the excerpt's cut-off last unit is not delivered). */
    static void compare(String name, Result mine, List<String> ref, int threads, boolean deint, int tail) {
        // with a cut-off tail our last pictures were made without the unit ffmpeg still had (bwdif looks one frame ahead)
        int n = Math.min(mine.md5.size(), ref.size()) - (mine.md5.size() < ref.size() ? tail : 0), same = 0;
        for (int i = 0; i < n; i++) if (mine.md5.get(i).equals(ref.get(i))) same++;
        boolean ok = mine.err == null && mine.eos && n > 10 && same == n && mine.md5.size() <= ref.size() && mine.md5.size() >= ref.size() - tail && increasing(mine.pts);
        check(ok, name, same + "/" + n + " pictures identical to the ffmpeg CLI (ours " + mine.md5.size() + ", ffmpeg " + ref.size() + ")"
            + (deint ? ", bwdif one picture per field" : "") + ", threads " + threads + ", pts increasing " + increasing(mine.pts)
            + ", " + mine.ms + " ms" + (mine.err != null ? ", error " + mine.err : ""));
    }

    /** VC-1 access units as the app gets them: Media3 TsExtractor + the app's BD reader on the real excerpt. */
    static Format vc1Format;

    static List<Au> vc1Units(String path) throws Exception {
        RandomAccessFile f = new RandomAccessFile(path, "r");
        long logical = M2tsStrip.logicalOf(f.length());
        TsExtractor ex = RsExtractorsFactory.createBdTsExtractor(new DefaultSubtitleParserFactory(), true);
        List<Au> aus = new ArrayList<>();
        M2tsTests.Out o = new M2tsTests.Out() {
            @Override public androidx.media3.extractor.TrackOutput track(int id, int type) {
                return tracks.computeIfAbsent(id, k -> type != C.TRACK_TYPE_VIDEO ? new M2tsTests.Track(k) : new M2tsTests.Track(k) {
                    final java.io.ByteArrayOutputStream cur = new java.io.ByteArrayOutputStream();
                    @Override void write(byte[] b, int off, int n) { cur.write(b, off, n); }
                    @Override public void format(Format fm) { super.format(fm); vc1Format = fm; }
                    @Override public void sampleMetadata(long t, int fl, int size, int off, androidx.media3.extractor.TrackOutput.CryptoData c) {
                        super.sampleMetadata(t, fl, size, off, c);
                        aus.add(new Au(cur.toByteArray(), t, (fl & C.BUFFER_FLAG_KEY_FRAME) != 0));
                        cur.reset();
                    }
                });
            }
        };
        String r = M2tsTests.run(ex, p -> new M2tsTests.StrippedFile(f, p), logical, o, 120000);
        if (!"ok".equals(r)) throw new IllegalStateException(r);
        return aus;
    }

    /** Other samples: the test-only demuxer inside the host library (libavformat; never in the APK). */
    static String demuxCodec;

    static Format demux(String path, List<Au> out) {
        Object[] info = new Object[3];
        long h = FfVideoTestHooks.demuxOpen(path, info);
        if (h == 0) throw new IllegalStateException("demux open " + path);
        ByteBuffer buf = ByteBuffer.allocateDirect(8 << 20);
        long[] meta = new long[2];
        for (;;) {
            int n = FfVideoTestHooks.demuxRead(h, buf, meta);
            if (n < 0) break;
            byte[] b = new byte[n];
            buf.position(0);
            buf.get(b);
            buf.clear();
            out.add(new Au(b, meta[0], meta[1] != 0));
        }
        FfVideoTestHooks.demuxClose(h);
        demuxCodec = (String) info[0];
        String[] wh = ((String) info[2]).split("x");
        String mime = "h264".equals(demuxCodec) ? MimeTypes.VIDEO_H264 : "vc1".equals(demuxCodec) ? MimeTypes.VIDEO_VC1 : MimeTypes.VIDEO_MPEG2;
        byte[] ex = (byte[]) info[1];
        Format.Builder fb = new Format.Builder().setSampleMimeType(mime).setWidth(Integer.parseInt(wh[0])).setHeight(Integer.parseInt(wh[1]));
        if (ex != null && ex.length > 0) fb.setInitializationData(List.of(ex));
        return fb.build();
    }

    /** AV1 access units + format exactly as the app gets them from an MKV: Media3's MatroskaExtractor. */
    static Format mkvUnits(String path, List<Au> out) throws Exception {
        byte[] file = java.nio.file.Files.readAllBytes(new File(path).toPath());
        M2tsTests.Out o = new M2tsTests.Out();
        String r = M2tsTests.run(new androidx.media3.extractor.mkv.MatroskaExtractor(new androidx.media3.extractor.text.DefaultSubtitleParserFactory()),
            M2tsTests.bytes(file), file.length, o, 20000);
        if (!"ok".equals(r)) throw new IllegalStateException(r);
        M2tsTests.Track t = o.byMime(MimeTypes.VIDEO_AV1);
        byte[] all = t.data.toByteArray();
        int pos = 0;
        for (int i = 0; i < t.sizes.size(); i++) { int n = t.sizes.get(i); out.add(new Au(java.util.Arrays.copyOfRange(all, pos, pos + n), t.times.get(i), i == 0 || n > 4000)); pos += n; }
        return t.last;
    }

    /** 0.3.0: AV1 through dav1d (8-bit, 10-bit), policy, and the 10-bit -> 8-bit YV12 conversion the Surface gets. */
    static void av1(String ff, String gen) throws Exception {
        boolean prefAv1 = FfVideo.av1;
        FfVideo.av1 = true;
        String c8 = FfVideo.codecFor(MimeTypes.VIDEO_AV1, null, false);
        FfVideo.av1 = false;
        String cOff = FfVideo.codecFor(MimeTypes.VIDEO_AV1, null, false), cForced = FfVideo.codecFor(MimeTypes.VIDEO_AV1, null, true);
        FfVideo.av1 = true;
        check("libdav1d".equals(c8) && cOff == null && "libdav1d".equals(cForced) && FfVideo.version().contains("dav1d 1.5.1") && "AV1 (dav1d)".equals(FfVideo.label("libdav1d")),
            "AV1.codecFor", "AV1 -> libdav1d (option on, or software decoder picked for the video); off -> system decoder; " + FfVideo.version());
        Format sdr = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_AV1).build();
        Format pq = sdr.buildUpon().setColorInfo(new androidx.media3.common.ColorInfo.Builder().setColorTransfer(C.COLOR_TRANSFER_ST2084).build()).build();
        Format hlg = sdr.buildUpon().setColorInfo(new androidx.media3.common.ColorInfo.Builder().setColorTransfer(C.COLOR_TRANSFER_HLG).build()).build();
        Format vc1 = new Format.Builder().setSampleMimeType("video/wvc1").build(), hevc = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).build();
        int A = FfVideoRenderer.ROLE_AV1, F = FfVideoRenderer.ROLE_FALLBACK, ALL = FfVideoRenderer.ROLE_ALL;
        check(FfVideoRenderer.accepts(sdr, A, true, false) && !FfVideoRenderer.accepts(pq, A, true, false) && !FfVideoRenderer.accepts(hlg, A, true, false)
                && !FfVideoRenderer.accepts(vc1, A, true, false) && !FfVideoRenderer.accepts(hevc, A, true, false)
                && FfVideoRenderer.accepts(vc1, F, true, false) && !FfVideoRenderer.accepts(vc1, F, false, false) && FfVideoRenderer.accepts(pq, F, false, false)
                && FfVideoRenderer.accepts(pq, ALL, false, true) && !FfVideoRenderer.accepts(hevc, ALL, true, true)
                && phoneAv1Rule(sdr, pq, vc1),
            "AV1.roles", "first-position dav1d renderer: SDR/unsigned AV1 only (PQ/HLG stay on the system decoder for 10-bit HDR output; VC-1/HEVC never);"
                + " last-position renderer: VC-1 only with the software-decoder option, AV1 as last resort; \"this video\" mode takes everything FFmpeg decodes");
        String[][] cases = {{"av1-8.mkv", "yuv420p"}, {"av1-10.mkv", "yuv420p10le"}};
        // (0.4.1 phone-decoder rule: see phoneAv1Rule)
        for (String[] c : cases) {
            String p = gen + "/" + c[0];
            if (!new File(p).exists()) { check(false, "AV1." + c[0], "missing sample " + p); continue; }
            List<Au> aus = new ArrayList<>();
            Format f = mkvUnits(p, aus);
            String cd = FfVideo.codecFor(f.sampleMimeType, f.initializationData, false);
            refPixFmt = c[1];
            List<String> rf = ref(ff, p, false);
            refPixFmt = "yuv420p";
            final int[] yv = {0, 0, 0}; // pictures checked, YV12 ok, max |error|
            final double[] meanErr = {0};
            final boolean ten = c[1].contains("10");
            final String[] fmtSeen = {null};
            peek = (d, o) -> {
                byte[] y = d.yv12(o), pl = d.planes(o);
                fmtSeen[0] = d.pictureFormat();
                int w = o.width, h = o.height, cs = (w / 2 + 15) & ~15, ch = (h + 1) / 2, cw = (w + 1) / 2;
                if (y.length != w * h + 2 * cs * ch) return;
                yv[0]++;
                boolean ok = true; long sum = 0; int maxE = 0;
                if (!ten) { // 8-bit: the Surface gets the decoder's planes unchanged (Y, then V, then U)
                    for (int i = 0; i < w * h && ok; i++) ok = y[i] == pl[i];
                    for (int r = 0; r < ch && ok; r++) for (int i = 0; i < cw && ok; i++) {
                        ok = y[w * h + r * cs + i] == pl[w * h + cw * ch + r * cw + i] && y[w * h + cs * ch + r * cs + i] == pl[w * h + r * cw + i];
                    }
                } else { // 10-bit: ordered dither to 8 bits, every sample within 1 step of v/4, no bias over the picture
                    for (int i = 0; i < w * h; i++) {
                        int v10 = (pl[2 * i] & 0xFF) | (pl[2 * i + 1] & 0xFF) << 8, v8 = y[i] & 0xFF;
                        double e = v8 - v10 / 4.0;
                        sum += Math.round(e * 4); maxE = Math.max(maxE, (int) Math.ceil(Math.abs(e)));
                    }
                    meanErr[0] = Math.max(meanErr[0], Math.abs(sum / 4.0 / (w * h)));
                    int off = w * h * 2;
                    for (int r = 0; r < ch; r++) for (int i = 0; i < cw; i++) { // U plane of the source vs U plane of YV12 (after V)
                        int v10 = (pl[off + 2 * (r * cw + i)] & 0xFF) | (pl[off + 2 * (r * cw + i) + 1] & 0xFF) << 8;
                        maxE = Math.max(maxE, (int) Math.ceil(Math.abs((y[w * h + cs * ch + r * cs + i] & 0xFF) - v10 / 4.0)));
                    }
                    ok = maxE <= 1;
                }
                if (ok) yv[1]++;
                yv[2] = Math.max(yv[2], maxE);
            };
            int th = 2;
            Result res = decode(f, cd, aus, th, false, -1, -1);
            peek = null;
            compare("AV1." + c[0] + ".decode", res, rf, th, false);
            check(yv[0] == res.md5.size() && yv[1] == yv[0] && (!ten || meanErr[0] < 0.05), "AV1." + c[0] + ".yv12",
                yv[1] + "/" + yv[0] + " pictures: " + (ten ? "10-bit -> 8-bit ordered dither, every sample within " + yv[2] + " step of v/4, worst mean error "
                    + String.format(java.util.Locale.US, "%.4f", meanErr[0]) + " steps (no shift)" : "8-bit planes copied unchanged into YV12 order (Y, V, U)"));
            check(res.err == null && fmtSeen[0] != null && fmtSeen[0].startsWith(ten ? "10-bit (shown as 8-bit, dithered) 4:2:0" : "8-bit 4:2:0") && fmtSeen[0].contains(ten ? "BT.709" : "BT.601 (not signalled"),
                "AV1." + c[0] + ".info", "info panel line: \"" + fmtSeen[0] + "\"");
        }
        FfVideo.av1 = prefAv1;
    }

    public static void main(String[] a) throws Exception {
        String tests = a[0], ff = a[1], gen = a[2];
        check(FfVideo.available() && FfVideo.version().contains("LGPL") && FfVideo.version().contains("7.1"), "FFV.library", "libroomstageVideo (host build) loaded: " + FfVideo.version());
        check("vc1".equals(FfVideo.codecFor("video/wvc1", List.of(new byte[]{0, 0, 1, 0x0F, 1}), false)) && "mpeg2video".equals(FfVideo.codecFor("video/mpeg2", null, false))
                && FfVideo.codecFor("video/avc", null, false) == null && "h264".equals(FfVideo.codecFor("video/avc", null, true)) && FfVideo.codecFor("video/hevc", null, true) == null,
            "FFV.codecFor", "VC-1 / MPEG-2 always; H.264 only when the user picks the software decoder; never HEVC");

        // VC-1 through the app's own TS reader
        String vc1 = tests + "/m2ts/vc1-excerpt.m2ts";
        List<Au> v = vc1Units(vc1);
        Format vf = vc1Format;
        check(vf != null && "video/wvc1".equals(vf.sampleMimeType) && v.size() > 50, "FFV.vc1.units", v.size() + " access units from the BD TS reader, format " + (vf == null ? "-" : vf.sampleMimeType + " " + vf.width + "x" + vf.height));
        String codec = FfVideo.codecFor(vf.sampleMimeType, vf.initializationData, false);
        compare("FFV.vc1.decode", decode(vf, codec, v, 1, false, -1, -1), ref(ff, vc1, false), 1, false, 1);
        Result vd = decode(vf, codec, v, 1, true, -1, -1);
        compare("FFV.vc1.bwdif", vd, ref(ff, vc1, true), 1, true, 2);
        check(vd.md5.size() > 1.8 * v.size(), "FFV.vc1.fieldrate", vd.md5.size() + " pictures from " + v.size() + " interlaced access units (25i -> 50p)");

        // flush in the middle (a seek), resume at a later keyframe: every picture after the flush is a picture ffmpeg also decodes
        int resume = -1;
        for (int i = 40; i < v.size(); i++) if (v.get(i).key) { resume = i; break; }
        Result fl = decode(vf, codec, v, 1, false, 20, resume);
        Set<String> all = new HashSet<>(ref(ff, vc1, false));
        int after = 0, known = 0;
        boolean seen = false;
        for (String m : fl.md5) { if (m.equals("FLUSH")) { seen = true; continue; } if (seen) { after++; if (all.contains(m)) known++; } }
        check(fl.err == null && fl.eos && resume > 0 && after > 10 && known == after, "FFV.vc1.flush", "flush after 20 units, resume at keyframe unit " + resume + ": " + known + "/" + after + " pictures match ffmpeg's, end of stream reached");

        // generated interlaced samples (+ one progressive) through the host demuxer
        String[][] cases = {{"mpeg2i.mkv", "1"}, {"h264i.mkv", "2"}, {"mpeg2p.mkv", "1"}};
        for (String[] c : cases) {
            String p = gen + "/" + c[0];
            if (!new File(p).exists()) { check(false, "FFV." + c[0], "missing sample " + p); continue; }
            List<Au> aus = new ArrayList<>();
            Format f = demux(p, aus);
            String cd = FfVideo.codecFor(f.sampleMimeType, f.initializationData, true);
            int th = Integer.parseInt(c[1]);
            compare("FFV." + c[0] + ".decode", decode(f, cd, aus, th, false, -1, -1), ref(ff, p, false), th, false);
            Result dr = decode(f, cd, aus, th, true, -1, -1);
            compare("FFV." + c[0] + ".bwdif", dr, ref(ff, p, true), th, true);
        }

        // speed (host x86_64, C code only: --disable-x86asm; NOT the phone number, which the app shows in its info panel)
        long t0 = System.nanoTime();
        Result sp = decode(vf, codec, v, 1, true, -1, -1);
        double sec = (System.nanoTime() - t0) / 1e9, media = v.size() / 25.0;
        System.out.println(String.format(java.util.Locale.US, "INFO FFV.speed: VC-1 1080i + bwdif on this x86_64 host without SIMD: %.2fx real time (%d units in %.2f s)", media / sec, v.size(), sec));
        check(sp.err == null, "FFV.speed.run", "timing run completed");

        av1(ff, gen);

        System.out.println("FfVideoTests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }

    /** 0.4.1: with a good phone AV1 decoder (hardware or system dav1d) neither dav1d role takes AV1; VC-1 unchanged; forced still works. */
    static boolean phoneAv1Rule(Format sdr, Format pq, Format vc1) {
        boolean was = FfVideo.phoneAv1;
        FfVideo.phoneAv1 = true;
        boolean ok = !FfVideoRenderer.accepts(sdr, FfVideoRenderer.ROLE_AV1, true, false) && !FfVideoRenderer.accepts(pq, FfVideoRenderer.ROLE_FALLBACK, true, false)
            && !FfVideoRenderer.accepts(sdr, FfVideoRenderer.ROLE_FALLBACK, true, false) && FfVideoRenderer.accepts(vc1, FfVideoRenderer.ROLE_FALLBACK, true, false)
            && FfVideoRenderer.accepts(pq, FfVideoRenderer.ROLE_ALL, false, true);
        FfVideo.phoneAv1 = was;
        return ok;
    }
}
