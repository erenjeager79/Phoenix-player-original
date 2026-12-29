// SPDX-License-Identifier: Apache-2.0
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import in.roomstage.player.DvCompat;
import in.roomstage.player.PicturePlan;
import in.roomstage.player.SixQuestions;
import in.roomstage.player.VideoInfoText;
import in.roomstage.player.audio.PacingStats;
import in.roomstage.player.video.DecodeSpeed;
import in.roomstage.player.video.FfVideo;
import in.roomstage.player.video.FfVideoRenderer;
import in.roomstage.player.video.VideoDecodePolicy;

import androidx.media3.decoder.ffmpeg.FfmpegChannelOrder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * 0.13.7 GOAL I "Playback truth" — gates written BEFORE the fixes (red first).
 * Phase 1: DV10 (AV1 Dolby Vision) routing to the app's dav1d when the phone declares no DV10 decoder,
 *          so it plays as its HDR10 base layer instead of crawling on a 2048-capped system decoder.
 * Phase 2: Details stops lying — recent-rate frame verdicts, pause-proof pacing, measured-only peaks,
 *          real panel nits, bit depth from the active decoder, drawing-aware decode verdict.
 * Phase 3: H1b — exported WAV/FLAC samples get the FFmpeg→standard channel permutation on the
 *          FfmpegExpose decode path (playback path already had it since 0.13.5).
 * Jellyfish 300 Mb/s is explicitly out of scope (owner instruction) — nothing here touches it.
 */
public final class V277Tests {

    static int pass, fail;

    static void check(boolean ok, String key, String detail) {
        if (ok) { pass++; System.out.println("PASS " + key + "  " + detail); }
        else { fail++; System.out.println("FAIL " + key + "  " + detail); }
    }

    static String f(float v) { return String.format(Locale.US, "%.2f", v); }

    static byte[] hdrStatic(int masteringPeak, int maxCll) {
        byte[] h = new byte[25];
        h[17] = (byte) masteringPeak; h[18] = (byte) (masteringPeak >> 8);
        h[21] = (byte) maxCll; h[22] = (byte) (maxCll >> 8);
        return h;
    }

    static Format fmt(String mime, String codecs, int w, int h, float fps, int transfer, byte[] hdr) {
        Format.Builder b = new Format.Builder().setSampleMimeType(mime).setCodecs(codecs)
            .setWidth(w).setHeight(h).setFrameRate(fps);
        if (transfer >= 0) b.setColorInfo(new ColorInfo.Builder()
            .setColorSpace(C.COLOR_SPACE_BT2020).setColorRange(C.COLOR_RANGE_LIMITED)
            .setColorTransfer(transfer).setHdrStaticInfo(hdr).build());
        return b.build();
    }

