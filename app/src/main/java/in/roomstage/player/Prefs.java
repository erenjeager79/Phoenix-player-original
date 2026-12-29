// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import in.roomstage.cinema.DialogueClarity;
import in.roomstage.cinema.MasterDynamics;
import in.roomstage.cinema.Scene;
import in.roomstage.player.dsp.DiscreteRenderer;
import in.roomstage.player.dsp.RoomStageEngine;

/**
 * Persisted settings. Defaults follow the plan: RoomStage ON, Top OFF, LFE Standard (only acts when present).
 * 0.2.0 additions all default to the 0.1.0 behaviour: speaker layout = 0.13 positions with 0 dB trims, aspect scale/pan
 * neutral, subtitle margin = the old fixed 6 %, landscape, background playback OFF, CPU hint OFF.
 */
public final class Prefs {
    public static final int ASPECT_FIT = 0, ASPECT_FILL = 1, ASPECT_STRETCH = 2, ASPECT_16_9 = 3, ASPECT_4_3 = 4, ASPECT_185 = 5, ASPECT_239 = 6, ASPECT_CUSTOM = 7;
    /** 0.2.4 presets, appended so stored 0.2.x indexes keep their meaning. ORIGINAL = 1 video pixel per screen pixel (mpv video-unscaled). */
    public static final int ASPECT_ORIGINAL = 8, ASPECT_235 = 9, ASPECT_240 = 10, ASPECT_21_9 = 11;
    public static final String[] ASPECT_NAMES = {"Fit", "Fill (crop)", "Stretch", "16:9", "4:3", "1.85:1", "2.39:1", "Custom ratio",
        "Original size", "2.35:1", "2.40:1", "21:9 (2.33:1)"};
    /** Order shown in the Aspect dialog. 0.4.0: only Fit, Original size, Stretch and Custom ratio are offered; stored presets are
     *  migrated by {@link VideoGeometry#migrate}. */
    public static final int[] ASPECT_ORDER = {ASPECT_FIT, ASPECT_ORIGINAL, ASPECT_STRETCH, ASPECT_CUSTOM};
    public static boolean aspectOffered(int a) { for (int o : ASPECT_ORDER) if (o == a) return true; return false; }
    public static final int ORIENT_LANDSCAPE = 0, ORIENT_PORTRAIT = 1, ORIENT_AUTO = 2;
    public static final String[] ORIENT_NAMES = {"Landscape", "Portrait", "Auto-rotate"};
    public static final float SUB_DEFAULT_MARGIN = .06f;
    /** Output modes (0.2.1). ROOMSTAGE = binaural for headphones; SPEAKER = plain stereo downmix in the app (louder on
     *  speakers, like Kodi/VLC); DIRECT = decoded audio handed to Android unchanged (device Dolby, Android downmix). */
    public static final int MODE_ROOMSTAGE = 0, MODE_SPEAKER = 1, MODE_DIRECT = 2;
    public static final String[] MODE_NAMES = {"Phoenix Surround (headphones)", "Speaker stereo", "Device Dolby/Direct"};
    public static final float BOOST_MAX_DB = 6f; // headphones: = RoomStage 0.13 MasterDynamics output volume limit
    /** 0.2.2 Speaker boost range. 0..+6 dB = 0.13 output volume (as 0.2.1); +6..+12 dB = extra pre-gain into the limiter. */
    public static final float SPEAKER_BOOST_MAX_DB = 12f;
    public static float boostMax(int mode) { return mode == MODE_SPEAKER ? SPEAKER_BOOST_MAX_DB : mode == MODE_ROOMSTAGE ? BOOST_MAX_DB : 0f; }

    private final SharedPreferences p;

    public Prefs(Context c) {
        p = c.getSharedPreferences("roomstage-player", Context.MODE_PRIVATE);
        // 0.1.0 -> 0.2.0: old "vertical offset" (-0.1..0.4, added to a fixed 6 % margin) becomes the bottom margin.
        if (!p.contains("subMargin") && p.contains("subOffset")) p.edit().putFloat("subMargin", SUB_DEFAULT_MARGIN + p.getFloat("subOffset", 0f)).apply();
    }

