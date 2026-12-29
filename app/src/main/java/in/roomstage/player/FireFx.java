// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;

import in.roomstage.player.cinematic.WingFlap;

import java.util.Random;

/**
 * The resting painter for the <b>Phoenix (front)</b> play-button style (WaterOrbView styles beyond orb / glass):
 * the app's own logo ({@code ic_phoenix_fg}) luminance-keyed off its black background (the blue-violet vignette
 * vetoed) and recoloured to the {@link FxTheme} ramp — it breathes, embers rise off the wings, sparkles twinkle
 * at fixed feather points and a soft glow pulses behind it.
 *
 * <p>The other button styles are the cinematic effects ({@code in.roomstage.player.cinematic}), which own their
 * own rest + transition rendering; this class paints only the front bird's rest state. Transition for the front
 * style is Phoenix Ascension ({@code PhoenixAscensionRenderer}), which reveals this same keyed logo — grab it
 * with {@link #bird()}.
 *
 * <p>Contract (same as {@link WaterOrb}): built once per size / palette, then one draw per frame while the button
 * is visible — cached shaders, flat float arrays for particles, no per-frame allocation, no timers. The view owns
 * the clock, the press squeeze and the ripple start; this class only paints.
 */
final class FireFx {
    private final float cx, cy, r;
    private final FxTheme th;

    private Bitmap bird;                       // keyed + recoloured logo (view owns the source)
    private final Paint birdP = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint glowP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lineP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sparkP = new Paint(Paint.ANTI_ALIAS_FLAG);

    private Shader glowSh;

    /** Particles: {x, y, vx, vy, age, maxAge, size, phase}. */
    private final float[][] embers = new float[16][];
    private final Random rnd = new Random(77);

    /** Fixed sparkle points over the front bird, in half-box units around the bird centre. */
    private static final float[][] SPARKS = {{-0.34f, -0.30f}, {0.34f, -0.30f}, {-0.46f, 0.02f}, {0.46f, 0.02f}, {0f, -0.46f}};

    FireFx(int style, int w, int h, float bodyR, FxTheme theme, Bitmap logo) {
        this.cx = w / 2f;
        this.cy = h / 2f;
        this.r = bodyR;
        this.th = theme;
        build(logo);
    }

    /** The keyed phoenix logo this style rests on (Phoenix Ascension reveals the same art). */
    Bitmap bird() { return bird; }

    private void build(Bitmap logo) {
        int core = th.c[0], body = th.c[1], deep = th.c[2];
        glowSh = new RadialGradient(cx, cy, r * 1.30f,
            new int[]{UiTheme.withAlpha(th.c[4], 0), UiTheme.withAlpha(th.c[4], 0), UiTheme.withAlpha(th.c[4], 0x66), UiTheme.withAlpha(th.c[4], 0)},
            new float[]{0f, 0.66f, 0.82f, 1f}, Shader.TileMode.CLAMP);
        fillP.setStyle(Paint.Style.FILL);
        lineP.setStyle(Paint.Style.STROKE);
        lineP.setStrokeCap(Paint.Cap.ROUND);
        sparkP.setStyle(Paint.Style.FILL);
        if (logo != null) bird = key(logo);
        seedParticles();
    }

    /** The logo, keyed off its black background and recoloured along the palette ramp (brightness drives the ramp). */
    private Bitmap key(Bitmap src) {
        int n = Math.max(64, Math.round(2f * r * 0.98f));
        Bitmap scaled = src.getWidth() == n ? src : Bitmap.createScaledBitmap(src, n, n, true);
        int[] px = new int[n * n];
        scaled.getPixels(px, 0, n, 0, 0, n, n);
        int core = th.c[0], body = th.c[1], deep = th.c[2];
        for (int i = 0; i < px.length; i++) {
            int p = px[i];
            int rr = (p >> 16) & 255, gg = (p >> 8) & 255, bb = p & 255;
            int mx = Math.max(rr, Math.max(gg, bb));
            // the logo's purple vignette is blue-dominant; the fire never is — veto it away
            if ((bb > rr + 8 && bb > gg + 8) || mx < 20) { px[i] = 0; continue; }
            int a = smooth(20, 58, mx);
            float L = mx / 255f;
            int col = L < 0.55f ? UiTheme.mix(deep, body, L / 0.55f) : UiTheme.mix(body, core, (L - 0.55f) / 0.45f);
            px[i] = (a << 24) | (col & 0xFFFFFF);
        }
        Bitmap out = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        out.setPixels(px, 0, n, 0, 0, n, n);
        if (scaled != src) scaled.recycle();
        return out;
    }

    private static int smooth(int lo, int hi, int v) {
        if (v <= lo) return 0;
        if (v >= hi) return 255;
        float f = (v - lo) / (float) (hi - lo);
        return Math.round(f * f * (3 - 2 * f) * 255);
    }

