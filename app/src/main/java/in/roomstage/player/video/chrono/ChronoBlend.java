// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.video.chrono;

/**
 * 0.13.0 step D (#14 Chronophotograph Pause): the composite.
 *
 * <p>Eight frames painted oldest first, each one over what is already there at {@link #TRAIL} alpha. That is not an
 * average: an average turns a runner into fog. Painting over leaves the newest pose sharp and each older pose fainter
 * by a fixed ratio — which is what a Marey plate actually looks like, and it means the picture the viewer paused on is
 * still the picture they can read.</p>
 *
 * <p>Two invariants, both gated in {@code V103Tests}:</p>
 * <ul>
 *   <li><b>The newest frame is the visible one.</b> After eight passes its weight is 0.45 of the composite, the one
 *   before 0.25, and the oldest under 1 % — so the study reads as a pose with trails, not as a smear.</li>
 *   <li><b>Frame space, never view space.</b> Nothing in this class or its capture size knows how the picture is laid
 *   out on screen. If the view changes shape between two captures — a breathing transition, a rotation, a pinch —
 *   the ghosts cannot change size, because the size was decided in frame pixels and the layout is applied afterwards,
 *   once, to the finished composite.</li>
 * </ul>
 */
public final class ChronoBlend {

    /** Alpha each later frame is painted over the running composite. */
    public static final float TRAIL = 0.55f;
    /** No capture is wider than this on its long side: eight frames must never cost more than a few megabytes. */
    public static final int MAX_SIDE = 480;

    private ChronoBlend() { }

    /**
     * Capture size for a frame, preserving its shape, longest side capped at {@link #MAX_SIDE}.
     * Deliberately takes no view size: this is the {@code chrono.space} invariant, expressed as an API that could not
     * break it even by accident.
     */
    public static int[] captureSize(int frameW, int frameH, int maxSide) {
        int cap = Math.max(16, maxSide > 0 ? maxSide : MAX_SIDE);
        if (frameW <= 0 || frameH <= 0) return new int[]{cap, Math.max(16, cap * 9 / 16)};
        float k = Math.min(1f, cap / (float) Math.max(frameW, frameH));
        return new int[]{Math.max(16, Math.round(frameW * k)), Math.max(16, Math.round(frameH * k))};
    }

    /**
     * Paints {@code frames} oldest-first into {@code out}, over the black page.
     * @param frames each {@code w*h} ARGB pixels, oldest first; null entries are skipped
     * @return {@code out}
     */
    public static int[] composite(int[][] frames, int w, int h, int[] out) {
        int n = w * h;
        java.util.Arrays.fill(out, 0, n, 0xff000000);
        if (frames == null) return out;
        for (int[] f : frames) if (f != null && f.length >= n) over(out, f, n, TRAIL);
        return out;
    }

    /** The weight a frame ends up with, for the Details line and the gate: the newest is {@code TRAIL} of the whole. */
    public static float weightOf(int index, int count) {
        if (count <= 0) return 0f;
        float w = TRAIL;
        for (int i = index + 1; i < count; i++) w *= (1f - TRAIL);
        return w;
    }

    /** One pixel pass: {@code acc += (src - acc) * a}, per channel, in integer arithmetic so it is exactly reproducible. */
    static void over(int[] acc, int[] src, int n, float a) {
        int k = Math.round(a * 4096f);
        for (int i = 0; i < n; i++) {
            int s = src[i], d = acc[i];
            int r = (d & 0xff) + (((s & 0xff) - (d & 0xff)) * k >> 12);
            int g = ((d >> 8) & 0xff) + ((((s >> 8) & 0xff) - ((d >> 8) & 0xff)) * k >> 12);
            int b = ((d >> 16) & 0xff) + ((((s >> 16) & 0xff) - ((d >> 16) & 0xff)) * k >> 12);
            acc[i] = 0xff000000 | (b << 16) | (g << 8) | r;
        }
    }

    /**
     * Where the composite's source region sits for a window, in bitmap pixels: {@code {left, top, right, bottom}}.
     * A full window hands back the whole bitmap, untouched.
     */
    public static float[] windowSource(int bw, int bh, float[] win) {
        if (win == null || win.length != 4) return new float[]{0, 0, bw, bh};
        float u0 = clamp01(win[0]), v0 = clamp01(win[1]), u1 = clamp01(win[2]), v1 = clamp01(win[3]);
        if (!(u1 - u0 > 0.02f) || !(v1 - v0 > 0.02f)) return new float[]{0, 0, bw, bh};
        return new float[]{u0 * bw, v0 * bh, u1 * bw, v1 * bh};
    }

    public static String describe(int w, int h, int frames) {
        return frames + " frames · " + w + "×" + h + " px · trail " + Math.round(TRAIL * 100) + " %";
    }

    private static float clamp01(float v) { return !Float.isFinite(v) ? 0f : (v < 0f ? 0f : (v > 1f ? 1f : v)); }
}
