// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.cinematic;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

/**
 * 17 — FIREWORKS. Pure canvas. Rest: a night-sky glow with slow twinkling stars; while playing small
 * celebratory bursts pop at seeded positions. Play: three rockets bloom in sequence — expanding rings and
 * colourful particle bursts — finishing with a white finale ring. Pause: the last embers rain down and the
 * sky dims back to its calm twinkle.
 */
public final class FireworksRenderer implements EffectRenderer {
    private static final int[] COLORS = {0xFFFF5252, 0xFFFFD54F, 0x40C4FF, 0xB388FF, 0x69F0AE};
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private float cx, cy, r;
    private Shader skySh;
    private int lastQ = -1, lastT = -1, lastR = -1;
    private final float[] twX = new float[9], twY = new float[9], twP = new float[9];
    private final float[] launch = {0.05f, 0.3f, 0.55f};
    private final float[] lx = {-0.55f, 0.5f, -0.05f}, ly = {-0.5f, -0.62f, -0.72f};

    @Override public void setSize(float cx, float cy, float r) {
        this.cx = cx; this.cy = cy; this.r = r;
        lastQ = -1; lastT = -1; lastR = -1;
        skySh = new RadialGradient(0, 0, 1f, new int[]{0x2A2450, 0x141030, 0x05040E},
            new float[]{0f, 0.6f, 1f}, Shader.TileMode.CLAMP);
        java.util.Random rnd = new java.util.Random(171);
        for (int i = 0; i < twX.length; i++) {
            float a = rnd.nextFloat() * 6.283f;
            float d = 0.35f + rnd.nextFloat() * 0.65f;
            twX[i] = (float) Math.cos(a) * d;
            twY[i] = (float) Math.sin(a) * d;
            twP[i] = rnd.nextFloat() * 6.283f;
        }
    }

    private void sky(Canvas c, float rad, int alpha) {
        p.setStyle(Paint.Style.FILL);
        p.setShader(skySh);
        p.setAlpha(alpha);
        c.save();
        c.translate(cx, cy);
        c.scale(rad, rad);
        c.drawCircle(0, 0, 1f, p);
        c.restore();
        p.setShader(null);
        p.setAlpha(255);
    }

    private void twinkles(Frame f, float bright) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFFFFFFF);
        for (int i = 0; i < twX.length; i++) {
            float tw = 0.4f + 0.6f * (0.5f + 0.5f * (float) Math.sin(f.t * 1.8f + twP[i]));
            p.setAlpha(Math.round(170 * tw * bright));
            f.c.drawCircle(cx + twX[i] * r, cy + twY[i] * r, r * 0.02f, p);
        }
        p.setAlpha(255);
    }

    /** One firework bloom: expanding ring + particle burst, gated by its own 0..1 phase. */
    private void bloom(Frame f, float ph, float tx, float ty, int color) {
        if (ph <= 0f || ph >= 1f) return;
        Canvas c = f.c;
        float bx = cx + tx * r, by = cy + ty * r;
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(2f, r * 0.07f * (1f - ph)));
        p.setColor(color);
        p.setAlpha(Math.round(230 * (1f - ph)));
        c.drawCircle(bx, by, r * (0.08f + 0.55f * Fx.ease(ph)), p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        p.setAlpha(Math.round(200 * (1f - ph)));
        c.drawCircle(bx, by, r * 0.05f * (1f - ph) + r * 0.015f, p);
    }

    @Override public void drawRest(Frame f) {
        sky(f.c, r * 1.35f, 150);
        twinkles(f, f.playing ? 1f : 0.7f);
        if (f.playing) { // small celebratory pops at seeded positions
            int q = (int) (f.t * 1.4f);
            if (q != lastQ) {
                lastQ = q;
                int i = q % lx.length;
                f.pool.burst(cx + lx[i] * r, cy + ly[i] * r, r * 0.15f, r * 0.7f, 0.9f,
                    COLORS[q % COLORS.length], r * 0.02f, Math.round(9 * f.intensity), 2f, r * 0.4f);
            }
        }
        p.setAlpha(255);
    }

    @Override public void drawTransition(Frame f) {
        float pr = f.progress;
        Canvas c = f.c;
        sky(c, r * 1.35f, f.toPlaying ? 175 : 150);
        twinkles(f, f.toPlaying ? 1f : 0.7f);
        if (f.toPlaying) {
            for (int i = 0; i < launch.length; i++) {
                float ph = Fx.ph(pr, launch[i], launch[i] + 0.3f);
                bloom(f, ph, lx[i], ly[i], COLORS[i]);
                int q = (int) (ph * 6f);
                if (ph > 0.05f && ph < 0.9f && q != lastT + i * 10) {
                    // particle spray while the bloom is open (quantised per bloom)
                    if (lastT / 10 != i || lastT % 10 != q) {
                        lastT = i * 10 + q;
                        f.pool.burst(cx + lx[i] * r, cy + ly[i] * r, r * 0.2f, r * 1.1f, 1.1f,
                            COLORS[i], r * 0.022f, Math.round(10 * f.intensity), 2.4f, r * 0.55f);
                    }
                }
            }
            float fin = Fx.ph(pr, 0.82f, 1f);                    // white finale ring
            if (fin > 0f && fin < 1f) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(2f, r * 0.1f * (1f - fin)));
                p.setColor(0xFFFFFFFF);
                p.setAlpha(Math.round(235 * (1f - fin)));
                c.drawCircle(cx, cy, r * (0.3f + 1.2f * Fx.ease(fin)), p);
            }
        } else {
            int q = (int) (pr * 4f);                             // embers rain down
            if (q != lastR) {
                lastR = q;
                f.pool.burst(cx, cy - r * 0.3f, r * 0.2f, r * 0.9f, 1.3f, 0xFFFFC46B, r * 0.02f,
                    Math.round(8 * f.intensity), 1.8f, r * 1.1f);
            }
            float dim = Fx.ph(pr, 0f, 0.6f);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF05040E);
            p.setAlpha(Math.round(110 * dim));
            c.drawCircle(cx, cy, r * 1.4f, p);
        }
        p.setAlpha(255);
        p.setStyle(Paint.Style.FILL);
    }
}
