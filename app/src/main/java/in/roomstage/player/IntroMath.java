// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

/**
 * 0.4.34: the intro's pure maths, kept out of {@link IntroView} so the host tests can run it.
 *
 * <p>The wing warp: a vertex's vertical offset is the product of three terms — how far out along the wing it is
 * ({@code |nx|^1.7}), how far above the shoulder line it sits, and one slow sine. Multiplying the first two is what
 * makes the tips travel far while the body barely moves: at {@code nx = 0} the whole first term is zero, so the body
 * is rigid apart from the bob, and the wing bends instead of the picture shearing as a rectangle.
 */
public final class IntroMath {

    /** Shoulder line, as a fraction of the bird's height. Above it, a vertex belongs to the wing. */
    public static final float SHOULDER = 0.52f;
    /** How sharply travel grows towards the tips. 1.0 = linear (rubbery), 1.7 = the wing folds instead. */
    public static final float TIP_POWER = 1.7f;

    private IntroMath() { }

    /** 0 → 1 ramp with smooth ends; the intro's only easing. */
    public static float smooth(long a, long b, long t) {
        if (t <= a) return 0f;
        if (t >= b) return 1f;
        float x = (t - a) / (float) (b - a);
        return x * x * (3 - 2 * x);
    }

    /** 0→1 smooth ramp, clamped, for values already normalised. */
    static float ramp01(float x) {
        if (x <= 0f) return 0f;
        if (x >= 1f) return 1f;
        return x * x * (3 - 2 * x);
    }

    /** Travel factor for a normalised column: 0 at the body, 1 at the wing tip. */
    public static float tipWeight(float nx) {
        return (float) Math.pow(Math.abs(nx), TIP_POWER);
    }

    /**
     * Fills {@code verts} with the warped mesh. {@code phase} is in cycles (0..1 is one wingbeat).
     *
     * @param verts   (mw+1)*(mh+1)*2 floats, x then y per vertex, row-major from the top
     * @param pw      per-column {@link #tipWeight}, length mw+1
     * @param amp     peak vertical travel of the tip, in px
     * @param squeeze sideways pull of the wing as it lifts, in px at the tip
     * @param bob     whole-body vertical offset, in px
     */
    public static void mesh(float[] verts, int mw, int mh, float[] pw, float left, float top, float bw, float bh,
                            float amp, float squeeze, float bob, float phase) {
        double turn = 2 * Math.PI * phase;
        float s = (float) Math.sin(turn);
        float cs = (float) Math.cos(turn);
        int k = 0;
        for (int j = 0; j <= mh; j++) {
            float v = j / (float) mh;
            float above = (SHOULDER - v) / SHOULDER;
            if (above < 0f) above = 0f;
            float flap = -amp * above * s;          // this row's flap, before the column weight
            float rowSqueeze = squeeze * above * cs;
            for (int i = 0; i <= mw; i++) {
                float u = i / (float) mw;
                float nx = (u - 0.5f) * 2f;
                verts[k++] = left + u * bw + nx * rowSqueeze;
                verts[k++] = top + v * bh + bob + flap * pw[i];
            }
        }
    }

    /** Whole-body bob: twice the wing rate, so the bird breathes under its own wingbeat. */
    public static float bob(float bh, float phase) {
        return (float) Math.sin(4 * Math.PI * phase) * bh * 0.006f;
    }

    /**
     * 0.4.36: the flap clock. Returns the phase in <em>cycles</em>, clamped at {@code cycles} — so the intro performs
     * exactly the number of wingbeats it says it does, and then holds the wings level instead of looping.
     */
    public static float flapPhase(long t, long start, long length, int cycles) {
        if (t <= start) return 0f;
        if (length <= 0) return cycles;
        float p = (t - start) / (float) length * cycles;
        return Math.min(cycles, p);
    }

    /**
     * Eases the wings in and out of the beat: 0 at the very start and at the very end, 1 in the middle. Without it the
     * first cycle starts with a visible snap, because the tips are already moving at full amplitude on frame one.
     */
    public static float flapEnvelope(float phase, int cycles) {
        float in = ramp01(phase / 0.3f);                                  // over the first 0.3 of a cycle
        float out = 1f - ramp01((phase - (cycles - 0.3f)) / 0.3f);        // and the last 0.3
        return Math.max(0f, Math.min(in, out));
    }

    /** One line of Cinzel at {@code size} must fit in {@code target} px; returns the size to use. */
    public static float fitSize(float measured, float size, float target) {
        return measured <= 0f ? size : size * Math.min(1f, target / measured);
    }
}