    public static void main(String[] args) throws Exception {
        dv10Routing();
        dv10Accepts();
        pacingGaps();
        measuredPeaks();
        bitDepthHints();
        recentRates();
        decodeVerdictDrawing();
        exportPermutation();
        wiring();
        System.out.println("V277Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }

    // ------------------------------------------------------------------ Phase 1: DV10

    static void dv10Routing() {
        FfVideo.av1 = true;
        Format dv10 = fmt("video/dolby-vision", "dav1.10.08", 3840, 1920, 23.976f, C.COLOR_TRANSFER_ST2084, hdrStatic(1000, 2010));
        check("libdav1d".equals(FfVideo.codecForFormat(dv10, false)), "dv10.codecForFormat",
            "DV10 (dav1.*) maps to libdav1d — the app's dav1d can decode its AV1 base layer");
        Format dv8 = fmt("video/dolby-vision", "dvhe.08.06", 3840, 2160, 24f, C.COLOR_TRANSFER_ST2084, null);
        check(FfVideo.codecForFormat(dv8, false) == null, "dv10.hevcNotDav1d",
            "HEVC Dolby Vision (dvhe.*) is NOT sent to dav1d — it stays on the MediaCodec DV path");
        Format plainAv1 = fmt("video/av01", "av01.0.05M.10", 3840, 2160, 24f, -1, null);
        check("libdav1d".equals(FfVideo.codecForFormat(plainAv1, false)), "dv10.plainAv1Unchanged",
            "plain AV1 still maps through codecForFormat exactly as before");

        check(VideoDecodePolicy.appDav1dForDvAv1("video/dolby-vision", 10, false), "dv10.policyTake",
            "profile 10 + no declared DV decoder -> app dav1d takes the base layer");
        check(!VideoDecodePolicy.appDav1dForDvAv1("video/dolby-vision", 10, true), "dv10.policyDeclared",
            "profile 10 declared by a phone DV decoder -> stays on the true DV path");
        check(!VideoDecodePolicy.appDav1dForDvAv1("video/dolby-vision", 8, false), "dv10.policyOtherProfile",
            "profile 8 is HEVC DV, not AV1 DV -> never dav1d");
        check(!VideoDecodePolicy.appDav1dForDvAv1("video/av01", 10, false), "dv10.policyMime",
            "plain AV1 mime is the 0.13.1 policy's business, not this one's");
        check(!VideoDecodePolicy.appDav1dForDvAv1("video/dolby-vision", -1, false), "dv10.policyUnknownProfile",
            "unknown profile (-1) never reroutes on a guess");
    }

    static void dv10Accepts() {
        FfVideo.av1 = true;
        FfVideo.phoneAv1 = true;      // this phone: system dav1d exists
        FfVideo.userAv1 = false;
        Format dv10 = fmt("video/dolby-vision", "dav1.10.08", 3840, 1920, 23.976f, C.COLOR_TRANSFER_ST2084, hdrStatic(1000, 2010));
        DvCompat.deviceDvProfiles = 0; // phone declares no DV10 decoder (owner's pipa)
        check(FfVideoRenderer.accepts(dv10, FfVideoRenderer.ROLE_AV1, true, false), "dv10.acceptsAv1Role",
            "ROLE_AV1 (front of queue) takes DV10 when no DV10 decoder is declared — even though it is HDR (base-layer playback, labelled)");
        check(FfVideoRenderer.accepts(dv10, FfVideoRenderer.ROLE_FALLBACK, true, false), "dv10.acceptsFallback",
            "ROLE_FALLBACK also takes DV10 undeclared (last-resort path if MediaCodec declines/fails)");
        DvCompat.deviceDvProfiles = (1 << 10); // a phone that declares DV10
        check(!FfVideoRenderer.accepts(dv10, FfVideoRenderer.ROLE_AV1, true, false), "dv10.declaredStaysMediaCodec",
            "declared DV10 stays on the MediaCodec DV path — app dav1d must not steal true DV");
        check(FfVideoRenderer.accepts(dv10, FfVideoRenderer.ROLE_ALL, true, true), "dv10.manualForce",
            "manual per-video software force (ROLE_ALL) may still take it deliberately");
        DvCompat.deviceDvProfiles = 0;
        Format sdrAv1 = fmt("video/av01", "av01.0.05M.08", 3840, 2160, 24f, -1, null);
        check(!FfVideoRenderer.accepts(sdrAv1, FfVideoRenderer.ROLE_AV1, true, false), "dv10.plainAv1GateKept",
            "plain AV1 gate unchanged: phoneAv1 + no user choice -> ROLE_AV1 declines (0.13.1 beyond-size path is separate)");
    }

    // ------------------------------------------------------------------ Phase 2: diagnostics truth

    static void pacingGaps() {
        PacingStats ps = new PacingStats();
        ps.setSampleRate(48000);
        for (int i = 0; i < 200; i++) ps.onBlock(256, 5_333_333L);
        String before = ps.line();
        ps.onBlock(256, 28_214_000_000L); // the owner paused ~28 s to read Details (HDR10+ sample dump)
        String after = ps.line();
        check(before.contains("stable") && after.contains("stable") && !after.contains("28214"), "pacing.pauseExcluded",
            "a 28 s pause gap is a discontinuity, not a block: worst-block stays honest (" + after + ")");
        PacingStats ps2 = new PacingStats();
        ps2.setSampleRate(48000);
        for (int i = 0; i < 200; i++) ps2.onBlock(256, 45_000_000L); // genuine 45 ms delivery jitter
        check(!ps2.line().contains("stable"), "pacing.realJitterKept",
            "real 45 ms jitter still reports jittery — the gap filter only removes pause-scale discontinuities (" + ps2.line() + ")");
    }

    static void measuredPeaks() {
        Format noStatic = fmt("video/hevc", "hvc1.2.4.H183.90", 3840, 2160, 29.97f, C.COLOR_TRANSFER_SDR, null);
        check(PicturePlan.peakNitsMeasured(noStatic) == 0f, "peak.unknownIsZero",
            "no HDR static info -> measured peak 0 (unknown), never the invented 1000 default (jellyfish SDR dump)");
        Format withStatic = fmt("video/av01", "av01.0.05M.10", 3840, 1606, 23.976f, C.COLOR_TRANSFER_ST2084, hdrStatic(1000, 690));
        check(PicturePlan.peakNitsMeasured(withStatic) == 690f, "peak.measuredValue",
            "MaxCLL 690 reads back as 690 cd/m2");
        check(PicturePlan.peakNits(noStatic) == 1000f, "peak.planDefaultKept",
            "the tone-map plan's own default (1000) is unchanged — only the measured reporting is new");

        SixQuestions.Facts unknown = new SixQuestions.Facts();
        unknown.panelNits = 420; unknown.contentPeakNits = 0;
        check(SixQuestions.FIX_NONE.equals(SixQuestions.ask(1, unknown).fix), "six.unknownSilent",
            "unknown content peak -> no 'why is it dark' sentence invented");
        SixQuestions.Facts known = new SixQuestions.Facts();
        known.panelNits = 420; known.contentPeakNits = 6733;
        String s = SixQuestions.ask(1, known).sentence;
        check(s.contains("420") && s.contains("6733"), "six.realPanelNumber",
            "the sentence uses the real panel peak (420), not the never-assigned 250 default: " + s);
    }

    static void bitDepthHints() {
        Format av1Pq = fmt("video/av01", null, 3840, 1612, 24f, C.COLOR_TRANSFER_ST2084, null);
        check(VideoInfoText.bitDepth(av1Pq, -1) == 10, "bitdepth.pqAv1Is10",
            "PQ AV1 with no signalled depth -> 10-bit (HDR AV1 is 10-bit; the active decoder also reports it)");
        Format av1Sdr = fmt("video/av01", null, 1920, 1080, 24f, C.COLOR_TRANSFER_SDR, null);
        check(VideoInfoText.bitDepth(av1Sdr, 8) == 8, "bitdepth.decoderHint",
            "the active decoder's reported depth (8) fills the gap when the format signals nothing");
        check(VideoInfoText.bitDepth(av1Sdr, -1) == -1, "bitdepth.unknownStaysUnknown",
            "SDR AV1 with no hint and no signal -> honestly unknown (-1)");
        Format vc1 = fmt("video/wvc1", null, 1920, 1080, 24f, -1, null);
        check(VideoInfoText.bitDepth(vc1, 10) == 8, "bitdepth.formatWins",
            "a format that does signal a depth (VC-1 = 8) beats the hint");
    }

    static void recentRates() {
        float r = DecodeSpeed.recentRate(new long[]{0, 1000, 2000, 3000}, new long[]{0, 24, 48, 72});
        check(Math.abs(r - 24f) < 0.01f, "rate.steady", "steady 24/s slope reads " + f(r));
        float rr = DecodeSpeed.recentRate(new long[]{0, 1000, 2000, 3000, 4000}, new long[]{100, 124, 148, 5, 29});
        check(Math.abs(rr - 24f) < 0.01f, "rate.counterReset",
            "counter reset at sample 4 (148 -> 5) restarts the window instead of splicing epochs: " + f(rr));
        float shortWin = DecodeSpeed.recentRate(new long[]{0, 400}, new long[]{0, 24});
        check(shortWin < 0, "rate.tooShort", "a 0.4 s window is too short to quote (-1), got " + f(shortWin));
        float paused = DecodeSpeed.recentRate(new long[]{0, 1000, 2000, 11000, 12000}, new long[]{0, 24, 48, 48, 72});
        check(paused >= 0 && paused < 24f, "rate.recentWindowHonest",
            "slope over the stored 10-sample window reflects the pause inside it: " + f(paused));
    }

    static void decodeVerdictDrawing() {
        String base = DecodeSpeed.verdict(4.1f, 23.976f);
        check(base.startsWith("keeps up"), "draw.decodeOnlyKept", "decode-only verdict unchanged: " + base);
        String withDraw = DecodeSpeed.verdict(33.9f, 29.7f, 24f);
        check(withDraw.contains("drawing"), "draw.warningPresent",
            "a 29.7 ms drawing cost (Jolt dump) is named in the verdict, not hidden behind a green decode line: " + withDraw);
        String calm = DecodeSpeed.verdict(4.1f, 2f, 24f);
        check(!calm.contains("drawing"), "draw.quietWhenCheap",
            "cheap drawing (2 ms) adds no warning: " + calm);
    }

    // ------------------------------------------------------------------ Phase 3: H1b export order

    static void exportPermutation() {
        int[] perm8 = FfmpegChannelOrder.reorder("audio/eac3", 8);
        short[] frame8 = {0, 1, 2, 3, 4, 5, 6, 7}; // FFmpeg positions labelled by value
        FfmpegChannelOrder.applyShorts(frame8, 8, perm8);
        check(java.util.Arrays.equals(frame8, new short[]{0, 1, 2, 3, 6, 7, 4, 5}), "export.eac3_7_1",
            "E-AC-3 7.1 export frame permuted to standard order: " + java.util.Arrays.toString(frame8));
        int[] perm7 = FfmpegChannelOrder.reorder("audio/dts", 7);
        short[] two7 = {0, 1, 2, 3, 4, 5, 6, 10, 11, 12, 13, 14, 15, 16};
        FfmpegChannelOrder.applyShorts(two7, 7, perm7);
        check(java.util.Arrays.equals(two7, new short[]{0, 1, 2, 3, 5, 6, 4, 10, 11, 12, 13, 15, 16, 14}), "export.dts_6_1",
            "DTS 6.1 export frames permuted per frame: " + java.util.Arrays.toString(two7));
        short[] untouched = {1, 2, 3, 4, 5, 6};
        FfmpegChannelOrder.applyShorts(untouched, 6, FfmpegChannelOrder.reorder("audio/eac3", 6));
        check(java.util.Arrays.equals(untouched, new short[]{1, 2, 3, 4, 5, 6}), "export.noCorrectionNoTouch",
            "no permutation for this layout -> samples untouched");
    }

    // ------------------------------------------------------------------ wiring (PlayerActivity is Android-bound; V276-style source gates)

    static void wiring() throws Exception {
        String pa = Files.readString(Path.of("app/src/main/java/in/roomstage/player/PlayerActivity.java"));
        String ac = Files.readString(Path.of("app/src/main/java/in/roomstage/player/audio/AudioConvert.java"));
        String cr = Files.readString(Path.of("app/src/main/java/in/roomstage/player/CodecReport.java"));
        String vp = Files.readString(Path.of("app/src/main/java/in/roomstage/player/VideoPath.java"));

        check(pa.contains("peakNitsMeasured") && pa.contains("getDesiredMaxLuminance"), "wire.sixFactsRealPanel",
            "sixFacts reads the measured content peak and the display's own desired-max luminance (not tgtNits)");
        check(pa.contains("recentRate("), "wire.frameVerdictRecent",
            "frameVerdict quotes the recent ring slope, not rendered/wall-age since build");
        check(pa.contains("codecForFormat("), "wire.codecForFormatCallsite",
            "PlayerActivity's fallback paths ask codecForFormat (DV-AV1 included), not the mime-only codecFor");
        check(ac.contains("applyShorts("), "wire.exportPermutationCallsite",
            "AudioConvert's FfmpegExpose decode path permutes samples before consume() (a real call site, V92 rule)");
        check(cr.contains("declares too small"), "wire.codecReportText",
            "CodecReport's software-video line describes the real 0.13.1+ dav1d rules, not 'when the device has no AV1 decoder'");
        check(vp.contains("Dolby Vision fix (HEVC)"), "wire.dvCounterLabels",
            "VideoPath step labels say the fix/count steps are HEVC-shaped, so AV1 DV files don't print fake zeros");
    }
}
