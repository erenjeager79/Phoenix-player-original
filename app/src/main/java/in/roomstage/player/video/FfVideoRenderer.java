package in.roomstage.player.video;

import android.os.Handler;
import android.view.Surface;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.decoder.CryptoConfig;
import androidx.media3.decoder.VideoDecoderOutputBuffer;
import androidx.media3.exoplayer.RendererCapabilities;
import androidx.media3.exoplayer.video.DecoderVideoRenderer;
import androidx.media3.exoplayer.video.VideoRendererEventListener;

/**
 * 0.2.7 video renderer for the player's own FFmpeg decoder. Offered after the MediaCodec renderer, so Media3 only picks it
 * when no hardware/system decoder can play the track (VC-1 on most phones); with "software decoder for this video" it is put
 * first. Output: YV12 straight into the video Surface (or into the GL pipeline's input surface).
 */
public final class FfVideoRenderer extends DecoderVideoRenderer {
    private static final int DEFAULT_INPUT = 2 << 20;
    private FfVideoDecoder decoder;
    /** 0.3.0 roles: ALL = first, every codec ("software decoder for this video"); AV1 = first, SDR AV1 only (no hardware AV1
     *  decoder on the phone); FALLBACK = last, used only when no system decoder can play the track (0.2.7 behaviour). */
    public static final int ROLE_ALL = 0, ROLE_AV1 = 1, ROLE_FALLBACK = 2;
    private final int role;

    public FfVideoRenderer(long allowedJoiningTimeMs, Handler eventHandler, VideoRendererEventListener eventListener) {
        this(allowedJoiningTimeMs, eventHandler, eventListener, FfVideo.preferForThis ? ROLE_ALL : ROLE_FALLBACK);
    }

    public FfVideoRenderer(long allowedJoiningTimeMs, Handler eventHandler, VideoRendererEventListener eventListener, int role) {
        super(allowedJoiningTimeMs, eventHandler, eventListener, 50);
        this.role = role;
    }

    @Override public String getName() { return role == ROLE_AV1 ? "PhoenixDav1dRenderer" : "PhoenixFfVideoRenderer"; }

    /** Whether this renderer takes the format (codec, policy and role). Host-tested. */
    public static boolean accepts(Format f, int role, boolean enabled, boolean preferForThis) {
        String codec = FfVideo.codecForFormat(f, preferForThis);
        if (codec == null) return false;
        boolean av1 = "libdav1d".equals(codec);
        // 0.13.7 (GOAL I, DV10-1): profile 10 Dolby Vision (AV1 base layer) on a phone that declares no DV10
        // decoder — the app's dav1d plays the HDR10 base layer at full speed instead of the system dav1d
        // crawling at its 2048x2048 cap. Declared DV10 stays on the MediaCodec DV path untouched.
        boolean dvAv1 = VideoDecodePolicy.appDav1dForDvAv1(f.sampleMimeType,
            in.roomstage.player.DvCompat.profileOf(f), in.roomstage.player.DvCompat.deviceSupports(in.roomstage.player.DvCompat.profileOf(f)));
        switch (role) {
            case ROLE_ALL: return true;
            case ROLE_AV1: return av1 && (!FfVideo.isHdr(f) || dvAv1) && (!FfVideo.phoneAv1 || FfVideo.userAv1 || dvAv1); // 0.13.2: the viewer's choice also takes it
            default: return av1 ? (!FfVideo.phoneAv1 || dvAv1) : enabled; // 0.4.1: never takes plain AV1 from a good phone decoder
        }
    }

