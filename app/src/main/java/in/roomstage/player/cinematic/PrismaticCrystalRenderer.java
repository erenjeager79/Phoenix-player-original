// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.cinematic;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.SweepGradient;

/**
 * 7 — PRISMATIC_CRYSTAL. A faceted crystal shell around the centre (hexagon + facets, rainbow sweep stroke,
 * refractive inner glow, twinkling vertices). Transition: it shatters into triangular shards that rotate, fly
 * outward, orbit briefly and reconstruct; a radial rainbow beam sweeps past and a refraction flash spikes.
 */
public final class PrismaticCrystalRenderer implements EffectRenderer {
    private static final int SHARDS = 10;
    private static final int[] HUE = {0xFF38E8FF, 0xFFFF4DD8, 0xFFFFD34D, 0xFF9B6BFF};
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path shell = new Path(), shardPath = new Path();
    private final java.util.Random rnd = new java.util.Random(47);
    private float cx, cy, r;
    private Shader sweepSh, innerSh;
    private final float[] sa = new float[SHARDS], sd = new float[SHARDS], sr = new float[SHARDS], ss = new float[SHARDS];
    private float[] verts = new float[12];

    @Override public void setSize(float cx, float cy, float r) {
        this.cx = cx; this.cy = cy; this.r = r;
        rnd.setSeed(47);
        for (int i = 0; i < SHARDS; i++) {
            sa[i] = i * 6.283f / SHARDS + rnd.nextFloat() * 0.3f;
            sd[i] = 0.55f + rnd.nextFloat() * 0.75f;
            sr[i] = (rnd.nextFloat() - 0.5f) * 420f;
            ss[i] = r * (0.07f + rnd.nextFloat() * 0.06f);
        }
        verts = new float[12];
        for (int i = 0; i < 6; i++) {
            float a = -1.5708f + i * 1.0472f;
            verts[i * 2] = (float) Math.cos(a) * r * 0.86f;
            verts[i * 2 + 1] = (float) Math.sin(a) * r * 0.86f;
        }
        sweepSh = new SweepGradient(cx, cy, HUE, null);
        innerSh = new RadialGradient(cx, cy, r * 0.85f, new int[]{0x30FFFFFF, 0x18FF4DD8, 0x0038E8FF},
            new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
    }

    @Override public void drawRest(Frame f) {
        Canvas c = f.c;
        float rot = f.t * (f.playing ? 14f : 4f);
        // refractive inner glow
        p.setStyle(Paint.Style.FILL);
        p.setShader(innerSh);
        p.setAlpha(f.playing ? 90 : 60);
        c.drawCircle(cx, cy, r * 0.9f, p);
        p.setShader(null);
        // shell + facets
        c.save();
        c.rotate(rot, cx, cy);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1.5f, r * 0.035f));
        p.setShader(sweepSh);
        p.setAlpha(235);
        shell.reset();
        shell.moveTo(cx + verts[0], cy + verts[1]);
        for (int i = 1; i < 6; i++) shell.lineTo(cx + verts[i * 2], cy + verts[i * 2 + 1]);
        shell.close();
        c.drawPath(shell, p);
        p.setStrokeWidth(Math.max(1f, r * 0.016f));
        p.setAlpha(150);
        for (int i = 0; i < 6; i++) { // facet lines: vertex → two neighbours' mid chords
            c.drawLine(cx + verts[i * 2], cy + verts[i * 2 + 1],
                cx - verts[i * 2] * 0.35f, cy - verts[i * 2 + 1] * 0.35f, p);
        }
        p.setShader(null);
        // vertex sparkles
        p.setStyle(Paint.Style.FILL);
        for (int i = 0; i < 6; i++) {
            float tw = 0.5f + 0.5f * (float) Math.sin(f.t * (f.playing ? 5f : 2.2f) + i * 1.7f);
            p.setColor(0xFFFFFFFF);
            p.setAlpha(Math.round(230 * tw));
            c.drawCircle(cx + verts[i * 2], cy + verts[i * 2 + 1], r * (0.02f + 0.014f * tw), p);
        }
        c.restore();
        p.setAlpha(255);
    }

    @Override public void drawTransition(Frame f) {
        float pr = f.progress;
        Canvas c = f.c;

        // rainbow beam sweep
        float beam = Fx.ph(pr, 0.18f, 0.68f);
        if (beam > 0f && beam < 1f && !f.reduced) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(r * 0.16f);
            p.setShader(sweepSh);
            p.setAlpha(Math.round(120 * (float) Math.sin(Math.PI * beam)));
            c.save();
            c.rotate(beam * 540f, cx, cy);
            c.drawArc(cx - r * 1.15f, cy - r * 1.15f, cx + r * 1.15f, cy + r * 1.15f, 0, 110, false, p);
            c.restore();
            p.setShader(null);
        }

        // shatter → orbit → reconstruct
        float fly = Fx.ph(pr, 0.12f, 0.58f);
        float back = Fx.ph(pr, 0.6f, 0.96f);
        float orbit = (float) Math.sin(Math.PI * Fx.ph(pr, 0.35f, 0.75f));
        float spread = Fx.ease(fly) * (1f - Fx.ease(back));
        if (fly > 0f && back < 1f) {
            p.setStyle(Paint.Style.FILL);
            for (int i = 0; i < SHARDS; i++) {
                float d = r * sd[i] * spread + r * 0.75f * Fx.ease(fly) * (1f - Fx.ease(back)) * 0f;
                float tang = orbit * 0.5f;
                float a = sa[i] + tang;
                float x = cx + (float) Math.cos(a) * d;
                float y = cy + (float) Math.sin(a) * d;
                float rot = sr[i] * spread;
                float sz = ss[i];
                c.save();
                c.rotate(rot, x, y);
                shardPath.reset();
                shardPath.moveTo(x, y - sz);
                shardPath.lineTo(x + sz * 0.9f, y + sz * 0.7f);
                shardPath.lineTo(x - sz * 0.9f, y + sz * 0.6f);
                shardPath.close();
                p.setColor(HUE[i % HUE.length]);
                p.setAlpha(Math.round(245 * Math.max(0.25f, 1f - back)));
                c.drawPath(shardPath, p);
                // sparkle edge
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(1f, r * 0.012f));
                p.setColor(0xFFFFFFFF);
                p.setAlpha(Math.round(170 * (1f - back)));
                c.drawPath(shardPath, p);
                p.setStyle(Paint.Style.FILL);
                c.restore();
            }
        }

        // refraction flash at the break (skipped when reduced)
        float flash = Fx.ph(pr, 0.25f, 0.5f);
        if (flash > 0f && flash < 1f && !f.reduced) {
            p.setStyle(Paint.Style.FILL);
            p.setShader(innerSh);
            p.setAlpha(Math.round(200 * (float) Math.sin(Math.PI * flash) * (0.5f + 0.5f * f.intensity)));
            c.drawCircle(cx, cy, r * 0.95f, p);
            p.setShader(null);
        }
        p.setAlpha(255);
        p.setStyle(Paint.Style.FILL);
    }
}