    /** Selected output mode; 0.1.0/0.2.0 "roomstage" switch migrates to RoomStage or Direct. */
    public int outputMode() {
        if (p.contains("outMode")) return Math.max(0, Math.min(2, p.getInt("outMode", MODE_ROOMSTAGE)));
        return p.getBoolean("roomstage", true) ? MODE_ROOMSTAGE : MODE_DIRECT;
    }
    public void outputMode(int v) { p.edit().putInt("outMode", v).putBoolean("roomstage", v == MODE_ROOMSTAGE).apply(); }
    public boolean roomStageMode() { return outputMode() == MODE_ROOMSTAGE; }
    /** Auto mode: RoomStage when headphones / USB audio / Bluetooth are connected, Speaker stereo on the built-in speaker. */
    public boolean autoMode() { return p.getBoolean("autoMode", false); }

    /**
     * 0.4.34: the startup intro (2 s phoenix). On by default, because it is the app's front door; the switch in Look
     * turns it off for anyone who wants to go straight to the file list.
     */
    public boolean showIntro() { return p.getBoolean("showIntro", true); }
    public void showIntro(boolean v) { p.edit().putBoolean("showIntro", v).apply(); }
    /** Volume boost per output mode, dB (0 .. +6), applied by 0.13 MasterDynamics before its .944 peak limiter. */
    public float boostDb(int mode) { return mode == MODE_SPEAKER ? p.getFloat("boostSpk", 0f) : mode == MODE_ROOMSTAGE ? p.getFloat("boostHp", 0f) : 0f; }
    public void boostDb(int mode, float db) { p.edit().putFloat(mode == MODE_SPEAKER ? "boostSpk" : "boostHp", Math.max(0, Math.min(boostMax(mode), db))).apply(); }
    /** Part of the boost that goes into 0.13's output volume (max +6 dB). */
    public float outputBoostDb(int mode) { return Math.min(BOOST_MAX_DB, boostDb(mode)); }
    /** Speaker boost above +6 dB (pre-gain into the limiter). */
    public float speakerPreDb(int mode) { return mode == MODE_SPEAKER ? Math.max(0f, boostDb(mode) - BOOST_MAX_DB) : 0f; }
    public boolean speakerLfe() { return p.getBoolean("speakerLfe", false); }
    public boolean stereo71() { return p.getBoolean("stereo71", false); }
    public boolean top() { return p.getBoolean("top", false); }
    public boolean lfe() { return p.getBoolean("lfe", true); }
    public boolean clarity() { return p.getBoolean("clarity", false); }
    public float clarityValue() { return p.getFloat("clarityValue", .5f); }
    public boolean leveler() { return p.getBoolean("leveler", false); }
    public float levelerStrength() { return p.getFloat("levelerStrength", .5f); }
    /** 0.4.6 Whisper Lift level (dsp.WhisperLift.OFF..STRONG); default Medium. */
    public int whisperLift() { return Math.max(0, Math.min(3, p.getInt("whisperLift", in.roomstage.player.dsp.WhisperLift.MEDIUM))); }
    public boolean maxHeadroom() { return p.getBoolean("maxHeadroom", false); }
    /** Opt-in content-aware headroom for discrete 5.1/7.1 routes; off preserves the power default. */
    public boolean correctedDiscrete() { return p.getBoolean("correctedDiscrete", false); }
    public boolean ffmpegFirst() { return p.getBoolean("ffmpegFirst", false); }
    public boolean cpuHint() { return p.getBoolean("cpuHint", false); }
    public boolean backgroundPlay() { return p.getBoolean("bgPlay", false); }
    public boolean infoPinned() { return p.getBoolean("infoPinned", false); }
    // 0.2.6: info overlay Off / With controls (default, = 0.2.5 unpinned) / Pinned; 0.2.5's "infoPinned" carries over
    public static final int INFO_OFF = 0, INFO_WITH_CONTROLS = 1, INFO_PINNED = 2;
    public static final String[] INFO_NAMES = {"Off", "With controls", "Pinned"};
    public int infoMode() { return infoModeFrom(p.getInt("infoMode", -1), infoPinned()); }
    /** Stored value (or -1 = never set) -> mode; a 0.2.5 "pinned" setting becomes Pinned, everything else With controls. */
    public static int infoModeFrom(int stored, boolean pinned025) {
        return stored >= INFO_OFF && stored <= INFO_PINNED ? stored : pinned025 ? INFO_PINNED : INFO_WITH_CONTROLS;
    }
    /** Whether the info overlay is on screen. Off hides it always (also before a video is opened). */
    public static boolean infoVisible(int mode, boolean controlsShowing, boolean noVideo, boolean pipOrLocked) {
        if (pipOrLocked || mode == INFO_OFF) return false;
        return mode == INFO_PINNED || controlsShowing || noVideo;
    }
    public void infoMode(int m) { p.edit().putInt("infoMode", Math.max(0, Math.min(2, m))).apply(); }
    /** 0.4.0: Dolby Vision this phone cannot play (profile 7 without 8.1, a failing Dolby Vision decoder) -> HDR10 (default off:
     *  the player says so and points to this switch). Replaces 0.2.6's "dvBaseLayer" (default on). */
    public boolean dvHdr10() { return p.contains("dvHdr10") ? p.getBoolean("dvHdr10", false) : p.getBoolean("dvStrip", false); } // 0.3.2 "plain HDR10" on -> on
    /** 0.4.0: this video always plays in HDR10 (chosen in the Dolby Vision info). */
    public boolean dvHdr10For(String key) { return key != null && p.getBoolean("dvh10:" + key, false); }
    public void dvHdr10For(String key, boolean v) { if (key == null) return; if (v) p.edit().putBoolean("dvh10:" + key, true).apply(); else p.edit().remove("dvh10:" + key).apply(); }
    /** 0.4.7: this video was switched to HDR10 automatically (Dolby Vision data that doesn't fit the picture / reached the plain
     *  HEVC decoder), with the reason; null = not automatic. Cleared by "Try Dolby Vision again". */
    public String dvAutoFor(String key) { return key == null ? null : p.getString("dvauto:" + key, null); }
    public void dvAutoFor(String key, String why) { if (key == null) return; if (why != null) p.edit().putString("dvauto:" + key, why).apply(); else p.edit().remove("dvauto:" + key).apply(); }
    /** 0.3.0: Dolby Vision profile 7 -> 8.1 on the fly for this phone's Dolby Vision decoder (default on; off = 0.2.8). */
    public boolean dv81() { return p.getBoolean("dv81", true); }
    /** 0.3.0: AV1 through the app's dav1d decoder when the phone has no hardware AV1 decoder (default on). */
    public boolean av1Dav1d() { return p.getBoolean("av1Dav1d", true); }
    /** 0.2.6: Device Dolby/Direct mode sends high-resolution PCM as float (24-bit sources keep their bits). */
    public boolean directFloat() { return p.getBoolean("directFloat", true); }
    /** 0.2.6: play the next video in the same folder when one ends (off by default). */
    public boolean autoNext() { return p.getBoolean("autoNext", false); }
    public int orientation() { return p.getInt("orientation", ORIENT_LANDSCAPE); }
    public void orientation(int v) { p.edit().putInt("orientation", v).apply(); }

