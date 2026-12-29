// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.audio;

import android.content.Context;
import androidx.media3.common.MimeTypes;
import android.os.Handler;
import android.os.Looper;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.text.TextOutput;
import androidx.media3.exoplayer.video.VideoRendererEventListener;
import androidx.media3.exoplayer.audio.AudioCapabilities;
import androidx.media3.exoplayer.audio.AudioRendererEventListener;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil;
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter;
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer;
import androidx.media3.common.Format;
import in.roomstage.player.DvCompat;
import java.util.ArrayList;
import java.util.List;

/**
 * Hardware decoders first with automatic fallback, then FFmpeg (TrueHD, DTS family and anything the platform
 * lacks). AV1 prefers a hardware decoder if the device has one; without one (0.3.0) the app's own dav1d decoder goes
 * first for SDR AV1 (0.4.1: only if the phone has no system dav1d either), then the platform dav1d software decoder, then libgav1. In RoomStage mode the sink advertises stereo PCM only, so Dolby/DTS bitstreams are always decoded
 * (never passed through to the device) and the RoomStage chain sees the real channels.
 */
public final class PlayerRenderersFactory extends DefaultRenderersFactory {
    public final boolean roomStageMode;
    public final RoomStageChain chain;

    public PlayerRenderersFactory(Context context, boolean roomStageMode, boolean ffmpegFirst, RoomStageChain chain) {
        this(context, roomStageMode, ffmpegFirst, chain, false);
    }

    /** 0.2.6: directFloat = Device Dolby/Direct mode with float output for high-resolution PCM (24/32-bit sources are not cut to
     *  16 bit). Only allowed without the RoomStage chain: RoomStage / Speaker stereo stay exactly as before (16-bit). */
    public final boolean floatOutput;

    public PlayerRenderersFactory(Context context, boolean roomStageMode, boolean ffmpegFirst, RoomStageChain chain, boolean directFloat) {
        super(context);
        this.floatOutput = useFloat(roomStageMode, directFloat);
        this.roomStageMode = roomStageMode;
        this.chain = chain;
        setExtensionRendererMode(ffmpegFirst ? EXTENSION_RENDERER_MODE_PREFER : EXTENSION_RENDERER_MODE_ON);
        setEnableDecoderFallback(true);
        setMediaCodecSelector(PlayerRenderersFactory::decoders);
        setEnableAudioFloatOutput(floatOutput); // RoomStage/Speaker: false, see RoomStageChain (float output would bypass the chain)
    }

    /** Float output only in Direct mode (no RoomStage chain) and only when the option is on. */
    public static boolean useFloat(boolean roomStageMode, boolean directFloat) { return !roomStageMode && directFloat; }

    /** 0.2.4 sync: wrap text / video renderers in OffsetRenderer (only when the offset is non-zero at build time). */
    public boolean wrapText, wrapVideo;
    public long textOffsetUs, videoOffsetUs;
    public final List<OffsetRenderer> textRenderers = new ArrayList<>(), videoRenderers = new ArrayList<>();

    /** 0.2.8: add the libass renderer before the TextRenderer (it takes ASS/SSA tracks only while "Full ASS styling" is on). */
    public boolean assRenderer;

    @Override
    protected void buildTextRenderers(Context context, TextOutput output, Looper outputLooper, int extensionRendererMode, ArrayList<Renderer> out) {
        ArrayList<Renderer> tmp = new ArrayList<>();
        if (assRenderer) tmp.add(new in.roomstage.player.subs.AssRenderer());
        super.buildTextRenderers(context, output, outputLooper, extensionRendererMode, tmp);
        if (!wrapText) { out.addAll(tmp); return; }
        for (Renderer r : tmp) { OffsetRenderer w = new OffsetRenderer(r, textOffsetUs); textRenderers.add(w); out.add(w); }
    }

