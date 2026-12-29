// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.cinematic;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

/**
 * 1 — PHOENIX_ASCENSION. Play: ignition ring + embers → the symbol cracks into molten fragments → a fireball
 * expands and reveals the app's own front-facing phoenix logo (head to viewer, symmetric wings) growing toward
 * you with wing trails, sparks, lens flare and a shockwave, then it curls into fire energy and the settled
 * symbol (FireFx's breathing bird) is what remains. Pause plays the same story in reverse — the bird dives
 * inward and compresses into embers, a few of which keep fading.
 */
public final class PhoenixAscensionRenderer implements EffectRenderer {
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();
    private final java.util.Random rnd = new java.util.Random(41);
    private float cx, cy, r;
    private Shader coreSh;
    private float prev = 1f;           // one-shot detection (progress restarting ⇒ new transition)
    private final float[] shard = new float[8 * 4]; // seeded: angle, dist, spin, size

    @Override public void setSize(float cx, float cy, float r) {
        this.cx = cx; this.cy = cy; this.r = r;
        rnd.setSeed(41);
        for (int i = 0; i < 8; i++) {
            shard[i * 4] = rnd.nextFloat() * 6.283f;
            shard[i * 4 + 1] = 0.5f + rnd.nextFloat() * 0.6f;
            shard[i * 4 + 2] = (rnd.nextFloat() - 0.5f) * 6f;
            shard[i * 4 + 3] = r * (0.05f + rnd.nextFloat() * 0.05f);
        }
        coreSh = new RadialGradient(0, 0, 1f, new int[]{0xFFFFFFFF, 0xFFFFC24D, 0x00FF7A1E},
            new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP);
    }

    @Override public void drawRest(Frame f) { /* rest is FireFx's breathing bird — nothing here */ }

