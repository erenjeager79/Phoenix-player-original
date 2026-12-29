// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.video.breath;

import in.roomstage.player.Prefs;
import in.roomstage.player.VideoGeometry;

/**
 * 0.13.0 step A: what "show only this part of the frame" means as a laid-out rectangle.
 *
 * <p>This class exists because of one finding from the pre-flight: <b>the picture in this player is fitted by resizing
 * the video {@code SurfaceView}, not by a matrix inside the GL renderer</b> — {@code PlayerActivity.videoRect()} feeds
 * {@code surface.layout()} and {@code subs.setVideoRect()}, and {@code VideoGl} draws one full-window quad with texture
 * coordinates 0..1. So a per-scene fit has to be expressed as a <em>rect</em>, and the only honest way to get one is to
 * ask {@link VideoGeometry} for it with the <em>cropped</em> content aspect.</p>
 *
 * <p>Two invariants, both gated in {@code V100Tests}:</p>
 * <ul>
 *   <li><b>Full window is the original picture, exactly.</b> {@code layout(...)} with a full window must return the
 *   same ints as {@code VideoGeometry.rect(w, h, ar, ASPECT_FIT, 1, 1, 1, 0, 0)} — same arguments, same rounding, no
 *   re-derivation. That is what keeps the default path bit-identical rather than merely equal.</li>
 *   <li><b>Never smaller than the window it fills.</b> A window whose aspect is wider than the view fills the width and
 *   letterboxes vertically; it can never produce a picture smaller than the unchanged fit.</li>
 * </ul>
 *
 * <p>Windows are fractions of the frame (0..1, origin top-left, {@code v} down) because that is what the detector
 * produces on its 256×256 probe grid.</p>
 */
public final class BreathRect {

    /** The probe grid the detector reports on. */
    public static final int GRID = 256;
    /** Corrections smaller than this are rounding, not a layout change. */
    private static final float EPS = 1e-4f;
    /** A window narrower than this in either axis is treated as "no window" — never crop the picture to a sliver. */
    private static final float MIN_EXTENT = 0.05f;

    private BreathRect() {
    }

    /**
     * Whether breathing may act at all. Anything the user has done to the picture by hand wins: a geometry preset, a
     * zoom, a pan or a one-shot black-bar crop all mean "the user chose this frame", so the feature stands down.
     *
     * <p>Note the naming trap: this player's {@link Prefs#ASPECT_FIT} is the untouched "fit the picture" default, which
     * is what the spec calls "Original". {@link Prefs#ASPECT_ORIGINAL} here means <em>native pixel size</em> and is a
     * choice, not a default — so it disables breathing too.</p>
     */
    public static boolean eligible(int aspect, float sx, float sy, float px, float py, boolean cropActive) {
        if (cropActive) return false;
        if (aspect != Prefs.ASPECT_FIT) return false;
        if (!(Math.abs(sx - 1f) <= EPS && Math.abs(sy - 1f) <= EPS)) return false;
        return Math.abs(px) <= EPS && Math.abs(py) <= EPS;
    }

    /** A full-frame window: the unchanged picture. */
    public static float[] full() {
        return new float[]{0f, 0f, 1f, 1f};
    }

    public static boolean isFull(float[] w) {
        if (w == null || w.length != 4) return true;
        return Math.abs(w[0]) <= EPS && Math.abs(w[1]) <= EPS
                && Math.abs(w[2] - 1f) <= EPS && Math.abs(w[3] - 1f) <= EPS;
    }

    /** int rect on the {@link #GRID} grid → fractions, clamped and ordered. Anything unusable becomes the full frame. */
    public static float[] fromGrid(int[] r) {
        if (r == null || r.length != 4) return full();
        float x0 = clampf(r[0] / (float) GRID), y0 = clampf(r[1] / (float) GRID);
        float x1 = clampf(r[2] / (float) GRID), y1 = clampf(r[3] / (float) GRID);
        if (!(x1 - x0 >= MIN_EXTENT) || !(y1 - y0 >= MIN_EXTENT)) return full();
        return new float[]{x0, y0, x1, y1};
    }