    @Override
    protected void buildVideoRenderers(Context context, int extensionRendererMode, MediaCodecSelector selector, boolean enableDecoderFallback,
                                       Handler eventHandler, VideoRendererEventListener eventListener, long allowedVideoJoiningTimeMs, ArrayList<Renderer> out) {
        ArrayList<Renderer> tmp = new ArrayList<>();
        super.buildVideoRenderers(context, extensionRendererMode, selector, enableDecoderFallback, eventHandler, eventListener, allowedVideoJoiningTimeMs, tmp);
        for (int i = 0; i < tmp.size(); i++) // 0.2.6.1: the stock MediaCodec renderer -> same renderer that tries the Dolby Vision decoder first
            if (tmp.get(i).getClass() == MediaCodecVideoRenderer.class)
                tmp.set(i, new DvFirstVideoRenderer(context, getCodecAdapterFactory(), selector, allowedVideoJoiningTimeMs, eventHandler, eventListener));
        // 0.2.7: the app's own FFmpeg video decoder — after the system decoders (used only when none can play the track),
        // first when the user picked "software decoder" for this video
        // 0.3.0: AV1 through dav1d goes first when the phone has no hardware AV1 decoder (the system software decoder is slower)
        if (in.roomstage.player.video.FfVideo.available()) {
            boolean prefer = in.roomstage.player.video.FfVideo.preferForThis && in.roomstage.player.video.FfVideo.enabled; // as 0.2.8: forcing needs the switch on
            if (prefer) tmp.add(0, new in.roomstage.player.video.FfVideoRenderer(allowedVideoJoiningTimeMs, eventHandler, eventListener, in.roomstage.player.video.FfVideoRenderer.ROLE_ALL));
            else {
                in.roomstage.player.video.FfVideo.phoneAv1 = phoneHasGoodAv1(); // 0.4.1
                // 0.13.1: offered whenever the AV1 switch is on. On a phone that can do the film it declines it in
                // supportsFormat (0.4.1 stands); it only takes one whose size the phone's decoders declare they cannot do.
                // 0.13.2: the viewer's explicit choice (a thread count, or switching the AV1 switch on) offers it too.
                if (in.roomstage.player.video.FfVideo.av1 || in.roomstage.player.video.FfVideo.userAv1)
                    tmp.add(0, new in.roomstage.player.video.FfVideoRenderer(allowedVideoJoiningTimeMs, eventHandler, eventListener, in.roomstage.player.video.FfVideoRenderer.ROLE_AV1));
                if (in.roomstage.player.video.FfVideo.enabled || in.roomstage.player.video.FfVideo.av1)
                    tmp.add(new in.roomstage.player.video.FfVideoRenderer(allowedVideoJoiningTimeMs, eventHandler, eventListener, in.roomstage.player.video.FfVideoRenderer.ROLE_FALLBACK));
            }
        }
        if (!wrapVideo) { out.addAll(tmp); return; }
        for (Renderer r : tmp) { OffsetRenderer w = new OffsetRenderer(r, videoOffsetUs); videoRenderers.add(w); out.add(w); }
    }

    /**
     * 0.2.6.1: Media3 sorts decoders by declared profile/level support, so a Dolby Vision decoder that under-declares its level
     * (seen on Xiaomi: DV profile 8 MKV ended up on the plain HEVC decoder) loses to the HEVC fallback. When the phone lists the
     * file's DV profile and the option is on, its DV decoders go first; if one fails to start, decoder fallback moves on to HEVC.
     */
    public static final class DvFirstVideoRenderer extends MediaCodecVideoRenderer {
        public DvFirstVideoRenderer(Context c, MediaCodecAdapter.Factory f, MediaCodecSelector s, long joinMs, Handler h, VideoRendererEventListener l) {
            super(c, f, s, joinMs, true, h, l, MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY);
        }

        private boolean toneMapAsked;

        // ---- 0.4.5: leave out pictures nothing depends on when the decoder is too slow for the video (see FrameSkip)
        private final in.roomstage.player.video.FrameSkip skip = new in.roomstage.player.video.FrameSkip();
        private Format skipFormat;
        private boolean skipCapabilityChecked;

