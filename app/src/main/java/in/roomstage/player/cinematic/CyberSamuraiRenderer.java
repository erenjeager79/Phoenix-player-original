// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.cinematic;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;

/**
 * 5 — CYBER_SAMURAI. Holographic scanlines over the button with rim electricity. Play: a bright katana slash
 * crosses at +45°, the old symbol splits into glowing fragments with brief RGB glitch offsets, anime speed
 * lines and electric arcs flash, then fragments reassemble. Pause: the same story with the slash at −45°.
 */
public final class CyberSamuraiRenderer implements EffectRenderer {
    private static final int FRAGS = 8, LINES = 10;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final android.graphics.RectF rect = new android.graphics.RectF();
    private final java.util.Random rnd = new java.util.Random(45);
    private float cx, cy, r;
    private Shader flashSh;
    private final float[] fa = new float[FRAGS], fd = new float[FRAGS], fs = new float[FRAGS];
    private int lastQ = -1;

    @Override public void setSize(float cx, float cy, float r) {
        this.cx = cx; this.cy = cy; this.r = r;
        rnd.setSeed(45);
        for (int i = 0; i < FRAGS; i++) {
            fa[i] = rnd.nextFloat() * 6.283f;
            fd[i] = r * (0.35f + rnd.nextFloat() * 0.55f);
            fs[i] = r * (0.05f + rnd.nextFloat() * 0.05f);
        }
        flashSh = new RadialGradient(0, 0, 1f, new int[]{0xFFFFFFFF, 0x66FFFFFF, 0x00FFFFFF},
            new float[]{0f, 0.4f, 1f}, Shader.TileMode.CLAMP);
    }

    @Override public void drawRest(Frame f) {
        Canvas c = f.c;
        ring(f, 0.85f);
        scanlines(f, f.t * (f.playing ? 26f : 9f), f.playing ? 46 : 26);
        if (f.playing) maybeArc(f, f.t, 1.4f);
        p.setAlpha(255);
    }

    @Override public void drawTransition(Frame f) {
        float pr = f.progress;
        Canvas c = f.c;
        float ang = f.toPlaying ? 45f : -45f; // different slash direction per direction
        float ca = (float) Math.cos(Math.toRadians(ang)), sa = (float) Math.sin(Math.toRadians(ang));

        ring(f, 1f);
        scanlines(f, f.t * 40f + pr * 60f, 60);

        // 1. anime speed lines (radial, inward)
        float sl = Fx.ph(pr, 0.08f, 0.45f);
        if (sl > 0f && sl < 1f) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setColor(0xFFFFFFFF);
            p.setAlpha(Math.round(190 * (float) Math.sin(Math.PI * sl)));
            p.setStrokeWidth(Math.max(1.5f, r * 0.02f));
            for (int i = 0; i < LINES; i++) {
                float a = i * 6.283f / LINES + 0.3f;
                float r0 = r * (1.05f - 0.35f * sl), r1 = r * 1.35f;
                c.drawLine(cx + (float) Math.cos(a) * r0, cy + (float) Math.sin(a) * r0,
                    cx + (float) Math.cos(a) * r1, cy + (float) Math.sin(a) * r1, p);
            }
        }

        // 2. the katana slash across the diagonal
        float slash = Fx.ph(pr, 0.12f, 0.5f);
        if (slash > 0f && slash < 1f) {
            float reach = r * 1.5f * Fx.ease(Math.min(1f, slash * 1.6f));
            float a = (float) Math.sin(Math.PI * Math.min(1f, slash * 1.25f));
            float x0 = cx - ca * reach, y0 = cy - sa * reach;
            float x1 = cx + ca * reach, y1 = cy + sa * reach;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setColor(0xFF7CFFEA);                       // holo glow
            p.setStrokeWidth(Math.max(2f, r * 0.16f));
            p.setAlpha(Math.round(90 * a));
            c.drawLine(x0, y0, x1, y1, p);
            p.setColor(0xFFFFFFFF);                       // white-hot edge
            p.setStrokeWidth(Math.max(1.5f, r * 0.05f));
            p.setAlpha(Math.round(255 * a));
            c.drawLine(x0, y0, x1, y1, p);
        }

        // 3. impact flash (skipped in reduced mode)
        float flash = Fx.ph(pr, 0.28f, 0.48f);
        if (flash > 0f && flash < 1f && !f.reduced) {
            p.setStyle(Paint.Style.FILL);
            p.setShader(flashSh);
            p.setAlpha(Math.round(200 * (float) Math.sin(Math.PI * flash) * (0.5f + 0.5f * f.intensity)));
            c.save();
            c.translate(cx, cy);
            c.scale(r * 1.2f, r * 1.2f);
            c.drawCircle(0, 0, 1f, p);
            c.restore();
            p.setShader(null);
        }

