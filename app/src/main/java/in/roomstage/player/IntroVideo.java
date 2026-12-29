// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import android.content.Context;
import android.graphics.Color;
import android.net.Uri;
import android.view.Gravity;
import android.view.TextureView;
import android.widget.FrameLayout;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;

/**
 * 0.4.44 — <b>the startup intro is the user's own film.</b>
 *
 * <p>0.4.34–0.4.43 opened with a canvas animation this project drew ({@link IntroView}). The user's
 * instruction was different: the medallion intro they built and delivered — the emblem with the
 * play symbol, the soundtrack taken from their reference clip and trimmed by 200 ms — is what the app
 * should open with. So the intro is now the delivered {@code .mp4} itself, played by the same engine the
 * player uses, and {@link IntroView} is kept only as the fallback for the case where the film cannot be
 * decoded at all.
 *
 * <p>Five files ship, one per shape, and the one closest to the screen's own aspect is played: a portrait
 * phone gets 9:16, a landscape phone 16:9, a tablet 16:10 or 4:3, a square window 1:1. Nothing is
 * stretched and nothing is cropped — the film sits inside the screen at its own aspect, on black, which
 * is what a player should do with a film that does not fill it.
 *
 * <p>The audio is the film's own track (the reference clip's audio, first 200 ms trimmed, peak −1 dBFS).
 * It is played through the media stream at the device's volume, with a transient audio-focus request, and
 * it is released with the view — the intro never outlives its layer and never fights the player for focus.
 */
public final class IntroVideo extends FrameLayout {

    /** The film for a screen of this shape — the rule itself lives in {@link IntroFilm}, where it is tested. */
    public static String assetFor(float w, float h) { return IntroFilm.assetFor(w, h); }

    private final TextureView texture;
    private ExoPlayer player;
    private Runnable onDone;
    private boolean finished;
    private int videoW, videoH;

    public IntroVideo(Context c) {
        super(c);
        setBackgroundColor(Color.BLACK);
        texture = new TextureView(c);
        addView(texture, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER));
    }

    /**
     * Starts the film. Returns false when it cannot start at all (no asset), which is the caller's cue to
     * fall back to the drawn intro — the caller owns the layer and the SKIP button either way.
     */
    public boolean start(Runnable done) {
        onDone = done;
        try {
            String asset = assetFor(getResources().getDisplayMetrics().widthPixels,
                getResources().getDisplayMetrics().heightPixels);
            player = new ExoPlayer.Builder(getContext(), new DefaultRenderersFactory(getContext())).build();
            player.setVideoTextureView(texture);
            player.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(), true);
            player.addListener(new Player.Listener() {
                @Override public void onPlaybackStateChanged(int state) {
                    if (state == Player.STATE_ENDED) finish();
                }

                @Override public void onPlayerError(PlaybackException error) {
                    finish();      // a decoration must never keep the app from opening
                }

                @Override public void onVideoSizeChanged(androidx.media3.common.VideoSize size) {
                    videoW = size.width;
                    videoH = size.height;
                    requestLayout();
                }
            });
            player.setMediaSource(new DefaultMediaSourceFactory(new AppDataSource.Factory(getContext()))
                .createMediaSource(MediaItem.fromUri(Uri.parse("asset:///" + asset))));
            player.prepare();
            player.setPlayWhenReady(true);
            return true;
        } catch (Throwable t) {
            release();
            return false;
        }
    }

    /** The film's own aspect, so the letterbox is the screen's and never the film's. */
    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        super.onMeasure(widthSpec, heightSpec);
        int w = getMeasuredWidth(), h = getMeasuredHeight();
        if (videoW <= 0 || videoH <= 0 || w <= 0 || h <= 0) {
            texture.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
            return;
        }
        float fit = Math.min(w / (float) videoW, h / (float) videoH);
        int vw = Math.round(videoW * fit), vh = Math.round(videoH * fit);
        texture.measure(MeasureSpec.makeMeasureSpec(vw, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(vh, MeasureSpec.EXACTLY));
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int w = r - l, h = b - t;
        int tw = texture.getMeasuredWidth(), th = texture.getMeasuredHeight();
        texture.layout((w - tw) / 2, (h - th) / 2, (w + tw) / 2, (h + th) / 2);
    }

    /** The last frame dissolves instead of cutting: 260 ms to black, then the player is shown. */
    private void finish() {
        if (finished) return;
        finished = true;
        animate().alpha(0f).setDuration(260).withEndAction(() -> {
            Runnable r = onDone;
            onDone = null;
            if (r != null) r.run();
        }).start();
    }

    /** Stops and releases the film. Safe to call twice, and safe to call before start(). */
    public void release() {
        Runnable ignored = onDone;
        onDone = null;
        try { animate().cancel(); } catch (RuntimeException ignored2) { }
        ExoPlayer p = player;
        player = null;
        if (p != null) {
            try { p.stop(); } catch (RuntimeException ignored3) { }
            try { p.release(); } catch (RuntimeException ignored4) { }
        }
    }
}
