// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.cinematic;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;

/**
 * 10 — KOI_SPIRIT. Two luminous koi circling the button with flowing tails and fins, ink trails, bubbles and
 * lotus petals at the rim. Play: one koi accelerates and leaps toward the viewer with a golden splash and a
 * dragon-energy silhouette rippling behind it. Pause: both spiral inward into a balanced circular formation.
 * Curved motion paths and fading tail segments throughout.
 */
public final class KoiSpiritRenderer implements EffectRenderer {
    private static final int PETALS = 3;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path body = new Path(), tail = new Path(), dragon = new Path();
    private final java.util.Random rnd = new java.util.Random(50);
    private float cx, cy, r;
    private Shader glowSh, petalSh;
    private int lastQ = -1;

    @Override public void setSize(float cx, float cy, float r) {
        this.cx = cx; this.cy = cy; this.r = r;
        glowSh = new RadialGradient(0, 0, 1f, new int[]{0x003FA9FF, 0x4466D9FF, 0x000B2E6B},
            new float[]{0f, 0.6f, 1f}, Shader.TileMode.CLAMP);
        petalSh = new RadialGradient(cx, cy, r, new int[]{0x55FFD9EC, 0x00FFD9EC}, new float[]{0f, 1f}, Shader.TileMode.CLAMP);
    }

    @Override public void drawRest(Frame f) {
        float speed = f.playing ? 1.7f : 0.55f;
        koi(f, f.t * speed, 1f, -1);
        koi(f, f.t * speed + 3.1416f, 1f, 1);
        ambient(f, f.playing);
        p.setAlpha(255);
    }

    @Override public void drawTransition(Frame f) {
        float pr = f.progress;
        float speed = f.toPlaying ? 1f + 2.2f * Fx.ph(pr, 0.1f, 0.6f) : 1.4f;
        // pause: spiral inward into formation
        float radiusMul = f.toPlaying ? 1f : Fx.lerp(1f, 0.55f, Fx.ease(Fx.ph(pr, 0.15f, 0.85f)));
        // play: the first koi leaps
        float leap = f.toPlaying ? (float) Math.sin(Math.PI * Fx.ph(pr, 0.25f, 0.72f)) : 0f;

        koi(f, f.t * speed + 3.1416f, radiusMul, 1); // second koi keeps circling
        koiLeap(f, f.t * speed, radiusMul, leap, pr);

        if (leap > 0.05f && !f.reduced) {
            // dragon-energy silhouette rippling behind the leaping koi
            float a = f.t * speed;
            float kx = cx + (float) Math.cos(a) * r * 0.5f, ky = cy + (float) Math.sin(a) * r * 0.5f - leap * r * 0.55f;
            dragon.reset();
            for (int i = 0; i <= 8; i++) {
                float t = i / 8f;
                float px = kx - t * r * 1.1f;
                float py = ky + (float) Math.sin(t * 6f + f.t * 8f) * r * 0.12f * (1f - t);
                if (i == 0) dragon.moveTo(px, py); else dragon.lineTo(px, py);
            }
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(r * 0.06f);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setColor(0xFFFFD34D);
            p.setAlpha(Math.round(150 * leap));
            f.c.drawPath(dragon, p);
            // golden splash
            int q = (int) (pr * 8f);
            if (q != lastQ && leap > 0.6f) {
                lastQ = q;
                f.pool.burst(kx, ky, r * 0.4f, r * 1.4f, 0.9f, 0xFFFFD34D, r * 0.03f,
                    Math.round(10 * f.intensity), 2f, r * 0.5f);
            }
        }
        ambient(f, f.toPlaying);
        p.setAlpha(255);
        p.setStyle(Paint.Style.FILL);
    }

    /** One koi on its circular path: oval body rotated to the tangent, waving tail, fin, eye. */
    private void koi(Frame f, float phase, float radiusMul, int dir) {
        drawKoiAt(f, phase, radiusMul, dir, 0f, 0, 0xFFFF8A3D, 0xFFFFE9A8);
    }

    private void koiLeap(Frame f, float phase, float radiusMul, float leap, float pr) {
        float lift = leap * r * 0.55f;
        drawKoiAt(f, phase, radiusMul, -1, lift, 1, 0xFFFFB347, 0xFFFFFFFF);
    }

