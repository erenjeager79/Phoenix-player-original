// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.cinematic;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

/**
 * 3 — SUPERNOVA_PORTAL. Rotating black-hole ring with orbiting stars and debris, swirling accretion arcs, a
 * bright central core. Play: the core collapses, then explodes into a supernova — radial light rays, chromatic
 * rings (cyan / magenta / gold), a shockwave and a particle burst. Pause: stars and debris are pulled inward
 * as time runs backwards. Ends with a stable, readable centre.
 */
public final class SupernovaPortalRenderer implements EffectRenderer {
    private static final int STARS = 10, DEBRIS = 6;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final java.util.Random rnd = new java.util.Random(43);
    private float cx, cy, r;
    private Shader coreSh;
    private final float[] starA = new float[STARS], starR = new float[STARS], starS = new float[STARS];
    private final float[] debA = new float[DEBRIS];
    private int lastBurst = -1;

    @Override public void setSize(float cx, float cy, float r) {
        this.cx = cx; this.cy = cy; this.r = r;
        rnd.setSeed(43);
        for (int i = 0; i < STARS; i++) { starA[i] = rnd.nextFloat() * 6.283f; starR[i] = 0.62f + rnd.nextFloat() * 0.45f; starS[i] = r * (0.014f + rnd.nextFloat() * 0.02f); }
        for (int i = 0; i < DEBRIS; i++) debA[i] = rnd.nextFloat() * 6.283f;
        coreSh = new RadialGradient(0, 0, 1f, new int[]{0xFFFFFFFF, 0xFFFFE9A8, 0x00FF8A1E},
            new float[]{0f, 0.4f, 1f}, Shader.TileMode.CLAMP);
    }

    @Override public void drawRest(Frame f) {
        float spin = f.playing ? 1.7f : 0.55f;
        float t = f.t * spin;
        Canvas c = f.c;
        // accretion arcs (two, counter-rotating)
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(r * 0.085f);
        p.setStrokeCap(Paint.Cap.ROUND);
        rect.set(cx - r * 0.9f, cy - r * 0.9f, cx + r * 0.9f, cy + r * 0.9f);
        p.setColor(0xFF9BD8FF);
        p.setAlpha(f.playing ? 150 : 95);
        c.drawArc(rect, (float) Math.toDegrees(t), 95, false, p);
        c.drawArc(rect, (float) Math.toDegrees(-t) + 140, 75, false, p);
        p.setColor(0xFFFFC24D);
        p.setAlpha(f.playing ? 120 : 70);
        c.drawArc(rect, (float) Math.toDegrees(t * 0.6f) + 200, 60, false, p);
        // orbiting stars + debris
        p.setStyle(Paint.Style.FILL);
        for (int i = 0; i < STARS; i++) {
            float a = starA[i] + t * (0.5f + (i % 3) * 0.25f);
            float rr = r * starR[i];
            float tw = 0.55f + 0.45f * (float) Math.sin(f.t * 3f + i);
            p.setColor(0xFFFFFFFF);
            p.setAlpha(Math.round(210 * tw));
            c.drawCircle(cx + (float) Math.cos(a) * rr, cy + (float) Math.sin(a) * rr, starS[i], p);
        }
        for (int i = 0; i < DEBRIS; i++) {
            float a = debA[i] - t * 0.35f;
            p.setColor(0xFF7A8AA8);
            p.setAlpha(140);
            c.drawCircle(cx + (float) Math.cos(a) * r * 0.78f, cy + (float) Math.sin(a) * r * 0.78f, r * 0.018f, p);
        }
        // core
        float pulse = 1f + 0.1f * (float) Math.sin(f.t * (f.playing ? 4f : 1.8f));
        float cr = r * (f.playing ? 0.34f : 0.28f) * pulse;
        p.setShader(coreSh);
        p.setAlpha(f.playing ? 200 : 130);
        c.save();
        c.translate(cx, cy);
        c.scale(cr, cr);
        c.drawCircle(0, 0, 1f, p);
        c.restore();
        p.setShader(null);
        p.setAlpha(255);
    }

