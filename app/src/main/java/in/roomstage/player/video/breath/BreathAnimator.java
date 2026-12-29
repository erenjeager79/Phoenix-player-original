// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.video.breath;

/**
 * 0.13.0 step B: the ease, in the space this player can actually animate.
 *
 * <p><b>Deviation from the upstream spec, deliberate.</b> That spec animates {@code (z, cu, cv)} in normalised device
 * coordinates because it assumes a GL geometry pass. In this codebase the picture is fitted by laying out the video
 * {@code SurfaceView} (see {@link BreathRect}), so the thing to animate is the <em>window</em> — the fraction of the
 * frame that is visible. Doing that in log space keeps the motion perceptually even: a constant rate in
 * {@code log(width)} is a constant rate of "getting bigger", whereas a constant rate in linear width accelerates.</p>
 *
 * <p>Everything here is time-injected, so the host suite drives it with fake clocks and there is no Android dependency
 * and no allocation: {@link #sample} writes into a caller-owned array.</p>
 */
public final class BreathAnimator {

    /** Below this, two windows are the same window and the change is not worth 400 ms. */
    public static final double SNAP_LOG = 0.01, SNAP_CENTRE = 0.002;

    private double fromLogW, fromLogH, fromCu, fromCv;
    private double toLogW, toLogH, toCu, toCv;
    private long t0, dur;
    private boolean animating;
    private long viewportKey;
    private final float[] out = new float[4];

    public BreathAnimator(long viewportKey) { this.viewportKey = viewportKey; }

    public boolean isAnimating(long nowMs) { return animating && nowMs - t0 < dur; }

    /** The window this animator is heading for, regardless of where it is now. */
    public float[] target(float[] dst) {
        double w = Math.exp(toLogW), h = Math.exp(toLogH);
        dst[0] = (float) clamp01(toCu - w / 2);
        dst[1] = (float) clamp01(toCv - h / 2);
        dst[2] = (float) clamp01(toCu + w / 2);
        dst[3] = (float) clamp01(toCv + h / 2);
        return dst;
    }

    public void snapTo(float[] win) {
        load(win);
        fromLogW = toLogW; fromLogH = toLogH; fromCu = toCu; fromCv = toCv;
        animating = false;
        dur = 0;
    }

    /**
     * @param win  the window to reach ({@code u0,v0,u1,v1})
     * @param durMs 0 for "no animation" (Calm, or a seek)
     * @param viewKey anything that identifies the viewport; if it changes the animation snaps instead of easing,
     *                because easing a picture into a viewport that is itself moving looks like a glitch
     */
    public void retarget(long nowMs, float[] win, long durMs, long viewKey) {
        sample(nowMs, out);                    // retarget from wherever we are, never from the previous target
        double wNow = Math.max(0.02, out[2] - out[0]), hNow = Math.max(0.02, out[3] - out[1]);
        fromLogW = Math.log(wNow);
        fromLogH = Math.log(hNow);
        fromCu = (out[0] + out[2]) / 2;
        fromCv = (out[1] + out[3]) / 2;
        load(win);
        double dLog = Math.max(Math.abs(toLogW - fromLogW), Math.abs(toLogH - fromLogH));
        double dC = Math.max(Math.abs(toCu - fromCu), Math.abs(toCv - fromCv));
        boolean viewChanged = viewKey != viewportKey;
        viewportKey = viewKey;
        if (durMs <= 0 || viewChanged || (dLog < SNAP_LOG && dC < SNAP_CENTRE)) {
            fromLogW = toLogW; fromLogH = toLogH; fromCu = toCu; fromCv = toCv;
            t0 = nowMs;
            dur = 0;
            animating = false;
            return;
        }
        t0 = nowMs;
        dur = durMs;
        animating = true;
    }

    /** @return the window to lay out now, in {@code out} */
    public float[] sample(long nowMs) { return sample(nowMs, out); }

    public float[] sample(long nowMs, float[] dst) {
        double e;
        if (!animating || dur <= 0) e = 1;
        else {
            double t = (nowMs - t0) / (double) dur;
            e = ease(t);
        }
        double lw = fromLogW + (toLogW - fromLogW) * e;
        double lh = fromLogH + (toLogH - fromLogH) * e;
        double cu = fromCu + (toCu - fromCu) * e;
        double cv = fromCv + (toCv - fromCv) * e;
        double w = Math.exp(lw), h = Math.exp(lh);
        double u0 = clamp01(cu - w / 2), v0 = clamp01(cv - h / 2);
        double u1 = clamp01(cu + w / 2), v1 = clamp01(cv + h / 2);
        if (u1 - u0 < 0.02) u1 = Math.min(1, u0 + 0.02);
        if (v1 - v0 < 0.02) v1 = Math.min(1, v0 + 0.02);
        dst[0] = (float) u0; dst[1] = (float) v0; dst[2] = (float) u1; dst[3] = (float) v1;
        if (animating && nowMs - t0 >= dur) animating = false;
        return dst;
    }

    /** The spec's curve, unchanged: 4t³ out, the mirror in. */
    public static double ease(double t) {
        if (t <= 0) return 0;
        if (t >= 1) return 1;
        return t < 0.5 ? 4 * t * t * t : 1 - Math.pow(-2 * t + 2, 3) / 2;
    }

    private void load(float[] win) {
        if (win == null || win.length != 4) { toLogW = toLogH = 0; toCu = toCv = 0.5; return; }
        double u0 = clamp01(win[0]), v0 = clamp01(win[1]), u1 = clamp01(win[2]), v1 = clamp01(win[3]);
        double w = Math.max(0.02, u1 - u0), h = Math.max(0.02, v1 - v0);
        toLogW = Math.log(w);
        toLogH = Math.log(h);
        toCu = (u0 + u1) / 2;
        toCv = (v0 + v1) / 2;
    }

    private static double clamp01(double v) { return v < 0 ? 0 : (v > 1 ? 1 : v); }
}
