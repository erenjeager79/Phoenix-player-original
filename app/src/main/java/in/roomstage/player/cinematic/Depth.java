// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.cinematic;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

/**
 * The depth pass that makes the button read as a lit volume instead of a flat disc.
 *
 * <p>Behind the subject: a breathing haze in the effect's own deep/base tones plus a hotter inner core, so the
 * hero sits inside a pool of its own light. Under it: a contact shadow and a faint coloured reflection, which
 * is what stops the subject floating. In front of everything: a near parallax layer of motes whose size,
 * brightness and speed all follow their depth — near motes are big and fast with a soft halo, far ones are
 * small dim specks. That size/brightness/speed gradient is the 3D read.
 *
 * <p>Shaders are cached against (radius, look) and rebuilt only when either changes; the front layer is a
 * closed-form function of time, so it needs no state and allocates nothing per frame.
 */
public final class Depth {
    private static final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final RectF oval = new RectF();
    private static Shader haze, core;
    private static float builtR = -1f;
    private static EffectLook builtLook;

    private Depth() { }

    private static void ensure(float r, EffectLook l) {
        if (haze != null && builtR == r && builtLook == l) return;
        builtR = r;
        builtLook = l;
        haze = new RadialGradient(0f, 0f, r * 1.2f,
            new int[]{Fx.withAlpha(l.base, 96), Fx.withAlpha(l.deep, 78), 0x00000000},
            new float[]{0f, 0.6f, 1f}, Shader.TileMode.CLAMP);
        core = new RadialGradient(0f, 0f, r * 0.8f,
            new int[]{Fx.withAlpha(l.hot, 130), Fx.withAlpha(l.base, 54), 0x00000000},
            new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
    }

    /** Haze + hot core + contact shadow. Drawn before the renderer, so the subject sits in the light. */
    public static void back(Frame f, EffectLook l) {
        Canvas c = f.c;
        float cx = f.cx, cy = f.cy, r = f.r;
        ensure(r, l);
        float breathe = 1f + 0.045f * (float) Math.sin(f.t * (f.playing ? 1.7f : 1.1f));
        c.save();
        c.translate(cx, cy);
        c.scale(breathe, breathe);
        p.setStyle(Paint.Style.FILL);
        p.setShader(haze);
        p.setAlpha(Math.round(Math.min(255f, 255f * in.roomstage.player.FxTuning.depth * in.roomstage.player.FxTuning.brightness)));
        c.drawCircle(0f, 0f, 1f, p);
        p.setShader(core);
        c.drawCircle(0f, 0f, 1f, p);
        p.setShader(null);
        c.restore();

        // contact shadow: the subject is standing on something
        float sh = (f.reduced ? 52 : (f.playing ? 92 : 68)) * in.roomstage.player.FxTuning.depth;
        oval.set(cx - r * 0.62f, cy + r * 0.42f, cx + r * 0.62f, cy + r * 0.66f);
        p.setColor(0xFF000000);
        p.setAlpha(Math.round(sh));
        c.drawOval(oval, p);
        // faint coloured reflection of the subject
        oval.set(cx - r * 0.46f, cy + r * 0.5f, cx + r * 0.46f, cy + r * 0.72f);
        p.setColor(l.base);
        p.setAlpha(46);
        c.drawOval(oval, p);
        p.setAlpha(255);
    }

    /** Near parallax motes in front of the subject — perspective sized, depth-graded. */
    public static void front(Frame f, EffectLook l) {
        if (f.reduced) return;
        Canvas c = f.c;
        float cx = f.cx, cy = f.cy, r = f.r, t = f.t;
        int n = Math.round(l.motes * in.roomstage.player.FxTuning.depth
            * (0.35f + 0.65f * in.roomstage.player.FxTuning.particles));
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        for (int i = 0; i < n; i++) {
            float z = (i * 0.618034f) % 1f;                                  // 0 = far, 1 = near
            float ang = (float) (i * 2.399963f + t * (0.25f + 0.55f * (1f - z)));
            float rr = r * (0.28f + 0.75f * z) + r * 0.05f * (float) Math.sin(t * 0.9f + i * 1.7f);
            float x = cx + (float) Math.cos(ang) * rr;
            float y = cy + (float) Math.sin(ang) * rr * 0.92f;
            float sz = Math.max(0.8f, r * 0.016f * (0.35f + z * 1.5f)
                * (0.6f + 0.4f * in.roomstage.player.FxTuning.depth));
            float pulse = 0.5f + 0.5f * (float) Math.sin(t * (1.6f + z * 2.2f) + i * 0.9f);
            p.setColor(Fx.mix(l.hot, l.spec, z));
            p.setAlpha(Math.round((30 + 120 * z) * (0.45f + 0.55f * pulse) * (0.8f + 0.4f * f.intensity)));
            c.drawCircle(x, y, sz, p);
            if (z > 0.78f) {                                                 // near motes get a soft halo
                p.setColor(l.base);
                p.setAlpha(36);
                c.drawCircle(x, y, sz * 2.6f, p);
            }
        }
        p.setAlpha(255);
    }
}
