import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.text.Cue;
import androidx.media3.common.util.TimestampAdjuster;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.mkv.MatroskaExtractor;
import androidx.media3.extractor.text.DefaultSubtitleParserFactory;
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory;
import androidx.media3.extractor.ts.TsExtractor;
import in.roomstage.player.DisplayRefresh;
import in.roomstage.player.DvCompat;
import in.roomstage.player.SubtitleOverlay;
import in.roomstage.player.VideoInfoText;
import in.roomstage.player.VideoProbe;
import in.roomstage.player.audio.PlayerRenderersFactory;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 0.2.6.1 host tests: Dolby Vision detected from the RPU inside the video stream (synthetic RPUs in real HEVC from libx265,
 * muxed to MKV/TS by FFmpeg, read by the real Media3 1.9.0 extractors), DV-decoder-first ordering, colour from the SPS VUI,
 * frame-rate estimate, subtitle placement (top block, top-row inset).
 * Usage: V261Tests TESTS_DIR
 */
public class V261Tests {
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

    static M2tsTests.Out run(byte[] file, boolean ts, boolean wrapped) {
        Extractor ex = ts ? new TsExtractor(TsExtractor.MODE_SINGLE_PMT, 0, new DefaultSubtitleParserFactory(), new TimestampAdjuster(0),
                new DefaultTsPayloadReaderFactory(0), TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES)
            : new MatroskaExtractor(new DefaultSubtitleParserFactory());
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

    // RPU NAL unit (type 62) with the data header only, as tests/rpu/make-rpu-fixtures.py writes it
    static String ue(int v) { v++; String s = Integer.toBinaryString(v); return "0".repeat(s.length() - 1) + s; }

    static byte[] rpu(int vdrProfile, int rpuFormat, boolean seqInfo, boolean fullRange, int vdrBitsMinus8, boolean elSpatial, boolean disableResidual) {
        StringBuilder b = new StringBuilder();
        b.append(String.format("%6s", Integer.toBinaryString(2)).replace(' ', '0'));
        b.append(String.format("%11s", Integer.toBinaryString(rpuFormat)).replace(' ', '0'));
        b.append(String.format("%4s", Integer.toBinaryString(vdrProfile)).replace(' ', '0'));
        b.append("0110").append(seqInfo ? '1' : '0');
        if (seqInfo) {
            b.append('0').append("00").append(ue(23)).append("01").append(fullRange ? '1' : '0');
            if ((rpuFormat & 0x700) == 0) b.append(ue(2)).append(ue(2)).append(ue(vdrBitsMinus8)).append('0').append("000").append(elSpatial ? '1' : '0').append(disableResidual ? '1' : '0');
        }
        b.append("10".repeat(20));
        while (b.length() % 8 != 0) b.append('0');
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(62 << 1); o.write(1); o.write(0x19);
        int z = 0;
        for (int i = 0; i < b.length(); i += 8) {
            int c = Integer.parseInt(b.substring(i, i + 8), 2);
            if (z >= 2 && c <= 3) { o.write(3); z = 0; }
            o.write(c);
            z = c == 0 ? z + 1 : 0;
        }
        o.write(0x80);
        return o.toByteArray();
    }

    static int prof(byte[] n) { return DvCompat.rpuProfile(n, 0, n.length); }

    public static void main(String[] a) throws Exception {
        File dir = new File(a[0]);
        rpuParse();
        device();
        streams(dir);
        colour(dir);
        fps();
        decoders();
        subtitles();
        v262(dir);
        refresh();
        System.out.println("V261Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }

    static void rpuParse() {
        int p8 = prof(rpu(1, 0, true, false, 2, false, true)), p5 = prof(rpu(0, 0, true, true, 2, false, true)), p7 = prof(rpu(1, 0, true, false, 4, true, false));
        int p4 = prof(rpu(1, 0, true, false, 2, true, false)), p8fmt = prof(rpu(1, 0x100, true, false, 0, false, false)), noSeq = prof(rpu(1, 0, false, false, 0, false, false));
        check(p8 == 8 && p5 == 5 && p7 == 7 && p4 == 4 && p8fmt == 8 && noSeq == 8, "RPU.profiles",
            "header -> profile: single-layer PQ 8, IPT full range 5, dual layer 12-bit 7, dual layer 10-bit 4, rpu_format 0x100 -> 8, no sequence info -> 8 (got "
            + p8 + "/" + p5 + "/" + p7 + "/" + p4 + "/" + p8fmt + "/" + noSeq + ")");
        byte[] bad1 = rpu(1, 0, true, false, 2, false, true); bad1[2] = 0x18;           // not the 0x19 prefix
        byte[] bad2 = rpu(0, 0, true, false, 2, false, true);                            // profile 0 without full range
        byte[] sei = rpu(1, 0, true, false, 2, false, true); sei[0] = (byte) (39 << 1);  // wrong NAL type
        check(prof(bad1) == -1 && prof(bad2) == -1 && prof(sei) == -1 && DvCompat.rpuProfile(new byte[]{(byte) 124, 1, 0x19}, 0, 3) == -1 && DvCompat.rpuProfile(null, 0, 0) == -1,
            "RPU.reject", "wrong prefix, profile 0 limited range, non-62 NAL, truncated, null -> -1");
        check(DvCompat.level(3840, 2160, 24) == 6 && DvCompat.level(3840, 2160, 23.976f) == 6 && DvCompat.level(1920, 1080, 24) == 3 && DvCompat.level(3840, 2160, 60) == 9
                && DvCompat.level(1280, 720, 24) == 1 && DvCompat.level(0, 0, 0) == 6,
            "DV.level", "4K24 -> 6, 1080p24 -> 3, 4K60 -> 9, 720p24 -> 1, unknown -> 6 (Dolby level table)");
    }

    static void device() {
        int m = DvCompat.profilesFromCodecBits(new int[]{32, 16, 256, 512}); // Xiaomi Pad 6 codec report: DV HEVC 32 16 256, DV AVC 512
        DvCompat.deviceDvProfiles = m;
        check(DvCompat.deviceSupports(4) && DvCompat.deviceSupports(5) && DvCompat.deviceSupports(8) && DvCompat.deviceSupports(9) && !DvCompat.deviceSupports(7)
                && !DvCompat.deviceSupports(-1) && !DvCompat.deviceSupports(11) && DvCompat.profilesFromCodecBits(new int[0]) == 0 && DvCompat.profilesFromCodecBits(new int[]{128}) == (1 << 7),
            "DV.device-profiles", "codec report bits 32/16/256/512 -> profiles 4, 5, 8, 9 (no 7); 128 -> 7; none -> 0");

        Format hevc = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).setCodecs("hvc1.2.4.L153.90").setWidth(3840).setHeight(2160).setFrameRate(23.976f).build();
        Format f8 = DvCompat.fromRpu(hevc, 8, true, m), f5 = DvCompat.fromRpu(hevc, 5, true, m);
        Format f8no = DvCompat.fromRpu(hevc, 8, true, 0), f5no = DvCompat.fromRpu(hevc, 5, true, 0), f8off = DvCompat.fromRpu(hevc, 8, false, m), f7 = DvCompat.fromRpu(hevc, 7, true, m | (1 << 7));
        check(MimeTypes.VIDEO_DOLBY_VISION.equals(f8.sampleMimeType) && "dvhe.08.06".equals(f8.codecs) && MimeTypes.VIDEO_DOLBY_VISION.equals(f5.sampleMimeType) && "dvhe.05.06".equals(f5.codecs)
                && f8.width == 3840 && ((DvCompat.Info) f8.customData).fromRpu,
            "DV.rpu-to-dv-decoder", "phone lists 5 and 8: RPU profile 8 -> " + f8.sampleMimeType + " " + f8.codecs + ", profile 5 -> " + f5.codecs);
        check(MimeTypes.VIDEO_H265.equals(f8no.sampleMimeType) && MimeTypes.VIDEO_H265.equals(f5no.sampleMimeType) && MimeTypes.VIDEO_H265.equals(f8off.sampleMimeType)
                && MimeTypes.VIDEO_H265.equals(f7.sampleMimeType) && "hvc1.2.4.L153.90".equals(f8no.codecs)
                && DvCompat.wrongColoursWarning(f5no) && !DvCompat.wrongColoursWarning(f8no) && !DvCompat.wrongColoursWarning(f5)
                && DvCompat.fromRpu(hevc, -1, true, m) == hevc,
            "DV.rpu-guards", "no DV decoder / option off / profile 7 -> stays HEVC (codecs kept); P5 on HEVC -> wrong-colours warning; no RPU -> same object");
        check(DvCompat.describe(f8).contains("found in the video stream") && DvCompat.describe(f8).contains("Dolby Vision decoder") && DvCompat.describe(f5no).contains("green/purple")
                && DvCompat.describe(f8no).contains("base layer"),
            "DV.rpu-describe", "\"" + DvCompat.describe(f8) + "\"");
    }

    static void streams(File dir) throws Exception {
        DvCompat.deviceDvProfiles = DvCompat.profilesFromCodecBits(new int[]{32, 16, 256, 512});
        DvCompat.rpuDetect = true; DvCompat.enabled = true; DvCompat.deviceCanP7 = false;
        byte[] ts8 = Files.readAllBytes(new File(dir, "rpu/rpu8.ts").toPath()), mkv5 = Files.readAllBytes(new File(dir, "rpu/rpu5.mkv").toPath());
        byte[] ts7 = Files.readAllBytes(new File(dir, "rpu/rpu7.ts").toPath()), base = Files.readAllBytes(new File(dir, "rpu/base.mkv").toPath());
        byte[] mkv8 = Files.readAllBytes(new File(dir, "rpu/rpu8.mkv").toPath());

        M2tsTests.Track r8 = video(run(ts8, true, false));
        VideoProbe.reset();
        M2tsTests.Out o8 = run(ts8, true, true);
        M2tsTests.Track w8 = video(o8);
        check(MimeTypes.VIDEO_H265.equals(r8.last.sampleMimeType) && MimeTypes.VIDEO_DOLBY_VISION.equals(w8.last.sampleMimeType) && w8.last.codecs.startsWith("dvhe.08.")
                && VideoProbe.current.rpuProfile == 8 && w8.formats == 1,
            "RPU.ts-p8", ".ts with RPU only: Media3 alone " + r8.last.sampleMimeType + " " + r8.last.codecs + "; with probe " + w8.last.sampleMimeType + " " + w8.last.codecs + " (one format call)");
        check(md5(r8.data.toByteArray()).equals(md5(w8.data.toByteArray())) && r8.sizes.equals(w8.sizes) && r8.times.equals(w8.times) && r8.sizes.size() == 24,
            "RPU.ts-samples-untouched", r8.sizes.size() + " samples, md5 " + md5(w8.data.toByteArray()).substring(0, 12) + ", sizes and times identical (format held back, bytes not changed)");

        M2tsTests.Track rm8 = video(run(mkv8, false, false));
        M2tsTests.Track wm8 = video(run(mkv8, false, true));
        check(MimeTypes.VIDEO_DOLBY_VISION.equals(wm8.last.sampleMimeType) && md5(rm8.data.toByteArray()).equals(md5(wm8.data.toByteArray())) && rm8.times.equals(wm8.times),
            "RPU.mkv-p8", "MKV without dvcC: " + wm8.last.sampleMimeType + " " + wm8.last.codecs + ", samples identical");

        Format w5 = video(run(mkv5, false, true)).last;
        DvCompat.deviceDvProfiles = 0;
        Format w5no = video(run(mkv5, false, true)).last;
        DvCompat.deviceDvProfiles = DvCompat.profilesFromCodecBits(new int[]{32, 16, 256});
        DvCompat.rpuDetect = false;
        Format w8off = video(run(ts8, true, true)).last;
        DvCompat.rpuDetect = true;
        check(MimeTypes.VIDEO_DOLBY_VISION.equals(w5.sampleMimeType) && w5.codecs.startsWith("dvhe.05.") && MimeTypes.VIDEO_H265.equals(w5no.sampleMimeType) && DvCompat.wrongColoursWarning(w5no)
                && MimeTypes.VIDEO_H265.equals(w8off.sampleMimeType) && w8off.customData instanceof DvCompat.Info,
            "RPU.p5-and-option", "P5 MKV -> " + w5.codecs + " with a P5 decoder, HEVC + warning without; option off -> HEVC (info kept: " + DvCompat.describe(w8off) + ")");

        Format w7 = video(run(ts7, true, true)).last;
        M2tsTests.Track rb = video(run(base, false, false)), wb = video(run(base, false, true));
        check(MimeTypes.VIDEO_H265.equals(w7.sampleMimeType) && ((DvCompat.Info) w7.customData).profile == 7 && MimeTypes.VIDEO_H265.equals(wb.last.sampleMimeType)
                && wb.last.customData == null && md5(rb.data.toByteArray()).equals(md5(wb.data.toByteArray())) && rb.times.equals(wb.times),
            "RPU.p7-and-plain", "dual-layer RPU (7) stays HEVC base layer; plain HDR10 HEVC unchanged (no info, samples identical)");
    }

    static void colour(File dir) throws Exception {
        Format raw = video(run(Files.readAllBytes(new File(dir, "rpu/base.mkv").toPath()), false, false)).last;
        int[] c = VideoProbe.spsColour(raw.initializationData.get(0));
        check(c != null && c[0] == C.COLOR_SPACE_BT2020 && c[1] == C.COLOR_RANGE_LIMITED && c[2] == C.COLOR_TRANSFER_ST2084 && c[3] == 10,
            "COLOUR.sps-vui", "SPS VUI of the x265 stream: " + (c == null ? "null" : VideoInfoText.colorSpace(c[0]) + " / " + VideoInfoText.range(c[1]) + " / " + VideoInfoText.transfer(c[2]) + " / " + c[3] + "-bit"));
        Format bare = raw.buildUpon().setColorInfo(null).build();
        Format filled = VideoProbe.fillColor(bare);
        Format partial = raw.buildUpon().setColorInfo(new ColorInfo.Builder().setColorSpace(C.COLOR_SPACE_BT709).build()).build();
        Format kept = VideoProbe.fillColor(partial);
        check(filled.colorInfo != null && filled.colorInfo.colorTransfer == C.COLOR_TRANSFER_ST2084 && filled.colorInfo.colorSpace == C.COLOR_SPACE_BT2020
                && kept.colorInfo.colorSpace == C.COLOR_SPACE_BT709 && kept.colorInfo.colorTransfer == C.COLOR_TRANSFER_ST2084 && VideoProbe.fillColor(raw) == raw
                && VideoProbe.fillColor(new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build()).colorInfo == null,
            "COLOUR.fill", "missing colour -> PQ/BT.2020 from the SPS; container values win (BT.709 kept, transfer added); complete info and other codecs untouched");
        VideoProbe.Result r = new VideoProbe.Result(); r.hdr10plus = true;
        Format tenBit = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).setCodecs("hvc1.2.4.H153.90").build();
        String s = VideoInfoText.lines(tenBit, r, "HDR10", "x");
        check(s.contains("HDR10+ metadata found, so this is PQ / BT.2020"), "COLOUR.hdr10plus-line", s.split("\n")[0]);
    }

    static void fps() {
        long[] t = new long[49];
        for (int i = 0; i < 49; i++) t[i] = Math.round(i * 1001.0 / 24.0) * 1000L; // ms-rounded 23.976 (MKV)
        long[] shuf = t.clone(); for (int i = 1; i + 2 < 49; i += 4) { long x = shuf[i]; shuf[i] = shuf[i + 2]; shuf[i + 2] = x; } // B-frame order
        long[] t25 = new long[49]; for (int i = 0; i < 49; i++) t25[i] = i * 40000L;
        long[] vfr = new long[49]; for (int i = 0; i < 49; i++) vfr[i] = i * (i % 2 == 0 ? 33000L : 50000L) + i * 1000L;
        float a = VideoProbe.estimateFps(shuf, 49), b = VideoProbe.estimateFps(t25, 49), c = VideoProbe.estimateFps(vfr, 49), d = VideoProbe.estimateFps(t25, 5);
        check(a == 23.976f && b == 25f && c == 0 && d == 0, "FPS.estimate",
            "ms-rounded 23.976 in decode order -> " + a + ", 25 -> " + b + ", irregular -> " + c + ", too few -> " + d);
        // 0.2.6.3: first 12 frames of a B-pyramid in decode order at 120 fps leave a gap (0.2.6.2 gave 101.539 on the Pad 6 file)
        int[] slot = {0, 8, 4, 2, 1, 3, 6, 5, 7, 16, 12, 10};
        long[] pyr = new long[slot.length]; for (int i = 0; i < slot.length; i++) pyr[i] = Math.round(slot[i] * 1e6 / 120);
        int[] slot2 = {0, 4, 2, 1, 3, 8, 6, 5, 7, 12, 10, 9};
        long[] pyr2 = new long[slot2.length]; for (int i = 0; i < slot2.length; i++) pyr2[i] = Math.round(slot2[i] * 1e6 / 119.88);
        float e = VideoProbe.estimateFps(pyr, pyr.length), e2 = VideoProbe.estimateFps(pyr2, pyr2.length);
        check(e == 120f && e2 == 119.88f, "FPS.pyramid-gaps", "B-pyramid decode order with missing frames: 120 fps -> " + e + ", 119.88 -> " + e2 + " (counts frame slots, not samples)");
    }

    static void decoders() throws Exception {
        MediaCodecInfo hevc = MediaCodecInfo.newInstance("OMX.qcom.video.decoder.hevc", MimeTypes.VIDEO_H265, MimeTypes.VIDEO_H265, null, true, false, true, false, false);
        MediaCodecInfo dv = MediaCodecInfo.newInstance("OMX.qcom.video.decoder.hevc", MimeTypes.VIDEO_DOLBY_VISION, MimeTypes.VIDEO_DOLBY_VISION, null, true, false, true, false, false);
        MediaCodecInfo sw = MediaCodecInfo.newInstance("c2.android.hevc.decoder", MimeTypes.VIDEO_H265, MimeTypes.VIDEO_H265, null, false, true, false, false, false);
        List<MediaCodecInfo> sorted = Arrays.asList(hevc, sw, dv); // what Media3 gives when the DV decoder under-declares its level
        int dev = DvCompat.profilesFromCodecBits(new int[]{32, 16, 256});
        List<MediaCodecInfo> r = PlayerRenderersFactory.dvFirst(sorted, MimeTypes.VIDEO_DOLBY_VISION, 8, true, dev);
        check(r.get(0) == dv && r.get(1) == hevc && r.get(2) == sw, "DECODER.dv-first", "DV profile 8 on a phone listing 8: " + r.get(0).mimeType + " first, then HEVC HW, then SW");
        check(PlayerRenderersFactory.dvFirst(sorted, MimeTypes.VIDEO_DOLBY_VISION, 7, true, dev) == sorted && PlayerRenderersFactory.dvFirst(sorted, MimeTypes.VIDEO_DOLBY_VISION, 8, false, dev) == sorted
                && PlayerRenderersFactory.dvFirst(sorted, MimeTypes.VIDEO_H265, 8, true, dev) == sorted,
            "DECODER.guards", "unlisted profile (7), option off, non-DV format -> Media3's order unchanged");
    }

    // ------------------------------------------------------------------ 0.2.6.2: 4K120 DV P8 .ts gave no picture on the Pad 6
    static void v262(File dir) throws Exception {
        DvCompat.deviceDvProfiles = DvCompat.profilesFromCodecBits(new int[]{32, 16, 256});
        DvCompat.deviceDvMaxLevel = new int[11];
        DvCompat.rpuDetect = true;
        byte[] ts120 = Files.readAllBytes(new File(dir, "rpu/rpu8-120fps.ts").toPath()), ts24 = Files.readAllBytes(new File(dir, "rpu/rpu8.ts").toPath());
        M2tsTests.Track raw = video(run(ts120, true, false));
        VideoProbe.reset();
        M2tsTests.Track w = video(run(ts120, true, true));
        Format f24 = video(run(ts24, true, true)).last;
        check(!(raw.last.frameRate > 0) && w.last.frameRate == 120f && f24.frameRate == 24f && w.formats == 1, "HOLD.fps",
            "Media3's TS reader gives no frame rate (" + raw.last.frameRate + "); held first " + VideoProbe.Track.HOLD_FRAMES + " frames -> " + w.last.frameRate + " fps (24 fps file -> " + f24.frameRate + ")");
        check(md5(raw.data.toByteArray()).equals(md5(w.data.toByteArray())) && raw.sizes.equals(w.sizes) && raw.times.equals(w.times) && raw.sizes.size() == 24,
            "HOLD.replay-untouched", "held bytes + sample metadata replayed: " + raw.sizes.size() + " samples, md5, sizes and times identical");
        Format k4 = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).setWidth(3840).setHeight(2160).setFrameRate(119.88f).build();
        int[] max = DvCompat.maxLevelsFromCodec(new int[]{32, 16, 256}, new int[]{0x100, 0x100, 0x100}); // Uhd60 = level 9
        Format hi = DvCompat.fromRpu(k4, 8, true, DvCompat.deviceDvProfiles, max), ok60 = DvCompat.fromRpu(k4.buildUpon().setFrameRate(59.94f).build(), 8, true, DvCompat.deviceDvProfiles, max);
        Format unknown = DvCompat.fromRpu(k4, 8, true, DvCompat.deviceDvProfiles, new int[11]);
        check(DvCompat.level(3840, 2160, 119.88f) == 10 && max[8] == 9 && max[5] == 9 && max[7] == 0 && MimeTypes.VIDEO_H265.equals(hi.sampleMimeType)
                && ((DvCompat.Info) hi.customData).decoderMaxLevel == 9 && DvCompat.describe(hi).contains("level 10 is above")
                && MimeTypes.VIDEO_DOLBY_VISION.equals(ok60.sampleMimeType) && "dvhe.08.09".equals(ok60.codecs) && MimeTypes.VIDEO_DOLBY_VISION.equals(unknown.sampleMimeType),
            "DV.level-guard", "4K 119.88 fps = level 10; decoder declares level 9 -> stays HEVC (\"" + DvCompat.describe(hi) + "\"); 4K59.94 -> " + ok60.codecs + "; no declared level -> DV decoder");
    }