    // ---- speaker layout (discrete sources only) ----
    public DiscreteRenderer.Layout layout() {
        DiscreteRenderer.Layout d = DiscreteRenderer.Layout.DEFAULT;
        return new DiscreteRenderer.Layout(p.getFloat("lyFront", (float) d.frontAz), p.getFloat("lySurround", (float) d.surroundAz),
            p.getFloat("lySide", (float) d.sideAz), p.getFloat("lyBack", (float) d.backAz), p.getFloat("lyCentreDb", d.centreDb), p.getFloat("lySurroundDb", d.surroundDb));
    }
    public void resetLayout() {
        p.edit().remove("lyFront").remove("lySurround").remove("lySide").remove("lyBack").remove("lyCentreDb").remove("lySurroundDb").apply();
    }

    // ---- aspect / video geometry ----
    public int aspect() { return p.getInt("aspect", ASPECT_FIT); }
    public void aspect(int v) { p.edit().putInt("aspect", v).apply(); }
    public float customW() { return p.getFloat("customW", 2.35f); }
    public float customH() { return p.getFloat("customH", 1f); }
    public float scaleX() { return p.getFloat("scaleX", 1f); }
    public float scaleY() { return p.getFloat("scaleY", 1f); }
    public float panX() { return p.getFloat("panX", 0f); }
    public float panY() { return p.getFloat("panY", 0f); }
    public void resetGeometry() {
        p.edit().remove("scaleX").remove("scaleY").remove("panX").remove("panY").apply();
    }
    /** 0.2.4: geometry for a video: its own override ("remember for this video") if saved, else the global default. */
    public VideoGeometry.Spec geometry(String uri) {
        VideoGeometry.Spec f = uri == null ? null : VideoGeometry.Spec.decode(p.getString("geo:" + uri, null));
        if (f != null) return VideoGeometry.migrate(f);
        VideoGeometry.Spec g = new VideoGeometry.Spec();
        g.aspect = aspect(); g.customW = customW(); g.customH = customH(); g.sx = scaleX(); g.sy = scaleY(); g.px = panX(); g.py = panY();
        return VideoGeometry.migrate(g);
    }
    public boolean hasFileGeometry(String uri) { return uri != null && VideoGeometry.Spec.decode(p.getString("geo:" + uri, null)) != null; }
    /** Saves to the video's override (uri != null) or to the global keys used since 0.2.0 (uri == null). */
    public void saveGeometry(VideoGeometry.Spec g, String uri) {
        if (uri != null) { p.edit().putString("geo:" + uri, g.encode()).apply(); return; }
        p.edit().putInt("aspect", g.aspect).putFloat("customW", g.customW).putFloat("customH", g.customH).putFloat("scaleX", g.sx)
            .putFloat("scaleY", g.sy).putFloat("panX", g.px).putFloat("panY", g.py).apply();
    }
    public void clearFileGeometry(String uri) { if (uri != null) p.edit().remove("geo:" + uri).apply(); }

