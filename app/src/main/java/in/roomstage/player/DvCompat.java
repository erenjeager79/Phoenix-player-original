// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;

/**
 * 0.2.6 Dolby Vision compatibility (pure, host-tested).
 *
 * Media3 1.9.0 only falls back to the base-layer codec for DV profiles 4/8/9/10 when the device has no Dolby Vision
 * decoder. Profile 7 (UHD Blu-ray, dual layer) gets no fallback, so the video track is unsupported and only the sound
 * plays. A profile 7 base layer is plain HDR10 HEVC; the enhancement layer and the RPU travel in NAL unit types 63/62,
 * which an HEVC decoder ignores. So the track is re-labelled as HEVC (what Kodi does) unless the phone has a Dolby
 * Vision decoder that declares profile 7. Profile 5 is left alone: its base layer is IPT-PQ-c2, not HDR10, and would
 * show wrong (green/purple) colours on an HEVC decoder.
 */
public final class DvCompat {
    private DvCompat() { }

    /** Set by the activity: the "play the HDR10 base layer" option (default on). */
    public static volatile boolean enabled = true;
    /** Set by the activity from MediaCodecList: a Dolby Vision decoder that declares profile 7 (DvheDtb). */
    public static volatile boolean deviceCanP7 = false;
    /** Set by the activity: the phone has any Dolby Vision decoder. */
    public static volatile boolean deviceHasDv = false;
    /** 0.2.6.1, set by the activity: bit p set = the phone has a Dolby Vision decoder that declares DV profile p. */
    public static volatile int deviceDvProfiles = 0;
    /** 0.2.6.1, set by the activity: Dolby Vision found only inside the video stream (RPU NAL units, no container flag) is
     *  played with the phone's Dolby Vision decoder when it supports that profile (option, default on). */
    public static volatile boolean rpuDetect = true;
    /** 0.2.6.2: set while the current file was switched to HEVC because the DV decoder produced no frames. */
    public static volatile boolean fallbackActive = false;
    /** 0.3.0, set by the activity: profile 7 is converted to profile 8.1 for the phone's Dolby Vision decoder (option, default on). */
    public static volatile boolean convert81 = true;
    /** 0.3.1, set by the activity: impossible Dolby Vision L5 letterbox offsets are zeroed ({@link DvConvert}, option, default on). */
    public static volatile boolean fixL5 = true; // 0.4.0: always on (the Picture switch was removed)
    /** 0.3.2: Dolby Vision profile 8 is played as plain HDR10, its RPUs removed. 0.4.0: set by the activity while the HDR10
     *  fallback is active for the current video ({@link #fallbackActive}). */
    public static volatile boolean stripDv = false;

    /** 0.3.0: profile 7 can be converted to 8.1 for this phone right now (option on, a DV decoder for profile 8, no fallback). */
    public static boolean to81Possible() { return convert81 && deviceSupports(8) && !fallbackActive; }

    /** 0.3.0: level fits the phone's profile 8 decoder (0 = the decoder declares no level: allowed). */
    static boolean levelFits81(int level, int[] maxLevels) {
        int max = maxLevels != null && maxLevels.length > 8 ? maxLevels[8] : 0;
        return max <= 0 || level <= 0 || level <= max;
    }

    /** android.media.MediaCodecInfo.CodecProfileLevel DolbyVisionProfile* bit -> DV profile number (0x1 -> 0 ... 0x400 -> 10). */
    public static int profilesFromCodecBits(int[] codecProfiles) {
        int m = 0;
        if (codecProfiles != null) for (int b : codecProfiles) if (b > 0 && Integer.bitCount(b) == 1) { int p = Integer.numberOfTrailingZeros(b); if (p <= 10) m |= 1 << p; }
        return m;
    }

    /** 0.2.6.2: highest DV level the phone's decoder declares per profile (index = profile, 0 = unknown / no limit known). */
    public static volatile int[] deviceDvMaxLevel = new int[11];

