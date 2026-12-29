// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.audio;

import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.AudioProcessorChain;
import androidx.media3.common.audio.SonicAudioProcessor;

/**
 * Replaces Media3's default chain in RoomStage mode:
 *   Sonic (resample to 48 kHz; inactive for 48 kHz sources) -> RoomStage -> Sonic (playback speed; inactive at 1x).
 * Media3's silence-skipping processor is not included (it accepts only 16-bit PCM and the player does not offer
 * skip-silence). Media3 itself always inserts its ToInt16 stage before this chain when float output is disabled,
 * which is required: with float output enabled Media3 bypasses the custom chain for high-resolution PCM.
 */
public final class RoomStageChain implements AudioProcessorChain {
    private final SonicAudioProcessor resampler = new SonicAudioProcessor();
    public final RoomStageAudioProcessor roomStage;
    private final SonicAudioProcessor speed = new SonicAudioProcessor();

    public RoomStageChain(RoomStageAudioProcessor roomStage) {
        this.roomStage = roomStage;
        resampler.setOutputSampleRateHz(48000);
    }

    @Override
    public AudioProcessor[] getAudioProcessors() {
        return new AudioProcessor[]{resampler, roomStage, speed};
    }

    @Override
    public PlaybackParameters applyPlaybackParameters(PlaybackParameters p) {
        speed.setSpeed(p.speed);
        speed.setPitch(p.pitch);
        return p;
    }

    @Override
    public boolean applySkipSilenceEnabled(boolean enabled) {
        return false;
    }

    @Override
    public long getMediaDuration(long playoutDuration) {
        return speed.isActive() ? speed.getMediaDuration(playoutDuration) : playoutDuration;
    }

    @Override
    public long getSkippedOutputFrameCount() {
        return 0;
    }
}
