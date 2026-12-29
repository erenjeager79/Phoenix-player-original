// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import java.util.Locale;

/** 0.2.6 info overlay: picture format lines (pure, host-tested). */
public final class VideoInfoText {
    private VideoInfoText() { }

    /** Codec profile name from the RFC 6381 codecs string ("hvc1.2.4.L153.B0" -> "Main 10"), or "". */
    public static String profile(Format f) {
        String c = f == null || f.codecs == null ? "" : f.codecs;
        try {
            if (c.startsWith("hvc1.") || c.startsWith("hev1.")) {
                String p = c.split("\\.")[1].replaceAll("[A-Za-z]", "");
                switch (Integer.parseInt(p)) {
                    case 1: return "Main";
                    case 2: return "Main 10";
                    case 3: return "Main Still";
                    case 4: return "Range Ext";
                    default: return "profile " + p;
                }
            }
            if (c.startsWith("avc1.") || c.startsWith("avc3.")) {
                int pi = Integer.parseInt(c.substring(5, 7), 16);
                switch (pi) {
                    case 66: return "Baseline";
                    case 77: return "Main";
                    case 100: return "High";
                    case 110: return "High 10";
                    case 122: return "High 4:2:2";
                    case 244: return "High 4:4:4";
                    default: return "profile " + pi;
                }
            }
            if (c.startsWith("av01.")) { String[] p = c.split("\\."); return p[1].equals("0") ? "Main" : p[1].equals("1") ? "High" : "Professional"; }
            if (c.startsWith("vp09.")) return "profile " + Integer.parseInt(c.split("\\.")[1]);
        } catch (RuntimeException ignored) { }
        return "";
    }

    /** Bit depth: ColorInfo luma bit depth if the extractor set it, else from the codecs string; -1 if unknown. */
    public static int bitDepth(Format f) { return bitDepth(f, -1); }

    /**
     * 0.13.7 (GOAL I, DG-5): the bit depth with the active decoder's report as a hint. Order is honesty first:
     * what the format signals wins; a PQ/HLG picture is a 10-bit film by definition; only then may the decoder
     * that is actually decoding fill the gap (the 0.13.6 dumps showed "unknown" for AV1 films the app's dav1d
     * was decoding, whose stream depth it knows). Still -1 when nothing knows.
     */
    public static int bitDepth(Format f, int decoderHint) {
        int bd = bitDepthSignalled(f);
        if (bd > 0) return bd;
        if (f != null && f.colorInfo != null && (f.colorInfo.colorTransfer == C.COLOR_TRANSFER_ST2084
            || f.colorInfo.colorTransfer == C.COLOR_TRANSFER_HLG)) return 10;
        return decoderHint == 8 || decoderHint == 10 ? decoderHint : -1;
    }

    private static int bitDepthSignalled(Format f) {
        if (f == null) return -1;
        if (f.colorInfo != null && f.colorInfo.lumaBitdepth != Format.NO_VALUE && f.colorInfo.lumaBitdepth > 0) return f.colorInfo.lumaBitdepth;
        String c = f.codecs == null ? "" : f.codecs;
        try {
            if (c.startsWith("av01.") || c.startsWith("vp09.")) { String[] p = c.split("\\."); if (p.length > 3) return Integer.parseInt(p[3]); }
        } catch (RuntimeException ignored) { }
        String pr = profile(f);
        if (pr.equals("Main 10") || pr.equals("High 10")) return 10;
        if (pr.equals("Main") || pr.equals("High") || pr.equals("Baseline")) return 8;
        if (f.customData instanceof DvCompat.Info || MimeTypes.VIDEO_DOLBY_VISION.equals(f.sampleMimeType)) return 10;
        // 0.2.8: these formats only have 8-bit pictures (the software decoder's VC-1 / MPEG-2 showed "bit depth ?")
        String m = f.sampleMimeType == null ? "" : f.sampleMimeType;
        if (m.equals(MimeTypes.VIDEO_VC1) || m.equals(MimeTypes.VIDEO_MPEG2) || m.equals(MimeTypes.VIDEO_MPEG) || m.equals("video/wvc1")
            || m.equals("video/x-ms-wmv") || m.equals(MimeTypes.VIDEO_H263) || m.equals(MimeTypes.VIDEO_MP4V)) return 8;
        return -1;
    }

    public static String colorSpace(int cs) {
        switch (cs) {
            case C.COLOR_SPACE_BT709: return "BT.709";
            case C.COLOR_SPACE_BT601: return "BT.601";
            case C.COLOR_SPACE_BT2020: return "BT.2020";
            default: return "";
        }
    }

    public static String range(int r) {
        switch (r) {
            case C.COLOR_RANGE_LIMITED: return "limited range";
            case C.COLOR_RANGE_FULL: return "full range";
            default: return "";
        }
    }