    // 0.2.6.4: Pad 6 kept 144 Hz although 48 Hz was requested -> say so honestly
    static void refresh() {
        float[] pad = {120.00001f, 144.00002f, 90f, 60.000004f, 50f, 48.000004f, 30.000002f};
        int i24 = DisplayRefresh.pick(23.976f, pad), i25 = DisplayRefresh.pick(25f, pad), i120 = DisplayRefresh.pick(120f, pad);
        String kept = DisplayRefresh.verdict(23.976f, 48f, 144.00002f), sw = DisplayRefresh.verdict(23.976f, 48f, 48.000004f), bad = DisplayRefresh.verdict(25f, 50f, 144f);
        check(pad[i24] == 48.000004f && pad[i25] == 50f && pad[i120] == 120.00001f && sw.equals("screen switched to 48 Hz") && kept.contains("kept 144 Hz") && kept.contains("6 ×")
                && kept.contains("every 7 s") && kept.contains("48 Hz would be every 21 s") && DisplayRefresh.verdict(24f, 48f, 144f).contains("= 6 × 24.000 fps: even") && bad.contains("judder"),
            "REFRESH.verdict", "Pad 6 modes: 23.976 -> 48 Hz, 25 -> 50 Hz, 120 -> 120 Hz; kept 144 for 23.976: \"" + kept + "\"; 25 fps at 144: \"" + bad + "\"");
    }