    /**
     * 0.13.1: the one case where the app's dav1d is allowed to take an AV1 track from a phone that has a good AV1
     * decoder — the phone's own decoders declare they cannot do this film's size, and the film is SDR. See
     * {@link VideoDecodePolicy}. It answers false for every other codec, every HDR film and every size that fits, so
     * this changes nothing on a phone that can play the film.
     */
    private boolean beyondPhoneAv1(Format f) {
        if (role != ROLE_AV1 || !VideoDecodePolicy.AV1.equals(f.sampleMimeType) || f.cryptoType != C.CRYPTO_TYPE_NONE) return false;
        return VideoDecodePolicy.appDav1dForAv1(f.sampleMimeType, FfVideo.isHdr(f), true,
            Av1Caps.phoneSupports(f.width, f.height, f.frameRate));
    }

    @Override
    public int supportsFormat(Format f) {
        if (!MimeTypes.isVideo(f.sampleMimeType)) return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE);
        if (!FfVideo.available()) return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_SUBTYPE);
        if (!accepts(f, role, FfVideo.enabled, FfVideo.preferForThis) && !beyondPhoneAv1(f))
            return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_SUBTYPE);
        if (f.cryptoType != C.CRYPTO_TYPE_NONE) return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_DRM);
        return RendererCapabilities.create(C.FORMAT_HANDLED, ADAPTIVE_NOT_SEAMLESS, TUNNELING_NOT_SUPPORTED);
    }

    @Override
    protected FfVideoDecoder createDecoder(Format f, CryptoConfig cryptoConfig) throws FfVideoDecoder.FfVideoException {
        String codec = FfVideo.codecForFormat(f, true); // 0.13.7: DV-AV1 (profile 10) decodes its base layer here too
        if (codec == null) throw new FfVideoDecoder.FfVideoException("no FFmpeg decoder for " + f.sampleMimeType);
        boolean av1 = "libdav1d".equals(codec);
        int threads = autoThreads(Runtime.getRuntime().availableProcessors(), av1, av1 ? FfVideo.av1Threads : 0);
        decoder = new FfVideoDecoder(f, codec, threads, FfVideo.deinterlace && !av1, f.maxInputSize != Format.NO_VALUE ? Math.max(f.maxInputSize, 64 << 10) : DEFAULT_INPUT);
        FfVideo.active = decoder;
        return decoder;
    }

    /**
     * 0.13.2: threads for a fresh decoder, host-tested. The app's dav1d scales with cores: dav1d 1.x fills 2–16
     * threads from this one number (its task pool splits frames, tiles and rows), and the phone's own system dav1d
     * deliberately uses only half the cores. The viewer's explicit count (0.13.1) wins whenever one was picked.
     */
    public static int autoThreads(int cpus, boolean av1, int chosen) {
        if (av1) {
            if (chosen > 0) return chosen;
            return Math.max(2, Math.min(8, cpus));
        }
        return Math.max(1, Math.min(4, cpus - 1));
    }

    @Override
    protected void renderOutputBufferToSurface(VideoDecoderOutputBuffer outputBuffer, Surface surface) throws FfVideoDecoder.FfVideoException {
        FfVideoDecoder d = decoder;
        if (d == null) throw new FfVideoDecoder.FfVideoException("no decoder");
        d.renderToSurface(outputBuffer, surface);
        outputBuffer.release();
    }

    @Override protected void setDecoderOutputMode(int outputMode) { }

    /** 0.4.3: same decision as Media3 (over 30 ms late), counted for the info overlay. */
    @Override
    protected boolean shouldDropOutputBuffer(long earlyUs, long elapsedSinceLastRenderUs) {
        boolean drop = super.shouldDropOutputBuffer(earlyUs, elapsedSinceLastRenderUs);
        FfVideoDecoder d = decoder;
        if (drop && d != null) d.noteDrop(earlyUs);
        return drop;
    }

    /** 0.4.3: same decision as Media3 (over 0.5 s late), counted for the info overlay. */
    @Override
    protected boolean shouldDropBuffersToKeyframe(long earlyUs, long elapsedRealtimeUs) {
        boolean skip = super.shouldDropBuffersToKeyframe(earlyUs, elapsedRealtimeUs);
        FfVideoDecoder d = decoder;
        if (skip && d != null) d.noteKeyframeSkip();
        return skip;
    }
}