    private void seedParticles() {
        for (int i = 0; i < embers.length; i++) { embers[i] = new float[8]; resetEmber(embers[i], true); }
    }

    /** Embers off the wings, rising with a curl. */
    private void resetEmber(float[] p, boolean anywhere) {
        p[0] = cx + (rnd.nextFloat() - 0.5f) * r * 1.6f;
        p[1] = cy + (0.05f + rnd.nextFloat() * 0.65f) * r;
        p[2] = (rnd.nextFloat() - 0.5f) * r * 0.14f;
        p[3] = -(0.22f + rnd.nextFloat() * 0.36f) * r;
        p[4] = anywhere ? rnd.nextFloat() * 1.6f : 0f;
        p[5] = 1.4f + rnd.nextFloat() * 1.6f;
        p[6] = r * (0.016f + rnd.nextFloat() * 0.024f);
        p[7] = rnd.nextFloat() * 6.283f;
    }

    // ------------------------------------------------------------------ frame
    void draw(Canvas c, float t, float dt, boolean playing, long now, long rippleStartMs) {
        drawFront(c, t, dt, playing);
        drawRipple(c, now, rippleStartMs);
    }

    /** Two expanding rings after every tap / play-pause toggle (0.7 s, fading out) — the orb's contract, fire colours. */
    private void drawRipple(Canvas c, long now, long rippleStartMs) {
        if (rippleStartMs == 0) return;
        float age = (now - rippleStartMs) / 700f;
        if (age >= 1f) return;
        lineP.setColor(th.c[0]);
        lineP.setStrokeWidth(Math.max(1.5f, r * 0.045f));
        for (int i = 0; i < 2; i++) {
            float a = age - i * 0.18f;
            if (a < 0f || a > 1f) continue;
            lineP.setAlpha(Math.round(150 * (1 - a)));
            c.drawCircle(cx, cy, r * (0.55f + 0.55f * a), lineP);
        }
        lineP.setAlpha(255);
    }

    // ------------------------------------------------------------------ Phoenix (front)
    private void drawFront(Canvas c, float t, float dt, boolean playing) {
        if (bird == null) return;
        // glow behind: slow pulse
        glowP.setShader(glowSh);
        glowP.setAlpha(Math.round(90f + 45f * (0.5f + 0.5f * (float) Math.sin(t * 1.4f))));
        c.drawCircle(cx, cy, r * (1.28f + 0.03f * (float) Math.sin(t * 1.4f)), glowP);
        // the bird: gentle breathing, alpha flicker (faster while playing = the fire is alive)
        float breathe = 1.05f + 0.014f * (float) Math.sin(t * 2.2f);
        float n = bird.getWidth();
        // wing flap: the keyed logo bends up/down around its body through the mesh deformer
        float flap = (float) Math.sin(t * (playing ? 3.2f : 2f)) * (playing ? 1f : 0.85f);
        birdP.setAlpha(240 + Math.round(15 * (float) Math.sin(t * 3.1f)));
        WingFlap.draw(c, bird, birdP, cx, cy - r * 0.04f, breathe, flap, 12f,
            birdP.getAlpha() / 255f, 0f);
        stepEmbers(c, t, dt, 0.6f);
        // sparkles twinkling at fixed feather points
        sparkP.setColor(th.c[0]);
        for (int i = 0; i < SPARKS.length; i++) {
            float a = (float) Math.max(0, Math.sin(t * 2.4f + i * 1.7f));
            if (a < 0.05f) continue;
            float sx = cx + SPARKS[i][0] * n * 0.5f, sy = cy - r * 0.04f + SPARKS[i][1] * n * 0.5f;
            sparkP.setAlpha(Math.round(a * 210));
            float sr = r * (0.020f + 0.012f * a);
            c.drawCircle(sx, sy, sr, sparkP);
            sparkP.setAlpha(Math.round(a * 90));
            c.drawCircle(sx, sy, sr * 2.4f, sparkP);
        }
        sparkP.setAlpha(255);
    }

    // ------------------------------------------------------------------ particles
    private void stepEmbers(Canvas c, float t, float dt, float gain) {
        sparkP.setColor(th.c[3]);
        for (float[] p : embers) {
            p[4] += dt;
            if (p[4] >= p[5]) resetEmber(p, false);
            p[0] += p[2] * dt;
            p[1] += p[3] * dt;
            p[0] += (float) Math.sin(t * 2.6f + p[7]) * r * 0.10f * dt; // curl
            float k = p[4] / p[5];
            float a = (float) Math.sin(Math.PI * Math.min(1f, k));
            if (a <= 0.02f) continue;
            sparkP.setAlpha(Math.round(a * 200 * gain));
            c.drawCircle(p[0], p[1], p[6] * (1f - 0.4f * k), sparkP);
        }
        sparkP.setAlpha(255);
    }
}
