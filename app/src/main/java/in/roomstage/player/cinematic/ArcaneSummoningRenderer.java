// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.cinematic;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

/**
 * 4 — ARCANE_SUMMONING. Three rune circles rotating at different speeds and directions with glowing glyphs
 * (ticks), geometric rings, sparks and orbiting runes. Play: the symbol is summoned up a vertical magical beam
 * with violet/gold lightning between rune points and an energy ring. Pause: spectral locking runes and chains
 * close around the centre.
 */
public final class ArcaneSummoningRenderer implements EffectRenderer {
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();
    private final java.util.Random rnd = new java.util.Random(44);
    private float cx, cy, r;
    private Shader glowSh, beamSh;
    private int lastQ = -1;

    @Override public void setSize(float cx, float cy, float r) {
        this.cx = cx; this.cy = cy; this.r = r;
        glowSh = new RadialGradient(0, 0, 1f, new int[]{0x006B3FA9, 0x558E5CFF, 0x001B0B4A},
            new float[]{0f, 0.6f, 1f}, Shader.TileMode.CLAMP);
        beamSh = new android.graphics.LinearGradient(0, -1f, 0, 1f,
            new int[]{0x00E4D4FF, 0xCCA78BFF, 0xFFFFFFFF, 0xCCA78BFF, 0x00E4D4FF},
            new float[]{0f, 0.3f, 0.5f, 0.7f, 1f}, Shader.TileMode.CLAMP);
    }

    @Override public void drawRest(Frame f) {
        float spin = f.playing ? 1.6f : 0.5f;
        rings(f, f.t * spin, f.playing ? 1f : 0.7f);
        if (f.playing) maybeLightning(f, f.t, 0.8f);
    }

