package in.roomstage.player.subs;

import java.nio.ByteBuffer;

/**
 * 0.2.8: full ASS/SSA subtitles. Entry point to libroomstageAss.so (libass 0.17.3 + FreeType + FriBidi + HarfBuzz, ISC/FTL/
 * LGPL/MIT) with an Android font provider (system fonts from /system/fonts, the MKV's attached fonts first).
 *
 * All calls on one Ass instance must come from one thread (AssView's render thread owns it).
 */
public final class Ass {
    static final boolean LOADED;
    static final String LOAD_ERROR;

    static {
        boolean ok = false;
        String err = "";
        try { System.loadLibrary("roomstageAss"); ok = true; }
        catch (Throwable t) { err = String.valueOf(t.getMessage() != null ? t.getMessage() : t); }
        LOADED = ok;
        LOAD_ERROR = err;
    }

    /** Settings choice (Prefs.assMode): true = "Full ASS styling" (libass), false = "Simple text" (Media3's text parser, 0.2.7). */
    public static volatile boolean fullStyling = true;

    public static boolean available() { return LOADED; }

    /** Muxed and side-loaded ASS/SSA go to libass (AssRenderer) instead of Media3's text parser. */
    public static boolean active() { return fullStyling && LOADED; }

    public static String version() { return LOADED ? nVersion() : "not loaded (" + LOAD_ERROR + ")"; }

    /** Android system font folders and the fonts that stand in for Arial / Times New Roman / Courier New and the generic names. */
    public static final String ANDROID_FONTS = "/system/fonts:/product/fonts:/system/product/fonts;sans=Roboto;serif=Noto Serif;mono=Droid Sans Mono";

    // ---------------------------------------------------------------- instance
    private long h;
    private long track;
    private final int[] box = new int[4];

    /** @param fontConfig "dir:dir;sans=..;serif=..;mono=.." (scans the folders: a few hundred ms on a phone, do it off the UI thread) */
    public Ass(String fontConfig, String defaultFontFile, String defaultFamily) {
        h = LOADED ? nCreate(fontConfig, defaultFontFile, defaultFamily) : 0;
    }

    public boolean ok() { return h != 0; }

    public void addFont(String name, byte[] data) { if (h != 0 && data != null) nAddFont(h, name, data, data.length); }

    /** New muxed track (MKV CodecPrivate = script info + styles); replaces the current one. */
    public void newTrack(byte[] header) { freeTrack(); if (h != 0) track = nNewTrack(h, header); }

    /** Whole .ass/.ssa file (side-loaded subtitle); replaces the current track. */
    public void readFile(byte[] data) { freeTrack(); if (h != 0 && data != null) track = nReadFile(h, data, data.length); }

    public boolean hasTrack() { return track != 0; }

    /** One MKV block (ReadOrder,Layer,Style,Name,MarginL,MarginR,MarginV,Effect,Text). Duplicates (after seeks) are ignored by libass. */
    public void chunk(byte[] data, int off, int len, long startMs, long durMs) {
        if (track == 0) newTrack(null);
        if (track != 0 && len > 0) nChunk(track, data, off, len, startMs, durMs);
    }

    public int events() { return track == 0 ? 0 : nEvents(track); }

    public int[] playRes() { int[] r = new int[2]; if (track != 0) nPlayRes(track, r); return r; }

    public void setSize(int frameW, int frameH, int videoW, int videoH, float scale) { if (h != 0) nSetSize(h, frameW, frameH, videoW, videoH, scale); }

    /**
     * Renders at ms into out (premultiplied RGBA of the box returned by box()).
     * @return 0 unchanged, 1 new picture, 2 empty, -N buffer too small (N bytes needed)
     */
    public int render(long ms, boolean force, ByteBuffer out) {
        if (h == 0 || track == 0) return 2;
        return nRender(h, track, ms, force ? 1 : 0, out, box);
    }

    /** x, y, w, h of the last picture within the frame. */
    public int[] box() { return box; }

    public void freeTrack() { if (track != 0) { nFreeTrack(track); track = 0; } }

    public void release() { freeTrack(); if (h != 0) { nRelease(h); h = 0; } }

    /** {registered system font faces, opened faces} of the newest instance. */
    public static int[] fontStats() { int[] r = new int[2]; if (LOADED) nFontStats(r); return r; }

    private static native String nVersion();
    private static native long nCreate(String config, String defaultFont, String defaultFamily);
    private static native void nRelease(long h);
    private static native void nAddFont(long h, String name, byte[] data, int len);
    private static native long nNewTrack(long h, byte[] header);
    private static native long nReadFile(long h, byte[] data, int len);
    private static native void nChunk(long track, byte[] data, int off, int len, long startMs, long durMs);
    private static native void nFlush(long track);
    private static native void nFreeTrack(long track);
    private static native int nEvents(long track);
    private static native void nPlayRes(long track, int[] out);
    private static native void nSetSize(long h, int fw, int fh, int sw, int sh, float scale);
    private static native int nRender(long h, long track, long ms, int force, ByteBuffer out, int[] box);
    private static native void nFontStats(int[] out);
}
