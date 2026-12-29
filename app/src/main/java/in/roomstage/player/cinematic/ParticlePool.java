// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.cinematic;

import android.graphics.Canvas;
import android.graphics.Paint;

import java.util.Random;

/**
 * Fixed-capacity reusable particle ring (spec: reuse particles, remove inactive, no per-frame allocation).
 * Round-robin slot allocation; a dead particle (age ≥ max) is simply overwritten by the next spawn.
 * The Random is seeded, so every transition of an effect spawns the same deterministic pattern.
 */
public final class ParticlePool {
    public static final int N = 460;

    /** Baseline density: two particles per requested one. The live value scales with the tuning knob. */
    public static final float BASE_DENSITY = 2f;

    private final float[] x = new float[N], y = new float[N], vx = new float[N], vy = new float[N];
    private final float[] age = new float[N], max = new float[N], size = new float[N];
    private final float[] drag = new float[N], grav = new float[N];
    private final int[] col = new int[N];
    private int cur;
    private final Random rnd = new Random(90210);

    public Random rnd() { return rnd; }

    public void clear() {
        for (int i = 0; i < N; i++) { age[i] = 0; max[i] = 0; }
        cur = 0;
    }

    private int slot() {
        for (int i = 0; i < N; i++) {
            int k = (cur + i) % N;
            if (age[k] >= max[k]) { cur = (k + 1) % N; return k; }
        }
        int k = cur; // full: overwrite oldest
        cur = (cur + 1) % N;
        return k;
    }

    /** rgb = colour without alpha (the fade supplies it); drag = damping /s (0 = none); grav = px/s² downward. */
    public void spawn(float px, float py, float pvx, float pvy, float life, int rgb, float psz, float pdrag, float pgrav) {
        int k = slot();
        x[k] = px; y[k] = py; vx[k] = pvx; vy[k] = pvy;
        age[k] = 0; max[k] = life; size[k] = psz;
        drag[k] = pdrag; grav[k] = pgrav; col[k] = rgb & 0xFFFFFF;
    }

    /** Radial burst of `count` particles (ring allocation keeps it allocation-free). */
    public void burst(float px, float py, float spdMin, float spdMax, float life, int rgb, float psz, int count, float pdrag, float pgrav) {
        int n = Math.max(1, Math.round(count * BASE_DENSITY * in.roomstage.player.FxTuning.particles));
        for (int i = 0; i < n; i++) {
            float a = rnd.nextFloat() * 6.2831853f;
            float s = spdMin + rnd.nextFloat() * (spdMax - spdMin);
            // wider size/life spread so a burst reads as depth, not a row of identical dots
            float lifeK = 0.6f + rnd.nextFloat() * 0.85f;
            float sizeK = 0.55f + rnd.nextFloat() * 0.95f;
            if (rnd.nextFloat() < 0.08f) sizeK *= 1.9f;    // a few hero sparks
            spawn(px, py, (float) Math.cos(a) * s, (float) Math.sin(a) * s,
                life * lifeK, rgb, psz * sizeK, pdrag, pgrav);
        }
    }

    public void step(float dt) {
        for (int i = 0; i < N; i++) {
            if (age[i] >= max[i]) continue;
            age[i] += dt;
            if (age[i] >= max[i]) continue;
            x[i] += vx[i] * dt;
            y[i] += vy[i] * dt;
            vx[i] -= vx[i] * drag[i] * dt;
            vy[i] -= vy[i] * drag[i] * dt + grav[i] * dt;
        }
    }

    /** Shared paint: colour per particle, alpha = fade curve (sinusoidal in/out), slight shrink over life. */
    public void draw(Canvas c, Paint p) {
        for (int i = 0; i < N; i++) {
            if (age[i] >= max[i]) continue;
            float k = age[i] / max[i];
            float a = (float) Math.sin(Math.PI * k);
            if (a <= 0.02f) continue;
            p.setColor(col[i] | 0xFF000000);
            p.setAlpha(Math.round(a * 255));
            c.drawCircle(x[i], y[i], size[i] * (1f - 0.35f * k), p);
        }
        p.setAlpha(255);
    }
}
