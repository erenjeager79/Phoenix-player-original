// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.os.Build;
import android.view.Display;
import androidx.media3.decoder.ffmpeg.FfmpegLibrary;

/** Device capability report for Phase 0 (what this tablet can decode, in hardware or software). */
public final class CodecReport {
    private static final String[][] MIMES = {
        {"video/av01", "AV1"}, {"video/hevc", "HEVC"}, {"video/avc", "H.264"}, {"video/x-vnd.on2.vp9", "VP9"},
        {"video/dolby-vision", "Dolby Vision"}, {"video/wvc1", "VC-1 (wvc1)"}, {"video/x-ms-wmv", "VC-1/WMV"},
        {"video/mpeg2", "MPEG-2"},
        {"audio/ac3", "AC-3"}, {"audio/eac3", "E-AC-3"}, {"audio/eac3-joc", "E-AC-3 JOC (Atmos)"}, {"audio/ac4", "AC-4"},
        {"audio/true-hd", "TrueHD"}, {"audio/vnd.dts", "DTS"}, {"audio/vnd.dts.hd", "DTS-HD"}, {"audio/mp4a-latm", "AAC"},
        {"audio/flac", "FLAC"}, {"audio/opus", "Opus"}, {"audio/raw", "PCM"},
    };
    private static final String[][] FFMPEG = {
        {"audio/true-hd", "TrueHD"}, {"audio/vnd.dts", "DTS"}, {"audio/vnd.dts.hd", "DTS-HD"}, {"audio/ac3", "AC-3"},
        {"audio/eac3", "E-AC-3"}, {"audio/flac", "FLAC"}, {"audio/alac", "ALAC"}, {"audio/mpeg", "MP3"}, {"audio/mp4a-latm", "AAC"},
    };