        /** Frame skipping is set up for the format the codec was configured with (lazily, once the codec is known). */
        private void updateSkip() {
            Format f = getCodecInputFormat();
            MediaCodecInfo ci = getCodecInfo();
            if (f == null || ci == null) return;
            if (f != skipFormat) {
                skipFormat = f;
                skipCapabilityChecked = false;
                String m = ci.mimeType, c = f.codecs == null ? "" : f.codecs;
                int codec = androidx.media3.common.MimeTypes.VIDEO_H265.equals(m) ? in.roomstage.player.video.FrameSkip.HEVC
                    : androidx.media3.common.MimeTypes.VIDEO_H264.equals(m) ? in.roomstage.player.video.FrameSkip.AVC
                    : androidx.media3.common.MimeTypes.VIDEO_DOLBY_VISION.equals(m) ? (c.startsWith("dvav") || c.startsWith("dva1") // DV on H.264
                        ? in.roomstage.player.video.FrameSkip.AVC : c.startsWith("dav1") ? in.roomstage.player.video.FrameSkip.NONE // DV on AV1
                        : in.roomstage.player.video.FrameSkip.HEVC) // dvhe / dvh1
                    : in.roomstage.player.video.FrameSkip.NONE;
                int tid = codec == in.roomstage.player.video.FrameSkip.HEVC ? in.roomstage.player.video.FrameSkip.hevcSpsMaxTid(f.initializationData) : -1;
                skip.configure(codec, f.width, f.height, f.frameRate > 0 ? f.frameRate : 0f, tid);
            }
            if (!skipCapabilityChecked && f.width > 0 && f.height > 0 && f.frameRate > 0) {
                skipCapabilityChecked = true;
                boolean can = true;
                try { can = ci.isVideoSizeAndRateSupportedV21(f.width, f.height, f.frameRate); } catch (Throwable ignored) { }
                skip.decoderCapability(can);
            }
        }

        @Override
        protected boolean shouldDiscardDecoderInputBuffer(androidx.media3.decoder.DecoderInputBuffer b) {
            if (super.shouldDiscardDecoderInputBuffer(b)) return true;
            if (!skip.active() || b.data == null || b.isEncrypted() || b.hasSupplementalData() || b.isEndOfStream()) return false;
            // here the sample is not flipped yet: its bytes are data[0, position)
            if (!skip.shouldSkip(b.data, 0, b.data.position(), b.isKeyFrame())) return false;
            b.clear();
            decoderCounters.skippedInputBufferCount++;
            return true;
        }

        // ---- 0.4.7: Dolby Vision at the decoder input (letterbox fix / data removal, see DvInput), decoder failures recorded
        private final in.roomstage.player.DvInput dvInput = new in.roomstage.player.DvInput();
        private Format dvModeFormat;
        private String dvModeCodec;
        private int dvMode, dvW, dvH;
        private boolean dvToldStrip, dvToldUnfixable;

        private void updateDvMode() {
            Format f = getCodecInputFormat();
            MediaCodecInfo ci = getCodecInfo();
            if (f == null || ci == null) { dvMode = in.roomstage.player.DvInput.MODE_OFF; return; }
            if (f == dvModeFormat && ci.name.equals(dvModeCodec)) return;
            dvModeFormat = f; dvModeCodec = ci.name;
            in.roomstage.player.VideoProbe.Result r = in.roomstage.player.VideoProbe.current;
            int[] d = in.roomstage.player.DvInput.decide(ci.mimeType, f.sampleMimeType, f.codecs, f.customData, f.width, f.height,
                r.dvRpu, r.rpuProfile, DvCompat.fixL5);
            dvMode = d[0]; dvW = f.width; dvH = f.height;
            in.roomstage.player.VideoPath.Counters k = in.roomstage.player.VideoPath.c;
            k.inputMode = dvMode == in.roomstage.player.DvInput.MODE_L5 ? "letterbox fix" : dvMode == in.roomstage.player.DvInput.MODE_STRIP ? "removed (HDR10)" : d[1] == 0 ? "" : "off";
            k.inputWhy = d[1] == 0 ? "" : in.roomstage.player.DvInput.WHY[d[1]];
            k.decoder = ci.name + (MimeTypes.VIDEO_DOLBY_VISION.equals(ci.mimeType) ? " (Dolby Vision)" : "");
        }

        @Override
        protected void onQueueInputBuffer(androidx.media3.decoder.DecoderInputBuffer b) throws androidx.media3.exoplayer.ExoPlaybackException {
            super.onQueueInputBuffer(b);
            in.roomstage.player.VideoPath.Counters k = in.roomstage.player.VideoPath.c;
            k.decIn++;
            if (b.data == null || b.isEncrypted() || b.isEndOfStream()) return;
            updateDvMode();
            if (dvMode == in.roomstage.player.DvInput.MODE_OFF) return;
            int res = dvInput.process(b.data, dvMode, dvW, dvH, k);
            java.util.function.BiConsumer<Integer, String> l = dvListener;
            if (l == null) return;
            if (dvMode == in.roomstage.player.DvInput.MODE_STRIP && dvInput.hadDv && !dvToldStrip) {
                dvToldStrip = true;
                l.accept(DV_EVENT_STRIPPED, dvModeCodec);
            }
            if ((dvInput.unfixable || res == in.roomstage.player.DvInput.R_NO_ROOM) && !dvToldUnfixable) {
                dvToldUnfixable = true;
                l.accept(DV_EVENT_UNFIXABLE, res == in.roomstage.player.DvInput.R_NO_ROOM ? "no room in the decoder buffer" : "letterbox data could not be rewritten");
            }
        }