    @Override public void drawTransition(Frame f) {
        float pr = f.progress;
        rings(f, f.t * (f.toPlaying ? 2.4f : 1.2f) + pr * 4f, 1f);
        Canvas c = f.c;

        if (f.toPlaying) {
            // vertical summoning beam
            float beam = Fx.ph(pr, 0.12f, 0.6f);
            if (beam > 0f && beam < 1f) {
                float h = r * 2.5f * Fx.ease(beam);
                float w = r * (0.34f - 0.16f * beam);
                float flick = 0.75f + 0.25f * (float) Math.sin(f.t * 47f);
                p.setStyle(Paint.Style.FILL);
                p.setShader(beamSh);
                p.setAlpha(Math.round(235 * (float) Math.sin(Math.PI * beam) * flick * (0.5f + 0.5f * f.intensity)));
                c.save();
                c.translate(cx, cy);
                c.scale(w, h);
                rect.set(-1f, -1f, 1f, 1f);
                p.setStyle(Paint.Style.FILL);
                c.drawRoundRect(rect, 0.5f, 0.5f, p);
                c.restore();
                p.setShader(null);
                // white-hot spine
                p.setColor(0xFFFFFFFF);
                p.setAlpha(Math.round(200 * (float) Math.sin(Math.PI * beam)));
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(1.5f, r * 0.05f));
                c.drawLine(cx, cy - h, cx, cy + h, p);
                p.setStyle(Paint.Style.FILL);
            }
            maybeLightning(f, f.t + pr * 6f, 0.3f);
            float ring = Fx.ph(pr, 0.6f, 0.95f);
            if (ring > 0f && ring < 1f) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(1.5f, r * 0.05f * (1f - ring)));
                p.setColor(0xFFFFD34D);
                p.setAlpha(Math.round(230 * (1f - ring)));
                c.drawCircle(cx, cy, r * (0.4f + 1.1f * Fx.ease(ring)), p);
                p.setStyle(Paint.Style.FILL);
            }
        } else {
            // locking runes + chains closing in
            float lock = Fx.ph(pr, 0.2f, 0.9f);
            float rr = r * Fx.lerp(1.15f, 0.72f, Fx.ease(lock));
            rect.set(cx - rr, cy - rr, cx + rr, cy + rr);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(2f, r * 0.045f));
            p.setColor(0xFF8E5CFF);
            p.setAlpha(Math.round(235 * Math.min(1f, lock * 2f)));
            Fx.dashCircle(c, rect, f.t * 60f, 360f, 10, p);
            // four lock glyphs pressing inward
            p.setColor(0xFFFFD34D);
            p.setStrokeWidth(Math.max(2f, r * 0.05f));
            p.setStrokeCap(Paint.Cap.ROUND);
            for (int i = 0; i < 4; i++) {
                float a = i * 1.5708f + 0.785f;
                float r1 = rr + r * 0.1f * (1f - lock), r2 = r1 + r * 0.16f;
                Fx.tick(c, cx, cy, a, r1, r2, p);
            }
            maybeLightning(f, f.t + pr * 4f, 0.45f);
            p.setStyle(Paint.Style.FILL);
        }
        p.setAlpha(255);
    }

    /** The three counter-rotating dashed circles + glyph ticks + orbiting rune dots + centre glow. */
    private void rings(Frame f, float phase, float glowMul) {
        Canvas c = f.c;
        p.setShader(glowSh);
        p.setStyle(Paint.Style.FILL);
        p.setAlpha(Math.round(60 * glowMul));
        c.save();
        c.translate(cx, cy);
        c.scale(r * 1.1f, r * 1.1f);
        c.drawCircle(0, 0, 1f, p);
        c.restore();
        p.setShader(null);

        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1.5f, r * 0.028f));
        float[] radii = {0.95f, 0.78f, 0.60f};
        float[] dirs = {1f, -0.7f, 1.3f};
        int[] cols = {0xFF8E5CFF, 0xFFFFD34D, 0xFF8E5CFF};
        for (int ring = 0; ring < 3; ring++) {
            float rr = r * radii[ring];
            rect.set(cx - rr, cy - rr, cx + rr, cy + rr);
            p.setColor(cols[ring]);
            p.setAlpha(Math.round((170 + 40 * glowMul) * (ring == 1 ? 0.9f : 1f)));
            float start = (float) Math.toDegrees(phase * dirs[ring]) + ring * 40f;
            Fx.dashCircle(c, rect, start, 360f, ring == 1 ? 6 : 8, p);
            // glyph ticks riding the ring
            p.setStrokeCap(Paint.Cap.ROUND);
            int ticks = ring == 1 ? 4 : 6;
            for (int i = 0; i < ticks; i++) {
                float a = (float) Math.toRadians(start) + i * 6.283f / ticks;
                Fx.tick(c, cx, cy, a, rr - r * 0.05f, rr + r * 0.05f, p);
            }
        }
        // orbiting rune dots
        p.setStyle(Paint.Style.FILL);
        for (int i = 0; i < 3; i++) {
            float a = (float) Math.toRadians(phase * (1.2f + i * 0.4f) * 57.3f) + i * 2.1f;
            float rr = r * radii[i];
            p.setColor(i == 1 ? 0xFFFFD34D : 0xFFC9B8FF);
            p.setAlpha(240);
            c.drawCircle(cx + (float) Math.cos(a) * rr, cy + (float) Math.sin(a) * rr, r * 0.035f, p);
        }
        p.setAlpha(255);
    }

    /** Violet/gold lightning between two seeded rune points, rate-limited by quantised time. */
    private void maybeLightning(Frame f, float t, float rate) {
        int q = (int) (t * rate * 3f);
        if (q == lastQ) return;
        lastQ = q;
        float a0 = rnd.nextFloat() * 6.283f, a1 = a0 + 2.2f + rnd.nextFloat() * 1.8f;
        float r0 = r * (0.6f + rnd.nextFloat() * 0.4f), r1 = r * (0.6f + rnd.nextFloat() * 0.4f);
        Fx.bolt(rnd, path,
            cx + (float) Math.cos(a0) * r0, cy + (float) Math.sin(a0) * r0,
            cx + (float) Math.cos(a1) * r1, cy + (float) Math.sin(a1) * r1,
            r * 0.09f, 7);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1.5f, r * 0.025f));
        p.setColor(rnd.nextBoolean() ? 0xFFC9B8FF : 0xFFFFD34D);
        p.setAlpha(Math.round(220 * (0.5f + 0.5f * f.intensity)));
        f.c.drawPath(path, p);
        p.setStyle(Paint.Style.FILL);
        p.setAlpha(255);
    }
}
