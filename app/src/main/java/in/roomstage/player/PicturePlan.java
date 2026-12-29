package in.roomstage.player;

import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.container.NalUnitUtil;

import java.util.List;

/**
 * 0.2.7 "Everything picture": decides what the GL video pipeline ({@link VideoGl}) has to do for the current video. Pure
 * (host-tested). Inputs come from the stream (format, codec data), the screen, the decoder and the settings.
 *
 * Rules:
 *  - Tone mapping (HDR -> SDR) only when wanted: setting Always, or Auto on a screen without HDR for that transfer. First the
 *    decoder is asked (Android 12+, KEY_COLOR_TRANSFER_REQUEST = SDR); only if it says no, the GL shader does it. Never for
 *    Dolby Vision (its colours are not HDR10/HLG; only a DV decoder can show them).
 *  - Enhanced contours on HDR keep HDR: drawn into a 10-bit BT.2020 PQ window (no tone mapping, no 8-bit step).
 *  - Deinterlacing in GL only for interlaced streams decoded in hardware (the software decoder deinterlaces with bwdif),
 *    and only with the setting "All".
 *  - Dolby Vision: never through GL (the DV decoder's output is left untouched).
 */
public final class PicturePlan {
    private PicturePlan() { }

    public static final int TONEMAP_OFF = 0, TONEMAP_AUTO = 1, TONEMAP_ALWAYS = 2;
    /** DEINT_AUTO: everywhere (GPU for hardware decoders, bwdif in software); DEINT_SW: only the software decoder's bwdif. */
    public static final int DEINT_OFF = 0, DEINT_AUTO = 1, DEINT_SW = 2;

    /** Transfer of the stream as GlShaders.TF_*. */
    public static int transfer(Format f) {
        ColorInfo c = f == null ? null : f.colorInfo;
        if (c == null) return GlShaders.TF_SDR;
        if (c.colorTransfer == C.COLOR_TRANSFER_ST2084) return GlShaders.TF_PQ;
        if (c.colorTransfer == C.COLOR_TRANSFER_HLG) return GlShaders.TF_HLG;
        return GlShaders.TF_SDR;
    }

    public static boolean fullRange(Format f) { return f != null && f.colorInfo != null && f.colorInfo.colorRange == C.COLOR_RANGE_FULL; }

    /** Content peak in cd/m2 from the HDR static info (MaxCLL, else mastering peak), 1000 if unknown; clamped to 400..10000. */
    public static float peakNits(Format f) {
        float m = peakNitsMeasured(f);
        return m > 0 ? m : 1000f;
    }

    /**
     * 0.13.7 (GOAL I, DG-4): the content peak the file actually declares, or 0 when it declares none.
     * Reporting and the six-questions must never present the planning default (1000) as a measurement —
     * an SDR file with no HDR static info said "peaks at 1000 nits" in the 0.13.6 dumps. 0 means unknown.
     */
    public static float peakNitsMeasured(Format f) {
        byte[] h = f == null || f.colorInfo == null ? null : f.colorInfo.hdrStaticInfo;
        int maxMaster = 0, maxCll = 0;
        if (h != null && h.length >= 25) {
            maxMaster = (h[17] & 0xff) | (h[18] & 0xff) << 8;
            maxCll = (h[21] & 0xff) | (h[22] & 0xff) << 8;
        }
        int v = maxCll > 0 ? maxCll : maxMaster;
        return v > 0 ? Math.max(400, Math.min(10000, v)) : 0f;
    }

    /** Is tone mapping wanted for this transfer? screenPq / screenHlg: the screen lists HDR10 / HLG. */
    public static boolean wantSdr(int pref, int transfer, boolean screenPq, boolean screenHlg) {
        if (transfer == GlShaders.TF_SDR || pref == TONEMAP_OFF) return false;
        if (pref == TONEMAP_ALWAYS) return true;
        return transfer == GlShaders.TF_PQ ? !screenPq : !screenHlg;
    }

    /**
     * The plan for the current video.
     * @param decoderToneMapped null = not asked / no answer yet, TRUE = the decoder outputs SDR, FALSE = it refused
     * @param interlaced 1 / 0 / -1 unknown ({@link #interlaced})
     * @param decoderName null until the decoder is known; "ffmpeg-..." = the app's own software decoder
     * @param api Build.VERSION.SDK_INT
     */
    public static VideoGl.Plan plan(Format f, boolean contoursPref, int toneMapPref, int deintPref, boolean screenPq, boolean screenHlg,
                                    Boolean decoderToneMapped, int interlaced, String decoderName, int api) {
        return plan(f, contoursPref, toneMapPref, deintPref, screenPq, screenHlg, decoderToneMapped, interlaced, decoderName, api, false);
    }

