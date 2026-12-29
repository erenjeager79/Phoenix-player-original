// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.cinematic;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

/**
 * 16 — HOWLING_WOLF. Image-based (keyed howling wolf) over a moonlit scene. Rest: the wolf stands under a
 * pale moon with drifting fog and twinkling stars; while playing the moon brightens and the fog moves
 * faster. Play: the moon rises into place, stars burst across the sky and the wolf tilts its head back.
 * Pause: a thicker fog rolls over the scene, then clears back to the calm night.
 */
public final class HowlingWolfRenderer implements EffectRenderer {
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private float cx, cy, r;
    private Shader moonSh;
    private int lastT = -1;
    private final float[] starX = new float[10], starY = new float[10], starS = new float[10], starP = new float[10];

    @Override public void setSize(float cx, float cy, float r) {
        this.cx = cx; this.cy = cy; this.r = r;
        moonSh = new RadialGradient(0, 0, 1f, new int[]{0xE8F4FAFF, 0x66BFD8EE, 0x0035506E},
            new float[]{0f, 0.4f, 1f}, Shader.TileMode.CLAMP);
        java.util.Random rnd = new java.util.Random(161);
        for (int i = 0; i < starX.length; i++) {
            float a = rnd.nextFloat() * 6.283f;
            float d = 0.55f + rnd.nextFloat() * 0.45f;
            starX[i] = (float) Math.cos(a) * d;
            starY[i] = (float) Math.sin(a) * d * 0.85f;
            starS[i] = r * (0.012f + rnd.nextFloat() * 0.016f);
            starP[i] = rnd.nextFloat() * 6.283f;
        }
    }

    private void moon(Canvas c, float dx, float dy, float rad, int alpha) {
        p.setStyle(Paint.Style.FILL);
        p.setShader(moonSh);
        p.setAlpha(alpha);
        c.save();
        c.translate(cx + dx, cy + dy);
        c.scale(rad, rad);
        c.drawCircle(0, 0, 1f, p);
        c.restore();
        p.setShader(null);
        p.setAlpha(255);
    }

    private void img(Canvas c, Bitmap b, float scale, float alpha, float rot, float dx, float dy) {
        if (b == null || alpha <= 0.01f) return;
        float iw = b.getWidth(), ih = b.getHeight();
        float fit = (r * 1.94f) / Math.max(iw, ih);
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setAlpha(Math.round(255 * (alpha > 1f ? 1f : alpha)));
        c.save();
        c.translate(cx + dx, cy + dy);
        c.rotate(rot);
        float s = fit * scale;
        c.scale(s, s);
        c.drawBitmap(b, -iw / 2f, -ih / 2f, p);
        c.restore();
        p.setAlpha(255);
    }

    private void stars(Frame f, float bright) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFFFFFFF);
        for (int i = 0; i < starX.length; i++) {
            float tw = 0.55f + 0.45f * (float) Math.sin(f.t * 2.4f + starP[i]);
            p.setAlpha(Math.round(190 * tw * bright));
            f.c.drawCircle(cx + starX[i] * r, cy + starY[i] * r, starS[i], p);
        }
        p.setAlpha(255);
    }

    private void fog(Frame f, float phase, float alpha) {
        if (alpha <= 1f) return;
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFC9DCEA);
        p.setAlpha(Math.round(alpha));
        float drift = (float) Math.sin(phase) * r * 0.18f;
        rect.set(cx - r * 1.15f + drift, cy + r * 0.32f, cx + r * 1.15f + drift, cy + r * 0.78f);
        f.c.drawOval(rect, p);
        float drift2 = (float) Math.sin(phase * 0.7f + 2f) * r * 0.24f;
        rect.set(cx - r * 1.25f + drift2, cy + r * 0.55f, cx + r * 1.25f + drift2, cy + r * 1.05f);
        f.c.drawOval(rect, p);
        p.setAlpha(255);
    }

    @Override public void drawRest(Frame f) {
        int moonA = f.playing ? 165 : 115;
        moon(f.c, 0f, -r * 0.38f, r * 0.62f, moonA);
        stars(f, f.playing ? 1f : 0.75f);
        float rot = f.playing
            ? -4f + 2.5f * (float) Math.sin(f.t * 1.6f)
            : -3f;
        img(f.c, f.img, 1f, 1f, rot, 0f, r * 0.12f);
        fog(f, f.t * (f.playing ? 1.6f : 0.6f), f.playing ? 46 : 34);
        p.setAlpha(255);
    }

    @Override public void drawTransition(Frame f) {
        float pr = f.progress;
        Canvas c = f.c;
        if (f.toPlaying) {
            float rise = Fx.ease(Fx.ph(pr, 0f, 0.5f));           // moon rises into place
            float moonDy = Fx.lerp(r * 0.25f, -r * 0.38f, rise);
            moon(c, 0f, moonDy, r * (0.45f + 0.17f * rise), Math.round(70 + 95 * rise));
            stars(f, 1f);
            int q = (int) (pr * 5f);                             // star burst
            if (q != lastT) {
                lastT = q;
                f.pool.burst(cx, cy - r * 0.3f, r * 0.4f, r * 1.5f, 1.1f, 0xFFF2F8FF, r * 0.017f,
                    Math.round(9 * f.intensity), 2.2f, 0f);
            }
            float al = Fx.ph(pr, 0.1f, 0.4f);
            float rot = Fx.lerp(-10f, -3f, Fx.ease(Fx.ph(pr, 0.15f, 0.6f)));
            img(c, f.img, 1f, Math.max(al, 0.25f + 0.75f * al), rot, 0f, r * 0.12f);
            fog(f, f.t * 1.2f, 38);
        } else {
            float veil = (float) Math.sin(Math.PI * Fx.ph(pr, 0f, 1f)); // fog thickens then clears
            moon(c, 0f, -r * 0.38f, r * 0.62f, Math.round(115 - 35 * veil));
            stars(f, 1f - 0.4f * veil);
            img(c, f.img, 1f, 1f, -3f, 0f, r * 0.12f);
            fog(f, f.t * 1.2f, 34 + 70 * veil);
        }
        p.setAlpha(255);
        p.setStyle(Paint.Style.FILL);
    }
}