        // 4. fragments with RGB glitch, then reassembly
        float fly = Fx.ph(pr, 0.2f, 0.68f);
        float back = Fx.ph(pr, 0.62f, 0.96f);
        if (fly > 0f && back < 1f) {
            p.setStyle(Paint.Style.FILL);
            float spread = Fx.ease(fly) * (1f - Fx.ease(back));
            float slashPush = spread * r * 0.55f; // pushed perpendicular off the blade
            for (int i = 0; i < FRAGS; i++) {
                float off = fd[i] * spread;
                float x = cx + (float) Math.cos(fa[i]) * off - sa * slashPush * ((i % 2) * 2 - 1) * 0.6f;
                float y = cy + (float) Math.sin(fa[i]) * off + ca * slashPush * ((i % 2) * 2 - 1) * 0.6f;
                float sz = fs[i] * (1f - 0.35f * spread);
                int glitch = spread > 0.05f && !f.reduced ? 1 : 0;
                // RGB glitch: red copy and cyan copy offset a couple of px
                drawShard(c, x - 2.5f * glitch, y, sz, 0xFFFF3B5C, Math.round(160 * spread * (1f - back)), fa[i] + spread * 4f);
                drawShard(c, x + 2.5f * glitch, y, sz, 0xFF3BE8FF, Math.round(160 * spread * (1f - back)), fa[i] + spread * 4f);
                drawShard(c, x, y, sz, 0xFFE8FFFF, Math.round(240 * (1f - back)), fa[i] + spread * 4f);
            }
        }

        // 5. electric arcs during the cut
        maybeArc(f, f.t + pr * 8f, 0.4f);

        // settle: one last bright ring
        float settle = Fx.ph(pr, 0.85f, 1f);
        if (settle > 0f && settle < 1f) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1.5f, r * 0.04f * (1f - settle)));
            p.setColor(0xFF7CFFEA);
            p.setAlpha(Math.round(220 * (1f - settle)));
            c.drawCircle(cx, cy, r * (0.6f + 0.6f * settle), p);
        }
        p.setAlpha(255);
        p.setStyle(Paint.Style.FILL);
    }

    private void drawShard(Canvas c, float x, float y, float sz, int col, int alpha, float rot) {
        if (alpha <= 0) return;
        c.save();
        c.rotate((float) Math.toDegrees(rot), x, y);
        p.setColor(col);
        p.setAlpha(alpha);
        path.reset();
        path.moveTo(x - sz, y - sz * 0.6f);
        path.lineTo(x + sz, y - sz);
        path.lineTo(x + sz * 0.7f, y + sz);
        path.lineTo(x - sz * 0.8f, y + sz * 0.5f);
        path.close();
        c.drawPath(path, p);
        c.restore();
    }

    private void ring(Frame f, float glowMul) {
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1.5f, r * 0.035f));
        p.setColor(0xFF3BE8FF);
        p.setAlpha(Math.round(120 * glowMul));
        f.c.drawCircle(f.cx, f.cy, f.r * 0.98f, p);
        p.setAlpha(255);
    }

    private void scanlines(Frame f, float offset, int alpha) {
        // holographic scanlines clipped to the button circle
        int save = f.c.save();
        path.reset();
        path.addOval(f.cx - f.r * 0.98f, f.cy - f.r * 0.98f, f.cx + f.r * 0.98f, f.cy + f.r * 0.98f, Path.Direction.CW);
        f.c.clipPath(path);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1f, f.r * 0.014f));
        p.setColor(0xFF7CFFEA);
        float gap = f.r * 0.16f;
        float start = (offset % gap) - f.r;
        for (float y = f.cy - f.r + start; y < f.cy + f.r; y += gap) {
            p.setAlpha(alpha);
            f.c.drawLine(f.cx - f.r, y, f.cx + f.r, y, p);
        }
        f.c.restoreToCount(save);
        p.setAlpha(255);
    }

    private void maybeArc(Frame f, float t, float rate) {
        int q = (int) (t * rate);
        if (q == lastQ) return;
        lastQ = q;
        float a = rnd.nextFloat() * 6.283f;
        float r0 = f.r * 0.98f, r1 = f.r * 0.55f;
        Fx.bolt(rnd, path,
            f.cx + (float) Math.cos(a) * r0, f.cy + (float) Math.sin(a) * r0,
            f.cx + (float) Math.cos(a + 1.1f) * r1, f.cy + (float) Math.sin(a + 1.1f) * r1,
            f.r * 0.08f, 6);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1.5f, f.r * 0.022f));
        p.setColor(0xFF7CFFEA);
        p.setAlpha(Math.round(230 * (0.5f + 0.5f * f.intensity)));
        f.c.drawPath(path, p);
        p.setAlpha(255);
    }
}
