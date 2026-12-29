// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RectF;

/**
 * 0.4.26 — "My animation" (style 26): the user's own clip as the play/pause button.
 *
 * <p>A clip is imported once through {@link ClipImporter} into the loop {@link ClipFrames} stores (45 frames,
 * 1.5 s, 224 px, background already keyed out). At playback time this class does nothing but draw one bitmap per
 * frame — the same canvas the rest of the orb uses, so the animation blends with the video behind it, exactly like
 * the procedural effects. No decoder, no GL surface, no rectangle on top of the player.
 *
 * <p>Contract shared with every other style: no play/pause glyph, no chrome or border, the animation itself is the
 * tap target, transparent where the clip is transparent, and <b>zero allocation per frame</b> — one reused paint,
 * one reused destination rect, one cached frame array.
 *
 * <p>Motion: the loop runs at 30 fps while playing and drifts at ~6 fps while paused (so a paused button still
 * breathes instead of looking frozen). A tap squeezes the disc and pushes a soft cyan rim outward from it — the
 * same 350 ms beat the procedural styles use, so switching between styles feels consistent.
 */
public final class ClipPlayPauseView {
    /** Tap beat, matching the plasma vortex so the two styles feel like one family. */
    private static final float BURST_S = 0.35f;
    /**
     * 0.4.29: the loop runs at the same rate whether the video is playing or paused. It used to drift at 6 fps when
     * paused, which on a 90-frame loop is a 15-second slideshow — the "super slow, full lag" the user saw.
     */
    private static final float IDLE_FPS = ClipFrames.FPS;

    /** Draws the imported frames untouched: no colour filter, no tint, no tuning. */
    private final Paint framePaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF frameRect = new RectF();
    private final RectF rimRect = new RectF();

    /** 0.4.30: which imported clip this view plays (0…ClipFrames.SLOTS-1). */
    private int slot;
    /** 0.4.30: ping-pong plays the loop forward then backward — an invisible join, for pulses and rotations. */
    private boolean pingPong;
    private int metaSlot = -1;
    /** 0.4.32: this slot's own rate (a long cycle plays slower so its speed stays 1:1). */
    private float clipFps = ClipFrames.DEFAULT_FPS;

    private Bitmap[] frames = new Bitmap[0];
    private volatile Bitmap[] loaded;
    private volatile boolean loading;
    private boolean emptyChecked;

    public ClipPlayPauseView(Context c) {
        framePaint.setDither(true);
        rimPaint.setStyle(Paint.Style.STROKE);
        rimPaint.setStrokeCap(Paint.Cap.ROUND);
        hintPaint.setStyle(Paint.Style.STROKE);
        hintPaint.setPathEffect(new DashPathEffect(new float[]{6f, 7f}, 0f));
    }

    public void setSlot(int s) {
        if (s == slot) return;
        slot = s;
        reload();
    }

    public int slot() { return slot; }

    /** Read the per-clip flags (ping-pong) that the clip menu writes next to the frames. */
    private void readFlags(Context ctx) {
        if (metaSlot == slot) return;
        metaSlot = slot;
        String meta = ClipFrames.readMeta(ctx, slot);
        pingPong = meta != null && meta.contains("ping-pong");
        clipFps = ClipFrames.fps(ctx, slot);
    }

    /** Reload after an import (or a "Remove clip"). */
    public void reload() {
        recycleFrames();
        frames = new Bitmap[0];
        loaded = null;
        loading = false;
        emptyChecked = false;
    }

    /**
     * 0.4.29: the frames are decoded off the UI thread. Loading 90 PNGs on the first paint was a visible stall —
     * part of the "full lag" — so the button draws its quiet ring for a moment instead and swaps in when ready.
     */
    private void startLoad(final Context ctx) {
        if (loading || ctx == null) return;
        loading = true;
        final Context app = ctx.getApplicationContext();
        final int which = slot;
        Thread t = new Thread(() -> {
            Bitmap[] got;
            try {
                got = ClipFrames.load(app, which);
            } catch (Throwable e) {
                got = new Bitmap[0];
            }
            loaded = got;
            loading = false;
        }, "clip-frames");
        t.setPriority(Thread.NORM_PRIORITY - 1);
        t.start();
    }