    /** Highest declared level per profile from MediaCodecInfo profile/level pairs (DolbyVisionLevel bit 0x1 = level 1 ... 0x1000 = 13). */
    public static int[] maxLevelsFromCodec(int[] profiles, int[] levels) {
        int[] m = new int[11];
        if (profiles == null || levels == null) return m;
        for (int i = 0; i < Math.min(profiles.length, levels.length); i++) {
            int pb = profiles[i], lb = levels[i];
            if (pb <= 0 || Integer.bitCount(pb) != 1 || lb <= 0) continue;
            int p = Integer.numberOfTrailingZeros(pb);
            if (p > 10) continue;
            int lv = 32 - Integer.numberOfLeadingZeros(lb); // highest set bit -> level number
            if (lv > m[p]) m[p] = lv;
        }
        return m;
    }

    public static boolean deviceSupports(int profile) { return profile >= 0 && profile <= 10 && (deviceDvProfiles & (1 << profile)) != 0; }

    /** What we know about the Dolby Vision signalling of a track (kept in Format.customData after a rewrite). */
    public static final class Info {
        public final int profile, level;
        public final String codecs;
        public final boolean baseLayerOnly;
        /** 0.2.6.1: profile read from the RPU in the video stream (the container does not declare Dolby Vision). */
        public final boolean fromRpu;
        /** 0.2.6.2: >0 when the stream's level is above what the phone's DV decoder declares (kept on the base layer). */
        public int decoderMaxLevel;
        /** 0.3.0: profile 7 converted to 8.1 on the fly ({@link DvConvert}): the decoder sees a single-layer profile 8.1 stream. */
        public boolean to81;
        /** 0.3.0: why a profile 7 track plays as the HDR10 base layer (decided when the format was adapted), or null. */
        public String baseReason;
        /** 0.4.52: this track was reduced to its HDR10 base layer by {@link #adapt} (a profile 7 file on a phone without a
         *  profile 7 decoder). Distinct from the profile 8 strip, which also ends up HEVC without metadata. */
        public boolean baseLayerPlayback;
        /** 0.3.2: profile 8 played as plain HDR10, the Dolby Vision metadata (RPU) removed by {@link DvConvert} (option). */
        public boolean stripped;
        public Info(int profile, int level, String codecs, boolean baseLayerOnly) { this(profile, level, codecs, baseLayerOnly, false); }
        public Info(int profile, int level, String codecs, boolean baseLayerOnly, boolean fromRpu) {
            this.profile = profile; this.level = level; this.codecs = codecs; this.baseLayerOnly = baseLayerOnly; this.fromRpu = fromRpu;
        }
        @Override public String toString() { return "DV profile " + profile + (level > 0 ? " level " + level : "") + (baseLayerOnly ? " (base layer)" : ""); }
    }

    /** Parses "dvhe.07.06", "dvh1.08.06", "dvav.09.05", "dav1.10.09" -> {profile, level}; null if not a DV codecs string. */
    public static int[] parse(String codecs) {
        if (codecs == null) return null;
        for (String c : codecs.split(",")) {
            String s = c.trim();
            if (!(s.startsWith("dvhe.") || s.startsWith("dvh1.") || s.startsWith("dvav.") || s.startsWith("dva1.") || s.startsWith("dav1."))) continue;
            String[] p = s.split("\\.");
            if (p.length < 2) return null;
            try {
                int profile = Integer.parseInt(p[1]);
                int level = p.length > 2 ? Integer.parseInt(p[2]) : 0;
                return new int[]{profile, level};
            } catch (NumberFormatException e) { return null; }
        }
        return null;
    }

    /** DV profile of a format: from the original codecs or from our Info after a rewrite; -1 if not Dolby Vision. */
    public static int profileOf(Format f) {
        if (f == null) return -1;
        if (f.customData instanceof Info) return ((Info) f.customData).to81 ? 8 : ((Info) f.customData).profile; // 0.3.0: what the decoder sees
        int[] pl = parse(f.codecs);
        return pl == null ? (MimeTypes.VIDEO_DOLBY_VISION.equals(f.sampleMimeType) ? 0 : -1) : pl[0];
    }

    /** True if the base layer of this profile is ordinary HDR10/SDR HEVC (decodable without Dolby Vision). */
    public static boolean hevcCompatible(int profile) { return profile == 7 || profile == 8 || profile == 4 || profile == 6; }

