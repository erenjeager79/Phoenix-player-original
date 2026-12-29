// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.cinematic;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;

import java.util.Random;

/** Small shared maths / drawing helpers for the effect renderers (no allocation beyond the given Path). */
public final class Fx {
    private Fx() { }

    /** Phase helper: progress p mapped through [a,b] → 0..1, clamped. */
    public static float ph(float p, float a, float b) {
        if (b <= a) return p >= b ? 1f : 0f;
        float v = (p - a) / (b - a);
        return v < 0f ? 0f : v > 1f ? 1f : v;
    }

    /** Smoothstep — the "settle" curve used across effects. */
    public static float ease(float v) { return v * v * (3f - 2f * v); }

    public static float lerp(float a, float b, float f) { return a + (b - a) * f; }

    public static int withAlpha(int rgb, int a) {
        return ((a < 0 ? 0 : a > 255 ? 255 : a) << 24) | (rgb & 0xFFFFFF);
    }

    public static int mix(int a, int b, float f) {
        int ar = (a >> 16) & 255, ag = (a >> 8) & 255, ab = a & 255;
        int br = (b >> 16) & 255, bg = (b >> 8) & 255, bb = b & 255;
        return 0xFF000000 | (Math.round(ar + (br - ar) * f) << 16)
            | (Math.round(ag + (bg - ag) * f) << 8) | Math.round(ab + (bb - ab) * f);
    }

    /**
     * Jagged lightning bolt: seeded segment displacement perpendicular to the line, zero at both ends.
     * Deterministic for a given Random + coordinates — no flicker between identical frames.
     */
    public static void bolt(Random rnd, Path path, float x0, float y0, float x1, float y1, float jag, int segs) {
        path.reset();
        path.moveTo(x0, y0);
        float dx = x1 - x0, dy = y1 - y0;
        float len = (float) Math.sqrt(dx * dx + dy * dy);
        float nx = len > 0.001f ? -dy / len : 0f, ny = len > 0.001f ? dx / len : 0f;
        for (int i = 1; i < segs; i++) {
            float t = (float) i / segs;
            float off = (rnd.nextFloat() * 2f - 1f) * jag * (float) Math.sin(Math.PI * t);
            path.lineTo(x0 + dx * t + nx * off, y0 + dy * t + ny * off);
        }
        path.lineTo(x1, y1);
    }

    /** Dashed circle: `dashes` arcs of ~55% duty around the rect. */
    public static void dashCircle(Canvas c, RectF rect, float startDeg, float sweepDeg, int dashes, Paint p) {
        float step = sweepDeg / dashes;
        for (int i = 0; i < dashes; i++) c.drawArc(rect, startDeg + i * step, step * 0.55f, false, p);
    }

    /** Short radial tick (rune glyph stand-in) at angle `a` between radii r0..r1. */
    public static void tick(Canvas c, float cx, float cy, float a, float r0, float r1, Paint p) {
        float ca = (float) Math.cos(a), sa = (float) Math.sin(a);
        c.drawLine(cx + ca * r0, cy + sa * r0, cx + ca * r1, cy + sa * r1, p);
    }
}