    // ---- 0.2.4 subtitle style (defaults = the fixed 0.1.0-0.2.3 look: white bold sans, black outline 12 %, no shadow) ----
    public int subColor() { return p.getInt("subColor", 0); }
    public int subOutlineColor() { return p.getInt("subOutlineColor", 0); }
    public float subOutline() { return p.getFloat("subOutline", SubtitleStyle.DEFAULT_OUTLINE); }
    public boolean subShadow() { return p.getBoolean("subShadow", false); }
    public boolean subBold() { return p.getBoolean("subBold", true); }
    public int subFont() { return p.getInt("subFont", 0); }
    /** PGS image size: 0 = follow the text size (as before), else own multiplier. */
    public float pgsScale() { return p.getFloat("pgsScale", 0f); }
    /** PGS follows the text height setting (as before) or stays at its authored position. */
    public boolean pgsFollow() { return p.getBoolean("pgsFollow", true); }
    public void putInt(String key, int v) { p.edit().putInt(key, v).apply(); }

    // ---- 0.2.4 sync (renderer clock offsets; 0 = renderers not wrapped at all, exactly as before) ----
    /** Live subtitle delay for one video (any track, embedded or external), ms; + = later. */
    public long subDelayMs(String uri) { return uri == null ? 0 : p.getLong("subDelay:" + uri, 0); }
    public void subDelayMs(String uri, long ms) { if (uri != null) { if (ms == 0) p.edit().remove("subDelay:" + uri).apply(); else p.edit().putLong("subDelay:" + uri, ms).apply(); } }
    /** Global audio delay (e.g. Bluetooth), ms; + = sound later than picture. */
    public long audioDelayMs() { return p.getLong("audioDelay", 0); }
    public void audioDelayMs(long ms) { p.edit().putLong("audioDelay", ms).apply(); }

    // ---- 0.2.4 touch gestures (all OFF by default: a tap toggles the controls exactly as before) ----
    public boolean gPinch() { return p.getBoolean("gPinch", false); }
    public boolean gDoubleTap() { return p.getBoolean("gDoubleTap", false); }
    public boolean gSwipe() { return p.getBoolean("gSwipe", false); }
    public boolean gSeek() { return p.getBoolean("gSeek", false); }
    public boolean anyGesture() { return gPinch() || gDoubleTap() || gSwipe() || gSeek(); }

    // ---- 0.2.4 display / battery / polish ----
    /** 0.4.45: on by default. Off, 23.976 fps was shown at whatever the panel ran (90 Hz = 3.75:1 pulldown: judder). */
    public boolean matchRefresh() { return p.getBoolean("matchRefresh", true); }
    public boolean autoPip() { return p.getBoolean("autoPip", false); }
    public String recent() { return p.getString("recent", ""); }
    public void recent(String v) { p.edit().putString("recent", v).apply(); }