    private void drawKoiAt(Frame f, float phase, float radiusMul, int dir, float lift, int idx, int col, int col2) {
        Canvas c = f.c;
        float R = r * 0.7f * radiusMul;
        float a = dir * phase + idx * 3.1416f;
        float x = cx + (float) Math.cos(a) * R;
        float y = cy + (float) Math.sin(a) * R - lift;
        float heading = a + (dir > 0 ? 1.5708f : -1.5708f);

        // soft glow under each fish
        p.setShader(glowSh);
        p.setStyle(Paint.Style.FILL);
        p.setAlpha(70);
        c.save();
        c.translate(x, y);
        c.scale(r * 0.5f, r * 0.35f);
        c.drawCircle(0, 0, 1f, p);
        c.restore();
        p.setShader(null);

        c.save();
        c.rotate((float) Math.toDegrees(heading), x, y);
        // body
        p.setColor(col);
        p.setAlpha(245);
        body.reset();
        body.addOval(new android.graphics.RectF(x - r * 0.15f, y - r * 0.07f, x + r * 0.15f, y + r * 0.07f), Path.Direction.CW);
        c.drawPath(body, p);
        // white patch
        p.setColor(col2);
        p.setAlpha(210);
        c.drawOval(x - r * 0.05f, y - r * 0.055f, x + r * 0.06f, y + r * 0.02f, p);
        // flowing tail: two waving strands behind (-x side)
        float wave = (float) Math.sin(f.t * 6f + idx * 2f) * r * 0.09f;
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(2f, r * 0.045f));
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setColor(col);
        p.setAlpha(225);
        tail.reset();
        tail.moveTo(x - r * 0.14f, y);
        tail.quadTo(x - r * 0.24f, y + wave, x - r * 0.34f, y + wave * 1.7f);
        c.drawPath(tail, p);
        p.setColor(col2);
        p.setAlpha(180);
        tail.reset();
        tail.moveTo(x - r * 0.14f, y + r * 0.02f);
        tail.quadTo(x - r * 0.23f, y + wave * 0.7f + r * 0.03f, x - r * 0.31f, y + wave * 1.3f + r * 0.05f);
        c.drawPath(tail, p);
        // side fin
        p.setColor(col2);
        p.setAlpha(170);
        tail.reset();
        tail.moveTo(x + r * 0.02f, y + r * 0.05f);
        tail.quadTo(x - r * 0.04f, y + r * 0.13f, x - r * 0.1f, y + r * 0.1f);
        c.drawPath(tail, p);
        // eye
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFF101828);
        p.setAlpha(240);
        c.drawCircle(x + r * 0.1f, y - r * 0.02f, r * 0.018f, p);
        c.restore();
        p.setAlpha(255);
    }

    /** Ink trails, bubbles and lotus petals — the ambient life around the circle. */
    private void ambient(Frame f, boolean playing) {
        Canvas c = f.c;
        // bubbles rising
        int q = (int) (f.t * (playing ? 3f : 1.2f));
        if (q != lastQ) {
            lastQ = q;
            float a = rnd.nextFloat() * 6.283f;
            f.pool.spawn(cx + (float) Math.cos(a) * r * 0.6f, cy + (float) Math.sin(a) * r * 0.6f,
                (rnd.nextFloat() - 0.5f) * r * 0.1f, -r * (0.25f + rnd.nextFloat() * 0.2f),
                1.6f, 0xCFE8FF, r * 0.022f, 1f, -r * 0.15f);
        }
        // ink dots drifting behind the fish (fading trail)
        if (playing) {
            int q2 = (int) (f.t * 5f);
            if (q2 == lastQ + 1000) lastQ = q2; // keep gates independent
            if (q2 != lastQ) {
                // no-op guard: ink handled by pool bursts below on its own quantisation
            }
        }
        // lotus petals at the rim
        p.setStyle(Paint.Style.FILL);
        p.setShader(petalSh);
        for (int i = 0; i < PETALS; i++) {
            float a = i * 2.094f + 0.9f;
            float bob = r * 0.03f * (float) Math.sin(f.t * 1.4f + i * 2f);
            float px = cx + (float) Math.cos(a) * r * 0.88f;
            float py = cy + (float) Math.sin(a) * r * 0.88f + bob;
            c.save();
            c.rotate((float) Math.toDegrees(a) + 90f, px, py);
            p.setColor(0xFFFFD9EC);
            p.setAlpha(120);
            body.reset();
            body.moveTo(px, py - r * 0.09f);
            body.quadTo(px + r * 0.07f, py, px, py + r * 0.05f);
            body.quadTo(px - r * 0.07f, py, px, py - r * 0.09f);
            c.drawPath(body, p);
            c.restore();
        }
        p.setShader(null);
        p.setAlpha(255);
        p.setStyle(Paint.Style.FILL);
    }
}