    @Override public void drawTransition(Frame f) {
        float pr = f.progress;
        Canvas c = f.c;
        float t = f.t * 2f + pr * 10f;

        // collapse (play) / gather (pause)
        float collapse = Fx.ph(pr, 0f, 0.3f);
        float cr = f.toPlaying ? r * (0.34f - 0.2f * Fx.ease(collapse)) : r * (0.2f + 0.14f * Fx.ease(pr));
        p.setShader(coreSh);
        p.setStyle(Paint.Style.FILL);
        p.setAlpha(Math.round((f.toPlaying ? 140 + 110 * collapse : 200 - 80 * pr) * (0.6f + 0.4f * f.intensity)));
        c.save();
        c.translate(cx, cy);
        c.scale(Math.max(0.05f, cr), Math.max(0.05f, cr));
        c.drawCircle(0, 0, 1f, p);
        c.restore();
        p.setShader(null);

        // supernova: rays + chromatic rings + shockwave (play), inward debris (pause)
        float boom = Fx.ph(pr, 0.3f, 0.7f);
        if (f.toPlaying && boom > 0f) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            int rays = f.reduced ? 6 : 14;
            float len = r * 1.55f * Fx.ease(boom);
            int rayA = Math.round(230 * (1f - Fx.ph(pr, 0.45f, 0.75f)) * (0.5f + 0.5f * f.intensity));
            for (int i = 0; i < rays; i++) {
                float a = i * 6.283f / rays + t * 0.15f;
                float l = len * (0.7f + 0.3f * ((i * 37) % 10) / 10f);
                p.setColor(i % 3 == 0 ? 0xFFFFFFFF : 0xFFFFE9A8);
                p.setAlpha(rayA);
                p.setStrokeWidth(Math.max(1.5f, r * 0.03f * (1f - boom * 0.6f)));
                c.drawLine(cx + (float) Math.cos(a) * r * 0.2f, cy + (float) Math.sin(a) * r * 0.2f,
                    cx + (float) Math.cos(a) * l, cy + (float) Math.sin(a) * l, p);
            }
            int[] chroma = {0xFF38E8FF, 0xFFFF4DD8, 0xFFFFD34D};
            for (int i = 0; i < 3; i++) {
                float rp = Fx.ph(pr, 0.32f + i * 0.05f, 0.78f + i * 0.05f);
                if (rp <= 0f || rp >= 1f) continue;
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(1.5f, r * 0.05f * (1f - rp)));
                p.setColor(chroma[i]);
                p.setAlpha(Math.round(210 * (1f - rp)));
                c.drawCircle(cx, cy, r * (0.25f + 1.3f * Fx.ease(rp)), p);
            }
            int q = (int) (pr * 8f);
            if (q != lastBurst) {
                lastBurst = q;
                f.pool.burst(cx, cy, r * 0.5f, r * 2.1f, 1.1f, 0xFFFFE9A8, r * 0.028f,
                    Math.round(14 * f.intensity), 1.4f, 0f);
            }
        }
        // shockwave ring (both directions — the "settle" ring)
        float shock = Fx.ph(pr, f.toPlaying ? 0.38f : 0.1f, f.toPlaying ? 0.95f : 0.6f);
        if (shock > 0f && shock < 1f) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1.5f, r * 0.05f * (1f - shock)));
            p.setColor(f.toPlaying ? 0xFFFFFFFF : 0xFF9BD8FF);
            p.setAlpha(Math.round(220 * (1f - shock)));
            c.drawCircle(cx, cy, r * (0.3f + 1.3f * Fx.ease(shock)), p);
        }
        // time reverse: debris falling inward
        if (!f.toPlaying) {
            int q = (int) (pr * 6f);
            if (q != lastBurst) {
                lastBurst = q;
                for (int i = 0; i < 7; i++) {
                    float a = rnd.nextFloat() * 6.283f;
                    float d = r * 1.45f;
                    float spd = r * (0.9f + rnd.nextFloat() * 0.7f);
                    f.pool.spawn(cx + (float) Math.cos(a) * d, cy + (float) Math.sin(a) * d,
                        -(float) Math.cos(a) * spd, -(float) Math.sin(a) * spd,
                        0.9f, 0xFF9BD8FF, r * 0.026f, 0.4f, 0f);
                }
            }
        }
        // stable centre at the end
        if (pr > 0.92f) {
            p.setStyle(Paint.Style.FILL);
            p.setShader(coreSh);
            p.setAlpha(Math.round(200 * Fx.ph(pr, 0.92f, 1f)));
            c.save();
            c.translate(cx, cy);
            c.scale(r * 0.3f, r * 0.3f);
            c.drawCircle(0, 0, 1f, p);
            c.restore();
            p.setShader(null);
        }
        p.setAlpha(255);
        p.setStyle(Paint.Style.FILL);
    }
}