    @Override public void drawTransition(Frame f) {
        float prevP = prev;
        prev = f.progress;
        float p0 = f.toPlaying ? f.progress : 1f - f.progress;           // pause = the story played backwards
        float prevP0 = f.toPlaying ? prevP : 1f - prevP;
        boolean red = f.reduced;
        float gain = f.intensity;
        Canvas c = f.c;
        float cx = f.cx, cy = f.cy, r = f.r;

        // 1. ignition ring + embers
        float ign = Fx.ph(p0, 0f, 0.25f);
        if (ign > 0f && ign < 1f) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(2f, r * 0.06f * (1f - ign)));
            p.setColor(0xFFFF8A1E);
            p.setAlpha(Math.round(220 * (1f - ign)));
            c.drawCircle(cx, cy, r * (0.55f + 0.75f * ign), p);
            if (p0 < 0.06f && f.toPlaying) {
                f.pool.burst(cx, cy, r * 0.4f, r * 1.1f, 1.1f, 0xFFFFB347, r * 0.035f,
                    Math.round(10 * gain), 1.2f, -r * 0.5f);
            }
        }

        // 2. molten fragments cracking outward
        float crack = Fx.ph(p0, 0.05f, 0.42f);
        if (crack > 0f && crack < 1f) {
            p.setStyle(Paint.Style.FILL);
            for (int i = 0; i < 8; i++) {
                float a = shard[i * 4], d = r * shard[i * 4 + 1] * (0.25f + 1.15f * crack);
                float sz = shard[i * 4 + 3] * (1f - 0.55f * crack);
                float x = cx + (float) Math.cos(a) * d, y = cy + (float) Math.sin(a) * d;
                c.save();
                c.rotate(shard[i * 4 + 2] * crack * 57.3f, x, y);
                p.setColor(Fx.mix(0xFFFFE9A8, 0xFF8A1E06, crack));
                p.setAlpha(Math.round(240 * (1f - crack)));
                path.reset();
                path.moveTo(x, y - sz);
                path.lineTo(x + sz, y + sz * 0.7f);
                path.lineTo(x - sz * 0.8f, y + sz);
                path.close();
                c.drawPath(path, p);
                c.restore();
            }
        }

        // 3. fireball (white-hot core)
        float ball = Fx.ph(p0, 0.15f, 0.5f);
        if (ball > 0f && ball < 1f) {
            float rad = r * (0.25f + 0.95f * Fx.ease(ball));
            p.setStyle(Paint.Style.FILL);
            p.setShader(coreSh);
            p.setAlpha(Math.round((red ? 90 : 235) * (1f - Fx.ph(p0, 0.42f, 0.62f)) * (0.55f + 0.45f * gain)));
            c.save();
            c.translate(cx, cy);
            c.scale(rad, rad);
            c.drawCircle(0, 0, 1f, p);
            c.restore();
            p.setShader(null);
        }

        // 4. the phoenix reveal — the real logo, growing toward the viewer, then dissolving into fire
        float rev = Fx.ph(p0, 0.33f, 0.55f);
        float out = Fx.ph(p0, 0.85f, 1f);
        if (f.logo != null && rev > 0f && out < 1f) {
            float grow = Fx.lerp(0.35f, 1.18f, Fx.ease(Fx.ph(p0, 0.33f, 0.85f)));
            float n = f.logo.getWidth() * grow;
            int alpha = Math.round(255 * rev * (1f - out));
            p.setShader(null);
            p.setAlpha(alpha);
            c.save();
            c.scale(1f + 0.02f * (float) Math.sin(f.t * 6f), 1f, cx, cy); // live flicker while revealed
            c.drawBitmap(f.logo, cx - n / 2f, cy - n / 2f - r * 0.04f, p);
            c.restore();

            // wing trails: two arcs sweeping off the wingtips
            float tr = Fx.ph(p0, 0.4f, 0.85f);
            if (tr > 0f && tr < 1f) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(r * 0.05f);
                p.setStrokeCap(Paint.Cap.ROUND);
                p.setColor(0xFFFFC24D);
                p.setAlpha(Math.round(180 * (1f - tr)));
                rect.set(cx - n * 0.55f, cy - n * 0.45f, cx + n * 0.55f, cy + n * 0.45f);
                c.drawArc(rect, 200 - tr * 90, 70, false, p);
                c.drawArc(rect, -20 + tr * 90, -70, false, p);
            }
        }

        // 5. sparks at full reveal + lens flare
        if (p0 > 0.5f && prevP0 <= 0.5f && f.toPlaying) {
            f.pool.burst(cx, cy, r * 0.6f, r * 1.8f, 0.9f, 0xFFFFE9A8, r * 0.03f,
                Math.round(16 * gain), 1.6f, r * 0.4f);
        }
        float flare = Fx.ph(p0, 0.55f, 0.8f);
        if (flare > 0f && flare < 1f && !red) {
            float a = (float) Math.sin(Math.PI * flare);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(r * 0.03f);
            p.setColor(0xFFFFFFFF);
            p.setAlpha(Math.round(200 * a * gain));
            float len = r * 1.3f * a;
            c.drawLine(cx - len, cy, cx + len, cy, p);
            c.drawLine(cx, cy - len, cx, cy + len, p);
            p.setStrokeWidth(r * 0.015f);
            p.setAlpha(Math.round(120 * a * gain));
            c.drawLine(cx - len * 0.6f, cy - len * 0.6f, cx + len * 0.6f, cy + len * 0.6f, p);
            c.drawLine(cx - len * 0.6f, cy + len * 0.6f, cx + len * 0.6f, cy - len * 0.6f, p);
        }

        // 6. shockwave
        float shock = Fx.ph(p0, 0.6f, 0.95f);
        if (shock > 0f && shock < 1f) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1.5f, r * 0.05f * (1f - shock)));
            p.setColor(0xFFFFE9A8);
            p.setAlpha(Math.round(230 * (1f - shock)));
            c.drawCircle(cx, cy, r * (0.4f + 1.25f * Fx.ease(shock)), p);
        }

        // 7. final curl: embers converging inward as the settled bird takes over
        if (f.toPlaying && prevP < 0.96f && f.progress >= 0.96f) {
            for (int i = 0; i < Math.round(8 * gain); i++) {
                float a = rnd.nextFloat() * 6.283f;
                float d = r * (0.7f + rnd.nextFloat() * 0.7f);
                float spd = r * (0.6f + rnd.nextFloat() * 0.6f);
                f.pool.spawn(cx + (float) Math.cos(a) * d, cy + (float) Math.sin(a) * d,
                    -(float) Math.cos(a) * spd, -(float) Math.sin(a) * spd,
                    1.2f, 0xFFFF8A1E, r * 0.028f, 1.8f, 0f);
            }
        }
        p.setAlpha(255);
        p.setStyle(Paint.Style.FILL);
    }
}
