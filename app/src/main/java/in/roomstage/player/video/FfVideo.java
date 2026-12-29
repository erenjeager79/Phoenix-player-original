package in.roomstage.player.video;

import java.nio.ByteBuffer;
import java.util.List;

/**
 * 0.2.7: entry point to libroomstageVideo.so, the player's own FFmpeg video decoder (LGPL build: VC-1, WMV3, MPEG-1/2,
 * H.264 + the bwdif deinterlacer; 0.3.0: AV1 through dav1d). Used only when the phone has no decoder for a video (VC-1 on most phones), or when
 * the user picks "software decoder" for one video. See native/rs_video.c.
 */
public final class FfVideo {
    private FfVideo() { }

    private static final boolean LOADED;
    public static final String LOAD_ERROR;

    static {
        boolean ok = false;
        String err = "";
        try { System.loadLibrary("roomstageVideo"); ok = true; }
        catch (Throwable t) { err = String.valueOf(t.getMessage() != null ? t.getMessage() : t); }
        LOADED = ok;
        LOAD_ERROR = err;
    }

    public static boolean available() { return LOADED; }

    public static String version() { return LOADED ? nVersion() : "not loaded (" + LOAD_ERROR + ")"; }

    // ---------------------------------------------------------------- policy (set by the activity before the player is built)
    /** Off: never used. Otherwise it is offered after the hardware decoders (only picked when none can play the video). */
    public static volatile boolean enabled = true;
    /** This video: prefer the software decoder (also allows H.264). */
    public static volatile boolean preferForThis = false;
    /** Deinterlace interlaced frames with bwdif (one picture per field). */
    public static volatile boolean deinterlace = true;
    /** 0.3.0: AV1 through the app's dav1d. 0.4.1: only on phones without a good AV1 decoder of their own (see phoneAv1). */
    public static volatile boolean av1 = true;
    /**
     * 0.4.1: the phone has a good AV1 decoder (hardware, or the system's dav1d c2.android.av1-dav1d); set by the renderers
     * factory. Then AV1 always goes to the phone's decoder: Media3's software-decoder renderer posts frames up to 30 ms early
     * without a display time (visible judder at 24 fps on 90/120 Hz screens) and this app shows 10-bit as 8-bit, while the
     * MediaCodec path releases frames vsync-aligned in full 10-bit HDR. Before 0.4.1 the app's renderer could even win 4K HDR
     * files from the system dav1d, because that one reports "exceeds capabilities" for 4K and ours "handled".
     */
    public static volatile boolean phoneAv1 = false;
    /**
     * 0.13.1: worker threads for the app's own AV1 decoder. 0 = the old automatic choice (all cores, up to eight).
     * A big.LITTLE phone cannot always use eight: the four small cores ask for work they finish late, and the frame
     * threads wait on them. Four often beats eight on a 4K film, so the number is the viewer's to set from Details.
     */
    public static volatile int av1Threads = 0;
    /**
     * 0.13.2: this session's explicit choice — picking a thread count below Auto, or switching the AV1 switch on,
     * means "the app's dav1d takes the current film now". Off by default, so the 0.4.1 / 0.13.1 routing rules still
     * decide everything until the viewer asks. Cleared by Auto (threads) or by switching the AV1 switch off. HDR is
     * never overridden (see VideoDecodePolicy.appDav1dByChoice).
     */
    public static volatile boolean userAv1 = false;
    /**
     * 0.13.6 (G3): the app's dav1d film-grain knob, plumbed to FFmpeg's libdav1d at open (see rs_video.c nOpen).
     * −1 (default) = the library's own behaviour — grain is synthesized into the picture, exactly as 0.13.5 did.
     * 0 = do not synthesize grain: the decode gets cheaper (weak devices), the picture comes out clean, and
     * libdav1d still exports the grain parameters as side data, so nothing is silently lost. 1 = force grain on.
     * The option string on the pinned FFmpeg 7.1.1 bundle is "filmgrain" (deprecated alias of the apply_grain
     * field) — see the evidence note in tests/V276Tests.java.
     */
    public static volatile int av1ApplyGrain = -1;
    /**
     * 0.13.6 (G3): cap on the app's dav1d output delay in frames (libdav1d's max_frame_delay option).
     * 0 (default) = the library's automatic choice, exactly as 0.13.5 did; 1..16 forces a smaller pipeline
     * (lower latency, more CPU per frame). Normalized by {@link #dav1dOpenOptions} before it reaches native.
     */
    public static volatile int av1MaxFrameDelay = 0;

    /** 0.13.6 (G3): the pair actually handed to the native open, normalized. Anything outside grain {-1, 0, 1}
     *  falls back to the library default and the delay clamps to 0..16 — dav1d accepts bigger values but the
     *  sane range for this knob is small, and dav1d clamps further against its own thread count anyway. Pure (host-tested, V276). */
    public static int[] dav1dOpenOptions(int applyGrain, int maxFrameDelay) {
        int g = applyGrain == 0 || applyGrain == 1 ? applyGrain : -1;
        int d = maxFrameDelay < 0 ? 0 : Math.min(16, maxFrameDelay);
        return new int[]{g, d};
    }

    /** Decoder of the current video (diagnostics), or null. */
    public static volatile FfVideoDecoder active;