    static void subtitles() {
        check(SubtitleOverlay.liftedBottom(1700, 1800, 0) == 1700 && SubtitleOverlay.liftedBottom(1700, 1800, 280) == 1520 && SubtitleOverlay.liftedBottom(1200, 1800, 280) == 1200,
            "SUBS.bottom-bar", "controls hidden: unchanged (1700); controls shown: above the bottom bar (1520); text already higher stays (1200)");
        check(SubtitleOverlay.isTop(.05f, Cue.LINE_TYPE_FRACTION, Cue.ANCHOR_TYPE_START) && !SubtitleOverlay.isTop(.95f, Cue.LINE_TYPE_FRACTION, Cue.ANCHOR_TYPE_END)
                && !SubtitleOverlay.isTop(Cue.DIMEN_UNSET, Cue.TYPE_UNSET, Cue.TYPE_UNSET) && !SubtitleOverlay.isTop(-1, Cue.LINE_TYPE_NUMBER, Cue.TYPE_UNSET)
                && !SubtitleOverlay.isTop(.45f, Cue.LINE_TYPE_FRACTION, Cue.ANCHOR_TYPE_END) && SubtitleOverlay.isTop(.45f, Cue.LINE_TYPE_FRACTION, Cue.ANCHOR_TYPE_START),
            "SUBS.top-block", "ASS \\an8 (line 0.05) -> top block; \\an2 (0.95 end), SRT (unset), line numbers -> bottom as before");
        float H = 1800, inset = 160;
        float plain = SubtitleOverlay.textTop(1500, 100, H, 0, false), hidden = SubtitleOverlay.textTop(20, 100, H, 0, false), shown = SubtitleOverlay.textTop(20, 100, H, inset, false);
        float topShown = SubtitleOverlay.textTop(54, 100, H, inset, true), tall = SubtitleOverlay.textTop(-500, 2000, H, inset, false), normal = SubtitleOverlay.textTop(1500, 100, H, inset, false);
        check(plain == 1500 && hidden == 20 && shown == 160 && topShown == 160 && tall == 0 && normal == 1500, "SUBS.top-row-inset",
            "bottom text unchanged (1500); text pushed to the top: y 20 without controls, " + shown + " (below the glass row) with controls; top block " + topShown
                + "; taller than the screen stays at " + tall);
    }
}