    /**
     * 0.4.48 (register A2, opt-in): the Dolby Vision plan.
     *
     * <p>Default ({@code dvSharpen == false}): unchanged since 0.2.7 — an empty plan, so the decoder writes straight to the
     * screen and the Dolby Vision signal reaches the display's own engine untouched. That is the only way to keep real
     * Dolby Vision, and it is why "Enhanced contours" has always said "Dolby Vision video".</p>
     *
     * <p>Opt-in ({@code dvSharpen == true}): the frames are taken through GL and the contours pass runs on them. This has a
     * price the switch says out loud — <b>the display no longer receives Dolby Vision</b>. What it receives is the 10-bit
     * BT.2020 PQ picture the container itself declares (the overlay calls it "PQ (HDR10)"), sharpened. The Dolby Vision
     * metadata is not applied by the panel any more, so the picture is the base layer's rendition plus the detail pass.
     * Nobody can know in advance whether a given vendor decoder emits PQ or Dolby's IPT here, so the caller must treat a
     * wrong-coloured result as a refusal and fall back to the direct path — which PlayerActivity does, per video.</p>
     */
    public static VideoGl.Plan plan(Format f, boolean contoursPref, int toneMapPref, int deintPref, boolean screenPq, boolean screenHlg,
                                    Boolean decoderToneMapped, int interlaced, String decoderName, int api, boolean dvSharpen) {
        VideoGl.Plan p = new VideoGl.Plan();
        boolean dv = f != null && MimeTypes.VIDEO_DOLBY_VISION.equals(f.sampleMimeType);
        int tf = transfer(f);
        p.fullRange = fullRange(f);
        p.srcNits = peakNits(f);
        if (dv) { // nothing unless the user asked for the detail pass (contours report "Dolby Vision video" as before)
            if (!dvSharpen || !contoursPref) return p;
            // Dolby Vision is PQ by definition: when the track does not declare a transfer, PQ is still the right shader
            p.transfer = tf == GlShaders.TF_SDR ? GlShaders.TF_PQ : tf;
            p.contours = f.width <= 0 || (long) f.width * f.height <= 3840L * 2160L;
            p.toneMap = false;   // tone mapping a DV picture would be a second, wrong mapping
            p.deint = false;     // DV is never interlaced
            p.hdrOut = p.contours;
            if (!p.needed()) { p.hdrOut = false; }
            return p;
        }
        if (wantSdr(toneMapPref, tf, screenPq, screenHlg)) {
            if (Boolean.TRUE.equals(decoderToneMapped)) tf = GlShaders.TF_SDR;          // decoder delivers SDR
            else if (api >= 31 && decoderToneMapped == null) return waiting(p);          // decoder answer pending: direct path meanwhile
            else p.toneMap = true;                                                       // decoder refused / Android 11: GL
        }
        p.transfer = tf;
        p.contours = contoursPref && (f == null || (long) f.width * f.height <= 3840L * 2160L);
        p.hdrOut = tf != GlShaders.TF_SDR && !p.toneMap && p.contours;
        p.deint = deintPref == DEINT_AUTO && interlaced == 1 && decoderName != null && !decoderName.startsWith("ffmpeg-");
        if (!p.needed()) { p.hdrOut = false; }
        return p;
    }

    private static VideoGl.Plan waiting(VideoGl.Plan p) { p.contours = p.toneMap = p.deint = p.hdrOut = false; p.waiting = true; return p; }

    // ---------------------------------------------------------------- interlace detection from the codec data
    /** 1 interlaced, 0 progressive, -1 unknown — from the sequence headers in the codec data (no frame parsing). */
    public static int interlaced(Format f) {
        if (f == null) return -1;
        return interlaced(f.sampleMimeType, f.initializationData);
    }

    public static int interlaced(String mime, List<byte[]> init) {
        if (mime == null || init == null || init.isEmpty()) return -1;
        switch (mime) {
            case MimeTypes.VIDEO_VC1: return vc1Interlace(init);
            case MimeTypes.VIDEO_MPEG2: return mpeg2Interlace(init);
            case MimeTypes.VIDEO_H264: return h264Interlace(init);
            default: return -1;
        }
    }

    /** VC-1 advanced profile sequence header: INTERLACE is bit 41 after the 00 00 01 0F start code. */
    static int vc1Interlace(List<byte[]> init) {
        for (byte[] b : init)
            for (int i = 0; b != null && i + 9 < b.length; i++)
                if (b[i] == 0 && b[i + 1] == 0 && b[i + 2] == 1 && b[i + 3] == 0x0F) {
                    int profile = (b[i + 4] & 0xff) >> 6;
                    if (profile != 3) return 0;
                    int bit = 41, by = i + 4 + bit / 8;
                    return ((b[by] & 0xff) >> (7 - bit % 8)) & 1;
                }
        return -1;
    }

    /** MPEG-2 sequence extension (00 00 01 B5, id 1): progressive_sequence. No extension = MPEG-1 = progressive. */
    static int mpeg2Interlace(List<byte[]> init) {
        boolean seq = false;
        for (byte[] b : init)
            for (int i = 0; b != null && i + 5 < b.length; i++) {
                if (b[i] != 0 || b[i + 1] != 0 || b[i + 2] != 1) continue;
                int code = b[i + 3] & 0xff;
                if (code == 0xB3) seq = true;
                if (code == 0xB5 && ((b[i + 4] & 0xff) >> 4) == 1) return ((b[i + 5] & 0xff) >> 3 & 1) == 1 ? 0 : 1;
            }
        return seq ? 0 : -1;
    }

    /** H.264 SPS frame_mbs_only_flag (0 = fields / MBAFF possible = interlaced coding). */
    static int h264Interlace(List<byte[]> init) {
        for (byte[] b : init)
            for (int i = 0; b != null && i + 4 < b.length; i++)
                if (b[i] == 0 && b[i + 1] == 0 && b[i + 2] == 1 && (b[i + 3] & 0x1f) == 7) {
                    try {
                        NalUnitUtil.SpsData s = NalUnitUtil.parseSpsNalUnit(b, i + 3, b.length);
                        return s.frameMbsOnlyFlag ? 0 : 1;
                    } catch (RuntimeException e) { return -1; }
                }
        return -1;
    }
}