    // 0.2.7.1: a Surface the software decoder has drawn into is connected to the CPU (ANativeWindow_lock) until the surface is
    // destroyed; EGL (the GL picture pipeline) and hardware decoders cannot attach to it before that. The app remembers such
    // surfaces and recreates them before handing them to anything else.
    private static final java.util.Map<Object, Boolean> CPU_DRAWN = java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    static void markCpuDrawn(Object surface) { if (surface != null) CPU_DRAWN.put(surface, Boolean.TRUE); }
    public static boolean wasCpuDrawn(Object surface) { return surface != null && CPU_DRAWN.containsKey(surface); }
    /** Called when the surface is destroyed (its next incarnation is a fresh, unconnected one). */
    public static void forgetCpuDrawn(Object surface) { if (surface != null) CPU_DRAWN.remove(surface); }

    /** FFmpeg decoder for a Media3 sample MIME type, or null. H.264 only when the user picked the software decoder. */
    public static String codecFor(String mime, List<byte[]> init, boolean allowH264) {
        if (mime == null) return null;
        switch (mime) {
            case "video/wvc1": return isAdvancedVc1(init) ? "vc1" : (init != null && !init.isEmpty() ? "wmv3" : "vc1");
            case "video/x-ms-wmv": return "wmv3";
            case "video/mpeg2": return "mpeg2video";
            case "video/mpeg": return "mpeg1video";
            case "video/avc": return allowH264 ? "h264" : null;
            case "video/av01": return av1 || allowH264 ? "libdav1d" : null; // 0.3.0
            default: return null;
        }
    }

    /**
     * 0.13.7 (GOAL I, DV10-1): the FFmpeg decoder for a whole track, DV-AV1 included. The mime-only
     * {@link #codecFor} returned null for every {@code video/dolby-vision} track, so profile 10 (AV1 base
     * layer, {@code dav1.10.*}) could never reach the app's dav1d — manual and fallback paths included — and
     * fell to the phone's 2048-capped system dav1d. HEVC Dolby Vision still returns null here: it belongs to
     * the MediaCodec DV path, never to dav1d. Callers gate the take with
     * {@link VideoDecodePolicy#appDav1dForDvAv1} (profile 10 + nothing declared), so this only answers
     * "could the app's decoder decode the base layer of this track".
     */
    public static String codecForFormat(androidx.media3.common.Format f, boolean allowH264) {
        if (f == null) return null;
        if ("video/dolby-vision".equals(f.sampleMimeType)) {
            String c = f.codecs == null ? "" : f.codecs;
            return c.startsWith("dav1.") && (av1 || allowH264) ? "libdav1d" : null;
        }
        return codecFor(f.sampleMimeType, f.initializationData, allowH264);
    }

    /** 0.3.0: HDR (PQ / HLG) per the container. dav1d leaves those to the system decoder, which keeps 10 bits and HDR output. */
    public static boolean isHdr(androidx.media3.common.Format f) {
        return f != null && f.colorInfo != null && (f.colorInfo.colorTransfer == androidx.media3.common.C.COLOR_TRANSFER_ST2084
            || f.colorInfo.colorTransfer == androidx.media3.common.C.COLOR_TRANSFER_HLG);
    }

    /** VC-1 advanced profile: the codec data holds a sequence header start code 00 00 01 0F. */
    static boolean isAdvancedVc1(List<byte[]> init) {
        if (init == null) return false;
        for (byte[] b : init)
            for (int i = 0; b != null && i + 3 < b.length; i++)
                if (b[i] == 0 && b[i + 1] == 0 && b[i + 2] == 1 && b[i + 3] == 0x0F) return true;
        return false;
    }

    /** One readable name for the info panel. */
    public static String label(String codec) {
        if (codec == null) return "";
        switch (codec) {
            case "vc1": return "VC-1";
            case "wmv3": return "WMV3 (VC-1 main)";
            case "mpeg2video": return "MPEG-2";
            case "mpeg1video": return "MPEG-1";
            case "h264": return "H.264";
            case "libdav1d": return "AV1 (dav1d)";
            default: return codec;
        }
    }

    // ---------------------------------------------------------------- natives (rs_video.c)
    static native String nVersion();
    static native long nOpen(String codec, byte[] extradata, int w, int h, int threads, int deint, int applyGrain, int maxFrameDelay);
    static native int nSend(long ctx, ByteBuffer data, int off, int size, long ptsUs, boolean key);
    static native long nReceive(long ctx, long[] meta);
    static native void nStats(long ctx, long[] out);
    static native void nFreeFrame(long frame);
    static native void nFlush(long ctx);
    static native void nClose(long ctx);
    static native int nCopyPlanes(long frame, byte[] out);
    static native int nRender(long ctx, Object surface, long frame);
    /** 0.3.0: the YV12 bytes nRender would write (stride = width); host tests. */
    static native int nToYv12(long frame, byte[] out);
    // host-test builds only (RS_HOST); absent from the APK library — see tests/hooks/FfVideoTestHooks.java
    static native long nDemuxOpen(String path, Object[] info);
    static native int nDemuxRead(long h, ByteBuffer buf, long[] meta);
    static native void nDemuxClose(long h);
}
