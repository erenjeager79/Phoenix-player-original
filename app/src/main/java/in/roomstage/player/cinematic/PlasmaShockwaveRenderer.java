// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.cinematic;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

/**
 * 0.4.21 — PLASMA_SHOCKWAVE (picker style 22). Pure Java canvas: the 0.4.14 Rive file is gone, because the Rive
 * runtime failed on real devices and the button fell back to a static play glyph ("plasma shockwave isn't
 * working"). Everything here is Paints, one Path and two cached shaders — no Rive, no Lottie, no sprite sheet,
 * nothing allocated per frame.
 *
 * <p>Rest: a soft smoke glow, a breathing inner ring, a ten-blade plasma pinwheel turning slowly, and three
 * staggered shockwave rings crawling outward. Playing: the pinwheel turns fast and bright, the rings fire more
 * often and the core pulses. Play: a hard white shockwave front leaves the centre, the blades snap outward and
 * dust is thrown off. Pause: the blades fold back, the rings collapse inward and the whole ring dims to ambient.
 */
public final class PlasmaShockwaveRenderer implements EffectRenderer {
    private static final int BLADES = 10, RINGS = 3;
    private static final float TWO_PI = 6.2831855f;

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path blade = new Path();
    private final RectF rect = new RectF();
    private float cx, cy, r;
    private Shader coreSh, haloSh;
    private int lastSpawn = -1;

    @Override public void setSize(float cx, float cy, float r) {
        this.cx = cx; this.cy = cy; this.r = r;
        lastSpawn = -1;
        // soft smoke glow behind the ring (unit radius: drawn through a scale so it never needs a rebuild)
        coreSh = new RadialGradient(0f, 0f, 1f,
            new int[]{0xE6FFFFFF, 0x998A2BFF, 0x00000000}, new float[]{0f, 0.42f, 1f}, Shader.TileMode.CLAMP);
        haloSh = new RadialGradient(0f, 0f, 1f,
            new int[]{0x66FF7BE0, 0x228A2BFF, 0x00000000}, new float[]{0.35f, 0.72f, 1f}, Shader.TileMode.CLAMP);
        // one tapered blade in unit-radius coordinates (pointing +x), reused for all ten by rotation
        blade.reset();
        blade.moveTo(0.26f, -0.015f);
        blade.quadTo(0.60f, -0.115f, 0.98f, -0.030f);   // outer edge sweeps out to the tip
        blade.quadTo(0.66f, 0.085f, 0.30f, 0.062f);     // inner edge curves back
        blade.close();
        glow.setStyle(Paint.Style.FILL);
        p.setStyle(Paint.Style.FILL);
    }

    // ---- the shared drawing core -------------------------------------------------------------------

