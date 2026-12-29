// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.cinematic;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

/**
 * 18 — LIGHTNING_STORM. Pure canvas (violet cousin of Storm God, striking downward from above). Rest: a
 * charged cloud band with a flickering violet core; while playing the core crackles. Play: two bolts
 * slam down in sequence with a white flash, an electric burst and a shockwave ring. Pause: the bolts
 * fade out, the cloud band settles and the core calms.
 */
public final class LightningStormRenderer implements EffectRenderer {
    private static final int BOLTS = 2;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path[] bolts = new Path[BOLTS];
    private final RectF rect = new RectF();
    private float cx, cy, r;
    private Shader coreSh;
    private int lastQ = -1, lastT = -1;

    public LightningStormRenderer() {
        for (int i = 0; i < BOLTS; i++) bolts[i] = new Path();
    }

    @Override public void setSize(float cx, float cy, float r) {
        this.cx = cx; this.cy = cy; this.r = r;
        lastQ = -1; lastT = -1;
        coreSh = new RadialGradient(0, 0, 1f, new int[]{0xFFFFFFFF, 0xFFD9B3FF, 0x007C3AED},
            new float[]{0f, 0.4f, 1f}, Shader.TileMode.CLAMP);
        java.util.Random rnd = new java.util.Random(181);
        for (int i = 0; i < BOLTS; i++) {                          // from above the button to its heart
            float x0 = cx + (i == 0 ? -r * 0.45f : r * 0.5f);
            Fx.bolt(rnd, bolts[i], x0, cy - r * 1.45f,
                cx + (i == 0 ? r * 0.15f : -r * 0.1f), cy - r * 0.05f, r * 0.16f, 10);
        }
    }

    @Override public void drawRest(Frame f) {
        cloudBand(f, f.playing ? 1f : 0.7f, f.t * (f.playing ? 2.4f : 0.8f));
        core(f, f.playing ? 1.2f : 0.75f, f);
        if (f.playing) {
            int q = (int) (f.t * 4f);
            if (q != lastQ) {
                lastQ = q;
                f.pool.burst(cx, cy - r * 0.4f, r * 0.1f, r * 0.5f, 0.5f, 0xFFE9D5FF, r * 0.018f,
                    Math.round(3 * f.intensity), 3f, 0f);
            }
        }
        p.setAlpha(255);
    }

    private void cloudBand(Frame f, float glowMul, float phase) {
        Canvas c = f.c;
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        for (int i = 0; i < 3; i++) {
            float rr = r * (1.05f + i * 0.12f);
            rect.set(cx - rr, cy - rr * 1.35f, cx + rr, cy + rr * 0.55f);
            p.setColor(i % 2 == 0 ? 0xFF4C3A78 : 0xFF5B4A96);
            p.setAlpha(Math.round((90 - i * 10) * glowMul));
            p.setStrokeWidth(r * (0.16f + 0.03f * i));
            c.drawArc(rect, 200f + phase * (i % 2 == 0 ? 12f : -9f) + i * 24f, 140f, false, p);
        }
        p.setStyle(Paint.Style.FILL);
        p.setAlpha(255);
    }

    private void core(Frame f, float glowMul, Frame frame) {
        Canvas c = f.c;
        p.setStyle(Paint.Style.FILL);
        p.setShader(coreSh);
        float flick = 0.8f + 0.2f * (float) Math.sin(frame.t * 15f) * (float) Math.sin(frame.t * 8.1f);
        p.setAlpha(Math.round(Math.min(255, 150 * glowMul) * flick * (0.55f + 0.45f * frame.intensity)));
        c.save();
        c.translate(f.cx, f.cy - r * 0.1f);
        float cr = f.r * 0.4f;
        c.scale(cr, cr);
        c.drawCircle(0, 0, 1f, p);
        c.restore();
        p.setShader(null);
        p.setAlpha(255);
    }

    @Override public void drawTransition(Frame f) {
        float pr = f.progress;
        Canvas c = f.c;
        cloudBand(f, 1f, f.t * 3f + pr * 40f);
        core(f, 1f + 0.9f * (float) Math.sin(Math.PI * Fx.ph(pr, 0.1f, 0.75f)), f);
        if (f.toPlaying) {
            for (int i = 0; i < BOLTS; i++) {                      // sequential strikes
                float env = Fx.ph(pr, 0.12f + i * 0.16f, 0.3f + i * 0.16f);
                float out = Fx.ph(pr, 0.55f + i * 0.16f, 0.8f + i * 0.16f);
                float a = (float) Math.sin(Math.PI * env) * (1f - out);
                if (a <= 0.02f) continue;
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(2f, r * 0.05f));
                p.setStrokeCap(Paint.Cap.ROUND);
                p.setColor(0xFFF3E8FF);
                p.setAlpha(Math.round(250 * a * (0.5f + 0.5f * f.intensity)));
                c.drawPath(bolts[i], p);
                p.setStrokeWidth(Math.max(3f, r * 0.12f));          // glow copy
                p.setColor(0xFFA855F7);
                p.setAlpha(Math.round(95 * a));
                c.drawPath(bolts[i], p);
            }
            int q = (int) (pr * 6f);                               // electric burst
            if (q != lastT) {
                lastT = q;
                f.pool.burst(cx, cy - r * 0.1f, r * 0.3f, r * 1.5f, 0.7f, 0xFFE9D5FF, r * 0.024f,
                    Math.round(10 * f.intensity), 2.2f, 0f);
            }
            float ring = Fx.ph(pr, 0.5f, 0.92f);                   // shockwave
            if (ring > 0f && ring < 1f) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(2f, r * 0.08f * (1f - ring)));
                p.setColor(0xFFD9B3FF);
                p.setAlpha(Math.round(225 * (1f - ring)));
                c.drawCircle(cx, cy, r * (0.4f + 1.15f * Fx.ease(ring)), p);
            }
            float flash = Fx.ph(pr, 0.24f, 0.36f);                 // white flash (skipped when reduced)
            if (flash > 0f && flash < 1f && !f.reduced) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(0xFFFFFFFF);
                p.setAlpha(Math.round(140 * (float) Math.sin(Math.PI * flash) * (0.4f + 0.6f * f.intensity)));
                c.drawCircle(cx, cy, r * 1.1f, p);
            }
        } else {
            float fade = 1f - Fx.ph(pr, 0f, 0.6f);                 // bolts fade, storm calms
            if (fade > 0.02f) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(2f, r * 0.05f));
                p.setStrokeCap(Paint.Cap.ROUND);
                for (int i = 0; i < BOLTS; i++) {
                    p.setColor(0xFFF3E8FF);
                    p.setAlpha(Math.round(235 * fade));
                    c.drawPath(bolts[i], p);
                }
            }
            float calm = Fx.ph(pr, 0.3f, 0.9f);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF120B22);
            p.setAlpha(Math.round(120 * calm));
            c.drawCircle(cx, cy, r * 1.35f, p);
        }
        p.setAlpha(255);
        p.setStyle(Paint.Style.FILL);
        p.setStrokeCap(Paint.Cap.BUTT);
    }
}