    // ---- subtitles ----
    public float subtitleScale() { return p.getFloat("subScale", 1f); }
    public void subtitleScale(float v) { p.edit().putFloat("subScale", v).apply(); }
    public float subtitleMargin() { return p.getFloat("subMargin", SUB_DEFAULT_MARGIN); }
    public void subtitleMargin(float v) { p.edit().putFloat("subMargin", v).apply(); }
    public float subtitleBgAlpha() { return p.getFloat("subBgAlpha", 0f); }
    public boolean contours() { return p.getBoolean("contours", false); }

    // 0.8.1 "The Wiring": the switches that make the 0.8.0 stages reachable from the app. Each defaults to the
    // behaviour of the build before it, so an upgrade changes nothing until the user asks for it.
    /** A2-6: 0 off, 2 the 60+ band. Off by default because it changes the mix. */
    // A1-7 satellite surrounds: a laboratory feature, off by default, and the only thing in the app that opens a socket.
    public boolean satelliteOn() { return p.getBoolean("satelliteOn", false); }

    public void setSatelliteOn(boolean v) { p.edit().putBoolean("satelliteOn", v).apply(); }

    /** "send" (master), "recv" (this phone is a satellite) or "off". */
    public String satelliteMode() { return p.getString("satelliteMode", "off"); }

    public void setSatelliteMode(String v) { p.edit().putString("satelliteMode", v).apply(); }

    // 0.6.0 (The Print): the two picture stages and the night room. Off by default: the stage is built and
    // measured, the decoder-to-GL seam that feeds it lands in 0.6.1 (see the release note for the numbers).
    public boolean deband() { return p.getBoolean("deband", false); }

    public void setDeband(boolean v) { p.edit().putBoolean("deband", v).apply(); }

    public boolean detail() { return p.getBoolean("detail", false); }

    public void setDetail(boolean v) { p.edit().putBoolean("detail", v).apply(); }

    public float nightRoom() { return p.getFloat("nightRoom", 0f); }

    public void setNightRoom(float v) { p.edit().putFloat("nightRoom", v).apply(); }

    // 0.5.0 A1-1/A2-2: the discrete stereo fold, and A2-1: measurement-driven evening mode.
    public boolean stereoFold() { return p.getBoolean("stereoFold", true); }
// ---- 0.5.0: A1-2 / A1-3 / A1-4 / A1-5
    public boolean headTrack() { return p.getBoolean("headTrack", false); }

    public void setHeadTrack(boolean v) { p.edit().putBoolean("headTrack", v).apply(); }

    public boolean xtc() { return p.getBoolean("xtc", true); }

    public void setXtc(boolean v) { p.edit().putBoolean("xtc", v).apply(); }

    /**
     * 0.12.0: how hard the virtualisation cancels. 1.0 full (-16.4 dB measured), 0.85 gentle (-14.1 dB),
     * 0.7 soft (-11.6 dB). Stored as a float so a future step can add values without a new key.
     */
    public float xtcStrength() { return p.getFloat("xtcStrength", 1.0f); }

    public void setXtcStrength(float v) { p.edit().putFloat("xtcStrength", Math.max(0f, Math.min(1f, v))).apply(); }

    /** A1-4 profile string, empty until the listener takes the three-question test. */
    /** A1-6: the speaker layout as one line ("FL 0.0 2.40;FR ..."). Empty means neutral. */
    public String avr() { return p.getString("avr", ""); }

    public void setAvr(String v) { p.edit().putString("avr", v == null ? "" : v).apply(); }

    public String hrtfFit() { return p.getString("hrtfFit", ""); }

    public void setHrtfFit(String v) { p.edit().putString("hrtfFit", v == null ? "" : v).apply(); }

    public boolean routeXfade() { return p.getBoolean("routeXfade", true); }

    public void setRouteXfade(boolean v) { p.edit().putBoolean("routeXfade", v).apply(); }

    public void setStereoFold(boolean v) { p.edit().putBoolean("stereoFold", v).apply(); }

    /**
     * 0.12.0 A1-1: how much fold to apply, 0-1. 1 is the full fold, 0 is bit-identical to fold-off, and the default
     * stays 1 so nothing changes for anyone who never opens the panel.
     */
    public float foldStrength() { return p.getFloat("foldStrength", 1f); }

