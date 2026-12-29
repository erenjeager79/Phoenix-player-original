// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.cinematic;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;

/**
 * Wing flap by hinge mesh-warp: each wing <em>pivots</em> about a hinge at the body instead of sliding
 * up and down. A vertex is rotated around the hinge by {@code flap * ampDeg}, and the rotation is faded in
 * with a smooth ramp from the wing root outward, so the central body band stays perfectly rigid while the
 * tips travel an arc — the wing also shortens horizontally as it rises, which is what sells the beat as a
 * 3D swing rather than a rubber stretch. Works on one keyed still per subject (phoenix logo, eagle,
 * butterfly, angel wings).
 *
 * <p>flap = -1..1 (0 = wings level, +1 = raised), ampDeg = peak wing angle in degrees, so travel is
 * bounded by the geometry and can never invert the art. One deformation grid is cached per bitmap — the
 * button is single-threaded, so there is no per-frame allocation.
 */
public final class WingFlap {
    private static final int MW = 16, MH = 8;
    private static Bitmap srcBmp;
    private static float[] base;   // rest vertices in bitmap space
    private static float[] verts;  // deformed vertices handed to drawBitmapMesh

    private WingFlap() { }

    /**
     * Draw {@code b} centred at (cx, cy), scaled bitmap-px → canvas-px, hinged by {@code flap * ampRad}.
     * {@code alpha01} 0..1, {@code rotDeg} rotation around the centre. Null bitmap = no-op.
     */
    public static void draw(Canvas c, Bitmap b, Paint p, float cx, float cy, float scale,
                            float flap, float ampDeg, float alpha01, float rotDeg) {
        if (b == null || alpha01 <= 0.01f) return;
        ensure(b);
        float bw = b.getWidth(), bh = b.getHeight();
        float hinge = bw * 0.12f;                          // wing root: inside this the body stays rigid
        float midY = bh * 0.5f;
        float theta = (float) Math.toRadians(flap * ampDeg);   // peak wing angle, clamped by art
        for (int j = 0; j <= MH; j++) {
            for (int i = 0; i <= MW; i++) {
                int vi = (j * (MW + 1) + i) * 2;
                float x = base[vi], y = base[vi + 1];
                float a = Math.abs(x / bw - 0.5f) * 2f;    // 0 at the body, 1 at the outer edge
                float ramp = (a - 0.12f) / 0.88f;          // rigid body band, then smooth fade-in
                ramp = ramp < 0f ? 0f : (ramp > 1f ? 1f : ramp);
                ramp = ramp * ramp * (3f - 2f * ramp);
                float t = ramp * a;                        // travel profile: hinge calm, tips move
                float hx = (x < bw * 0.5f ? -hinge : hinge) + bw * 0.5f;
                float dx = x - hx, dy = y - midY;
                float sgn = dx >= 0f ? 1f : -1f;
                float th = -sgn * theta;                   // mirror so both wings lift together
                float cth = (float) Math.cos(th), sth = (float) Math.sin(th);
                float rx = hx + dx * cth - dy * sth;       // swing on the arc (and shorten sideways)
                float ry = midY + dx * sth + dy * cth;
                verts[vi] = x + (rx - x) * t;
                verts[vi + 1] = y + (ry - y) * t;
            }
        }
        p.setFilterBitmap(true);
        p.setStyle(Paint.Style.FILL);
        p.setAlpha(Math.round(255 * (alpha01 > 1f ? 1f : alpha01)));
        c.save();
        c.translate(cx, cy);
        if (rotDeg != 0f) c.rotate(rotDeg);
        c.scale(scale, scale);
        c.translate(-bw / 2f, -bh / 2f);
        c.drawBitmapMesh(b, MW, MH, verts, /*vertOffset*/ 0, /*colors*/ null, /*colorOffset*/ 0, p);
        c.restore();
        p.setAlpha(255);
    }

    private static void ensure(Bitmap b) {
        if (b == srcBmp && base != null) return;
        int bw = b.getWidth(), bh = b.getHeight();
        base = new float[(MW + 1) * (MH + 1) * 2];
        verts = new float[base.length];
        int n = 0;
        for (int j = 0; j <= MH; j++) {
            for (int i = 0; i <= MW; i++) {
                base[n++] = bw * i / (float) MW;
                base[n++] = bh * j / (float) MH;
            }
        }
        srcBmp = b;
    }
}