    /**
     * @param spinDeg   pinwheel rotation
     * @param bladeK    0..1 blade length / brightness (the snap out on play, the fold in on pause)
     * @param ringGain  0..1 multiplier on the shockwave rings
     * @param ringRate  rings per second
     * @param scale     overall scale (the transition squash)
     * @param hot       0..1 extra core heat
     */
    private void plasma(Frame f, float spinDeg, float bladeK, float ringGain, float ringRate, float scale,
                        float hot) {
        Canvas c = f.c;
        float R = r * scale;
        EffectLook l = EffectLook.of(EffectType.PLASMA_SHOCKWAVE);

        // 1 ─ smoke glow behind everything
        c.save();
        c.translate(cx, cy);
        c.scale(R * 1.22f, R * 1.22f);
        glow.setShader(haloSh);
        glow.setAlpha(Math.round(160 + 60 * hot));
        c.drawCircle(0f, 0f, 1f, glow);
        glow.setShader(coreSh);
        glow.setAlpha(Math.round((60 + 120 * hot) * (f.playing ? 1f : 0.72f)));
        c.scale(0.62f, 0.62f);
        c.drawCircle(0f, 0f, 1f, glow);
        glow.setShader(null);
        glow.setAlpha(255);
        c.restore();

        // 2 ─ three staggered shockwave rings crawling outward
        for (int i = 0; i < RINGS; i++) {
            float ph = (f.t * ringRate + i / (float) RINGS) % 1f;
            float rad = R * (0.26f + 0.98f * Fx.ease(ph));
            float a = (1f - ph) * (1f - ph) * ringGain;
            if (a <= 0.01f) continue;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1.5f, R * 0.055f * (0.5f + 0.5f * (1f - ph))));
            p.setColor(l.hot);
            p.setAlpha(Math.round(200 * a));
            c.drawCircle(cx, cy, rad, p);
            p.setStrokeWidth(Math.max(1f, R * 0.02f));
            p.setColor(l.spec);
            p.setAlpha(Math.round(150 * a * a));
            c.drawCircle(cx, cy, rad, p);
        }

        // 3 ─ breathing inner ring
        float breathe = 0.5f + 0.5f * (float) Math.sin(f.t * (f.playing ? 3.1f : 1.5f));
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(Math.max(2f, R * (0.09f + 0.03f * breathe)));
        p.setColor(l.base);
        p.setAlpha(Math.round((150 + 70 * breathe) * (0.55f + 0.45f * bladeK)));
        c.drawCircle(cx, cy, R * (0.50f + 0.04f * breathe), p);
        p.setStrokeWidth(Math.max(1f, R * 0.028f));
        p.setColor(l.hot);
        p.setAlpha(Math.round((190 + 60 * hot) * (0.5f + 0.5f * bladeK)));
        c.drawCircle(cx, cy, R * (0.50f + 0.04f * breathe), p);

        // 4 ─ the ten-blade plasma pinwheel
        c.save();
        c.translate(cx, cy);
        c.rotate(spinDeg);
        for (int i = 0; i < BLADES; i++) {
            float bs = 0.42f + 0.58f * bladeK;                 // blades retract toward the hub
            c.save();
            c.rotate(i * (360f / BLADES));
            c.scale(R * bs, R * bs);
            p.setStyle(Paint.Style.FILL);
            p.setColor(l.base);
            p.setAlpha(Math.round((120 + 90 * bladeK) * (f.playing ? 1f : 0.8f)));
            c.drawPath(blade, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(0.018f);
            p.setColor(l.spec);
            p.setAlpha(Math.round(150 * bladeK));
            c.drawPath(blade, p);
            c.restore();
        }
        // hub light
        p.setStyle(Paint.Style.FILL);
        p.setColor(l.spec);
        p.setAlpha(Math.round(190 + 60 * hot));
        c.drawCircle(0f, 0f, Math.max(1.5f, R * (0.07f + 0.02f * breathe)), p);
        p.setColor(l.hot);
        p.setAlpha(Math.round(120 + 80 * hot));
        c.drawCircle(0f, 0f, Math.max(2f, R * (0.13f + 0.02f * breathe)), p);
        c.restore();

        p.setAlpha(255);
        p.setStyle(Paint.Style.FILL);
        p.setStrokeCap(Paint.Cap.BUTT);
        rect.setEmpty();
    }

    /** Hard white shockwave front + a trailing violet dust ring, used through the play transition. */
    private void shockFront(Frame f, float ph, float gain) {
        if (ph <= 0f || ph >= 1f) return;
        Canvas c = f.c;
        float rad = r * Fx.lerp(0.18f, 1.30f, Fx.ease(ph));
        float a = (1f - ph) * gain;
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(2f, r * 0.13f * (1f - ph)));
        p.setColor(0xFFFFFFFF);
        p.setAlpha(Math.round(230 * a));
        c.drawCircle(cx, cy, rad, p);
        p.setStrokeWidth(Math.max(1.5f, r * 0.05f * (1f - ph)));
        p.setColor(0xFFFF7BE0);
        p.setAlpha(Math.round(180 * a));
        c.drawCircle(cx, cy, rad * 0.86f, p);
        p.setAlpha(255);
        p.setStyle(Paint.Style.FILL);
    }

    @Override public void drawRest(Frame f) {
        float spd = f.playing ? 74f : 22f;
        plasma(f, f.t * spd, f.playing ? 1f : 0.72f, f.playing ? 1f : 0.6f, f.playing ? 5.2f : 2.4f,
            1f, f.playing ? 0.35f + 0.25f * (float) Math.sin(f.t * 2.4f) : 0.1f);
    }

    @Override public void drawTransition(Frame f) {
        float pr = f.progress;
        if (f.toPlaying) {
            float snap = Fx.ease(Fx.ph(pr, 0f, 0.42f));        // blades shoot out
            float ring = Fx.ph(pr, 0.06f, 0.95f);               // shockwave front travels
            float settle = Fx.ph(pr, 0.55f, 1f);
            plasma(f, f.t * 74f + (1f - snap) * 210f, 0.34f + 0.66f * snap, 1f,
                Fx.lerp(9f, 5.2f, settle), 1f + 0.06f * (1f - snap), 0.4f + 0.6f * snap);
            shockFront(f, ring, 1f);
            int q = (int) (pr * 6f);                            // sparks thrown off the front
            if (q != lastSpawn) {
                lastSpawn = q;
                float pix = 0.20f + 0.14f * q;
                f.pool.burst(cx, cy, r * pix * 1.2f, r * (pix + 0.22f), 0.55f, 0xFFFF9BE8, r * 0.020f,
                    Math.round(7 * f.intensity), 2.2f, r * 0.05f);
            }
        } else {
            float fold = (float) Math.sin(Math.PI * Fx.ph(pr, 0f, 1f)); // fold in and bloom back
            float implode = Fx.ease(Fx.ph(pr, 0f, 0.7f));
            plasma(f, f.t * 22f + fold * 90f, 0.72f - 0.5f * fold, 0.6f - 0.42f * fold,
                Fx.lerp(2.4f, 1.1f, implode), 1f - 0.10f * fold, 0.1f * (1f - fold));
            if (fold > 0.05f) {                                  // a dim ring falling inward
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(1.5f, r * 0.05f));
                p.setColor(0xFFFF7BE0);
                p.setAlpha(Math.round(120 * fold));
                f.c.drawCircle(cx, cy, r * (1.15f - 0.75f * implode), p);
                p.setAlpha(255);
                p.setStyle(Paint.Style.FILL);
            }
        }
        p.setAlpha(255);
        p.setStyle(Paint.Style.FILL);
    }
}
