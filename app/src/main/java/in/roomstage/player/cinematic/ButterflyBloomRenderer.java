// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.cinematic;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

/**
 * 14 — BUTTERFLY_BLOOM. Image-based (keyed blue morpho). Rest: the butterfly drifts and sways with a slow
 * wing beat; while playing the flutter quickens. Play: it spirals up from below, settles with a shower of
 * blue sparkles. Pause: it flutters away above the button and fades, with the glow dimming behind it.
 */
public final class ButterflyBloomRenderer implements EffectRenderer {
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private float cx, cy, r;
    private Shader glowSh;
    private int lastQ = -1, lastT = -1;

    @Override public void setSize(float cx, float cy, float r) {
        this.cx = cx; this.cy = cy; this.r = r;
        lastQ = -1; lastT = -1;
        glowSh = new RadialGradient(0, 0, 1f, new int[]{0x5566D9FF, 0x1E2E7FD0, 0x000B1E40},
            new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
    }

    private void glow(Canvas c, float rad, int alpha) {
        p.setStyle(Paint.Style.FILL);
        p.setShader(glowSh);
        p.setAlpha(alpha);
        c.save();
        c.translate(cx, cy);
        c.scale(rad, rad);
        c.drawCircle(0, 0, 1f, p);
        c.restore();
        p.setShader(null);
        p.setAlpha(255);
    }

    private float flap, flapAmp;   // wing-beat state, set before each img() call

    private void img(Canvas c, Bitmap b, float scale, float alpha, float rot, float dx, float dy) {
        if (b == null || alpha <= 0.01f) return;
        float fit = (r * 1.85f) / Math.max(b.getWidth(), b.getHeight());
        WingFlap.draw(c, b, p, cx + dx, cy + dy, fit * scale, flap, flapAmp, alpha, rot);
    }

    @Override public void drawRest(Frame f) {
        // rapid two-harmonic flutter through the mesh deformer — livelier while playing
        flap = (float) Math.sin(f.t * (f.playing ? 4.6f : 2.8f));
        flapAmp = 20f;
        float dy = (float) Math.sin(f.t * (f.playing ? 2.2f : 1.4f)) * r * 0.07f;
        float rot = (float) Math.sin(f.t * (f.playing ? 1.7f : 1.1f)) * 6f;
        glow(f.c, r * (f.playing ? 1.1f : 0.98f), f.playing ? 115 : 80);
        img(f.c, f.img, 1f, 1f, rot, 0f, dy);
        if (f.playing) {
            int q = (int) (f.t * 3f);
            if (q != lastQ) {
                lastQ = q;
                f.pool.burst(cx, cy + dy, r * 0.1f, r * 0.55f, 0.9f, 0xFF8BE0FF, r * 0.016f,
                    Math.round(2 * f.intensity), 3f, r * 0.3f);
            }
        }
        p.setAlpha(255);
    }

    @Override public void drawTransition(Frame f) {
        float pr = f.progress;
        Canvas c = f.c;
        flap = (float) Math.sin(f.t * 4.6f) * 0.9f;               // steady flutter while flying
        flapAmp = 14f;
        if (f.toPlaying) {
            float fly = Fx.ease(Fx.ph(pr, 0f, 0.6f));             // spiral up from below
            float dx = (float) Math.cos(fly * 5.4f) * r * 0.8f * (1f - fly);
            float dy = Fx.lerp(r * 1.6f, 0f, fly);
            float rot = Fx.lerp(140f, 0f, fly);
            float al = Fx.ph(pr, 0f, 0.2f);
            glow(c, r * (0.55f + 0.55f * fly), Math.round(45 + 85 * fly));
            img(c, f.img, 1f, al, rot, dx, dy);
            int q = (int) (pr * 5f);                             // sparkle shower on landing
            if (q != lastT) {
                lastT = q;
                f.pool.burst(cx, cy, r * 0.25f, r * 1.2f, 1f, 0xFF9BE7FF, r * 0.018f,
                    Math.round(7 * f.intensity), 2.5f, r * 0.35f);
            }
        } else {
            float fly = Fx.ease(Fx.ph(pr, 0f, 0.75f));            // flutter away upward
            float dx = (float) Math.sin(fly * 4f) * r * 0.35f;
            float dy = Fx.lerp(0f, -r * 1.6f, fly);
            float rot = Fx.lerp(0f, -120f, fly);
            float al = 1f - Fx.ph(pr, 0.3f, 0.95f);
            glow(c, r * (1.05f - 0.45f * fly), Math.round(95 * (1f - 0.65f * fly)));
            img(c, f.img, 1f, al, rot, dx, dy);
        }
        p.setAlpha(255);
        p.setStyle(Paint.Style.FILL);
    }
}
