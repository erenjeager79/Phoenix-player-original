// SPDX-License-Identifier: Apache-2.0
package androidx.media3.decoder.ffmpeg;

import androidx.media3.common.Format;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.decoder.SimpleDecoderOutputBuffer;

/**
 * 0.4.8: {@link FfmpegAudioDecoder} is package-private, but video→audio conversion ({@code in.roomstage.player.audio.AudioConvert})
 * needs it when the phone has no MediaCodec decoder for a codec (E-AC-3 on this device — playback uses the same decoder
 * through {@link FfmpegAudioRenderer}). This class lives in the media3 package purely to expose it; playback code is untouched.
 */
public final class FfmpegExpose {
    private FfmpegExpose() {}

    /** Public face of the package-private decoder (SimpleDecoder queue protocol + the two getters). */
    public static final class Dec {
        private final FfmpegAudioDecoder d;
        private Dec(FfmpegAudioDecoder d) { this.d = d; }

        public DecoderInputBuffer dequeueInputBuffer() throws FfmpegDecoderException { return d.dequeueInputBuffer(); }

        public void queueInputBuffer(DecoderInputBuffer b) throws FfmpegDecoderException { d.queueInputBuffer(b); }

        public SimpleDecoderOutputBuffer dequeueOutputBuffer() throws FfmpegDecoderException { return d.dequeueOutputBuffer(); }

        public int getChannelCount() { return d.getChannelCount(); }

        public int getSampleRate() { return d.getSampleRate(); }

        public void release() { d.release(); }
    }

    /** 16 input / 16 output buffers, as {@link FfmpegAudioRenderer#createDecoder} builds them. */
    public static Dec create(Format format, int maxInputSize) throws FfmpegDecoderException {
        return new Dec(new FfmpegAudioDecoder(format, 16, 16, maxInputSize, false));
    }

    public static boolean available() { return FfmpegLibrary.isAvailable(); }

    public static boolean supportsFormat(String mime) { return FfmpegLibrary.supportsFormat(mime); }
}