    public static String build(Context ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("Phoenix Player ").append(BuildInfo.VERSION).append(" codec report\n");
        sb.append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append(" (").append(Build.DEVICE).append("), Android ")
            .append(Build.VERSION.RELEASE).append(" API ").append(Build.VERSION.SDK_INT).append(", SoC ")
            .append(Build.VERSION.SDK_INT >= 31 ? Build.SOC_MODEL : Build.HARDWARE).append("\n\n");
        MediaCodecInfo[] infos = new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos();
        for (String[] m : MIMES) {
            sb.append("== ").append(m[1]).append(" (").append(m[0]).append(")\n");
            boolean any = false;
            for (MediaCodecInfo i : infos) {
                if (i.isEncoder()) continue;
                for (String t : i.getSupportedTypes()) {
                    if (!t.equalsIgnoreCase(m[0])) continue;
                    any = true;
                    sb.append("  ").append(i.getName());
                    if (Build.VERSION.SDK_INT >= 29) sb.append(i.isHardwareAccelerated() ? "  [HW]" : "  [SW]").append(i.isAlias() ? " alias" : "");
                    try {
                        MediaCodecInfo.CodecCapabilities cc = i.getCapabilitiesForType(t);
                        if (cc.getVideoCapabilities() != null) {
                            MediaCodecInfo.VideoCapabilities v = cc.getVideoCapabilities();
                            sb.append("  max ").append(v.getSupportedWidths().getUpper()).append('x').append(v.getSupportedHeights().getUpper());
                            sb.append("  4K24:").append(yn(v.areSizeAndRateSupported(3840, 2160, 24)));
                            sb.append(" 4K60:").append(yn(v.areSizeAndRateSupported(3840, 2160, 60)));
                            sb.append(" 1080p60:").append(yn(v.areSizeAndRateSupported(1920, 1080, 60)));
                            sb.append(" 4K120:").append(yn(v.areSizeAndRateSupported(3840, 2160, 120))); // 0.2.6.2
                            sb.append("  profiles:");
                            int shown = 0;
                            for (MediaCodecInfo.CodecProfileLevel pl : cc.profileLevels) { if (shown++ < 12) sb.append(' ').append(pl.profile).append(t.equalsIgnoreCase("video/dolby-vision") ? "/L" + (32 - Integer.numberOfLeadingZeros(pl.level)) : ""); } // 0.2.6.2: DV max level
                        }
                        if (cc.getAudioCapabilities() != null) sb.append("  max channels ").append(cc.getAudioCapabilities().getMaxInputChannelCount());
                    } catch (Throwable e) { sb.append("  (caps error ").append(e.getClass().getSimpleName()).append(')'); }
                    sb.append('\n');
                }
            }
            if (!any) sb.append("  (no platform decoder)\n");
        }
        sb.append("\n== FFmpeg extension (Jellyfin media3-ffmpeg-decoder 1.9.0+1)\n");
        try {
            boolean ok = FfmpegLibrary.isAvailable();
            sb.append("  loaded: ").append(ok).append(ok ? ", version " + FfmpegLibrary.getVersion() : "").append('\n');
            if (ok) for (String[] f : FFMPEG) sb.append("  ").append(f[1]).append(": ").append(yn(FfmpegLibrary.supportsFormat(f[0]))).append('\n');
        } catch (Throwable e) { sb.append("  error: ").append(e).append('\n'); }

        sb.append("\n== Display\n");
        Display d = ctx.getDisplay();
        if (d != null) {
            Display.Mode mode = d.getMode();
            sb.append("  current ").append(mode.getPhysicalWidth()).append('x').append(mode.getPhysicalHeight()).append(" @ ").append(fmt(mode.getRefreshRate())).append(" Hz\n  modes:");
            for (Display.Mode mm : d.getSupportedModes()) sb.append(' ').append(mm.getPhysicalWidth()).append('x').append(mm.getPhysicalHeight()).append('@').append(fmt(mm.getRefreshRate()));
            sb.append("\n  HDR types:");
            Display.HdrCapabilities hc = d.getHdrCapabilities();
            if (hc != null) for (int t : hc.getSupportedHdrTypes()) sb.append(' ').append(t == 1 ? "DolbyVision" : t == 2 ? "HDR10" : t == 3 ? "HLG" : t == 4 ? "HDR10+" : String.valueOf(t));
            sb.append('\n');
        }
        sb.append("\n== Audio outputs\n");
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        for (AudioDeviceInfo dev : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            sb.append("  type ").append(dev.getType()).append(' ').append(dev.getProductName()).append("  channels ");
            for (int c : dev.getChannelCounts()) sb.append(c).append(' ');
            sb.append(" encodings ");
            for (int e : dev.getEncodings()) sb.append(e).append(' ');
            sb.append('\n');
        }
        if (Build.VERSION.SDK_INT >= 32) {
            android.media.Spatializer sp = am.getSpatializer();
            sb.append("  Android spatializer: level ").append(sp.getImmersiveAudioLevel()).append(", available ").append(sp.isAvailable()).append(", enabled ").append(sp.isEnabled()).append('\n');
            android.media.AudioAttributes aa = new android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE).build();
            AudioFormat f51 = new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(48000).setChannelMask(AudioFormat.CHANNEL_OUT_5POINT1).build();
            sb.append("  5.1 PCM can be spatialized: ").append(sp.canBeSpatialized(aa, f51)).append('\n');
        }
        sb.append("\nNotes: [HW]/[SW] from Android's isHardwareAccelerated().\n");
        sb.append("Phoenix Player software video decoder (FFmpeg + dav1d): ").append(in.roomstage.player.video.FfVideo.available()
            ? in.roomstage.player.video.FfVideo.version() + " \u2014 VC-1, WMV3, MPEG-1/2, H.264 (on request), bwdif deinterlacer; used when the list above has no decoder for a video. "
                + "AV1 (dav1d): only when the list above has neither a hardware AV1 decoder nor the system dav1d (0.4.1)."
            : in.roomstage.player.video.FfVideo.version()).append('\n');
        return sb.toString();
    }

    // ------------------------------------------------------------------ 0.4.6 structured report for the Details screen
    private static final String[][] VIDEO = {
        {"video/hevc", "HEVC (H.265)"}, {"video/avc", "H.264 (AVC)"}, {"video/av01", "AV1"}, {"video/x-vnd.on2.vp9", "VP9"},
        {"video/dolby-vision", "Dolby Vision"}, {"video/x-vnd.on2.vp8", "VP8"}, {"video/mpeg2", "MPEG-2"}, {"video/mp4v-es", "MPEG-4 Part 2"},
        {"video/wvc1", "VC-1"}, {"video/3gpp", "H.263"},
    };
    private static final String[][] AUDIO = {
        {"audio/mp4a-latm", "AAC"}, {"audio/ac3", "Dolby Digital (AC-3)"}, {"audio/eac3", "Dolby Digital Plus (E-AC-3)"},
        {"audio/eac3-joc", "Dolby Atmos in DD+ (JOC)"}, {"audio/ac4", "Dolby AC-4"}, {"audio/true-hd", "Dolby TrueHD"}, {"audio/vnd.dts", "DTS"},
        {"audio/vnd.dts.hd", "DTS-HD"}, {"audio/flac", "FLAC"}, {"audio/opus", "Opus"}, {"audio/vorbis", "Vorbis"}, {"audio/mpeg", "MP3"},
        {"audio/alac", "ALAC"},
    };

    /** HDR formats a decoder lists in its profile levels ("HDR10, HDR10+", "DV P5, P8"), or "". Pure (host-tested). */
    public static String hdrProfiles(String mime, int[] profiles) {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        java.util.TreeSet<Integer> dv = new java.util.TreeSet<>();
        for (int p : profiles) {
            switch (mime) {
                case "video/hevc":
                    if (p == 0x1000) out.add("HDR10");
                    if (p == 0x2000) out.add("HDR10+");
                    if (p == 2) out.add("10-bit");
                    break;
                case "video/av01":
                    if ((p & 0x1000) != 0) out.add("HDR10");
                    if ((p & 0x2000) != 0) out.add("HDR10+");
                    if (p == 2) out.add("10-bit");
                    break;
                case "video/x-vnd.on2.vp9":
                    if (p == 0x1000 || p == 0x2000) out.add("HDR10");
                    if (p == 0x4000 || p == 0x8000) out.add("HDR10+");
                    if (p == 4 || p == 8) out.add("10-bit");
                    break;
                case "video/dolby-vision":
                    if (p > 0) dv.add(Integer.numberOfTrailingZeros(p));
                    break;
                case "video/avc":
                    if (p == 0x10) out.add("High 10");
                    break;
                default:
            }
        }
        if (!dv.isEmpty()) {
            StringBuilder b = new StringBuilder("profiles");
            for (int n : dv) b.append(" P").append(n);
            out.add(b.toString());
        }
        if (out.contains("HDR10") || out.contains("HDR10+")) out.remove("10-bit"); // HDR implies 10-bit
        return String.join(", ", out);
    }

    /** Device sections for the Details screen: device, video decoders, audio decoders, Phoenix decoders, display, outputs. */
    public static java.util.List<DetailsView.Section> deviceSections(Context ctx) {
        java.util.List<DetailsView.Section> list = new java.util.ArrayList<>();
        DetailsView.Section dev = new DetailsView.Section("This device");
        dev.row("Model", Build.MANUFACTURER + " " + Build.MODEL + " (" + Build.DEVICE + ")");
        dev.row("Android", Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")");
        dev.row("Chip", Build.VERSION.SDK_INT >= 31 ? Build.SOC_MANUFACTURER + " " + Build.SOC_MODEL : Build.HARDWARE);
        dev.row("Player", "Phoenix Player " + BuildInfo.VERSION);
        list.add(dev);

        MediaCodecInfo[] infos;
        try { infos = new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos(); } catch (Throwable e) { infos = new MediaCodecInfo[0]; }
        DetailsView.Section vid = new DetailsView.Section("Video decoders");
        for (String[] m : VIDEO) vid.row(m[1], describe(infos, m[0], true));
        vid.note("HW = hardware decoder (fast, power-efficient; needed for 4K HDR). SW = software. Sizes are the largest the decoder reports.");
        list.add(vid);
        DetailsView.Section aud = new DetailsView.Section("Audio decoders");
        for (String[] m : AUDIO) aud.row(m[1], describe(infos, m[0], false));
        list.add(aud);

        DetailsView.Section own = new DetailsView.Section("Phoenix Player's own decoders");
        try {
            boolean ok = FfmpegLibrary.isAvailable();
            if (ok) {
                StringBuilder b = new StringBuilder();
                for (String[] f : FFMPEG) if (FfmpegLibrary.supportsFormat(f[0])) b.append(b.length() > 0 ? ", " : "").append(f[1]);
                own.row("FFmpeg audio", b + " \u00b7 " + FfmpegLibrary.getVersion());
            } else own.row("FFmpeg audio", "not loaded");
        } catch (Throwable e) { own.row("FFmpeg audio", "error: " + e.getClass().getSimpleName()); }
        own.row("Software video", in.roomstage.player.video.FfVideo.available()
            ? "VC-1, WMV3, MPEG-1/2, H.264 (on request), AV1 via dav1d when the phone declares too small a size or the AV1 switch is on, Dolby Vision 10 (AV1) via dav1d as HDR10 when the phone declares no DV10 decoder \u00b7 " + in.roomstage.player.video.FfVideo.version()
            : in.roomstage.player.video.FfVideo.version());
        list.add(own);

        DetailsView.Section disp = new DetailsView.Section("Display");
        Display d = ctx.getDisplay();
        if (d != null) {
            Display.Mode mode = d.getMode();
            disp.row("Now", mode.getPhysicalWidth() + " \u00d7 " + mode.getPhysicalHeight() + " @ " + fmt(mode.getRefreshRate()) + " Hz");
            java.util.TreeSet<String> rates = new java.util.TreeSet<>((x, y) -> Float.compare(Float.parseFloat(x), Float.parseFloat(y)));
            for (Display.Mode mm : d.getSupportedModes()) rates.add(String.format(java.util.Locale.US, "%.0f", mm.getRefreshRate()));
            disp.row("Refresh rates", String.join(", ", rates) + " Hz");
            Display.HdrCapabilities hc = d.getHdrCapabilities();
            StringBuilder h = new StringBuilder();
            if (hc != null) for (int t : hc.getSupportedHdrTypes()) h.append(h.length() > 0 ? ", " : "").append(t == 1 ? "Dolby Vision" : t == 2 ? "HDR10" : t == 3 ? "HLG" : t == 4 ? "HDR10+" : "type " + t);
            disp.row("HDR", h.length() == 0 ? "SDR only" : h.toString());
            if (hc != null && hc.getDesiredMaxLuminance() > 0)
                disp.row("Brightness", String.format(java.util.Locale.US, "peak %.0f nits \u00b7 full-screen %.0f nits", hc.getDesiredMaxLuminance(), hc.getDesiredMaxAverageLuminance()));
        }
        list.add(disp);

        DetailsView.Section outs = new DetailsView.Section("Audio outputs");
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            for (AudioDeviceInfo dv : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                StringBuilder ch = new StringBuilder();
                for (int cc : dv.getChannelCounts()) ch.append(ch.length() > 0 ? "/" : "").append(cc);
                String enc = encodings(dv.getEncodings());
                outs.row(outputType(dv.getType()), (dv.getProductName() == null ? "" : dv.getProductName() + " \u00b7 ") + (ch.length() > 0 ? ch + " ch" : "any channels")
                    + (enc.isEmpty() ? "" : " \u00b7 " + enc));
            }
            if (Build.VERSION.SDK_INT >= 32) {
                android.media.Spatializer sp = am.getSpatializer();
                outs.row("Android spatial audio", (sp.getImmersiveAudioLevel() > 0 ? "supported" : "not supported") + (sp.isEnabled() ? ", on" : ", off")
                    + " (Phoenix Surround does its own; Device Dolby/Direct uses this)");
            }
        } catch (Throwable e) { outs.note("Could not read the outputs: " + e.getClass().getSimpleName()); }
        list.add(outs);
        return list;
    }

    private static String describe(MediaCodecInfo[] infos, String mime, boolean video) {
        StringBuilder hw = new StringBuilder(), sw = new StringBuilder();
        for (MediaCodecInfo i : infos) {
            if (i.isEncoder()) continue;
            if (Build.VERSION.SDK_INT >= 29 && i.isAlias()) continue;
            for (String t : i.getSupportedTypes()) {
                if (!t.equalsIgnoreCase(mime)) continue;
                boolean isHw = Build.VERSION.SDK_INT >= 29 ? i.isHardwareAccelerated() : !i.getName().startsWith("c2.android") && !i.getName().startsWith("OMX.google");
                StringBuilder b = isHw ? hw : sw;
                if (b.length() > 0) { b.append("; "); }
                b.append(i.getName());
                try {
                    MediaCodecInfo.CodecCapabilities cc = i.getCapabilitiesForType(t);
                    if (video && cc.getVideoCapabilities() != null) {
                        MediaCodecInfo.VideoCapabilities v = cc.getVideoCapabilities();
                        b.append(" \u00b7 up to ").append(v.getSupportedWidths().getUpper()).append('\u00d7').append(v.getSupportedHeights().getUpper());
                        boolean k60 = v.areSizeAndRateSupported(3840, 2160, 60), k120 = v.areSizeAndRateSupported(3840, 2160, 120), k24 = v.areSizeAndRateSupported(3840, 2160, 24);
                        b.append(k120 ? " \u00b7 4K120" : k60 ? " \u00b7 4K60" : k24 ? " \u00b7 4K24" : v.areSizeAndRateSupported(1920, 1080, 60) ? " \u00b7 1080p60" : "");
                        int[] pr = new int[cc.profileLevels.length];
                        for (int k = 0; k < pr.length; k++) pr[k] = cc.profileLevels[k].profile;
                        String hdr = hdrProfiles(mime.toLowerCase(java.util.Locale.ROOT), pr);
                        if (!hdr.isEmpty()) b.append(" \u00b7 ").append(hdr);
                    }
                    if (!video && cc.getAudioCapabilities() != null) b.append(" \u00b7 up to ").append(cc.getAudioCapabilities().getMaxInputChannelCount()).append(" ch");
                } catch (Throwable ignored) { }
            }
        }
        if (hw.length() == 0 && sw.length() == 0) return "\u2014 not on this device";
        StringBuilder out = new StringBuilder();
        if (hw.length() > 0) out.append("HW  ").append(hw);
        if (sw.length() > 0) out.append(out.length() > 0 ? "\n" : "").append("SW  ").append(sw);
        return out.toString();
    }

    static String outputType(int t) {
        switch (t) {
            case AudioDeviceInfo.TYPE_BUILTIN_SPEAKER: return "Speaker";
            case AudioDeviceInfo.TYPE_BUILTIN_EARPIECE: return "Earpiece";
            case AudioDeviceInfo.TYPE_WIRED_HEADPHONES: return "Wired headphones";
            case AudioDeviceInfo.TYPE_WIRED_HEADSET: return "Wired headset";
            case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP: return "Bluetooth";
            case AudioDeviceInfo.TYPE_BLUETOOTH_SCO: return "Bluetooth (calls)";
            case AudioDeviceInfo.TYPE_HDMI: return "HDMI";
            case AudioDeviceInfo.TYPE_HDMI_ARC: return "HDMI ARC";
            case AudioDeviceInfo.TYPE_USB_DEVICE: case AudioDeviceInfo.TYPE_USB_HEADSET: return "USB audio";
            case 26: return "Bluetooth LE audio";
            case 30: return "Bluetooth LE broadcast";
            case 29: return "HDMI eARC";
            case AudioDeviceInfo.TYPE_TELEPHONY: return "Telephony";
            default: return "Output type " + t;
        }
    }

    static String encodings(int[] e) {
        java.util.LinkedHashSet<String> s = new java.util.LinkedHashSet<>();
        for (int x : e) {
            switch (x) {
                case AudioFormat.ENCODING_AC3: s.add("AC-3"); break;
                case AudioFormat.ENCODING_E_AC3: s.add("E-AC-3"); break;
                case AudioFormat.ENCODING_E_AC3_JOC: s.add("Atmos (JOC)"); break;
                case AudioFormat.ENCODING_DOLBY_TRUEHD: s.add("TrueHD"); break;
                case AudioFormat.ENCODING_DTS: s.add("DTS"); break;
                case AudioFormat.ENCODING_DTS_HD: s.add("DTS-HD"); break;
                case AudioFormat.ENCODING_AC4: s.add("AC-4"); break;
                case AudioFormat.ENCODING_PCM_FLOAT: s.add("PCM float"); break;
                case AudioFormat.ENCODING_PCM_24BIT_PACKED: case AudioFormat.ENCODING_PCM_32BIT: s.add("PCM 24/32-bit"); break;
                default:
            }
        }
        return String.join(", ", s);
    }

    private static String yn(boolean b) { return b ? "yes" : "no"; }
    private static String fmt(float f) { return String.format(java.util.Locale.US, "%.2f", f); }
}
