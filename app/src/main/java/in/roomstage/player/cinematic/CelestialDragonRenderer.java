// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.cinematic;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;

/**
 * 2 — CELESTIAL_DRAGON. A luminous serpentine dragon coiling around the button: tapered body segments, glowing
 * head with horns and eye, scales implied by the segment ramp, a fading tail. Play = it circles faster and
 * breathes blue-violet fire (sparks + smoke ribbons) with an energy burst; Pause = it draws in and coils
 * protectively around the symbol. Gradient segment colours + fading tail = motion trails.
 */
public final class CelestialDragonRenderer implements EffectRenderer {
    private static final int SEGS = 26;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final java.util.Random rnd = new java.util.Random(42);
    private float cx, cy, r;
    private Shader glowSh;
    private int lastBreathQ = -1, lastBurstQ = -1;

    @Override public void setSize(float cx, float cy, float r) {
        this.cx = cx; this.cy = cy; this.r = r;
        glowSh = new RadialGradient(0, 0, 1f, new int[]{0x005AB8FF, 0x663FA9FF, 0x001B0B4A},
            new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
    }

    private float coilRadius(Frame f) {
        // pause: draw inward into a protective coil; play: full sweep with a slight breathing bulge
        float base = f.toPlaying || !f.animating ? 0.92f : 0.92f - 0.16f * Fx.ease(Fx.ph(f.progress, 0.15f, 0.8f));
        if (f.animating && f.toPlaying) base -= 0.06f * (float) Math.sin(Math.PI * Fx.ph(f.progress, 0.1f, 0.9f));
        return r * base;
    }

    @Override public void drawRest(Frame f) {
        boolean live = f.playing;
        float speed = live ? 1.6f : 0.55f;
        drawCoil(f, f.t * speed, live ? 1f : 0.75f, live);
        if (live) maybeBreathe(f, f.t, 0.55f);
    }

    @Override public void drawTransition(Frame f) {
        float ramp = Fx.ph(f.progress, 0.08f, 0.6f);
        float speed = f.toPlaying ? 1f + 2.6f * ramp : 1.6f - 1.1f * Fx.ease(f.progress);
        float glow = f.toPlaying ? 0.8f + 0.6f * ramp : 1.2f - 0.5f * f.progress;
        drawCoil(f, f.t * speed + f.progress * 6f, glow, f.toPlaying);
        if (f.toPlaying) {
            maybeBreathe(f, f.t + f.progress * 4f, 0.25f);
            float burst = Fx.ph(f.progress, 0.55f, 0.9f);
            if (burst > 0f && burst < 1f) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(2f, r * 0.05f * (1f - burst)));
                p.setColor(0xFF8E7CFF);
                p.setAlpha(Math.round(220 * (1f - burst)));
                f.c.drawCircle(cx, cy, r * (0.5f + 1.1f * Fx.ease(burst)), p);
                p.setStyle(Paint.Style.FILL);
            }
        } else {
            // protective close: sparks pulled toward the coil
            int q = (int) (f.progress * 6f);
            if (q != lastBurstQ) {
                lastBurstQ = q;
                f.pool.burst(cx, cy, r * 1.2f, r * 1.5f, 0.7f, 0xFF9BD8FF, r * 0.025f,
                    Math.round(6 * f.intensity), 3f, 0f);
            }
        }
        p.setAlpha(255);
    }

    /** The coil: SEGS tapering circles along a wobbling circle, head + horns + eye at the front. */
    private void drawCoil(Frame f, float phase, float glowMul, boolean live) {
        Canvas c = f.c;
        float R = coilRadius(f);
        // glow behind the body
        p.setShader(glowSh);
        p.setStyle(Paint.Style.FILL);
        p.setAlpha(Math.round(70 * glowMul * (0.5f + 0.5f * f.intensity)));
        c.save();
        c.translate(cx, cy);
        c.scale(R * 1.15f, R * 1.15f);
        c.drawCircle(0, 0, 1f, p);
        c.restore();
        p.setShader(null);

        float segA = 0.155f;
        float headX = 0, headY = 0, headA = 0;
        for (int i = SEGS - 1; i >= 0; i--) {
            float a = phase + i * segA;
            float wob = 1f + 0.07f * (float) Math.sin(i * 0.65f + f.t * 2f);
            float rr = R * wob;
            float x = cx + (float) Math.cos(a) * rr, y = cy + (float) Math.sin(a) * rr;
            float k = i / (float) (SEGS - 1); // 0 head → 1 tail
            float size = r * (0.135f - 0.085f * k * k);
            int col = Fx.mix(0xFF9BD8FF, 0xFF2A1B6B, k); // bright head → deep violet tail
            p.setColor(col);
            p.setAlpha(Math.round((255 - 120 * k) * (0.55f + 0.45f * glowMul)));
            c.drawCircle(x, y, size, p);
            if (i == 0) { headX = x; headY = y; headA = a; }
        }
        // head detail: snout, two horns, eye
        p.setColor(0xFFE4F7FF);
        p.setAlpha(240);
        c.drawCircle(headX + (float) Math.cos(headA) * r * 0.07f, headY + (float) Math.sin(headA) * r * 0.07f, r * 0.085f, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1.5f, r * 0.028f));
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setColor(0xFFC9B8FF);
        p.setAlpha(230);
        float hx = (float) Math.cos(headA), hy = (float) Math.sin(headA);
        float nx = -hy, ny = hx;
        p.setStyle(Paint.Style.STROKE);
        c.drawLine(headX - hx * r * 0.02f + nx * r * 0.05f, headY - hy * r * 0.02f + ny * r * 0.05f,
            headX - hx * r * 0.14f + nx * r * 0.12f, headY - hy * r * 0.14f + ny * r * 0.12f, p);
        c.drawLine(headX - hx * r * 0.02f - nx * r * 0.05f, headY - hy * r * 0.02f - ny * r * 0.05f,
            headX - hx * r * 0.14f - nx * r * 0.12f, headY - hy * r * 0.14f - ny * r * 0.12f, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFFFFFFF);
        p.setAlpha(255);
        c.drawCircle(headX + hx * r * 0.035f + nx * r * 0.03f, headY + hy * r * 0.035f + ny * r * 0.03f, r * 0.022f, p);
        p.setAlpha(255);
    }

    /** Blue-violet fire breath + smoke ribbons from the mouth, rate-limited by quantised time (deterministic). */
    private void maybeBreathe(Frame f, float t, float rate) {
        int q = (int) (t * rate * 2f);
        if (q == lastBreathQ) return;
        lastBreathQ = q;
        float a = f.t * 1.6f;
        float hx = cx + (float) Math.cos(a) * r * 0.95f, hy = cy + (float) Math.sin(a) * r * 0.95f;
        f.pool.burst(hx, hy, r * 0.3f, r * 0.9f, 0.8f, 0xFF8E7CFF, r * 0.03f,
            Math.round(5 * f.intensity), 2.2f, -r * 0.3f);
        f.pool.burst(hx, hy, r * 0.15f, r * 0.4f, 1.4f, 0x8A7A9A, r * 0.045f,
            Math.round(3 * f.intensity), 1.5f, -r * 0.5f);
    }
}