        /** 0.4.7: Media3 calls this when a decoder fails to start (then falls back to the next one) or fails while decoding. */
        @Override
        protected void onCodecError(Exception e) {
            super.onCodecError(e);
            String rec = describeCodecError(e);
            in.roomstage.player.VideoPath.Counters k = in.roomstage.player.VideoPath.c;
            k.decoderErrors = k.decoderErrors.isEmpty() ? rec : k.decoderErrors + " | " + rec;
            if (rec.contains(".dv.") || rec.toLowerCase(java.util.Locale.US).contains("dolby")) k.dvDecoderFailed = true;
        }

        @Override
        public void render(long positionUs, long elapsedRealtimeUs) throws androidx.media3.exoplayer.ExoPlaybackException {
            super.render(positionUs, elapsedRealtimeUs);
            if (getCodecInfo() == null) return;
            updateSkip();
            if (getState() == STATE_STARTED)
                skip.onCounters(android.os.SystemClock.elapsedRealtime(), decoderCounters.renderedOutputBufferCount, decoderCounters.droppedBufferCount);
        }

        @Override
        protected void onPositionReset(long positionUs, boolean joining, boolean sampleStreamReplaced) throws androidx.media3.exoplayer.ExoPlaybackException {
            super.onPositionReset(positionUs, joining, sampleStreamReplaced);
            skip.resetWindow();
        }

        @Override
        protected void onDisabled() {
            super.onDisabled();
            skipFormat = null;
            dvModeFormat = null; dvModeCodec = null; dvToldStrip = false; dvToldUnfixable = false;
            in.roomstage.player.video.FrameSkip.status = "";
        }

        /** 0.2.7: HDR -> SDR by the decoder (Android 12+) when the app wants SDR; the answer is checked in onOutputFormatChanged. */
        @Override
        protected android.media.MediaFormat getMediaFormat(Format f, String codecMime, CodecMaxValues max, float rate, boolean tunneling, int session) {
            android.media.MediaFormat mf = super.getMediaFormat(f, codecMime, max, rate, tunneling, session);
            toneMapAsked = false;
            if (android.os.Build.VERSION.SDK_INT >= 31 && toneMapRequest(f)) {
                mf.setInteger(android.media.MediaFormat.KEY_COLOR_TRANSFER_REQUEST, android.media.MediaFormat.COLOR_TRANSFER_SDR_VIDEO);
                toneMapAsked = true;
            }
            return mf;
        }

        @Override
        protected void onOutputFormatChanged(Format f, android.media.MediaFormat mf) {
            super.onOutputFormatChanged(f, mf);
            if (!toneMapAsked || mf == null) return;
            boolean sdr = android.os.Build.VERSION.SDK_INT >= 31 && mf.containsKey(android.media.MediaFormat.KEY_COLOR_TRANSFER)
                && mf.getInteger(android.media.MediaFormat.KEY_COLOR_TRANSFER) == android.media.MediaFormat.COLOR_TRANSFER_SDR_VIDEO;
            java.util.function.Consumer<Boolean> l = toneMapListener;
            if (l != null) l.accept(sdr);
        }

