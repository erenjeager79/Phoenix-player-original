// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;

/**
 * A1-7 on the satellite phone: the received rear pair, played as media audio.
 *
 * <p>One {@link AudioTrack}, created once, streamed into. If it cannot be created the satellite says so and keeps
 * counting packets instead of pretending to play them.</p>
 */
public final class SatelliteSink implements SatelliteLab.Sink, AutoCloseable {

    private static final int RATE = 48000;

    private AudioTrack track;
    private final short[] pcm = new short[480 * 2 * 2];

    public boolean open() {
        try {
            int min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
            track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build())
                .setAudioFormat(new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build())
                .setBufferSizeInBytes(Math.max(min, 4800 * 2 * 2))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build();
            track.play();
            return track.getState() == AudioTrack.STATE_INITIALIZED;
        } catch (RuntimeException e) {
            Logx.quiet("satellite sink: could not open AudioTrack", e);
            track = null;
            return false;
        }
    }

    @Override public void play(float[] block, int frames) {
        AudioTrack t = track;
        if (t == null) return;
        int n = Math.min(frames * 2, pcm.length);
        for (int i = 0; i < n; i++) {
            float v = Math.max(-1f, Math.min(1f, block[i]));
            pcm[i] = (short) Math.round(v * 32767f);
        }
        t.write(pcm, 0, n);
    }

    @Override public void close() {
        AudioTrack t = track;
        track = null;
        if (t != null) {
            try {
                t.stop();
            } catch (RuntimeException ignored) {
            }
            t.release();
        }
    }
}