    public void setFoldStrength(float v) { p.edit().putFloat("foldStrength", Math.max(0f, Math.min(1f, v))).apply(); }
    public boolean eveningMode() { return p.getBoolean("eveningMode", false); }
    public void setEveningMode(boolean v) { p.edit().putBoolean("eveningMode", v).apply(); }
    public float eveningTarget() { return p.getFloat("eveningTarget", -20f); }
    public void setEveningTarget(float v) { p.edit().putFloat("eveningTarget", v).apply(); }
    /**
     * 0.4.48 (register A2): run the contours pass on Dolby Vision too. Off by default, because the only way to sharpen DV in
     * this app is to take the frames away from the display's Dolby Vision engine — the picture becomes the base layer's
     * 10-bit PQ rendition plus the detail pass. Opt-in, per install, with a per-video automatic fallback.
     */
    /**
     * 0.4.53: the Dolby Vision detail pass has no switch any more (0.4.52 removed it), so a stored "on" from 0.4.48-0.4.51
     * would otherwise keep taking Dolby Vision frames through the GPU with nothing on screen able to turn it off. The answer
     * is now always no, and {@link #clearDvSharpen()} removes the stored key.
     */
    public boolean dvSharpen() { return false; }

    /** 0.4.53: drop the stored Dolby Vision detail-pass choice. Returns true when there was one. */
    public boolean clearDvSharpen() {
        if (!p.contains("dvSharpen")) return false;
        p.edit().remove("dvSharpen").apply();
        return true;
    }

    public float contourStrength() { return p.getFloat("contourStrength", .5f); }
    /** 0.4.0: Spline36 instead of bilinear when the GPU picture path is on and the picture is enlarged. Default off. */
    public boolean spline36() { return p.getBoolean("spline36", false); }
    // 0.13.0 #1 Aspect Breathing. On by default: it is the point of the release, and it stands down by itself the moment
    // the user sets the picture by hand (a preset, a zoom, a pan or a one-shot crop).
    public boolean aspectBreathing() { return p.getBoolean("aspectBreathing", true); }
    public void setAspectBreathing(boolean on) { p.edit().putBoolean("aspectBreathing", on).apply(); }
    /** 0.13.0 #1: ease into a new window instead of cutting to it. Off = the change happens on the next frame. */
    public boolean breathEase() { return p.getBoolean("breathEase", true); }
    /** 0.13.0 #14 Chronophotograph Pause: hold on a paused picture to keep the last eight poses. On by default: the
     *  gesture exists and does nothing else, so it cannot surprise anyone who never holds. */
    /** 0.13.1: the corrected speaker fold (truthful headroom, LFE low-pass). Off = the 0.13 fold, sample for sample. */
    public boolean foldClassic() { return p.getBoolean("foldClassic", false); }
    public void setFoldClassic(boolean on) { p.edit().putBoolean("foldClassic", on).apply(); }

    /** 0.13.1: worker threads for the app's own AV1 (dav1d) decoder: 0 = automatic. */
    public int av1Threads() { return p.getInt("av1Threads", 0); }
    public void setAv1Threads(int n) { p.edit().putInt("av1Threads", Math.max(0, Math.min(8, n))).apply(); }

    public boolean chrono() { return p.getBoolean("chrono", true); }
    public void setChrono(boolean on) { p.edit().putBoolean("chrono", on).apply(); }
    /** 0.4.2: ask the window for HDR mode (Android 14+ COLOR_MODE_HDR) while an HDR video is on screen. Default on. */
    public boolean hdrMode() { return p.getBoolean("hdrMode", true); }
    // 0.2.7 picture
    /** HDR -> SDR tone mapping: 0 Off (default = as before), 1 Auto (only on a screen without HDR), 2 Always. */
    /**
     * 0.4.52 (prompt item 6): Auto is the default. A value the user actually chose is respected — only "never chosen"
     * becomes Auto — so this reads the stored value if there is one and 1 otherwise.
     */
    public int toneMap() { int v = p.getInt("toneMap", 1); return v < 0 || v > 2 ? 1 : v; }

