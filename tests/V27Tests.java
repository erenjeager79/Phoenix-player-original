import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import in.roomstage.player.GlShaders;
import in.roomstage.player.PicturePlan;
import in.roomstage.player.VideoGl;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * 0.2.7 "Everything picture" host tests: interlace detection from REAL codec headers (VC-1 1080i Blu-ray sample, ffmpeg-made
 * MPEG-2 and x264 streams), tone-mapping decision, HDR peak, the picture plan rules, and the app wiring (source checks).
 * Usage: V27Tests ROOT
 */
public final class V27Tests {
    static int pass, fail;

    static void check(String name, boolean ok, String detail) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + name + (detail == null || detail.isEmpty() ? "" : "  [" + detail + "]"));
    }

    static byte[] hex(String h) {
        byte[] b = new byte[h.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(h.substring(2 * i, 2 * i + 2), 16);
        return b;
    }

    static byte[] cat(byte[]... parts) {
        int n = 0; for (byte[] p : parts) n += p.length;
        byte[] r = new byte[n]; int o = 0;
        for (byte[] p : parts) { System.arraycopy(p, 0, r, o, p.length); o += p.length; }
        return r;
    }

    // real headers (hex) — see REPORT-0.2.7 for their origin
    /** VC-1 AP sequence header of samples.ffmpeg.org vc1-interlaced-bframes.m2ts (also in tests/m2ts/vc1-excerpt.m2ts): 1080i. */
    static final String VC1_I = "0000010fdbbe3bf21bca3bf886f180850a2cb56f27040000";
    /** MPEG-2 sequence header + sequence extension: ffmpeg mpeg2video +ildct+ilme 1080i (progressive_sequence 0). */
    static final String M2_I = "000001b378043833ffffe570000001b5144200010000000001b8";
    /** MPEG-2 progressive 720x576 (progressive_sequence 1). */
    static final String M2_P = "000001b35002d033ffffe2b8000001b5146a00010000000001b8";
    /** x264 interlaced=1 1080i SPS (frame_mbs_only 0), from the MKV avcC. */
    static final String H264_I = "00000167640028acd94078044fde0220000003002000000643e2c5b2c0";
    /** x264 progressive 1080p SPS (frame_mbs_only 1). */
    static final String H264_P = "00000167640028acd940780227e5c044000003000400000300c83c60c65800";

    static Format fmt(String mime, int tf, byte[] hdr, int w, int h) {
        Format.Builder b = new Format.Builder().setSampleMimeType(mime).setWidth(w).setHeight(h);
        if (tf != 0) b.setColorInfo(new ColorInfo.Builder().setColorSpace(C.COLOR_SPACE_BT2020).setColorRange(C.COLOR_RANGE_LIMITED)
            .setColorTransfer(tf).setHdrStaticInfo(hdr).build());
        return b.build();
    }

    static byte[] hdrInfo(int masterPeak, int maxCll) {
        byte[] h = new byte[25];
        h[17] = (byte) masterPeak; h[18] = (byte) (masterPeak >> 8);
        h[21] = (byte) maxCll; h[22] = (byte) (maxCll >> 8);
        return h;
    }

    public static void main(String[] a) throws Exception {
        Path root = Paths.get(a.length > 0 ? a[0] : ".");

        // ------------------------------------------------------------ interlace detection
        List<byte[]> vc1i = Collections.singletonList(hex(VC1_I));
        check("V27.interlace.vc1: real VC-1 1080i Blu-ray sequence header -> interlaced (bit 41)", PicturePlan.interlaced(MimeTypes.VIDEO_VC1, vc1i) == 1, "");
        byte[] vp = hex(VC1_I); vp[4 + 5] &= ~0x40; // clear INTERLACE (bit 41 = byte 5, mask 0x40); PULLDOWN (0x80) stays
        check("V27.interlace.vc1p: same header with INTERLACE cleared -> progressive", PicturePlan.interlaced(MimeTypes.VIDEO_VC1, Collections.singletonList(vp)) == 0, "");
        byte[] vs = hex(VC1_I); vs[4] = (byte) (vs[4] & 0x3f); // simple/main profile bits
        check("V27.interlace.vc1sm: VC-1 simple/main profile -> progressive", PicturePlan.interlaced(MimeTypes.VIDEO_VC1, Collections.singletonList(vs)) == 0, "");
        // MKV VC-1: 40-byte BITMAPINFOHEADER in front of the sequence header
        check("V27.interlace.vc1mkv: header behind a 40-byte BITMAPINFOHEADER (MKV) still found",
            PicturePlan.interlaced(MimeTypes.VIDEO_VC1, Collections.singletonList(cat(new byte[40], hex(VC1_I)))) == 1, "");
        check("V27.interlace.mpeg2i: ffmpeg 1080i MPEG-2 (progressive_sequence 0) -> interlaced",
            PicturePlan.interlaced(MimeTypes.VIDEO_MPEG2, Collections.singletonList(hex(M2_I))) == 1, "");
        check("V27.interlace.mpeg2p: progressive MPEG-2 -> progressive",
            PicturePlan.interlaced(MimeTypes.VIDEO_MPEG2, Collections.singletonList(hex(M2_P))) == 0, "");
        check("V27.interlace.mpeg1: sequence header without extension (MPEG-1) -> progressive",
            PicturePlan.interlaced(MimeTypes.VIDEO_MPEG2, Collections.singletonList(Arrays.copyOf(hex(M2_I), 12))) == 0, "");
        check("V27.interlace.h264i: x264 interlaced SPS (frame_mbs_only 0) -> interlaced",
            PicturePlan.interlaced(MimeTypes.VIDEO_H264, Arrays.asList(hex(H264_I), hex("0000000168eb"))) == 1, "");
        check("V27.interlace.h264p: x264 progressive SPS -> progressive",
            PicturePlan.interlaced(MimeTypes.VIDEO_H264, Collections.singletonList(hex(H264_P))) == 0, "");
        check("V27.interlace.unknown: HEVC / no codec data / garbage -> unknown (-1)",
            PicturePlan.interlaced(MimeTypes.VIDEO_H265, vc1i) == -1 && PicturePlan.interlaced(MimeTypes.VIDEO_VC1, Collections.<byte[]>emptyList()) == -1
                && PicturePlan.interlaced(MimeTypes.VIDEO_VC1, Collections.singletonList(new byte[]{1, 2, 3})) == -1 && PicturePlan.interlaced((Format) null) == -1, "");
        Format vf = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_VC1).setInitializationData(vc1i).build();
        check("V27.interlace.format: via Format.initializationData", PicturePlan.interlaced(vf) == 1, "");
        // optional: the cached ffmpeg samples (same generation recipe) when present
        Path vsd = Paths.get(System.getProperty("vsamples", "/nonexistent"));
        if (Files.isDirectory(vsd)) {
            byte[] mi = Files.readAllBytes(vsd.resolve("mpeg2i.mkv")), mp = Files.readAllBytes(vsd.resolve("mpeg2p.mkv"));
            check("V27.interlace.files: whole MKV files scanned (mpeg2i 1, mpeg2p 0)",
                PicturePlan.interlaced(MimeTypes.VIDEO_MPEG2, Collections.singletonList(mi)) == 1 && PicturePlan.interlaced(MimeTypes.VIDEO_MPEG2, Collections.singletonList(mp)) == 0, "");
        }

        // ------------------------------------------------------------ tone-mapping decision
        int PQ = GlShaders.TF_PQ, HLG = GlShaders.TF_HLG, SDR = GlShaders.TF_SDR;
        boolean t1 = !PicturePlan.wantSdr(PicturePlan.TONEMAP_AUTO, PQ, true, true) && PicturePlan.wantSdr(PicturePlan.TONEMAP_AUTO, PQ, false, true)
            && PicturePlan.wantSdr(PicturePlan.TONEMAP_AUTO, HLG, true, false) && !PicturePlan.wantSdr(PicturePlan.TONEMAP_AUTO, HLG, false, true);
        check("V27.tonemap.auto: Auto only when the screen lacks that HDR type (PQ needs HDR10, HLG needs HLG)", t1, "");
        boolean t2 = PicturePlan.wantSdr(PicturePlan.TONEMAP_ALWAYS, PQ, true, true) && PicturePlan.wantSdr(PicturePlan.TONEMAP_ALWAYS, HLG, true, true)
            && !PicturePlan.wantSdr(PicturePlan.TONEMAP_OFF, PQ, false, false) && !PicturePlan.wantSdr(PicturePlan.TONEMAP_ALWAYS, SDR, false, false);
        check("V27.tonemap.always/off: Always maps every HDR video, Off never, SDR never", t2, "");
        check("V27.tonemap.peak: MaxCLL first, else mastering peak, default 1000, clamp 400..10000",
            PicturePlan.peakNits(fmt(MimeTypes.VIDEO_H265, C.COLOR_TRANSFER_ST2084, hdrInfo(4000, 1500), 3840, 2160)) == 1500f
                && PicturePlan.peakNits(fmt(MimeTypes.VIDEO_H265, C.COLOR_TRANSFER_ST2084, hdrInfo(4000, 0), 3840, 2160)) == 4000f
                && PicturePlan.peakNits(fmt(MimeTypes.VIDEO_H265, C.COLOR_TRANSFER_ST2084, null, 3840, 2160)) == 1000f
                && PicturePlan.peakNits(fmt(MimeTypes.VIDEO_H265, C.COLOR_TRANSFER_ST2084, hdrInfo(100, 120), 3840, 2160)) == 400f
                && PicturePlan.peakNits(fmt(MimeTypes.VIDEO_H265, C.COLOR_TRANSFER_ST2084, hdrInfo(0, 20000), 3840, 2160)) == 10000f, "");

        // ------------------------------------------------------------ plan rules
        Format sdr = fmt(MimeTypes.VIDEO_H264, 0, null, 1920, 1080);
        Format hdr = fmt(MimeTypes.VIDEO_H265, C.COLOR_TRANSFER_ST2084, hdrInfo(1000, 800), 3840, 2160);
        Format hlg = fmt(MimeTypes.VIDEO_H265, C.COLOR_TRANSFER_HLG, null, 3840, 2160);
        Format dv = fmt(MimeTypes.VIDEO_DOLBY_VISION, C.COLOR_TRANSFER_ST2084, null, 3840, 2160);
        Format big = fmt(MimeTypes.VIDEO_H265, 0, null, 7680, 4320);
        String hw = "c2.qti.avc.decoder", sw = "ffmpeg-vc1+bwdif";
        VideoGl.Plan p;

        p = PicturePlan.plan(sdr, false, 1, 1, true, true, null, 0, hw, 34);
        check("V27.plan.default: SDR progressive, contours off, defaults -> no GL (decoder draws straight to the screen, as before)", !p.needed() && !p.hdrOut && !p.waiting, p.toString());
        p = PicturePlan.plan(sdr, true, 1, 1, true, true, null, 0, hw, 34);
        check("V27.plan.contours: SDR + contours -> contours only, 8-bit window", p.contours && !p.toneMap && !p.deint && !p.hdrOut && p.transfer == SDR, p.toString());
        p = PicturePlan.plan(hdr, true, 1, 1, true, true, null, 0, hw, 34);
        check("V27.plan.hdrContours: HDR10 + contours on an HDR screen -> 10-bit PQ window, no tone mapping", p.contours && p.hdrOut && !p.toneMap && p.transfer == PQ && p.srcNits == 800f, p.toString());
        p = PicturePlan.plan(hdr, false, 1, 1, true, true, null, 0, hw, 34);
        check("V27.plan.hdrUntouched: HDR10 on an HDR screen, contours off -> no GL (untouched HDR path)", !p.needed() && !p.hdrOut, p.toString());
        p = PicturePlan.plan(hdr, false, 1, 1, false, false, null, 0, hw, 34);
        check("V27.plan.waiting: HDR10 on an SDR screen, Android 12+, decoder not answered -> wait on the direct path", p.waiting && !p.needed(), p.toString());
        p = PicturePlan.plan(hdr, false, 1, 1, false, false, Boolean.TRUE, 0, hw, 34);
        check("V27.plan.decoderSdr: decoder delivers SDR -> no GL needed", !p.needed() && !p.waiting && p.transfer == SDR, p.toString());
        p = PicturePlan.plan(hdr, true, 1, 1, false, false, Boolean.TRUE, 0, hw, 34);
        check("V27.plan.decoderSdrContours: decoder SDR + contours -> 8-bit contours on the SDR picture", p.contours && !p.hdrOut && !p.toneMap && p.transfer == SDR, p.toString());
        p = PicturePlan.plan(hdr, false, 1, 1, false, false, Boolean.FALSE, 0, hw, 34);
        check("V27.plan.glToneMap: decoder refused -> GL tone mapping (PQ in)", p.toneMap && !p.hdrOut && p.transfer == PQ, p.toString());
        p = PicturePlan.plan(hdr, false, 1, 1, false, false, null, 0, hw, 30);
        check("V27.plan.android11: Android 11 (no decoder request) -> GL tone mapping at once", p.toneMap && !p.waiting, p.toString());
        p = PicturePlan.plan(hlg, false, 2, 1, true, true, Boolean.FALSE, 0, hw, 34);
        check("V27.plan.hlgAlways: Always + HLG -> GL tone mapping with HLG input", p.toneMap && p.transfer == HLG, p.toString());
        p = PicturePlan.plan(hdr, true, 2, 1, true, true, Boolean.FALSE, 0, hw, 34);
        check("V27.plan.toneMapContours: tone mapping + contours -> one pass, SDR window", p.toneMap && p.contours && !p.hdrOut, p.toString());
        p = PicturePlan.plan(dv, true, 2, 1, false, false, Boolean.FALSE, 1, hw, 34);
        check("V27.plan.dv: Dolby Vision -> never through GL (no contours, tone map or deinterlace)", !p.needed() && !p.waiting && !p.hdrOut, p.toString());
        p = PicturePlan.plan(big, true, 1, 1, true, true, null, 0, hw, 34);
        check("V27.plan.8k: contours not above 4K", !p.contours && !p.needed(), p.toString());
        p = PicturePlan.plan(sdr, false, 1, 1, true, true, null, 1, hw, 34);
        check("V27.plan.deintHw: interlaced + hardware decoder + Auto -> GL deinterlace", p.deint && !p.contours && !p.toneMap, p.toString());
        p = PicturePlan.plan(sdr, false, 1, 1, true, true, null, 1, sw, 34);
        check("V27.plan.deintSw: software decoder (bwdif already) -> no GL deinterlace", !p.deint && !p.needed(), p.toString());
        boolean d3 = !PicturePlan.plan(sdr, false, 1, 0, true, true, null, 1, hw, 34).deint
            && !PicturePlan.plan(sdr, false, 1, 1, true, true, null, -1, hw, 34).deint
            && !PicturePlan.plan(sdr, false, 1, 1, true, true, null, 1, null, 34).deint;
        check("V27.plan.deintOff: Off, unknown interlacing or decoder not known yet -> no deinterlace", d3, "");
        check("V27.plan.deintSwOnly: 'Software decoder' (default) -> hardware-decoded interlaced video keeps its old direct path",
            !PicturePlan.plan(sdr, false, 0, PicturePlan.DEINT_SW, true, true, null, 1, hw, 34).needed(), "");
        VideoGl.Plan x = PicturePlan.plan(hdr, true, 1, 1, true, true, null, 0, hw, 34), y = PicturePlan.plan(hdr, true, 1, 1, true, true, null, 0, "other", 34);
        VideoGl.Plan z = PicturePlan.plan(sdr, true, 1, 1, true, true, null, 0, hw, 34);
        check("V27.plan.sameSetup: same plan keeps the GL pipeline, SDR<->HDR window rebuilds it", x.sameSetup(y) && !x.sameSetup(z) && !z.sameSetup(null), "");

        // ------------------------------------------------------------ wiring (source)
        String src = new String(Files.readAllBytes(root.resolve("app/src/main/java/in/roomstage/player/PlayerActivity.java")), StandardCharsets.UTF_8);
        String rf = new String(Files.readAllBytes(root.resolve("app/src/main/java/in/roomstage/player/audio/PlayerRenderersFactory.java")), StandardCharsets.UTF_8);
        String bld = new String(Files.readAllBytes(root.resolve("tools/build-apk.sh")), StandardCharsets.UTF_8);
        String r8 = new String(Files.readAllBytes(root.resolve("tools/r8-rules.pro")), StandardCharsets.UTF_8);
        check("V27.wire.activity: PlayerActivity uses VideoGl + PicturePlan (ContourRenderer retired)",
            !src.contains("ContourRenderer") && src.contains("PicturePlan.plan(") && src.contains("VideoGl.create(")
                && !Files.exists(root.resolve("app/src/main/java/in/roomstage/player/ContourRenderer.java")), "");
        int dvIdx = rf.indexOf("new DvFirstVideoRenderer("), ffIdx = rf.indexOf("new in.roomstage.player.video.FfVideoRenderer(");
        check("V27.wire.renderer: FFmpeg video renderer after the system decoders, first only when forced, only when enabled",
            // 0.3.0: roles (ROLE_ALL first when forced, ROLE_AV1 first for SDR AV1 without hardware AV1, ROLE_FALLBACK last); FfVideoTests checks accepts()
            dvIdx > 0 && ffIdx > dvIdx && rf.contains("boolean prefer = in.roomstage.player.video.FfVideo.preferForThis && in.roomstage.player.video.FfVideo.enabled;")
                && rf.contains("if (prefer) tmp.add(0, new in.roomstage.player.video.FfVideoRenderer(") && rf.contains("FfVideo.phoneAv1 = phoneHasGoodAv1(); // 0.4.1") && rf.contains("if (in.roomstage.player.video.FfVideo.av1 || in.roomstage.player.video.FfVideo.userAv1)\n                    tmp.add(0, ") // 0.13.1: offered when the switch is on, declines in supportsFormat; 0.13.2: also when the viewer asks
                && rf.contains("if (in.roomstage.player.video.FfVideo.enabled || in.roomstage.player.video.FfVideo.av1)\n                    tmp.add(new ")
                && rf.contains("if (in.roomstage.player.video.FfVideo.available()) {"), "");
        check("V27.wire.toneMapRequest: KEY_COLOR_TRANSFER_REQUEST=SDR only on Android 12+ and only when tone mapping is wanted",
            rf.contains("SDK_INT >= 31 && toneMapRequest(f)") && rf.contains("KEY_COLOR_TRANSFER_REQUEST, android.media.MediaFormat.COLOR_TRANSFER_SDR_VIDEO"), "");
        check("V27.wire.apk: build copies libroomstageVideo.so (arm64) and R8 keeps the FfVideo natives",
            bld.contains("libroomstageVideo.so") && r8.contains("in.roomstage.player.video.FfVideo"), "");
        String prefs = new String(Files.readAllBytes(root.resolve("app/src/main/java/in/roomstage/player/Prefs.java")), StandardCharsets.UTF_8);
        check("V27.defaults: tone mapping Auto (0.4.52) and deinterlace 'Software decoder' by default (video that played before is unchanged), software decoder on",
            prefs.contains("p.getInt(\"toneMap\", 1)") && prefs.contains("p.getInt(\"deint\", 2)") && prefs.contains("p.getBoolean(\"swVideo\", true)")
                && src.contains("FfVideo.deinterlace = prefs.deinterlace() != PicturePlan.DEINT_OFF"), "");
        check("V27.wire.noAudio: info shows 'no audio track' instead of 'waiting for audio' for silent videos",
            src.contains("this video has no audio track"), "");

        System.out.println("V27Tests: " + pass + " PASS / " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }
}