    /** Drop the bitmaps when the view goes away — they are the biggest thing this app holds. */
    public void recycleFrames() {
        for (int i = 0; i < frames.length; i++) {
            if (frames[i] != null && !frames[i].isRecycled()) frames[i].recycle();
            frames[i] = null;
        }
    }

    public boolean hasFrames() { return frames.length > 0; }

    /**
     * Draw the clip. Nothing is allocated here: the loop is indexed, not iterated, and the destination rect is a
     * field.
     *
     * @param t       effect seconds
     * @param burst01 0..1 through the 350 ms tap, 0 = idle
     * @param press   1 = at rest, < 1 = squeezed
     */
    public void paint(Canvas c, float cx, float cy, float r, float t, boolean playing, float burst01, float press,
                      Context ctx) {
        ensureFrames(ctx);
        if (ctx != null) readFlags(ctx);
        float scale = press * (1f + 0.012f * (float) Math.sin(t * (playing ? 2.6f : 1.1f)));
        float R = r * scale;

        if (frames.length == 0) {
            // nothing imported yet: a quiet dashed ring that says "this is a slot", never a glyph
            hintPaint.setStrokeWidth(Math.max(1.6f, R * 0.035f));
            hintPaint.setColor(0xFF00CCFF);
            hintPaint.setAlpha(Math.round(clamp01(0.28f + 0.18f) * 255));
            rimRect.set(cx - R * 0.82f, cy - R * 0.82f, cx + R * 0.82f, cy + R * 0.82f);
            c.drawOval(rimRect, hintPaint);
            return;
        }

        // ---- the frame itself
        int count = frames.length;
        float fps = clipFps > 0f ? clipFps : (playing ? ClipFrames.FPS : IDLE_FPS);
        int step = (int) (t * fps);
        int idx;
        if (pingPong && count > 2) {
            // forward, then backward: the last frame is followed by the one before it, so the join cannot be seen
            int period = count * 2 - 2;
            int p = step % period;
            if (p < 0) p += period;
            idx = p < count ? p : period - p;
        } else {
            idx = step % count;
            if (idx < 0) idx += count;
        }
        Bitmap f = frames[idx];
        if (f != null && !f.isRecycled()) {
            frameRect.set(cx - R, cy - R, cx + R, cy + R);
            // 0.4.33: the clip is drawn exactly as imported. Effect tuning belongs to the effects the app draws;
            // it must never tint the user's own video. (0.4.32 put a LightingColorFilter here with only the red
            // channel filled in — that is why every imported animation turned red.)
            framePaint.setColorFilter(null);
            framePaint.setAlpha(255);
            c.drawBitmap(f, null, frameRect, framePaint);
        }

        // ---- the tap: a soft rim pushed out of the disc (no glyph, no border at rest)
        if (burst01 > 0f) {
            float grow = 0.90f + 0.30f * ease(burst01);
            float fade = 1f - burst01;
            rimPaint.setStrokeWidth(Math.max(1.5f, R * 0.05f * fade));
            rimPaint.setColor(0xFF66E0FF);
            rimPaint.setAlpha(Math.round(clamp01(0.55f * fade) * 255));
            rimRect.set(cx - R * grow, cy - R * grow, cx + R * grow, cy + R * grow);
            c.drawOval(rimRect, rimPaint);
        }
    }

    // ---- internals -----------------------------------------------------------------------------------

    /** Pick up a finished background load; kick one off when there is nothing to draw yet. */
    private void ensureFrames(Context ctx) {
        if (ctx == null) return;
        Bitmap[] ready = loaded;
        if (ready != null) {
            loaded = null;
            recycleFrames();
            frames = ready;
        }
        if (frames.length > 0 || loading) return;
        if (emptyChecked) return;                 // already tried and found nothing; wait for an explicit reload()
        emptyChecked = true;
        startLoad(ctx);
    }

    private static float ease(float x) { return x < 0f ? 0f : x > 1f ? 1f : x * x * (3f - 2f * x); }

    private static float clamp01(float v) { return v < 0f ? 0f : v > 1f ? 1f : v; }
}