        @Override
        protected List<MediaCodecInfo> getDecoderInfos(MediaCodecSelector s, Format f, boolean secure) throws MediaCodecUtil.DecoderQueryException {
            List<MediaCodecInfo> l = super.getDecoderInfos(s, f, secure);
            int p = DvCompat.profileOf(f);
            int[] pl = f == null ? null : DvCompat.parse(f.codecs);
            int[] max = DvCompat.deviceDvMaxLevel;
            // 0.2.6.2: not forced when the stream's level is above what the DV decoder declares (Media3's order then)
            List<MediaCodecInfo> r;
            String why;
            if (pl != null && p >= 0 && p < max.length && max[p] > 0 && pl[1] > max[p]) { r = l; why = "level " + pl[1] + " above the Dolby Vision decoder's " + max[p] + ": Media3's order"; }
            else { r = dvFirst(l, f == null ? null : f.sampleMimeType, p, DvCompat.rpuDetect, DvCompat.deviceDvProfiles); why = r == l ? "Media3's order" : "Dolby Vision decoders first"; }
            if (f != null && androidx.media3.common.MimeTypes.isVideo(f.sampleMimeType)) { // 0.4.7: shown in Details > HDR
                StringBuilder sb = new StringBuilder();
                for (MediaCodecInfo i : r) { if (sb.length() > 0) sb.append(" \u2192 "); sb.append(i.name); }
                in.roomstage.player.VideoPath.Counters k = in.roomstage.player.VideoPath.c;
                k.decoderOrder = sb.length() == 0 ? "none" : sb.toString();
                k.orderWhy = why + (f.sampleMimeType != null ? " for " + f.sampleMimeType + (f.codecs != null ? " " + f.codecs : "") : "");
            }
            return r;
        }
    }

    /** 0.4.7: decoder-input Dolby Vision events (playback thread): the data was removed for a plain HEVC decoder / the letterbox
     *  data does not fit and could not be fixed. Second argument: decoder name / reason. */
    public static final int DV_EVENT_STRIPPED = 1, DV_EVENT_UNFIXABLE = 2;
    public static volatile java.util.function.BiConsumer<Integer, String> dvListener;

    /** 0.4.7: "c2.qti.dv.decoder: DecoderInitializationException: <cause class>: <message> (diagnostic info)". Pure. */
    public static String describeCodecError(Throwable e) {
        if (e == null) return "";
        StringBuilder s = new StringBuilder();
        String name = null;
        if (e instanceof androidx.media3.exoplayer.mediacodec.MediaCodecRenderer.DecoderInitializationException) {
            androidx.media3.exoplayer.mediacodec.MediaCodecRenderer.DecoderInitializationException d = (androidx.media3.exoplayer.mediacodec.MediaCodecRenderer.DecoderInitializationException) e;
            if (d.codecInfo != null) name = d.codecInfo.name;
            s.append(name != null ? name : "decoder").append(" failed to start: ");
            Throwable c = d.getCause();
            s.append(c != null ? c.getClass().getSimpleName() + (c.getMessage() != null ? ": " + c.getMessage() : "") : String.valueOf(d.getMessage()));
            if (d.diagnosticInfo != null) s.append(" (").append(d.diagnosticInfo).append(')');
        } else if (e instanceof androidx.media3.exoplayer.mediacodec.MediaCodecDecoderException) {
            androidx.media3.exoplayer.mediacodec.MediaCodecDecoderException d = (androidx.media3.exoplayer.mediacodec.MediaCodecDecoderException) e;
            s.append(d.codecInfo != null ? d.codecInfo.name : "decoder").append(" failed while decoding: ");
            Throwable c = d.getCause();
            s.append(c != null ? c.getClass().getSimpleName() + (c.getMessage() != null ? ": " + c.getMessage() : "") : String.valueOf(d.getMessage()));
            if (d.diagnosticInfo != null) s.append(" (").append(d.diagnosticInfo).append(')');
        } else s.append(e.getClass().getSimpleName()).append(e.getMessage() != null ? ": " + e.getMessage() : "");
        return s.toString();
    }

    /** 0.2.7 tone mapping: set by the activity before the player is built (Off / Auto on a non-HDR screen / Always). */
    public static volatile int toneMapPref = 0;
    public static volatile boolean screenPq = true, screenHlg = true;
    /** Called on the playback thread with the decoder's answer (true = it outputs SDR). */
    public static volatile java.util.function.Consumer<Boolean> toneMapListener;

    static boolean toneMapRequest(Format f) {
        int tf = in.roomstage.player.PicturePlan.transfer(f);
        return in.roomstage.player.PicturePlan.wantSdr(toneMapPref, tf, screenPq, screenHlg);
    }

