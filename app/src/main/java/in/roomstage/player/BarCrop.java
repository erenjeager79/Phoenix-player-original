// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

/**
 * 0.2.5 "crop black bars" (mpv-style, one shot): finds letterbox / pillarbox bars in one captured frame and computes the
 * zoom + pan that makes the picture inside the bars fill the screen (fit, never cut into the picture). Android-free.
 */
public final class BarCrop {
    private BarCrop() { }

    /** A row/column is "black" when its mean luma <= MEAN_MAX and at most OUTLIERS of its pixels exceed PEAK_MAX. */
    static final int MEAN_MAX = 24, PEAK_MAX = 48;
    static final float OUTLIERS = 0.04f;
    /** Bars thinner than this fraction of the frame are ignored (encoder edge lines, rounding). */
    static final float MIN_BAR = 0.01f;
    /** The remaining picture must keep at least this fraction (else: dark scene, refuse). */
    static final float MIN_CONTENT = 0.35f;

    /** @return {left, top, right, bottom} of the picture inside the bars, in frame pixels (right/bottom exclusive), or null
     *  if the frame is too dark to tell (refuse rather than guess). */
    public static int[] detect(int[] luma, int w, int h) {
        if (luma == null || w < 8 || h < 8 || luma.length < w * h) return null;
        int top = 0, bottom = h, left = 0, right = w;
        while (top < h && blackRow(luma, w, top, 0, w)) top++;
        while (bottom > top && blackRow(luma, w, bottom - 1, 0, w)) bottom--;
        if (bottom - top < h * MIN_CONTENT) return null;
        while (left < w && blackCol(luma, w, left, top, bottom)) left++;
        while (right > left && blackCol(luma, w, right - 1, top, bottom)) right--;
        if (right - left < w * MIN_CONTENT) return null;
        if (top < h * MIN_BAR) top = 0;
        if (h - bottom < h * MIN_BAR) bottom = h;
        if (left < w * MIN_BAR) left = 0;
        if (w - right < w * MIN_BAR) right = w;
        return new int[]{left, top, right, bottom};
    }

    static boolean blackRow(int[] l, int w, int y, int x0, int x1) {
        long sum = 0; int over = 0, n = x1 - x0;
        for (int x = x0; x < x1; x++) { int v = l[y * w + x]; sum += v; if (v > PEAK_MAX) over++; }
        return sum <= (long) MEAN_MAX * n && over <= OUTLIERS * n;
    }

    static boolean blackCol(int[] l, int w, int x, int y0, int y1) {
        long sum = 0; int over = 0, n = y1 - y0;
        for (int y = y0; y < y1; y++) { int v = l[y * w + x]; sum += v; if (v > PEAK_MAX) over++; }
        return sum <= (long) MEAN_MAX * n && over <= OUTLIERS * n;
    }

    /** Rec.601 luma of an ARGB pixel. */
    public static int luma(int argb) {
        int r = (argb >> 16) & 0xFF, g = (argb >> 8) & 0xFF, b = argb & 0xFF;
        return (r * 77 + g * 150 + b * 29) >> 8;
    }

    /**
     * Zoom and pan for VideoGeometry (which scales the video rectangle about its centre and places that centre at
     * view centre + pan * view size).
     * @param viewW,viewH view size; rect the current video rectangle {l,t,r,b}; content from detect() on a fw x fh frame
     * @return {z, kx, ky}: multiply the scale by z; then, with zApplied the factor actually applied (after limits), set
     *  pan x = -kx * zApplied and pan y = -ky * zApplied (this centres the picture inside the bars). null = nothing to do.
     */
    public static float[] zoomPan(int viewW, int viewH, int[] rect, int[] content, int fw, int fh) {
        if (content == null || rect == null || viewW <= 0 || viewH <= 0) return null;
        float rw = rect[2] - rect[0], rh = rect[3] - rect[1];
        if (rw <= 0 || rh <= 0 || fw <= 0 || fh <= 0) return null;
        float fx0 = content[0] / (float) fw, fx1 = content[2] / (float) fw, fy0 = content[1] / (float) fh, fy1 = content[3] / (float) fh;
        float cw = rw * (fx1 - fx0), ch = rh * (fy1 - fy0);
        if (cw <= 0 || ch <= 0) return null;
        float z = Math.min(viewW / cw, viewH / ch);
        if (!(z >= 1.005f) || !Float.isFinite(z)) return null;
        float kx = ((fx0 + fx1) / 2f - .5f) * rw / viewW, ky = ((fy0 + fy1) / 2f - .5f) * rh / viewH;
        return new float[]{z, kx, ky};
    }
}
