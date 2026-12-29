// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.audio;

import androidx.media3.common.Format;
import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.exoplayer.ForwardingRenderer;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.RendererConfiguration;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.SampleStream;

/**
 * 0.2.4 sync offsets. Wraps one renderer and shifts the playback position it is given:
 * subtitle delay +d ms -> text renderer position - d (cues appear d later); audio delay +d ms -> video renderer
 * position + d (each picture is shown d earlier, so the sound is d later than the picture).
 * The audio renderer, the audio path and the clock are not touched. Only installed when an offset is non-zero when
 * the player is built (offset 0 = renderers unwrapped, exactly as in 0.2.3). The offset is read once per call
 * (volatile), so it can be changed live from the UI.
 */
public final class OffsetRenderer extends ForwardingRenderer {
    private volatile long offsetUs;

    public OffsetRenderer(Renderer renderer, long offsetUs) {
        super(renderer);
        this.offsetUs = offsetUs;
    }

    public void setOffsetUs(long us) { offsetUs = us; }
    public long getOffsetUs() { return offsetUs; }

    @Override
    public void enable(RendererConfiguration configuration, Format[] formats, SampleStream stream, long positionUs, boolean joining,
                       boolean mayRenderStartOfStream, long startPositionUs, long offsetUs, MediaSource.MediaPeriodId mediaPeriodId)
        throws ExoPlaybackException {
        super.enable(configuration, formats, stream, positionUs + this.offsetUs, joining, mayRenderStartOfStream, startPositionUs, offsetUs, mediaPeriodId);
    }

    @Override
    public void resetPosition(long positionUs, boolean sampleStreamIsResetToKeyFrame) throws ExoPlaybackException {
        super.resetPosition(positionUs + offsetUs, sampleStreamIsResetToKeyFrame);
    }

    @Override
    public boolean supportsResetPositionWithoutKeyFrameReset(long positionUs) {
        return super.supportsResetPositionWithoutKeyFrameReset(positionUs + offsetUs);
    }

    @Override
    public void render(long positionUs, long elapsedRealtimeUs) throws ExoPlaybackException {
        super.render(positionUs + offsetUs, elapsedRealtimeUs);
    }

    @Override
    public long getDurationToProgressUs(long positionUs, long elapsedRealtimeUs) {
        return super.getDurationToProgressUs(positionUs + offsetUs, elapsedRealtimeUs);
    }
}
