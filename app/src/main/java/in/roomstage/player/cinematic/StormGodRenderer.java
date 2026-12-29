// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.cinematic;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

/**
 * 9 — STORM_GOD. Rotating cloud arcs around the border with a flickering electric core. Play: branching lightning
 * bolts strike in sequence, electric particles burst and a bright thunder-ring shockwave rolls out. Pause: the
 * lightning freezes for a beat, then two icy/electric bars form before the storm dissipates to a calm centre.
 * Bolt shapes are generated once in setSize (seeded) so frozen bolts never flicker.
 */
public final class StormGodRenderer implements EffectRenderer {
    private static final int CLOUDS = 4, BOLTS = 3;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path[] bolts = new Path[BOLTS];
    private final RectF rect = new RectF();
    private final java.util.Random rnd = new java.util.Random(49);
    private float cx, cy, r;
    private Shader coreSh;
    private final float[] cloudR = {1.02f, 0.9f, 1.12f, 0.8f}, cloudS = {30f, -22f, 16f, -34f};
    private int lastQ = -1;

    public StormGodRenderer() {
        for (int i = 0; i < BOLTS; i++) bolts[i] = new Path();
    }

    @Override public void setSize(float cx, float cy, float r) {
        this.cx = cx; this.cy = cy; this.r = r;
        rnd.setSeed(49);
        coreSh = new RadialGradient(0, 0, 1f, new int[]{0xFFFFFFFF, 0xFF9BD8FF, 0x003FA9FF},
            new float[]{0f, 0.4f, 1f}, Shader.TileMode.CLAMP);
        // seeded, stable bolt shapes: rim → near centre
        for (int i = 0; i < BOLTS; i++) {
            float a = i * 2.094f + 0.5f;
            Fx.bolt(rnd, bolts[i],
                cx + (float) Math.cos(a) * r * 1.05f, cy + (float) Math.sin(a) * r * 1.05f,
                cx + (float) Math.cos(a + 0.7f) * r * 0.18f, cy + (float) Math.sin(a + 0.7f) * r * 0.18f,
                r * 0.14f, 9);
        }
    }

    @Override public void drawRest(Frame f) {
        clouds(f, f.t * (f.playing ? 1.6f : 0.5f), f.playing ? 1f : 0.7f);
        core(f, f.playing ? 1.15f : 0.7f, f);
        if (f.playing) { // small inner sparks, deterministic quantised rate
            int q = (int) (f.t * 3f);
            if (q != lastQ) {
                lastQ = q;
                f.pool.burst(f.cx, f.cy, f.r * 0.1f, f.r * 0.5f, 0.5f, 0xFF9BD8FF, f.r * 0.02f,
                    Math.round(3 * f.intensity), 3f, 0f);
            }
        }
        p.setAlpha(255);
    }

