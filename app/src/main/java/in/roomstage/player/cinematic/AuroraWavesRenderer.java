// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.cinematic;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

/**
 * 19 — AURORA_WAVES. Pure canvas. Rest: four soft light ribbons undulate across the button — slow and calm
 * while paused, brighter and quicker while playing. Play: the bands rise from below into place with a drift
 * of stars; Pause: they sink back and dim to the calm night glow.
 */
public final class AuroraWavesRenderer implements EffectRenderer {
    private static final int BANDS = 4, STEPS = 22;
    private static final int[] COLS = {0xFF34D399, 0xFF22D3EE, 0xFF818CF8, 0xFF2DD4BF};
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();
    private float cx, cy, r;
    private Shader bgSh;
    private final float[] amp = {0.16f, 0.13f, 0.18f, 0.11f};
    private final float[] off = {-0.42f, -0.14f, 0.14f, 0.42f};
    private final float[] spd = {0.9f, 1.25f, 0.7f, 1.5f};
    private final float[] freq = {2.1f, 2.7f, 1.7f, 3.1f};
    private int lastT = -1;

    @Override public void setSize(float cx, float cy, float r) {
        this.cx = cx; this.cy = cy; this.r = r;
        lastT = -1;
        bgSh = new RadialGradient(0, 0, 1f, new int[]{0x1A0B1E2A, 0x0C0A1620, 0x04060A10},
            new float[]{0f, 0.6f, 1f}, Shader.TileMode.CLAMP);
    }

    private void bg(Canvas c, int alpha) {
        p.setStyle(Paint.Style.FILL);
        p.setShader(bgSh);
        p.setAlpha(alpha);
        c.save();
        c.translate(cx, cy);
        c.scale(r * 1.4f, r * 1.4f);
        c.drawCircle(0, 0, 1f, p);
        c.restore();
        p.setShader(null);
        p.setAlpha(255);
    }

    /** One ribbon: a sine band drawn twice (wide dim + narrow bright) for the glow feel. */
    private void band(Canvas c, int i, float phase, float rise, float bright) {
        float baseY = cy + (off[i] + rise) * r;
        float a = r * amp[i] * (0.6f + 0.4f * bright);
        path.reset();
        path.moveTo(cx - r * 1.3f, baseY + (float) Math.sin(-r * 1.3f / r * freq[i] + phase) * a);
        for (int s = 1; s <= STEPS; s++) {
            float x = -r * 1.3f + (2.6f * r) * s / STEPS;
            float y = baseY + (float) Math.sin(x / r * freq[i] + phase) * a;
            path.lineTo(cx + x, y);
        }
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setColor(COLS[i]);
        p.setAlpha(Math.round(46 * bright));
        p.setStrokeWidth(r * 0.2f);
        c.drawPath(path, p);
        p.setAlpha(Math.round(120 * bright));
        p.setStrokeWidth(r * 0.065f);
        c.drawPath(path, p);
        p.setStrokeWidth(r * 0.02f);
        p.setAlpha(Math.round(160 * bright));
        c.drawPath(path, p);
    }

    @Override public void drawRest(Frame f) {
        bg(f.c, 130);
        float rate = f.playing ? 1.5f : 0.55f;
        float bright = f.playing ? 1f : 0.72f;
        for (int i = 0; i < BANDS; i++) band(f.c, i, f.t * spd[i] * rate + i * 1.7f, 0f, bright);
        p.setAlpha(255);
        p.setStyle(Paint.Style.FILL);
    }

    @Override public void drawTransition(Frame f) {
        float pr = f.progress;
        Canvas c = f.c;
        bg(c, f.toPlaying ? 150 : 130);
        if (f.toPlaying) {
            float riseIn = 1f - Fx.ease(Fx.ph(pr, 0f, 0.55f));    // bands rise from below
            float bright = 0.55f + 0.45f * Fx.ph(pr, 0f, 0.4f);
            for (int i = 0; i < BANDS; i++) {
                band(c, i, f.t * spd[i] * 1.6f + i * 1.7f + pr * 3f, riseIn * 0.9f, bright);
            }
            int q = (int) (pr * 5f);                              // star drift with the lights
            if (q != lastT) {
                lastT = q;
                f.pool.burst(cx, cy - r * 0.5f, r * 0.3f, r * 1.4f, 1.2f, 0xFFCFFAFE, r * 0.016f,
                    Math.round(7 * f.intensity), 2.5f, r * 0.25f);
            }
            float halo = Fx.ph(pr, 0.55f, 0.95f);                 // settling halo
            if (halo > 0f && halo < 1f) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(2f, r * 0.07f * (1f - halo)));
                p.setColor(0xFF5EEAD4);
                p.setAlpha(Math.round(200 * (1f - halo)));
                c.drawCircle(cx, cy, r * (0.5f + 1.05f * Fx.ease(halo)), p);
            }
        } else {
            float sink = Fx.ease(Fx.ph(pr, 0f, 0.7f));            // bands sink and dim
            float bright = 0.72f - 0.35f * sink;
            float rise = sink * 0.55f;
            for (int i = 0; i < BANDS; i++) {
                band(c, i, f.t * spd[i] * 0.6f + i * 1.7f, rise, Math.max(0.3f, bright));
            }
        }
        p.setAlpha(255);
        p.setStyle(Paint.Style.FILL);
    }
}
