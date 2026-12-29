// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.cinematic;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

/**
 * 12 — EAGLE_STRIKE. Image-based (keyed bald eagle). Rest: the eagle hovers over a soft glow with a slow
 * bob and gentle rock; while playing the bob quickens and loose feathers drift down. Play: it dives in from
 * the top-left, strikes the centre with a shockwave ring and a feather burst, then settles. Pause: it lifts
 * off and flies out of frame while the ring folds inward.
 */
public final class EagleStrikeRenderer implements EffectRenderer {
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private float cx, cy, r;
    private Shader glowSh;
    private int lastQ = -1, lastT = -1;
    private float flap, flapAmp;   // wing-beat state, set before each img() call

    @Override public void setSize(float cx, float cy, float r) {
        this.cx = cx; this.cy = cy; this.r = r;
        lastQ = -1; lastT = -1;
        glowSh = new RadialGradient(0, 0, 1f, new int[]{0x669AD4FF, 0x224E90E0, 0x00123A66},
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

    private void img(Canvas c, Bitmap b, float scale, float alpha, float rot, float dx, float dy) {
        if (b == null || alpha <= 0.01f) return;
        float fit = (r * 2f) / Math.max(b.getWidth(), b.getHeight());
        WingFlap.draw(c, b, p, cx + dx, cy + dy, fit * scale, flap, flapAmp, alpha, rot);
    }

    @Override public void drawRest(Frame f) {
        flap = (float) Math.sin(f.t * (f.playing ? 3.4f : 2.1f)) * (f.playing ? 1f : 0.85f);
        flapAmp = 14f;
        float speed = f.playing ? 2.1f : 1.0f;
        float bob = (float) Math.sin(f.t * speed) * r * (f.playing ? 0.07f : 0.045f);
        float rock = (float) Math.sin(f.t * speed * 0.7f + 1f) * (f.playing ? 5f : 3f);
        glow(f.c, r * (f.playing ? 1.15f : 1f), f.playing ? 120 : 85);
        img(f.c, f.img, 1f, 1f, rock, 0f, bob);
        if (f.playing) { // loose feathers drifting down (deterministic quantised rate)
            int q = (int) (f.t * 2f);
            if (q != lastQ) {
                lastQ = q;
                f.pool.burst(cx, cy + r * 0.35f, r * 0.05f, r * 0.3f, 1.1f, 0xFFEAD9B4, r * 0.018f,
                    Math.round(2 * f.intensity), 2.5f, r * 0.45f);
            }
        }
        p.setAlpha(255);
    }

    @Override public void drawTransition(Frame f) {
        float pr = f.progress;
        Canvas c = f.c;
        flap = (float) Math.sin(f.t * 3.4f) * 0.9f;   // steady beat while flying in
        flapAmp = 9.8f;
        if (f.toPlaying) {
            float fly = Fx.ease(Fx.ph(pr, 0f, 0.55f));           // dive in from the top-left
            float dx = Fx.lerp(-r * 1.6f, 0f, fly);
            float dy = Fx.lerp(-r * 1.7f, 0f, fly);
            float sc = Fx.lerp(1.55f, 1f, fly);
            float rot = Fx.lerp(-30f, 0f, fly);
            float al = Fx.ph(pr, 0f, 0.2f);
            glow(c, r * (0.7f + 0.5f * fly), Math.round(60 + 90 * fly));
            img(c, f.img, sc, al, rot, dx, dy);
            float hit = Fx.ph(pr, 0.5f, 0.85f);                   // impact shockwave
            if (hit > 0f && hit < 1f) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(2f, r * 0.09f * (1f - hit)));
                p.setColor(0xFFDFF1FF);
                p.setAlpha(Math.round(230 * (1f - hit)));
                c.drawCircle(cx, cy, r * (0.35f + 1.1f * Fx.ease(hit)), p);
            }
            int q = (int) (pr * 5f);                              // feather burst on impact
            if (q != lastT) {
                lastT = q;
                f.pool.burst(cx, cy, r * 0.3f, r * 1.3f, 1f, 0xFFEAD9B4, r * 0.022f,
                    Math.round(8 * f.intensity), 2.2f, r * 0.5f);
            }
            float fl = Fx.ph(pr, 0.55f, 0.75f);                   // settle flash (skipped when reduced)
            if (fl > 0f && fl < 1f && !f.reduced) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(0xFFFFFFFF);
                p.setAlpha(Math.round(90 * (float) Math.sin(Math.PI * fl) * (0.4f + 0.6f * f.intensity)));
                c.drawCircle(cx, cy, r * 1.05f, p);
            }
        } else {
            float fly = Fx.ease(Fx.ph(pr, 0f, 0.7f));             // lift off and fly out
            float dx = Fx.lerp(0f, r * 1.5f, fly);
            float dy = Fx.lerp(0f, -r * 1.7f, fly);
            float sc = Fx.lerp(1f, 1.5f, fly);
            float rot = Fx.lerp(0f, 26f, fly);
            float al = 1f - Fx.ph(pr, 0.35f, 0.9f);
            glow(c, r * (1.1f - 0.4f * fly), Math.round(110 * (1f - 0.6f * fly)));
            img(c, f.img, sc, al, rot, dx, dy);
            float fold = Fx.ph(pr, 0.1f, 0.6f);                   // ring folds inward
            if (fold > 0f && fold < 1f) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(2f, r * 0.07f * (1f - fold)));
                p.setColor(0xFF9FC8E8);
                p.setAlpha(Math.round(200 * (1f - fold)));
                c.drawCircle(cx, cy, r * (0.9f - 0.55f * fold), p);
            }
        }
        p.setAlpha(255);
        p.setStyle(Paint.Style.FILL);
    }
}
