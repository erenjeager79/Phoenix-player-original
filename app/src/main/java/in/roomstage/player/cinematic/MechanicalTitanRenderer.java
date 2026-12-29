// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.cinematic;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

/**
 * 6 — MECHANICAL_TITAN. An armored mechanical iris of rotating segmented panels over a glowing reactor core,
 * with gears, sequential panel illumination and steam vents. Play: the armor opens, gears spin up, the reactor
 * charges and releases steam + an energy pulse. Pause: panels close and locking clamps grip the rim.
 */
public final class MechanicalTitanRenderer implements EffectRenderer {
    private static final int PANELS = 8;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private float cx, cy, r;
    private Shader coreSh, plateSh;
    private float open; // 0 closed → 1 open (rest keeps it closed with a breathing seam)
    private int lastQ = -1;

    @Override public void setSize(float cx, float cy, float r) {
        this.cx = cx; this.cy = cy; this.r = r;
        coreSh = new RadialGradient(0, 0, 1f, new int[]{0xFFFFFFFF, 0xFFFFD34D, 0x00FF6B1E},
            new float[]{0f, 0.42f, 1f}, Shader.TileMode.CLAMP);
        plateSh = new android.graphics.LinearGradient(0, -1f, 0, 1f,
            new int[]{0xFF5A6478, 0xFF2E3446, 0xFF454E63}, new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP);
    }

    @Override public void drawRest(Frame f) {
        float target = 0f;
        open += (target - open) * Math.min(1f, f.dt * 8f);
        drawCore(f, f.playing ? 0.85f : 0.5f);
        drawPanels(f, open, f.playing ? f.t * 3.5f : f.t * 0.8f, f.playing);
        drawGears(f, f.t * (f.playing ? 4.5f : 1.2f));
        p.setAlpha(255);
    }

