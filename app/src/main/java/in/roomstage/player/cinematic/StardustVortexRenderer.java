// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.cinematic;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

/**
 * 20 — STARDUST_VORTEX. Pure canvas. Rest: seeded stars orbit the centre — a slow calm drift while paused,
 * a livelier spin while playing. Play: the stars spiral out of a tight glowing vortex into their calm
 * orbits with a flash at the release. Pause: they scatter wide, then gather back to the calm ring.
 */
public final class StardustVortexRenderer implements EffectRenderer {
    private static final int N = 24;
    private static final int[] COLS = {0xFFFFE082, 0xFFB9E3FF, 0xFFD8B4FE, 0xFFFFFFFF};
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private float cx, cy, r;
    private Shader coreSh;
    private final float[] sA = new float[N], sR = new float[N], sS = new float[N],
        sP = new float[N], sV = new float[N];
    private final int[] sC = new int[N];
    private int lastT = -1;

    @Override public void setSize(float cx, float cy, float r) {
        this.cx = cx; this.cy = cy; this.r = r;
        lastT = -1;
        coreSh = new RadialGradient(0, 0, 1f, new int[]{0x80FFFFFF, 0x307DD3FF, 0x00102038},
            new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP);
        java.util.Random rnd = new java.util.Random(201);
        for (int i = 0; i < N; i++) {
            sA[i] = rnd.nextFloat() * 6.283f;
            sR[i] = 0.3f + rnd.nextFloat() * 0.7f;
            sS[i] = r * (0.014f + rnd.nextFloat() * 0.02f);
            sP[i] = rnd.nextFloat() * 6.283f;
            sV[i] = 0.5f + rnd.nextFloat() * 0.9f;
            sC[i] = COLS[i % COLS.length];
        }
    }

    private void core(Canvas c, float rad, int alpha) {
        p.setStyle(Paint.Style.FILL);
        p.setShader(coreSh);
        p.setAlpha(alpha);
        c.save();
        c.translate(cx, cy);
        c.scale(rad, rad);
        c.drawCircle(0, 0, 1f, p);
        c.restore();
        p.setShader(null);
        p.setAlpha(255);
    }

    /** Draw the star field. radMul scales the orbits, extraSpin adds a spiral twist, bright scales alpha. */
    private void field(Frame f, float radMul, float extraSpin, float bright, float speed) {
        p.setStyle(Paint.Style.FILL);
        for (int i = 0; i < N; i++) {
            float a = sA[i] + f.t * sV[i] * speed + extraSpin;
            float d = r * sR[i] * radMul;
            float tw = 0.55f + 0.45f * (float) Math.sin(f.t * 2.6f + sP[i]);
            float rad = sS[i] * (0.75f + 0.5f * tw);
            p.setColor(sC[i]);
            p.setAlpha(Math.round(235 * tw * bright));
            f.c.drawCircle(cx + (float) Math.cos(a) * d, cy + (float) Math.sin(a) * d, rad, p);
            if (f.playing && speed > 1f && i % 4 == 0) {          // a few trails while lively
                p.setAlpha(Math.round(90 * tw * bright));
                f.c.drawCircle(cx + (float) Math.cos(a - 0.12f) * d, cy + (float) Math.sin(a - 0.12f) * d,
                    rad * 0.6f, p);
            }
        }
        p.setAlpha(255);
    }

    @Override public void drawRest(Frame f) {
        core(f.c, r * 0.9f, f.playing ? 95 : 60);
        field(f, 1f, 0f, f.playing ? 1f : 0.8f, f.playing ? 1.7f : 0.6f);
    }

    @Override public void drawTransition(Frame f) {
        float pr = f.progress;
        Canvas c = f.c;
        if (f.toPlaying) {
            float release = Fx.ease(Fx.ph(pr, 0f, 0.7f));         // tight vortex → calm orbits
            float radMul = Fx.lerp(0.18f, 1f, release);
            float spin = (1f - release) * 4.5f;
            float bright = 0.6f + 0.4f * release;
            core(c, r * (0.5f + 0.5f * release), Math.round(60 + 70 * release));
            field(f, radMul, spin, bright, 2.4f);
            float flash = Fx.ph(pr, 0.68f, 0.9f);                 // release flash (skipped when reduced)
            if (flash > 0f && flash < 1f && !f.reduced) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(2f, r * 0.09f * (1f - flash)));
                p.setColor(0xFFE0F2FE);
                p.setAlpha(Math.round(220 * (1f - flash)));
                c.drawCircle(cx, cy, r * (0.3f + 1.2f * Fx.ease(flash)), p);
            }
            int q = (int) (pr * 5f);
            if (q != lastT) {
                lastT = q;
                f.pool.burst(cx, cy, r * 0.3f, r * 1.3f, 0.9f, 0xFFFFE9A8, r * 0.017f,
                    Math.round(6 * f.intensity), 2.5f, 0f);
            }
        } else {
            float scat = (float) Math.sin(Math.PI * Fx.ph(pr, 0f, 1f)); // scatter out, gather back
            float radMul = 1f + 0.95f * scat;
            float bright = 1f - 0.55f * scat;
            core(c, r * 0.9f, Math.round(60 - 25 * scat));
            field(f, radMul, scat * 1.6f, Math.max(0.35f, bright * 0.9f), 1.1f);
        }
        p.setAlpha(255);
        p.setStyle(Paint.Style.FILL);
    }
}