    @Override public void drawTransition(Frame f) {
        float pr = f.progress;
        clouds(f, f.t * 2.2f + pr * 3f, 1f);
        core(f, 1f + 0.8f * (float) Math.sin(Math.PI * Fx.ph(pr, 0.1f, 0.7f)), f);
        Canvas c = f.c;

        if (f.toPlaying) {
            // sequential bolts
            for (int i = 0; i < BOLTS; i++) {
                float env = Fx.ph(pr, 0.15f + i * 0.13f, 0.32f + i * 0.13f);
                float out = Fx.ph(pr, 0.45f + i * 0.13f, 0.7f + i * 0.13f);
                float a = (float) Math.sin(Math.PI * env) * (1f - out);
                if (a <= 0.02f) continue;
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(2f, r * 0.05f));
                p.setStrokeCap(Paint.Cap.ROUND);
                p.setColor(0xFFDFF6FF);
                p.setAlpha(Math.round(245 * a * (0.5f + 0.5f * f.intensity)));
                c.drawPath(bolts[i], p);
                // glow copy
                p.setStrokeWidth(Math.max(3f, r * 0.11f));
                p.setColor(0xFF5AB8FF);
                p.setAlpha(Math.round(90 * a));
                c.drawPath(bolts[i], p);
            }
            // electric burst
            int q = (int) (pr * 6f);
            if (q != lastQ) {
                lastQ = q;
                f.pool.burst(f.cx, f.cy, f.r * 0.4f, f.r * 1.6f, 0.8f, 0xFFDFF6FF, f.r * 0.025f,
                    Math.round(10 * f.intensity), 2f, 0f);
            }
            // thunder rings
            for (int i = 0; i < 2; i++) {
                float rp = Fx.ph(pr, 0.42f + i * 0.1f, 0.9f + i * 0.06f);
                if (rp <= 0f || rp >= 1f) continue;
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(2f, r * 0.07f * (1f - rp)));
                p.setColor(0xFFE4F7FF);
                p.setAlpha(Math.round(230 * (1f - rp)));
                c.drawCircle(cx, cy, r * (0.4f + 1.25f * Fx.ease(rp)), p);
            }
            // flash (skipped when reduced)
            float flash = Fx.ph(pr, 0.3f, 0.42f);
            if (flash > 0f && flash < 1f && !f.reduced) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(0xFFFFFFFF);
                p.setAlpha(Math.round(150 * (float) Math.sin(Math.PI * flash) * (0.4f + 0.6f * f.intensity)));
                c.drawCircle(cx, cy, r * 1.05f, p);
            }
        } else {
            // freeze the bolts, then two icy/electric bars form
            float freeze = 1f - Fx.ph(pr, 0.35f, 0.55f);
            if (freeze > 0f) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(2f, r * 0.05f));
                p.setStrokeCap(Paint.Cap.ROUND);
                for (int i = 0; i < BOLTS; i++) {
                    p.setColor(0xFFDFF6FF);
                    p.setAlpha(Math.round(235 * freeze));
                    c.drawPath(bolts[i], p);
                }
            }
            float bars = Fx.ph(pr, 0.5f, 0.9f);
            if (bars > 0f && bars < 1f) {
                float w = r * 1.5f * Fx.ease(bars);
                p.setStyle(Paint.Style.FILL);
                p.setColor(0xFFBFE9FF);
                p.setAlpha(Math.round(235 * (float) Math.sin(Math.PI * Math.min(1f, bars * 1.2f))));
                rect.set(cx - w / 2f, cy - r * 0.30f, cx + w / 2f, cy - r * 0.10f);
                c.drawRoundRect(rect, r * 0.08f, r * 0.08f, p);
                rect.set(cx - w / 2f, cy + r * 0.10f, cx + w / 2f, cy + r * 0.30f);
                c.drawRoundRect(rect, r * 0.08f, r * 0.08f, p);
            }
        }
        p.setAlpha(255);
        p.setStyle(Paint.Style.FILL);
    }

    private void clouds(Frame f, float phase, float glowMul) {
        Canvas c = f.c;
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        for (int i = 0; i < CLOUDS; i++) {
            float rr = r * cloudR[i];
            rect.set(cx - rr, cy - rr, cx + rr, cy + rr);
            p.setColor(i % 2 == 0 ? 0xFF4A5570 : 0xFF5F4B8C);
            p.setAlpha(Math.round((95 - i * 8) * glowMul));
            p.setStrokeWidth(r * (0.15f + 0.03f * (i % 2)));
            c.drawArc(rect, phase * 57.3f * (cloudS[i] > 0 ? 1 : -1) + i * 70f, 140f, false, p);
        }
        p.setStyle(Paint.Style.FILL);
        p.setAlpha(255);
    }

    private void core(Frame f, float glowMul, Frame frame) {
        p.setStyle(Paint.Style.FILL);
        p.setShader(coreSh);
        float flick = 0.8f + 0.2f * (float) Math.sin(frame.t * 13f) * (float) Math.sin(frame.t * 7.3f);
        p.setAlpha(Math.round(Math.min(255, 165 * glowMul) * flick * (0.55f + 0.45f * frame.intensity)));
        f.c.save();
        f.c.translate(f.cx, f.cy);
        float cr = f.r * 0.42f;
        f.c.scale(cr, cr);
        f.c.drawCircle(0, 0, 1f, p);
        f.c.restore();
        p.setShader(null);
        p.setAlpha(255);
    }
}