    @Override public void drawTransition(Frame f) {
        float pr = f.progress;
        if (f.toPlaying) {
            float o = Fx.ease(Fx.ph(pr, 0.15f, 0.65f));
            open = o;
            drawCore(f, 0.5f + 1.1f * o);
            drawPanels(f, o, f.t * 3f + pr * 10f, true);
            drawGears(f, f.t * 4f + pr * 14f);
            // sequential panel illumination while opening
            p.setStyle(Paint.Style.FILL);
            for (int i = 0; i < PANELS; i++) {
                float lit = Fx.ph(pr, 0.2f + i * 0.045f, 0.4f + i * 0.045f);
                if (lit <= 0f || lit >= 1f) continue;
                float a = i * 45f + 22.5f;
                panelPath(f, i, o, 0.92f);
                p.setColor(0xFFFFD34D);
                p.setAlpha(Math.round(140 * (float) Math.sin(Math.PI * lit)));
                f.c.drawPath(pathFor(), p);
            }
            // steam vents
            int q = (int) (pr * 7f);
            if (q != lastQ) {
                lastQ = q;
                for (int i = 0; i < 4; i++) {
                    float a = i * 1.5708f + 0.4f;
                    float x = f.cx + (float) Math.cos(a) * f.r * 0.8f, y = f.cy + (float) Math.sin(a) * f.r * 0.8f;
                    f.pool.spawn(x, y, (float) Math.cos(a) * f.r * 0.4f, (float) Math.sin(a) * f.r * 0.4f - f.r * 0.3f,
                        1.1f, 0xD8E8F0, f.r * 0.05f, 2.5f, -f.r * 0.4f);
                }
            }
            // energy pulse
            float pulse = Fx.ph(pr, 0.7f, 0.97f);
            if (pulse > 0f && pulse < 1f) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(2f, f.r * 0.06f * (1f - pulse)));
                p.setColor(0xFFFFD34D);
                p.setAlpha(Math.round(230 * (1f - pulse)));
                f.c.drawCircle(f.cx, f.cy, f.r * (0.35f + 1.15f * Fx.ease(pulse)), p);
                p.setStyle(Paint.Style.FILL);
            }
        } else {
            float o = 1f - Fx.ease(Fx.ph(pr, 0.12f, 0.7f));
            open = o;
            drawCore(f, 0.5f + 0.6f * o);
            drawPanels(f, o, f.t * 2f, false);
            drawGears(f, f.t * 3f);
            // locking clamps around the closed iris
            float lock = Fx.ph(pr, 0.5f, 0.95f);
            if (lock > 0f) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(2f, f.r * 0.07f));
                p.setStrokeCap(Paint.Cap.BUTT);
                p.setColor(0xFF8A93A8);
                p.setAlpha(Math.round(240 * lock));
                rect.set(f.cx - f.r * 1.02f, f.cy - f.r * 1.02f, f.cx + f.r * 1.02f, f.cy + f.r * 1.02f);
                for (int i = 0; i < 4; i++) f.c.drawArc(rect, i * 90f + 30f, 30f * lock, false, p);
                p.setStyle(Paint.Style.FILL);
            }
        }
        p.setAlpha(255);
    }

    // ------------------------------------------------------------------ layers
    private final android.graphics.Path path = new android.graphics.Path();

    private android.graphics.Path pathFor() { return path; }

    private void drawCore(Frame f, float glowMul) {
        p.setStyle(Paint.Style.FILL);
        p.setShader(coreSh);
        p.setAlpha(Math.round(Math.min(255, 150 * glowMul) * (0.55f + 0.45f * f.intensity)));
        f.c.save();
        f.c.translate(f.cx, f.cy);
        float cr = f.r * (0.30f + 0.06f * (float) Math.sin(f.t * (f.playing ? 5f : 2f)));
        f.c.scale(cr, cr);
        f.c.drawCircle(0, 0, 1f, p);
        f.c.restore();
        p.setShader(null);
    }

    /** One panel wedge: sector [i*45+gap, (i+1)*45-gap] pushed radially outward by `open`. */
    private void panelPath(Frame f, int i, float openAmt, float shrink) {
        float gap = 3.5f;
        float a0 = i * 45f + gap, a1 = (i + 1) * 45f - gap;
        float push = openAmt * f.r * 0.34f;
        float rot = openAmt * 34f * (i % 2 == 0 ? 1 : -1);
        float mid = (a0 + a1) / 2f;
        float mx = (float) Math.cos(Math.toRadians(mid)) * push;
        float my = (float) Math.sin(Math.toRadians(mid)) * push;
        float rad = f.r * 0.97f * shrink;
        path.reset();
        float am0 = (float) Math.toRadians(a0 + rot), am1 = (float) Math.toRadians(a1 + rot);
        float inner = f.r * 0.16f;
        path.moveTo(f.cx + mx + (float) Math.cos(am0) * inner, f.cy + my + (float) Math.sin(am0) * inner);
        path.lineTo(f.cx + mx + (float) Math.cos(am0) * rad, f.cy + my + (float) Math.sin(am0) * rad);
        rect.set(f.cx + mx - rad, f.cy + my - rad, f.cx + mx + rad, f.cy + my + rad);
        path.addArc(rect, (float) Math.toDegrees(am0), (float) Math.toDegrees(am1 - am0));
        path.lineTo(f.cx + mx + (float) Math.cos(am1) * inner, f.cy + my + (float) Math.sin(am1) * inner);
        path.close();
    }

    private void drawPanels(Frame f, float openAmt, float phase, boolean wave) {
        p.setStyle(Paint.Style.FILL);
        for (int i = 0; i < PANELS; i++) {
            panelPath(f, i, openAmt, 1f);
            p.setShader(plateSh);
            int glow = wave ? (int) (60 * (0.5f + 0.5f * Math.sin(phase * 3f - i * 0.8f))) : 0;
            p.setAlpha(255);
            f.c.drawPath(path, p);
            p.setShader(null);
            if (glow > 0) { // seam light leaking through this panel
                p.setColor(0xFFFFD34D);
                p.setAlpha(glow);
                f.c.drawPath(path, p);
            }
            // panel edge
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, f.r * 0.012f));
            p.setColor(0xFF9AA6C0);
            p.setAlpha(150);
            f.c.drawPath(path, p);
            p.setStyle(Paint.Style.FILL);
        }
    }

    private void drawGears(Frame f, float phase) {
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        float[][] gears = {{-0.52f, -0.42f, 0.20f}, {0.5f, 0.45f, 0.16f}};
        for (int g = 0; g < 2; g++) {
            float gx = f.cx + gears[g][0] * f.r, gy = f.cy + gears[g][1] * f.r, gr = gears[g][2] * f.r;
            float dir = g == 0 ? phase : -phase * 1.3f;
            p.setColor(0xFF8A93A8);
            p.setStrokeWidth(Math.max(1.5f, f.r * 0.02f));
            p.setAlpha(210);
            rect.set(gx - gr, gy - gr, gx + gr, gy + gr);
            f.c.drawCircle(gx, gy, gr, p);
            for (int t = 0; t < 8; t++) {
                float a = (float) Math.toRadians(dir * 57.3f + t * 45f);
                f.c.drawLine(gx + (float) Math.cos(a) * gr, gy + (float) Math.sin(a) * gr,
                    gx + (float) Math.cos(a) * gr * 1.35f, gy + (float) Math.sin(a) * gr * 1.35f, p);
            }
            p.setAlpha(120);
            f.c.drawCircle(gx, gy, gr * 0.35f, p);
        }
        p.setAlpha(255);
        p.setStyle(Paint.Style.FILL);
    }
}