    /**
     * The display aspect of the window: cropping changes the shape of what is left, which is the whole reason a
     * letterboxed 2.39 scene can fill a 20:9 phone once its bars are gone.
     */
    public static float contentAr(float videoAr, float[] w) {
        float ar = (videoAr > 0f && Float.isFinite(videoAr)) ? videoAr : 16f / 9f;
        if (w == null || w.length != 4) return ar;
        float u0 = clampf(w[0]), v0 = clampf(w[1]), u1 = clampf(w[2]), v1 = clampf(w[3]);
        float du = u1 - u0, dv = v1 - v0;
        if (!(du >= MIN_EXTENT) || !(dv >= MIN_EXTENT)) return ar;
        float car = ar * (du / dv);
        return (car > 0.1f && car < 10f && Float.isFinite(car)) ? car : ar;
    }

    /**
     * The video rectangle for a window, in view pixels — {@code {left, top, right, bottom}}, deliberately allowed to
     * extend past the view exactly like {@link VideoGeometry#rect}.
     *
     * <p><b>This is a zoom, not a re-fit, and step A had that wrong.</b> A rectangle on the video {@code SurfaceView}
     * cannot remove anything: every pixel of the frame is still drawn inside whatever rectangle the surface is given.
     * Giving the surface the <em>content</em> aspect simply squeezes the whole frame — bars included — into a shape it
     * does not have, which distorts the picture and can even make it smaller. The only way a layout can crop is the way
     * this player's own one-shot black-bar crop already does it: <b>scale the surface up and let the parts outside the
     * view fall off it</b>.</p>
     *
     * <p>So: take the frame's fitted rectangle as the window sees it, scale it by the largest factor that still fits
     * the <em>window</em> inside the view, and move the window's centre to the view's centre. Uniform scale, so the
     * picture's shape never changes. A full window returns the rectangle it was given, untouched, by identity.</p>
     */
    public static int[] crop(int w, int h, int[] frameRect, float[] win) {
        if (frameRect == null || frameRect.length != 4) return frameRect;
        if (isFull(win)) return frameRect;
        float du = clampf(win[2]) - clampf(win[0]), dv = clampf(win[3]) - clampf(win[1]);
        if (!(du >= MIN_EXTENT) || !(dv >= MIN_EXTENT)) return frameRect;
        float fw = frameRect[2] - frameRect[0], fh = frameRect[3] - frameRect[1];
        if (!(fw > 0f) || !(fh > 0f)) return frameRect;
        float k = Math.min(w / (fw * du), h / (fh * dv));
        if (!(k > 1f) || !Float.isFinite(k)) return frameRect;      // never shrink the picture to show less of it
        float cx = frameRect[0] + fw * (clampf(win[0]) + clampf(win[2])) / 2f;
        float cy = frameRect[1] + fh * (clampf(win[1]) + clampf(win[3])) / 2f;
        int left = Math.round(w / 2f - (cx - frameRect[0]) * k);
        int top = Math.round(h / 2f - (cy - frameRect[1]) * k);
        int rw = Math.round(fw * k), rh = Math.round(fh * k);
        return new int[]{left, top, left + rw, top + rh};
    }

    /** Convenience: the fitted rectangle for {@code videoAr}, then {@link #crop} with the window. */
    public static int[] layout(int w, int h, float videoAr, float[] win) {
        int[] r = VideoGeometry.rect(w, h, videoAr, Prefs.ASPECT_FIT, 1f, 1f, 1f, 0f, 0f);
        return isFull(win) ? r : crop(w, h, r, win);
    }

    /** Convenience for the Details line and the gate. */
    public static String describe(float[] win) {
        if (isFull(win)) return "full";
        return String.format(java.util.Locale.US, "%.3f,%.3f-%.3f,%.3f", win[0], win[1], win[2], win[3]);
    }

    private static float clampf(float v) {
        if (!Float.isFinite(v)) return 0f;
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }
}