    public static String transfer(int t) {
        switch (t) {
            case C.COLOR_TRANSFER_ST2084: return "PQ (HDR10)";
            case C.COLOR_TRANSFER_HLG: return "HLG";
            case C.COLOR_TRANSFER_SDR: return "SDR";
            case C.COLOR_TRANSFER_SRGB: return "sRGB";
            case C.COLOR_TRANSFER_GAMMA_2_2: return "gamma 2.2";
            case C.COLOR_TRANSFER_LINEAR: return "linear";
            default: return "";
        }
    }

    public static boolean isHdr(Format f) {
        if (f == null) return false;
        if (f.colorInfo != null && (f.colorInfo.colorTransfer == C.COLOR_TRANSFER_ST2084 || f.colorInfo.colorTransfer == C.COLOR_TRANSFER_HLG)) return true;
        return DvCompat.profileOf(f) >= 0;
    }

    /** MaxCLL / MaxFALL / mastering peak from Media3's 25-byte static HDR info (little endian), or "". */
    public static String staticHdr(byte[] h) {
        if (h == null || h.length < 25 || h[0] != 0) return "";
        int maxLum = u16(h, 17), maxCll = u16(h, 21), maxFall = u16(h, 23);
        StringBuilder s = new StringBuilder();
        if (maxLum > 0) s.append("mastering ").append(maxLum).append(" nits");
        if (maxCll > 0) s.append(s.length() > 0 ? " · " : "").append("MaxCLL ").append(maxCll);
        if (maxFall > 0) s.append(s.length() > 0 ? " · " : "").append("MaxFALL ").append(maxFall);
        return s.toString();
    }

    private static int u16(byte[] b, int i) { return (b[i] & 0xFF) | ((b[i + 1] & 0xFF) << 8); }

    /**
     * Picture lines for the info overlay.
     * @param display e.g. "HDR10 HLG" (types the display supports) or "" if none
     * @param hdrNow  "yes (2.3× headroom)" / "no" / "unknown (Android 14+)"
     */
    public static String lines(Format f, VideoProbe.Result r, String display, String hdrNow) {
        if (f == null) return "";
        StringBuilder s = new StringBuilder();
        ColorInfo ci = f.colorInfo;
        boolean dvDecoder = MimeTypes.VIDEO_DOLBY_VISION.equals(f.sampleMimeType); // 0.2.6.1
        int bd = bitDepth(f);
        s.append("Colour: ").append(bd > 0 ? bd + "-bit" : "bit depth ?");
        String pr = profile(f);
        if (!pr.isEmpty()) s.append(" (").append(pr).append(')');
        if (ci != null) {
            String cs = colorSpace(ci.colorSpace), rg = range(ci.colorRange), tr = transfer(ci.colorTransfer);
            s.append(" · ").append(cs.isEmpty() ? "primaries not signalled" : cs);
            s.append(" · ").append(rg.isEmpty() ? "range not signalled (limited assumed)" : rg);
            s.append(" · ").append(tr.isEmpty() ? (dvDecoder ? "transfer from the Dolby Vision metadata" : "transfer not signalled") : tr);
            String st = staticHdr(ci.hdrStaticInfo);
            if (!st.isEmpty()) s.append("\n  HDR static: ").append(st);
        } else if (dvDecoder) {
            s.append(" · colour comes from the Dolby Vision metadata (the Dolby Vision decoder handles it)");
        } else if (r != null && (r.hdr10plus || r.dvRpu) && bd >= 10) { // 0.2.6.1: HDR10+/DV metadata only exists on PQ video
            s.append(" · not signalled in the file; ").append(r.hdr10plus ? "HDR10+" : "Dolby Vision").append(" metadata found, so this is PQ / BT.2020 HDR");
        } else {
            s.append(" · not signalled in the file (decoder default, usually BT.709 limited SDR)");
        }
        { String hp = hdr10PlusLine(f, r); if (!hp.isEmpty()) s.append("\n  ").append(hp); }
        String dv = DvCompat.describe(f);
        if (dv != null) s.append("\n  ").append(dv);
        String dg = DvCompat.diag(f, DvConvert.stats); // 0.3.2
        if (dg != null) s.append("\n  ").append(dg);
        if (r != null && r.bdDovi != null) s.append("\n  Blu-ray: ").append(r.bdDovi);
        if (r != null && dv == null && r.dvRpu) s.append("\n  Dolby Vision RPU present (decoded as ").append(MimeTypes.VIDEO_H265.equals(f.sampleMimeType) ? "HEVC" : f.sampleMimeType).append(')');
        s.append('\n').append(displayLine(f, display, hdrNow));
        return s.toString();
    }