    /**
     * 0.4.52 (prompt item 2): the per-video "its HDR10 base layer" switch was removed, so the choices it wrote go with it.
     * Without this, a film switched to its base layer in an older version would stay there for ever with no switch to
     * undo it. Returns how many overrides were cleared.
     */
    public int clearDvHdr10Overrides() {
        android.content.SharedPreferences.Editor e = p.edit();
        int n = 0;
        for (String k : new java.util.ArrayList<>(p.getAll().keySet()))
            if (k.startsWith("dvh10:")) { e.remove(k); n++; }
        if (n > 0) e.apply();
        return n;
    }
    /** Deinterlacing (1080i): 0 Off, 1 All (also hardware-decoded video, GPU), 2 Software decoder only (default: bwdif on the
     *  new software path; video that played before stays on its old path). */
    public int deinterlace() { int v = p.getInt("deint", 2); return v < 0 || v > 2 ? 2 : v; }
    /** The app's own FFmpeg video decoder (VC-1, MPEG-2, ...) when the phone has none: on by default. */
    public boolean swVideo() { return p.getBoolean("swVideo", true); }
    // 0.2.8 subtitles
    /** ASS/SSA: true = Full ASS styling (libass: fonts, positions, karaoke, typesetting; default), false = Simple text (0.2.7). */
    public boolean assFull() { return p.getBoolean("assFull", true); }
    /** Size multiplier for full-styled ASS text (1 = as the subtitle author made it). */
    public float assScale() { float v = p.getFloat("assScale", 1f); return v < .5f || v > 2f ? 1f : v; }
    public boolean subtitleFloat() { return p.getBoolean("subFloat", false); }
    public boolean subtitleScreenRef() { return p.getBoolean("subScreenRef", false); }

    public void put(String key, boolean v) { p.edit().putBoolean(key, v).apply(); }
    public void put(String key, float v) { p.edit().putFloat(key, v).apply(); }

    public String str(String key) { return p.getString(key, null); }
    public void putString(String key, String v) { if (v == null) p.edit().remove(key).apply(); else p.edit().putString(key, v).apply(); }
    /** 0.4.7: centre play button: 0 = water orb (default), 1 = classic glass. */
    // 0.5.0: five styles — the literal must match WaterOrbView.STYLE_NAMES.length (Prefs is host-compiled without it)
    // clamp mirrors WaterOrbView.STYLE_NAMES.length — the host suite compiles Prefs standalone (no view class)
    /**
     * 0.4.20 fix: the old→new style migration runs ONCE, guarded by the {@code styleV2} flag. Running it on
     * every read shifted every freshly picked style of 12+ down again (pick Fireworks → Butterfly Bloom, and
     * Plasma / the Iridescent orb could never be selected at all).
     */
    public int playButtonStyle() {
        if (!p.getBoolean("styleV2", false)) {
            int migrated = StyleIndex.migrate(p.getInt("playButtonStyle", 0));
            p.edit().putInt("playButtonStyle", migrated).putBoolean("styleV2", true).apply();
            return StyleIndex.resolve(migrated, false);
        }
        return StyleIndex.resolve(p.getInt("playButtonStyle", 0), false);
    }

    /**
     * 0.4.34: the order the Play button list is shown in, and therefore the order the user arranged it in.
     * Stored as style numbers; anything that is out of range, retired, or a duplicate is dropped, and every
     * visible style still missing is appended in its shipped order — so an upgrade can never lose a style.
     */
    public int[] styleOrder() {
        String s = p.getString("styleOrder", "");
        if (s.isEmpty()) return StyleIndex.sanitizeOrder(null);
        String[] parts = s.split(",");
        int[] raw = new int[parts.length];
        int n = 0;
        for (String part : parts) {
            try { raw[n] = Integer.parseInt(part.trim()); n++; } catch (RuntimeException ignored) { }
        }
        int[] trimmed = new int[n];
        System.arraycopy(raw, 0, trimmed, 0, n);
        return StyleIndex.sanitizeOrder(trimmed);
    }

    public void styleOrder(int[] order) {
        StringBuilder b = new StringBuilder();
        for (int v : order) {
            if (v < 0 || v >= StyleIndex.COUNT || StyleIndex.isRetired(v)) continue;
            if (b.length() > 0) b.append(',');
            b.append(v);
        }
        p.edit().putString("styleOrder", b.toString()).apply();
    }