    /**
     * Returns the format to hand to Media3: profile 7 relabelled as HEVC (codecs cleared so the HEVC decoder's profile
     * check is not confused by "dvhe"), else the unchanged format.
     */
    public static Format adapt(Format f, boolean enabled, boolean deviceCanP7) { return adapt(f, enabled, deviceCanP7, false, null); }

    /**
     * 0.3.0: as above, but first choice (when {@code to81} = {@link #to81Possible()}) is the conversion to profile 8.1: the
     * track stays Dolby Vision, labelled "dvhe.08.LL" (same prefix and level), and {@link DvConvert} rewrites the samples.
     * Not when the level is above what the phone's profile 8 decoder declares; then the HDR10 base layer as before.
     */
    public static Format adapt(Format f, boolean enabled, boolean deviceCanP7, boolean to81, int[] maxLevels) {
        if (f == null || deviceCanP7) return f;
        boolean dvMime = MimeTypes.VIDEO_DOLBY_VISION.equals(f.sampleMimeType);
        int[] pl = parse(f.codecs);
        if (pl == null || pl[0] != 7) return f;
        if (!dvMime && !MimeTypes.VIDEO_H265.equals(f.sampleMimeType)) return f;
        if (to81 && levelFits81(pl[1], maxLevels)) {
            String c81 = codecs81(f.codecs);
            Info i = new Info(7, pl[1], f.codecs, false);
            i.to81 = true;
            return f.buildUpon().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).setCodecs(c81).setCustomData(i).build();
        }
        if (!enabled && !fallbackActive) return f; // 0.4.0: the per-video HDR10 fallback also plays the base layer
        Info bi = new Info(pl[0], pl[1], f.codecs, true);
        // 0.4.52 (prompt part 7): a base-layer track reaches the decoder WITHOUT its Dolby Vision metadata, so it must say
        // so to the decode path as well as to the readout. Until now only the profile 8 strip set this flag, and a profile 7
        // file reduced to its base layer was described one way and decoded another — the contradiction the register found.
        // DvConvert now removes the RPUs it used to leave in, and VideoPath.c.decStripped counts them, so the two numbers
        // in Details describe one thing.
        bi.stripped = true;
        bi.baseLayerPlayback = true;
        bi.baseReason = fallbackActive ? "the Dolby Vision decoder gave no picture" : !convert81 ? "conversion to 8.1 is off"
            : !deviceSupports(8) ? "no Dolby Vision decoder for profile 8 here" : to81 ? "level above this phone's Dolby Vision decoder" : "conversion to 8.1 not possible";
        return f.buildUpon()
            .setSampleMimeType(MimeTypes.VIDEO_H265)
            .setCodecs(null)
            .setCustomData(bi)
            .build();
    }

    /** "dvhe.07.06" -> "dvhe.08.06" (prefix and level kept; other entries of a list dropped). */
    static String codecs81(String codecs) {
        for (String c : codecs.split(",")) {
            String t = c.trim();
            int[] pl = parse(t);
            if (pl == null) continue;
            String[] p = t.split("\\.");
            return p[0] + ".08" + (p.length > 2 ? "." + p[2] : "");
        }
        return codecs;
    }

    // ------------------------------------------------------------------ 0.2.6.1: Dolby Vision found only in the stream (RPU)

    /**
     * Profile from a Dolby Vision RPU NAL unit (HEVC type 62; b[s] = first NAL header byte, escaped bytes allowed), following
     * the RPU data header as read by dovi_tool: 5 = single layer IPT (vdr_rpu_profile 0, full range), 8 = HDR10/SDR/HLG
     * compatible, 7 = dual layer with 12-bit output, 4 = dual layer otherwise. -1 if not a parsable RPU.
     */
    public static int rpuProfile(byte[] b, int s, int e) {
        if (b == null || e - s < 6 || ((b[s] >> 1) & 0x3F) != 62) return -1;
        byte[] p = VideoProbe.unescape(b, s + 2, Math.min(e, s + 2 + 64));
        if (p.length < 4 || (p[0] & 0xFF) != 0x19) return -1;
        Bits r = new Bits(p, 1);
        try {
            int rpuType = r.u(6), rpuFormat = r.u(11);
            if (rpuType != 2) return -1;
            int vdrProfile = r.u(4);
            r.u(4); // vdr_rpu_level
            if (r.u(1) == 0) return vdrProfile == 1 ? 8 : -1; // no sequence info: cannot tell 7 from 8; 8 is the common one
            r.u(1); // chroma_resampling_explicit_filter_flag
            int coefType = r.u(2);
            if (coefType == 0) r.ue();
            r.u(2); // vdr_rpu_normalized_idc
            boolean blFullRange = r.u(1) == 1;
            if (vdrProfile == 0) return blFullRange ? 5 : -1;
            if (vdrProfile != 1) return -1;
            if ((rpuFormat & 0x700) != 0) return 8;
            r.ue(); r.ue(); // bl, el bit depth - 8
            int vdrBitDepthMinus8 = r.ue();
            r.u(1); r.u(3); // spatial_resampling_filter_flag, reserved
            boolean elSpatial = r.u(1) == 1, disableResidual = r.u(1) == 1;
            if (elSpatial && !disableResidual) return vdrBitDepthMinus8 == 4 ? 7 : 4;
            return 8;
        } catch (IndexOutOfBoundsException ex) { return -1; }
    }

    private static final class Bits {
        final byte[] b; int pos;
        Bits(byte[] b, int byteOff) { this.b = b; this.pos = byteOff * 8; }
        int u(int n) { int v = 0; for (int i = 0; i < n; i++) { int bit = (b[pos >> 3] >> (7 - (pos & 7))) & 1; pos++; v = (v << 1) | bit; } return v; }
        int ue() { int z = 0; while (u(1) == 0) { if (++z > 31) throw new IndexOutOfBoundsException(); } return z == 0 ? 0 : (1 << z) - 1 + u(z); }
    }

    /** Dolby Vision level from picture size and frame rate (Dolby's level table, pixel rate per second). */
    public static int level(int w, int h, float fps) {
        if (w <= 0 || h <= 0) return 6;
        float f = fps > 0 ? fps : 24f;
        double pps = (double) w * h * f;
        double[] max = {22118400, 27648000, 49766400, 62208000, 124416000, 199065600, 248832000, 398131200, 497664000, 995328000, 995328000, 1990656000, 3981312000.0};
        for (int i = 0; i < max.length; i++) if (pps <= max[i] * 1.001) return i + 1;
        return 13;
    }

    /**
     * Decision for an HEVC track whose container says nothing about Dolby Vision but whose first access unit carries an
     * RPU of profile {@code rpuProfile}: profiles 5 and 8 go to the phone's Dolby Vision decoder when it declares that
     * profile (and the option is on); otherwise the format stays HEVC and only remembers what was found.
     */
    public static Format fromRpu(Format f, int rpuProfile, boolean rpuDetect, int deviceProfiles) { return fromRpu(f, rpuProfile, rpuDetect, deviceProfiles, null); }

    /** As above; 0.2.6.2: also stays HEVC when the stream's level (size x frame rate) is above the decoder's declared maximum. */
    public static Format fromRpu(Format f, int rpuProfile, boolean rpuDetect, int deviceProfiles, int[] maxLevels) {
        return fromRpu(f, rpuProfile, rpuDetect, deviceProfiles, maxLevels, false);
    }

    /** 0.3.0: as above; a profile 7 RPU (dual-layer .ts / MKV without the DV flag) is converted to 8.1 when {@code to81}. */
    public static Format fromRpu(Format f, int rpuProfile, boolean rpuDetect, int deviceProfiles, int[] maxLevels, boolean to81) {
        if (f == null || rpuProfile < 0 || !MimeTypes.VIDEO_H265.equals(f.sampleMimeType) || f.customData != null) return f;
        int lv = level(f.width, f.height, f.frameRate);
        String codecs = String.format(java.util.Locale.US, "dvhe.%02d.%02d", rpuProfile, lv);
        if (rpuProfile == 7 && to81 && rpuDetect && (deviceProfiles & (1 << 8)) != 0 && levelFits81(lv, maxLevels)) {
            Info i = new Info(7, lv, codecs, false, true);
            i.to81 = true;
            return f.buildUpon().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).setCodecs(String.format(java.util.Locale.US, "dvhe.08.%02d", lv))
                .setCustomData(i).build();
        }
        boolean dvDecoder = rpuDetect && (rpuProfile == 5 || rpuProfile == 8) && (deviceProfiles & (1 << rpuProfile)) != 0;
        int max = maxLevels != null && rpuProfile < maxLevels.length ? maxLevels[rpuProfile] : 0;
        if (dvDecoder && max > 0 && lv > max) {
            Info i = new Info(rpuProfile, lv, codecs, rpuProfile != 5, true);
            i.decoderMaxLevel = max;
            return f.buildUpon().setCustomData(i).build();
        }
        if (dvDecoder) return f.buildUpon().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).setCodecs(codecs)
            .setCustomData(new Info(rpuProfile, lv, codecs, false, true)).build();
        return f.buildUpon().setCustomData(new Info(rpuProfile, lv, codecs, rpuProfile != 5, true)).build();
    }

    /**
     * 0.3.2: with {@link #stripDv} on, a Dolby Vision profile 8 HEVC track (declared by the file or found in the stream) becomes
     * plain HEVC (its base layer is HDR10/HLG/SDR) and {@link DvConvert} removes the RPU NAL units, so no decoder or display
     * applies Dolby Vision metadata. Profile 5 (no compatible base layer), 7 (own switches), AVC/AV1 profiles: unchanged.
     */
    public static Format strip(Format f) {
        if (!stripDv || f == null) return f;
        Info i = f.customData instanceof Info ? (Info) f.customData : null;
        if (i != null && (i.to81 || i.stripped)) return f;
        boolean dvMime = MimeTypes.VIDEO_DOLBY_VISION.equals(f.sampleMimeType);
        if (!dvMime && !(i != null && i.fromRpu && MimeTypes.VIDEO_H265.equals(f.sampleMimeType))) return f;
        int profile, level; String codecs;
        if (i != null) { profile = i.profile; level = i.level; codecs = i.codecs; }
        else {
            int[] pl = parse(f.codecs);
            if (pl == null) return f;
            String c0 = f.codecs.trim();
            if (!(c0.startsWith("dvhe.") || c0.startsWith("dvh1."))) return f; // HEVC-based only
            profile = pl[0]; level = pl[1]; codecs = f.codecs;
        }
        if (profile != 8) return f;
        Info n = new Info(8, level, codecs, true, i != null && i.fromRpu);
        n.stripped = true;
        return f.buildUpon().setSampleMimeType(MimeTypes.VIDEO_H265).setCodecs(null).setCustomData(n).build();
    }

    /** 0.3.2: this track goes out with its Dolby Vision metadata removed. */
    public static boolean isStripped(Format f) { return f != null && f.customData instanceof Info && ((Info) f.customData).stripped; }

    /**
     * 0.4.51 (register A5): this track reaches the decoder WITHOUT its Dolby Vision metadata, by either route — the
     * profile 8 strip, or a profile 7 file played as its HDR10 base layer. Diagnostics only: the decoder path keeps asking
     * {@link #isStripped}, so nothing about how a file is decoded changes here. Without this, a profile 7 file that had
     * been reduced to its base layer still answered "metadata removed: no" and the overlay fell back to the letterbox line.
     */
    public static boolean dvDropped(Format f) {
        if (f == null) return false;
        if (isStripped(f)) return true;
        return f.customData instanceof Info && ((Info) f.customData).baseLayerPlayback;
    }

    /**
     * 0.3.2: what happened to the Dolby Vision metadata in this file so far (info overlay / long-press), or null when the
     * track is not Dolby Vision.
     */
    public static String diag(Format f, DvConvert.Stats st) {
        if (f == null || st == null || profileOf(f) < 0) return null;
        // 0.4.45: two stages did the removal (extractor and decoder input) and only the second one is usually non-zero;
        // printing one of them alone read as a contradiction next to the frame counters. Both are shown now.
        if (dvDropped(f)) { // 0.4.51 (A5): both routes, and the two stages named, always in that order
            long ex = st.stripped, di = VideoPath.c.decStripped;
            if (ex + di == 0) return "Dolby Vision data is not sent to the decoder (only its base layer is) \u2192 the panel "
                + "is given HDR10; nothing needed removing at either stage";
            return "Dolby Vision data removed: " + ex + " frames in the extractor, " + di + " at the decoder input \u2192 full HDR10 picture";
        }
        Info i = f.customData instanceof Info ? (Info) f.customData : null;
        if (i != null && i.to81) return null; // the 8.1 line already counts the RPUs
        if (!fixL5) return "Letterbox check: off";
        if (!st.l5Check) return "Letterbox check: not needed for this track ("
            + (!MimeTypes.VIDEO_DOLBY_VISION.equals(f.sampleMimeType) ? "not played by the Dolby Vision decoder" : "full-height picture") + ")";
        StringBuilder b = new StringBuilder("Dolby Vision metadata: ");
        if (st.samples == 0) b.append("checking…");
        else if (st.samples > 0 && st.rpus == 0) b.append("no RPU found in ").append(st.samples).append(" frames").append(st.noStart > 0 ? " (" + st.noStart + " without start code)" : "");
        else {
            b.append(st.rpus - st.rpuBad).append(" RPUs read");
            if (st.rpuBad > 0) b.append(", ").append(st.rpuBad).append(" unreadable");
            b.append(" · letterbox data (L5): ");
            if (st.l5Seen == 0) b.append("none");
            else if (((long) st.seenL | st.seenR | st.seenT | st.seenB) == 0) b.append("all 0 (no bars)");
            else {
                b.append("largest top ").append(st.seenT).append(", bottom ").append(st.seenB);
                if (st.seenL != 0 || st.seenR != 0) b.append(", left ").append(st.seenL).append(", right ").append(st.seenR);
                b.append(st.l5Fixed > 0 ? " → fixed in " + st.l5Fixed + " frames" : " → fits the " + st.width + "×" + st.height + " picture, kept");
            }
        }
        return b.toString();
    }

    /** Whether a profile-5 picture is about to be shown by an ordinary HEVC decoder (wrong colours): warn the user. */
    public static boolean wrongColoursWarning(Format f) {
        return f != null && f.customData instanceof Info && ((Info) f.customData).fromRpu && ((Info) f.customData).profile == 5
            && MimeTypes.VIDEO_H265.equals(f.sampleMimeType);
    }

    /** One line for the info overlay / messages; null if the format is not Dolby Vision. */
    public static String describe(Format f) {
        String s = describeTrack(f);
        return s == null ? null : s + l5Note(DvConvert.stats);
    }

    /** 0.3.1: "; letterbox data ... ignored" when {@link DvConvert} zeroed wrong L5 offsets in this file, else "". */
    public static String l5Note(DvConvert.Stats st) {
        if (st == null || st.l5Fixed == 0) return "";
        StringBuilder b = new StringBuilder("; letterbox data (L5 offsets ");
        if (st.l5Top != 0 || st.l5Bottom != 0) b.append("top ").append(st.l5Top).append(", bottom ").append(st.l5Bottom);
        if (st.l5Left != 0 || st.l5Right != 0) b.append(st.l5Top != 0 || st.l5Bottom != 0 ? ", " : "").append("left ").append(st.l5Left).append(", right ").append(st.l5Right);
        return b.append(") does not fit the ").append(st.width).append("×").append(st.height).append(" picture → ignored, so the picture is not cut").toString();
    }

    private static String describeTrack(Format f) {
        if (f == null) return null;
        // 0.4.52 (prompt part 7): a profile 7 track reduced to its base layer says exactly that, with the reason. It used
        // to fall through to the profile-8 "off for this video" wording once both flags were set, which described the
        // wrong thing.
        if (f.customData instanceof Info && ((Info) f.customData).baseLayerPlayback) {
            Info i = (Info) f.customData;
            String s = "Dolby Vision profile " + i.profile + (i.level > 0 ? " level " + i.level : "")
                + (i.fromRpu ? " (found in the video stream)" : "") + " \u2192 HDR10 base layer";
            if (i.baseReason != null && !i.baseReason.isEmpty()) s += " (" + i.baseReason + ")";
            return s;
        }
        if (isStripped(f)) { // 0.3.2
            Info i = (Info) f.customData;
            return "Dolby Vision profile 8" + (i.level > 0 ? " level " + i.level : "") + (i.fromRpu ? " (found in the video stream)" : "")
                + " → HDR10 (Dolby Vision off for this video)";
        }
        if (f.customData instanceof Info && ((Info) f.customData).to81) { // 0.3.0
            Info i = (Info) f.customData;
            DvConvert.Stats st = DvConvert.stats;
            String layer = st.fel > 0 ? "FEL" : st.mel > 0 ? "MEL" : "";
            String s = "Dolby Vision profile 7" + (layer.isEmpty() ? "" : " " + layer) + (i.level > 0 ? " level " + i.level : "")
                + (i.fromRpu ? " (found in the video stream)" : "") + " → converted to profile 8.1 → Dolby Vision decoder";
            if (st.fel > 0) s += "; FEL detail layer skipped";
            if (st.kept > 0) s += "; " + st.kept + " RPU(s) not convertible, kept";
            return s;
        }
        if (f.customData instanceof Info && ((Info) f.customData).fromRpu) {
            Info i = (Info) f.customData;
            String s = "Dolby Vision profile " + i.profile + " level " + i.level + " (found in the video stream; the file does not declare it)";
            if (MimeTypes.VIDEO_DOLBY_VISION.equals(f.sampleMimeType)) return s + " → Dolby Vision decoder";
            if (i.decoderMaxLevel > 0) return s + " → base layer (HDR10): level " + i.level + " is above this phone's Dolby Vision decoder (level " + i.decoderMaxLevel + ")";
            if (fallbackActive) return s + " → base layer: the Dolby Vision decoder gave no picture, switched to HEVC for this file";
            if (i.profile == 5) return s + " → no Dolby Vision decoder for profile 5 here: colours are wrong (green/purple)";
            return s + " → base layer (" + (i.profile == 8 ? "HDR10/HLG/SDR" : "HDR10") + ")"
                + (!rpuDetect && i.profile == 8 && deviceSupports(8) ? "; Picture option off" : "");
        }
        if (f.customData instanceof Info) {
            Info i = (Info) f.customData;
            String why = i.baseReason != null ? i.baseReason : "no Dolby Vision decoder for profile 7";
            return "Dolby Vision profile " + i.profile + (i.level > 0 ? " level " + i.level : "") + " → HDR10 base layer (" + why + "; enhancement layer ignored)";
        }
        int[] pl = parse(f.codecs);
        if (pl == null && !MimeTypes.VIDEO_DOLBY_VISION.equals(f.sampleMimeType)) return null;
        String s = "Dolby Vision" + (pl != null ? " profile " + pl[0] + (pl[1] > 0 ? " level " + pl[1] : "") : "");
        if (pl != null && pl[0] == 5) s += " (single layer IPT, needs a Dolby Vision decoder)";
        else if (pl != null && pl[0] == 8) s += " (HDR10/HLG compatible base layer)";
        return s;
    }

    /** Message when a Dolby Vision track cannot be played on this phone. */
    public static String unsupportedMessage(Format f) {
        int p = profileOf(f);
        if (p == 5) return "Dolby Vision profile 5 needs a Dolby Vision decoder, which this phone doesn't have (no HDR10 version inside), so only the sound plays.";
        if (hevcCompatible(p) && !enabled) return "This phone can't play this Dolby Vision video" + (p > 0 ? " (profile " + p + ")" : "")
            + ". Turn on Picture › \"Unsupported Dolby Vision → HDR10\" to watch it in HDR10.";
        return "This phone has no decoder for this Dolby Vision video" + (p > 0 ? " (profile " + p + ")" : "") + ", so only the sound plays.";
    }
}