    /** 0.4.52: the HDR10+ line on its own ("HDR10+: …"), or "" when the file is not HDR video at all. */
    public static String hdr10PlusLine(Format f, VideoProbe.Result r) {
        if (f == null || r == null) return "";
        boolean hevcOrAv1 = MimeTypes.VIDEO_H265.equals(f.sampleMimeType) || MimeTypes.VIDEO_AV1.equals(f.sampleMimeType) || MimeTypes.VIDEO_DOLBY_VISION.equals(f.sampleMimeType);
        if (r.hdr10plus || r.vp9Supplemental) return "HDR10+: yes (dynamic metadata" + (r.vp9Supplemental && !r.hdr10plus ? ", VP9 block additions" : "") + ")";
        if (hevcOrAv1 && isHdr(f)) return "HDR10+: " + (r.scanned > 0 ? "no (first " + r.scanned + " frames checked)" : "checking…");
        return "";
    }

    /** 0.4.52: the display line on its own ("Display: HDR … · showing HDR now: …"). */
    public static String displayLine(Format f, String display, String hdrNow) {
        StringBuilder b = new StringBuilder("Display: ").append(display == null || display.isEmpty() ? "SDR only" : "HDR " + display);
        if (f != null && isHdr(f)) b.append(" · showing HDR now: ").append(hdrNow == null ? "unknown" : hdrNow);
        return b.toString();
    }

    /**
     * 0.4.52 (prompt part 3): the two lines the overlay keeps — the HDR10+ state, unchanged, and the display line.
     * Everything else that used to come out of {@link #lines} (colour signalling, the Dolby Vision profile and its
     * letterbox metadata report) is engineering detail: it lives in Details, not over the film.
     */
    public static String shortLines(Format f, VideoProbe.Result r, String display, String hdrNow) {
        if (f == null) return "";
        StringBuilder s = new StringBuilder();
        String hp = hdr10PlusLine(f, r);
        if (!hp.isEmpty()) s.append(hp).append('\n');
        String cl = colourLine(f, r); // 0.4.54: the colour the picture is in and whether it is HDR or SDR
        if (!cl.isEmpty()) s.append(cl).append('\n');
        s.append(displayLine(f, display, hdrNow));
        return s.toString();
    }

    /**
     * 0.4.54: one line — the colour the picture is in, its bit depth, and one word for HDR or SDR.
     * "Colour: BT.2020 · 10-bit · HDR10 (PQ)" or "Colour: BT.709 · 8-bit · SDR".
     */
    public static String colourLine(Format f, VideoProbe.Result r) {
        if (f == null) return "";
        StringBuilder s = new StringBuilder("Colour: ").append(primariesWord(f, r));
        int bd = bitDepth(f);
        if (bd > 0) s.append(" \u00b7 ").append(bd).append("-bit");
        s.append(" \u00b7 ").append(hdrWord(f, r));
        return s.toString();
    }

    /** The primaries the picture is coded in, or the honest default when the file signals none. */
    public static String primariesWord(Format f, VideoProbe.Result r) {
        if (f == null) return "";
        if (f.colorInfo != null) {
            String cs = colorSpace(f.colorInfo.colorSpace);
            if (!cs.isEmpty()) return cs;
        }
        if (DvCompat.profileOf(f) >= 0 || MimeTypes.VIDEO_DOLBY_VISION.equals(f.sampleMimeType)) return "BT.2020 (Dolby Vision)";
        if ((r != null && (r.hdr10plus || r.dvRpu)) && bitDepth(f) >= 10) return "BT.2020 (from the HDR metadata)";
        return "BT.709 (not signalled)";
    }

    /** One word: the HDR flavour the picture is in, or SDR. */
    public static String hdrWord(Format f, VideoProbe.Result r) {
        if (f == null) return "";
        if (DvCompat.profileOf(f) >= 0 || MimeTypes.VIDEO_DOLBY_VISION.equals(f.sampleMimeType)) return "HDR (Dolby Vision)";
        if (r != null && r.hdr10plus) return "HDR (HDR10+)";
        if (f.colorInfo != null) {
            if (f.colorInfo.colorTransfer == C.COLOR_TRANSFER_ST2084) return "HDR (PQ)";
            if (f.colorInfo.colorTransfer == C.COLOR_TRANSFER_HLG) return "HDR (HLG)";
            if (f.colorInfo.colorTransfer == C.COLOR_TRANSFER_SDR) return "SDR";
        }
        if (r != null && r.dvRpu && bitDepth(f) >= 10) return "HDR (Dolby Vision metadata)";
        return "SDR";
    }

    public static String fps(float f) { return String.format(Locale.US, "%.3f", f); }
}