    public void playButtonStyle(int v) {
        if (v >= 0 && v < StyleIndex.COUNT) p.edit().putInt("playButtonStyle", v).apply();
    }

    // ---- 0.4.19 effect tuning: 0..100 %, 100 = the look the effects shipped with ----------------------
    /** 0.4.32: the knobs run to 200 % — above the shipped look, so "increase" really increases. */
    public static final int TUNE_MAX = 200;
    public static final int TUNE_INTENSITY = 100, TUNE_BRIGHTNESS = 100, TUNE_DEPTH = 100,
        TUNE_COLOUR = 100, TUNE_PARTICLES = 100;

    private int tune(String key) { int v = p.getInt(key, 100); return v < 0 ? 0 : Math.min(TUNE_MAX, v); }

    public int tuneIntensity() { return tune("tuneIntensity"); }
    public void tuneIntensity(int v) { p.edit().putInt("tuneIntensity", clampTune(v)).apply(); }
    public int tuneBrightness() { return tune("tuneBrightness"); }
    public void tuneBrightness(int v) { p.edit().putInt("tuneBrightness", clampTune(v)).apply(); }
    public int tuneDepth() { return tune("tuneDepth"); }
    public void tuneDepth(int v) { p.edit().putInt("tuneDepth", clampTune(v)).apply(); }
    public int tuneColour() { return tune("tuneColour"); }
    public void tuneColour(int v) { p.edit().putInt("tuneColour", clampTune(v)).apply(); }
    public int tuneParticles() { return tune("tuneParticles"); }
    public void tuneParticles(int v) { p.edit().putInt("tuneParticles", clampTune(v)).apply(); }

    private static int clampTune(int v) { return v < 0 ? 0 : Math.min(TUNE_MAX, v); }

    public void resetTuning() {
        p.edit().remove("tuneIntensity").remove("tuneBrightness").remove("tuneDepth")
            .remove("tuneColour").remove("tuneParticles").apply();
    }
    /** 0.4.11: the Droplet Swarm button's effects on/off (off = static play/pause glyph). */
    public boolean buttonFx() { return p.getBoolean("buttonFx", true); }
    public void buttonFx(boolean v) { p.edit().putBoolean("buttonFx", v).apply(); }
    /** 0.4.10: the FX1| palette code of the Phoenix (front) fire palette (slot 0); "" = gold default. */
    public String fxPalette(int i) { return p.getString("fxPalette" + i, ""); }
    public void fxPalette(int i, String v) { putStr("fxPalette" + i, v); }
    public void putStr(String key, String v) { if (v == null) p.edit().remove(key).apply(); else p.edit().putString(key, v).apply(); }
    public long getLong(String key) { return p.getLong(key, 0); }
    public void putLong(String key, long v) { p.edit().putLong(key, v).apply(); }
    public boolean flag(String key) { return p.getBoolean(key, false); }
    public void remove(String... keys) { SharedPreferences.Editor e = p.edit(); for (String k : keys) e.remove(k); e.apply(); }

    public long position(String uri) { return p.getLong("pos:" + uri, 0); }
    public void position(String uri, long ms) { p.edit().putLong("pos:" + uri, ms).apply(); }

    public RoomStageEngine.Settings engineSettings() { return engineSettings(outputMode()); }

    public RoomStageEngine.Settings engineSettings(int mode) {
        RoomStageEngine.Settings s = new RoomStageEngine.Settings(true, stereo71() ? Scene.MOVIE_71 : Scene.MOVIE_51, top(), lfe(),
            new DialogueClarity.Settings(clarity(), clarityValue()), dynamics(mode));
        s.maxHeadroom = maxHeadroom();
        s.correctedDiscrete = correctedDiscrete();
        s.layout = layout();
        s.speaker = mode == MODE_SPEAKER;
        s.speakerLfe = speakerLfe();
        s.speakerPreDb = speakerPreDb(mode);
        s.whisper = whisperLift();
        return s;
    }

    /** Peak protection always on; boost 0 dB gives exactly the 0.1.0/0.2.0 settings object values. */
    public MasterDynamics.Settings dynamics(int mode) {
        float b = outputBoostDb(mode);
        return b == 0 ? new MasterDynamics.Settings(true, leveler(), levelerStrength()) : new MasterDynamics.Settings(true, leveler(), levelerStrength(), b);
    }
}
