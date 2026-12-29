// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.cinematic;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

/**
 * 21 — MANDALA_SPIN. Pure canvas. Rest: a golden-ivory geometric mandala — petals, ticks and a dashed
 * ring — turning slowly; while playing it spins faster with a breathing inner light. Play: the pattern
 * blooms outward from a seed with a sweep of petals and a ring of light, then keeps turning. Pause: the
 * whole mandala folds into itself, dims, then blooms back at rest.
 */
public final class MandalaSpinRenderer implements EffectRenderer {
    private static final int PETALS = 8, TICKS = 12;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private float cx, cy, r;
    private Shader coreSh;
    private int lastT = -1;

    @Override public void setSize(float cx, float cy, float r) {
        this.cx = cx; this.cy = cy; this.r = r;
        lastT = -1;
        coreSh = new RadialGradient(0, 0, 1f, new int[]{0xFFFDF6E3, 0x80F5D98A, 0x004A3A18},
            new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP);
    }

    /** The whole pattern, drawn around the centre. scale/alpha drive the bloom/fold transitions. */
    private void pattern(Frame f, float rotDeg, float scale, float alpha, float petalSweep, float dashDeg,
            float glowMul) {
        Canvas c = f.c;
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        c.save();
        c.translate(cx, cy);
        c.scale(scale, scale);

        // petals: paired arcs around the ring
        float pr = r * 0.62f;
        rect.set(-pr, -pr, pr, pr);
        p.setStrokeWidth(r * 0.11f);
        for (int i = 0; i < PETALS; i++) {
            float a = rotDeg + i * (360f / PETALS);
            p.setColor(0xFFF5D98A);
            p.setAlpha(Math.round(215 * alpha));
            c.drawArc(rect, a - petalSweep / 2f, petalSweep, false, p);
        }
        // inner petal ring
        float ir = r * 0.34f;
        rect.set(-ir, -ir, ir, ir);
        p.setStrokeWidth(r * 0.07f);
        for (int i = 0; i < PETALS; i++) {
            float a = -rotDeg * 1.4f + i * (360f / PETALS) + 22.5f;
            p.setColor(0xFFFFF3D6);
            p.setAlpha(Math.round(195 * alpha));
            c.drawArc(rect, a - petalSweep * 0.35f, petalSweep * 0.7f, false, p);
        }
        // outer ticks
        p.setStrokeWidth(r * 0.045f);
        p.setColor(0xFFEAD9A8);
        for (int i = 0; i < TICKS; i++) {
            float a = (float) Math.toRadians(rotDeg * 0.6f + i * (360f / TICKS));
            p.setAlpha(Math.round(190 * alpha));
            float ca = (float) Math.cos(a), sa = (float) Math.sin(a);
            float r0 = r * 0.82f, r1 = r * 0.96f;
            c.drawLine(ca * r0, sa * r0, ca * r1, sa * r1, p);
        }
        // dashed halo
        float dr = r * 1.06f;
        rect.set(-dr, -dr, dr, dr);
        p.setStrokeWidth(r * 0.05f);
        p.setColor(0xFFFFEFC2);
        p.setAlpha(Math.round(200 * alpha));
        Fx.dashCircle(c, rect, rotDeg * 1.6f, Math.max(1f, dashDeg), TICKS, p);

        // breathing core light
        p.setStyle(Paint.Style.FILL);
        p.setShader(coreSh);
        p.setAlpha(Math.round(170 * alpha * glowMul));
        c.scale(r * 0.3f, r * 0.3f);
        c.drawCircle(0, 0, 1f, p);
        c.restore();
        p.setShader(null);
        p.setAlpha(255);
        p.setStyle(Paint.Style.FILL);
    }

    @Override public void drawRest(Frame f) {
        float rot = f.t * (f.playing ? 46f : 14f);
        float glow = f.playing ? 0.85f + 0.35f * (float) Math.sin(f.t * 3f) : 0.7f;
        pattern(f, rot, 1f, 1f, 34f, 360f, glow);
    }

    @Override public void drawTransition(Frame f) {
        float pr = f.progress;
        if (f.toPlaying) {
            float bloom = Fx.ease(Fx.ph(pr, 0f, 0.55f));          // seed → full pattern
            float scale = Fx.lerp(0.25f, 1f, bloom);
            float sweep = 34f * Fx.ease(Fx.ph(pr, 0f, 0.6f));
            float dash = 360f * Fx.ease(Fx.ph(pr, 0.35f, 0.85f));
            float alpha = Fx.ph(pr, 0f, 0.25f);
            float rot = f.t * 46f + (1f - bloom) * 160f;
            pattern(f, rot, scale, alpha, sweep, dash, 0.6f + 0.6f * bloom);
            int q = (int) (pr * 5f);                             // golden sparkles as it blooms
            if (q != lastT) {
                lastT = q;
                f.pool.burst(cx, cy, r * 0.4f, r * 1.3f, 0.9f, 0xFFFFE9A8, r * 0.018f,
                    Math.round(6 * f.intensity), 2.5f, 0f);
            }
            float ring = Fx.ph(pr, 0.55f, 0.95f);                // ring of light
            if (ring > 0f && ring < 1f) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(2f, r * 0.08f * (1f - ring)));
                p.setColor(0xFFFFF3D6);
                p.setAlpha(Math.round(220 * (1f - ring)));
                f.c.drawCircle(cx, cy, r * (0.4f + 1.15f * Fx.ease(ring)), p);
            }
        } else {
            float fold = (float) Math.sin(Math.PI * Fx.ph(pr, 0f, 1f)); // fold in, bloom back
            float scale = 1f - 0.62f * fold;
            float alpha = 1f - 0.72f * fold;
            float sweep = 34f * (1f - 0.8f * fold);
            float rot = f.t * 24f + fold * 120f;
            pattern(f, rot, scale, Math.max(0.22f, alpha), sweep, 360f, 0.7f - 0.3f * fold);
        }
        p.setAlpha(255);
        p.setStyle(Paint.Style.FILL);
    }
}
