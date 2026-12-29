// SPDX-License-Identifier: Apache-2.0
package androidx.media3.decoder.ffmpeg;

import androidx.media3.decoder.Decoder;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.decoder.SimpleDecoderOutputBuffer;

/**
 * The stock FFmpeg audio decoder plus the H1 (0.13.5) correction: every decoded PCM buffer is permuted from
 * FFmpeg's declared channel order to the Android order the sink derives from the channel count -- see
 * {@link FfmpegChannelOrder} for the per-codec evidence and {@link FfmpegOrderAudioRenderer} for why the wrapper
 * sits here rather than in a sink. A top-level class, not a nested one: the renderer's extends clause is
 * attributed before its own members are entered, so a same-class nested type cannot be its decoder type.
 *
 * <p>The channel count is only known after the first decoded frame (the decoder learns it there too), so the
 * permutation is computed once, on the first buffer, from the stream's sample MIME type -- which the decoder
 * cannot report through its native interface.</p>
 */
final class FfmpegOrderDecoder
        implements Decoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, FfmpegDecoderException> {

    private final FfmpegAudioDecoder inner;
    private final String mime;
    private int channels;
    private int[] perm;
    private float[] scratch;

    FfmpegOrderDecoder(FfmpegAudioDecoder inner, String mime) {
        this.inner = inner;
        this.mime = mime;
    }

    int getChannelCount() { return inner.getChannelCount(); }

    int getSampleRate() { return inner.getSampleRate(); }

    int getEncoding() { return inner.getEncoding(); }

    @Override public String getName() { return inner.getName(); }

    @Override public void setOutputStartTimeUs(long timeUs) { inner.setOutputStartTimeUs(timeUs); }

    @Override public DecoderInputBuffer dequeueInputBuffer() throws FfmpegDecoderException {
        return inner.dequeueInputBuffer();
    }

    @Override public void queueInputBuffer(DecoderInputBuffer buffer) throws FfmpegDecoderException {
        inner.queueInputBuffer(buffer);
    }

    @Override public SimpleDecoderOutputBuffer dequeueOutputBuffer() throws FfmpegDecoderException {
        SimpleDecoderOutputBuffer buffer = inner.dequeueOutputBuffer();
        if (buffer != null && buffer.data != null) {
            if (perm == null && channels == 0) {
                channels = inner.getChannelCount();
                if (channels > 0) {
                    perm = FfmpegChannelOrder.reorder(mime, channels);
                    scratch = new float[channels];
                }
            }
            if (perm != null && scratch != null) {
                FfmpegChannelOrder.apply(buffer.data, channels, inner.getEncoding(), perm, scratch);
            }
        }
        return buffer;
    }

    @Override public void flush() { inner.flush(); }

    @Override public void release() { inner.release(); }
}
