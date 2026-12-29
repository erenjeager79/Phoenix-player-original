// SPDX-License-Identifier: Apache-2.0
package androidx.media3.decoder.ffmpeg;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.TraceUtil;
import androidx.media3.common.util.Util;
import androidx.media3.decoder.CryptoConfig;
import androidx.media3.exoplayer.audio.AudioRendererEventListener;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.DecoderAudioRenderer;
import android.os.Handler;

/**
 * The stock FFmpeg audio renderer with one addition (H1, 0.13.5): every decoded PCM buffer is permuted from
 * FFmpeg's declared channel order to the Android order the sink derives from the channel count, for the layouts
 * where the two differ ({@link FfmpegChannelOrder} holds the per-codec evidence). Everything else -- format
 * support, float-output policy, decoder construction, buffer counts -- is upstream Media3 1.9.0's
 * {@code FfmpegAudioRenderer} verbatim, and the renderer keeps the stock name, so every diagnostic that names
 * the audio decoder stays true.
 *
 * <p>The correction lives in a wrapper decoder rather than a sink wrapper: {@code DecoderAudioRenderer} passes
 * each {@code SimpleDecoderOutputBuffer.data} straight to {@code AudioSink.handleBuffer}, so permuting the buffer
 * between {@code dequeueOutputBuffer} and that call touches nothing else -- no latency, no allocation beyond one
 * small scratch array, and the presentation timing, gapless metadata and sink negotiation are untouched.
 * Nullability is documented in javadoc instead of annotations: the pinned androidx.annotation jar ships no
 * classes and the SDK's android.annotation stub is package-private, so no @Nullable compiles on either
 * classpath.
 */
public final class FfmpegOrderAudioRenderer extends DecoderAudioRenderer<FfmpegOrderDecoder> {

    /** The number of input and output buffers (upstream). */
    private static final int NUM_BUFFERS = 16;
    /** The default input buffer size (upstream). */
    private static final int DEFAULT_INPUT_BUFFER_SIZE = 960 * 6;

    /** Built by PlayerRenderersFactory with the same sink the platform renderer uses. */
    public FfmpegOrderAudioRenderer(Handler eventHandler, AudioRendererEventListener eventListener,
                                    AudioSink audioSink) {
        super(eventHandler, eventListener, audioSink);
    }

    /** The stock name: it is still the FFmpeg audio renderer; the order correction is an implementation detail. */
    @Override
    public String getName() {
        return "FfmpegAudioRenderer";
    }

    @Override
    protected int supportsFormatInternal(Format format) {
        String mimeType = format.sampleMimeType;
        if (mimeType == null || !FfmpegLibrary.isAvailable() || !MimeTypes.isAudio(mimeType)) {
            return C.FORMAT_UNSUPPORTED_TYPE;
        } else if (!FfmpegLibrary.supportsFormat(mimeType)
            || (!sinkSupportsFormat(format, C.ENCODING_PCM_16BIT)
                && !sinkSupportsFormat(format, C.ENCODING_PCM_FLOAT))) {
            return C.FORMAT_UNSUPPORTED_SUBTYPE;
        } else if (format.cryptoType != C.CRYPTO_TYPE_NONE) {
            return C.FORMAT_UNSUPPORTED_DRM;
        } else {
            return C.FORMAT_HANDLED;
        }
    }

    @Override
    public int supportsMixedMimeTypeAdaptation() {
        return ADAPTIVE_NOT_SEAMLESS;
    }

    @Override
    protected FfmpegOrderDecoder createDecoder(Format format, CryptoConfig cryptoConfig)
            throws FfmpegDecoderException {
        TraceUtil.beginSection("createFfmpegAudioDecoder");
        int initialInputBufferSize =
            format.maxInputSize != Format.NO_VALUE ? format.maxInputSize : DEFAULT_INPUT_BUFFER_SIZE;
        FfmpegAudioDecoder decoder =
            new FfmpegAudioDecoder(format, NUM_BUFFERS, NUM_BUFFERS, initialInputBufferSize, shouldOutputFloat(format));
        TraceUtil.endSection();
        return new FfmpegOrderDecoder(decoder, format.sampleMimeType);
    }

    @Override
    protected Format getOutputFormat(FfmpegOrderDecoder decoder) {
        return new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setChannelCount(decoder.getChannelCount())
            .setSampleRate(decoder.getSampleRate())
            .setPcmEncoding(decoder.getEncoding())
            .build();
    }

    /** Whether the sink accepts the PCM this stream would produce in the requested encoding (upstream logic). */
    private boolean sinkSupportsFormat(Format inputFormat, @C.PcmEncoding int pcmEncoding) {
        return sinkSupportsFormat(Util.getPcmFormat(pcmEncoding, inputFormat.channelCount, inputFormat.sampleRate));
    }

    /** Upstream float-output policy, verbatim. */
    private boolean shouldOutputFloat(Format inputFormat) {
        if (!sinkSupportsFormat(inputFormat, C.ENCODING_PCM_16BIT)) {
            // We have no choice because the sink doesn't support 16-bit integer PCM.
            return true;
        }
        int formatSupport =
            getSinkFormatSupport(Util.getPcmFormat(C.ENCODING_PCM_FLOAT, inputFormat.channelCount, inputFormat.sampleRate));
        switch (formatSupport) {
            case AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY:
                // AC-3 is always 16-bit, so there's no point using floating point. Assume that it's worth
                // using for all other formats.
                return !MimeTypes.AUDIO_AC3.equals(inputFormat.sampleMimeType);
            case AudioSink.SINK_FORMAT_UNSUPPORTED:
            case AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING:
            default:
                // Always prefer 16-bit PCM if the sink does not provide direct support for floating point.
                return false;
        }
    }

}