    /** Dolby Vision decoders first (stable) when the format is DV, the option is on and the phone lists the profile. Pure. */
    public static List<MediaCodecInfo> dvFirst(List<MediaCodecInfo> l, String sampleMime, int profile, boolean on, int deviceProfiles) {
        if (!on || !MimeTypes.VIDEO_DOLBY_VISION.equals(sampleMime) || profile < 0 || profile > 10 || (deviceProfiles & (1 << profile)) == 0) return l;
        List<MediaCodecInfo> r = new ArrayList<>();
        for (MediaCodecInfo i : l) if (MimeTypes.VIDEO_DOLBY_VISION.equals(i.mimeType)) r.add(i);
        for (MediaCodecInfo i : l) if (!MimeTypes.VIDEO_DOLBY_VISION.equals(i.mimeType)) r.add(i);
        return r;
    }

    private static volatile Boolean hwAv1;

    /** 0.3.0: the phone has a hardware AV1 decoder (then AV1 stays on it; dav1d is only the fallback). */
    public static boolean hasHardwareAv1() {
        Boolean h = hwAv1;
        if (h != null) return h;
        boolean r = false;
        try { for (MediaCodecInfo i : MediaCodecUtil.getDecoderInfos(MimeTypes.VIDEO_AV1, false, false)) if (i.hardwareAccelerated && !i.softwareOnly) r = true; }
        catch (Throwable ignored) { }
        hwAv1 = r;
        return r;
    }

    private static volatile Boolean goodAv1;

    /** 0.4.1: the phone has a good AV1 decoder of its own: hardware, or the system's dav1d (c2.android.av1-dav1d, Android 12+). */
    public static boolean phoneHasGoodAv1() {
        Boolean g = goodAv1;
        if (g != null) return g;
        boolean r = false;
        try {
            for (MediaCodecInfo i : MediaCodecUtil.getDecoderInfos(MimeTypes.VIDEO_AV1, false, false))
                if ((i.hardwareAccelerated && !i.softwareOnly) || i.name.contains("dav1d")) r = true;
        } catch (Throwable ignored) { }
        goodAv1 = r;
        return r;
    }

    static List<MediaCodecInfo> decoders(String mime, boolean secure, boolean tunneling) throws MediaCodecUtil.DecoderQueryException {
        List<MediaCodecInfo> all = MediaCodecUtil.getDecoderInfos(mime, secure, tunneling);
        if (!MimeTypes.VIDEO_AV1.equals(mime)) return all;
        List<MediaCodecInfo> sorted = new ArrayList<>();
        for (MediaCodecInfo i : all) if (i.hardwareAccelerated && !i.softwareOnly) sorted.add(i);
        for (MediaCodecInfo i : all) if (!sorted.contains(i) && i.name.contains("dav1d")) sorted.add(i);
        for (MediaCodecInfo i : all) if (!sorted.contains(i)) sorted.add(i);
        return sorted;
    }

    @Override
    protected AudioSink buildAudioSink(Context context, boolean enableFloatOutput, boolean enableAudioTrackPlaybackParams) {
        if (!roomStageMode) return super.buildAudioSink(context, floatOutput, enableAudioTrackPlaybackParams); // 0.2.6: Direct float
        return new DefaultAudioSink.Builder(context)
            .setAudioCapabilities(AudioCapabilities.DEFAULT_AUDIO_CAPABILITIES)
            .setAudioProcessorChain(chain)
            .setEnableFloatOutput(false)
            .setEnableAudioTrackPlaybackParams(false)
            .build();
    }

    /**
     * H1 (0.13.5): DefaultRenderersFactory loads the stock FFmpeg audio renderer reflectively; the same
     * renderer is rebuilt here as {@link androidx.media3.decoder.ffmpeg.FfmpegOrderAudioRenderer}, which is the
     * upstream renderer plus FFmpeg→Android channel-order correction on the decoded PCM. Same name, same sink,
     * same position in the list, so selection order and every diagnostic that names the audio decoder are
     * unchanged. The stock instance is constructed by super and simply replaced; R8 strips it.
     */
    @Override
    protected void buildAudioRenderers(Context context, int extensionRendererMode,
                                       MediaCodecSelector mediaCodecSelector, boolean enableDecoderFallback,
                                       AudioSink audioSink, Handler eventHandler,
                                       AudioRendererEventListener eventListener, ArrayList<Renderer> out) {
        super.buildAudioRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback,
            audioSink, eventHandler, eventListener, out);
        for (int i = 0; i < out.size(); i++) {
            if (out.get(i) instanceof androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer) {
                out.set(i, new androidx.media3.decoder.ffmpeg.FfmpegOrderAudioRenderer(eventHandler, eventListener, audioSink));
                break;
            }
        }
    }
}
