// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.cinematic;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;

/**
 * 8 — LIQUID_GALAXY. The button filled with animated nebula colours: three orbiting gradient blobs, drifting
 * stars and a liquid ribbon, all clipped to the circle. Transition: ripples and glowing droplets — Play splashes
 * outward, Pause pulls everything back in a whirlpool — while the nebula stretches and swirls before reforming.
 * Clipped gradients and curved paths only, never a plain fade.
 */
public final class LiquidGalaxyRenderer implements EffectRenderer {
    private static final int STARS = 12;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clip = new Path(), ribbon = new Path();
    private final java.util.Random rnd = new java.util.Random(48);
    private float cx, cy, r;
    private final Shader[] blob = new Shader[3];
    private final int[] blobCol = {0xFF7A3BFF, 0xFF1FB6C9, 0xFF3B5BFF};
    private final float[] starA = new float[STARS], starR = new float[STARS];
    private int lastQ = -1;

    @Override public void setSize(float cx, float cy, float r) {
        this.cx = cx; this.cy = cy; this.r = r;
        rnd.setSeed(48);
        for (int i = 0; i < STARS; i++) { starA[i] = rnd.nextFloat() * 6.283f; starR[i] = rnd.nextFloat() * 0.9f; }
        for (int i = 0; i < 3; i++) {
            blob[i] = new RadialGradient(0, 0, 1f, new int[]{blobCol[i] | 0xFF000000, 0x00FFFFFF & blobCol[i]},
                new float[]{0f, 1f}, Shader.TileMode.CLAMP);
        }
        clip.reset();
        clip.addCircle(cx, cy, r * 0.99f, Path.Direction.CW);
    }

    @Override public void drawRest(Frame f) {
        float speed = f.playing ? 1.7f : 0.5f;
        field(f, f.t * speed, 1f, 0f);
        if (f.playing) maybeSplash(f, f.t, 1.6f, true);
        p.setAlpha(255);
    }

    @Override public void drawTransition(Frame f) {
        float pr = f.progress;
        float stretch = 1f + 0.55f * (float) Math.sin(Math.PI * Fx.ph(pr, 0.12f, 0.88f));
        float speed = f.toPlaying ? 2.4f : 1.2f;
        field(f, f.t * speed + pr * 5f, stretch, pr);

        // ripples from the tap
        for (int i = 0; i < 2; i++) {
            float rp = Fx.ph(pr, 0.06f + i * 0.1f, 0.55f + i * 0.12f);
            if (rp <= 0f || rp >= 1f) continue;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1.5f, r * 0.05f * (1f - rp)));
            p.setColor(0xFFBFE9FF);
            p.setAlpha(Math.round(210 * (1f - rp)));
            f.c.drawCircle(f.cx, f.cy, f.r * (0.2f + 0.95f * Fx.ease(rp)), p);
        }

        // droplets: splash out on play, whirlpool in on pause
        int q = (int) (pr * 7f);
        if (q != lastQ) {
            lastQ = q;
            if (f.toPlaying) {
                f.pool.burst(f.cx, f.cy, f.r * 0.5f, f.r * 1.7f, 1f, 0xFFBFE9FF, f.r * 0.035f,
                    Math.round(8 * f.intensity), 2f, f.r * 0.2f);
            } else {
                for (int i = 0; i < 6; i++) {
                    float a = rnd.nextFloat() * 6.283f;
                    float d = f.r * (0.9f + rnd.nextFloat() * 0.35f);
                    float spd = f.r * (0.8f + rnd.nextFloat() * 0.6f);
                    // inward + tangential = whirlpool
                    float ix = -(float) Math.cos(a) * spd - (float) Math.sin(a) * spd * 0.6f;
                    float iy = -(float) Math.sin(a) * spd + (float) Math.cos(a) * spd * 0.6f;
                    f.pool.spawn(f.cx + (float) Math.cos(a) * d, f.cy + (float) Math.sin(a) * d,
                        ix, iy, 1f, 0xFF9BE8FF, f.r * 0.032f, 1.2f, 0f);
                }
            }
        }
        p.setAlpha(255);
        p.setStyle(Paint.Style.FILL);
    }

    /** The field: clipped nebula blobs orbiting (stretch = liquid pull), stars, ribbon. */
    private void field(Frame f, float t, float stretch, float pr) {
        Canvas c = f.c;
        int save = c.save();
        c.clipPath(clip);
        c.save();
        c.translate(cx, cy);
        c.scale(stretch, 2f - stretch); // stretch x, squash y = liquid pull
        for (int i = 0; i < 3; i++) {
            float a = t * (0.7f + i * 0.35f) + i * 2.1f;
            float d = r * (0.22f + 0.1f * i) * (1f + 0.4f * pr * (float) Math.sin(pr * 6.283f));
            float br = r * (0.75f + 0.12f * i);
            p.setShader(blob[i]);
            p.setAlpha(Math.round((i == 0 ? 150 : 120) * (0.6f + 0.4f * f.intensity)));
            c.save();
            c.translate((float) Math.cos(a) * d, (float) Math.sin(a) * d);
            c.scale(br, br);
            c.drawCircle(0, 0, 1f, p);
            c.restore();
        }
        p.setShader(null);
        // liquid ribbon: a sine band sweeping across
        ribbon.reset();
        float wob = 0.16f * r * (float) Math.sin(t * 1.7f);
        ribbon.moveTo(-r * 1.3f, wob);
        ribbon.quadTo(-r * 0.4f, wob - r * 0.45f, r * 0.3f, wob + r * 0.1f);
        ribbon.quadTo(r * 0.9f, wob + r * 0.5f, r * 1.4f, wob - r * 0.1f);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(r * 0.09f);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setColor(0xFFCFE0FF);
        p.setAlpha(70);
        c.drawPath(ribbon, p);
        c.restore();
        // stars (orbit slowly, twinkle)
        p.setStyle(Paint.Style.FILL);
        for (int i = 0; i < STARS; i++) {
            float a = starA[i] + t * 0.25f;
            float tw = 0.5f + 0.5f * (float) Math.sin(f.t * 3.5f + i * 2f);
            p.setColor(0xFFFFFFFF);
            p.setAlpha(Math.round(220 * tw));
            c.drawCircle((float) Math.cos(a) * starR[i] * r, (float) Math.sin(a) * starR[i] * r,
                r * (0.012f + 0.01f * tw), p);
        }
        c.restoreToCount(save);
        p.setAlpha(255);
    }

    private void maybeSplash(Frame f, float t, float rate, boolean outward) {
        int q = (int) (t * rate);
        if (q == lastQ) return;
        lastQ = q;
        f.pool.burst(f.cx, f.cy, f.r * 0.3f, f.r * 1.1f, 1.2f, 0xFF9BE8FF, f.r * 0.025f,
            Math.round(4 * f.intensity), 2.5f, f.r * 0.15f);
    }
}
