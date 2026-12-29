// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import in.roomstage.player.cinematic.EffectLook;

/**
 * 0.4.19 effect tuning — the five knobs behind "Effect tuning", and the single place the rest of the drawing
 * code reads them from.
 *
 * <p>All five are stored as 0..200 % where **100 = the look the effects shipped with**, so the sliders can take
 * an effect down to nothing or push it past its shipped ceiling. Pure Java (no Android types) so the host test
 * suite can compile it and assert that every knob really reaches the renderers:
 *
 * <ul>
 *   <li>{@link #intensity} — glow / hot-core strength, ripple alpha, shear and jelly energy;</li>
 *   <li>{@link #brightness} — luminance of the palettes, haze and cores (darks stay dark);</li>
 *   <li>{@link #depth} — haze + contact-shadow strength and the front parallax mote layer;</li>
 *   <li>{@link #richness} — palette saturation (0 = near-monochrome, 2 = full dichroic);</li>
 *   <li>{@link #particles} — the density multiplier every burst and mote ring uses.</li>
 * </ul>
 */
public final class FxTuning {
    /** 100 % = as shipped. */
    public static final int DEFAULT = 100;

    /** 0..1 — 1 at the shipped look. */
    public static float intensity = 1f;
    /** 0..1 — 1 at the shipped look. */
    public static float brightness = 1f;
    /** 0..1 — 1 at the shipped look. */
    public static float depth = 1f;
    /** 0..1 — 1 at the shipped look. */
    public static float richness = 1f;
    /** 0..1 — 1 at the shipped look (× the pool's two-particle baseline). */
    public static float particles = 1f;

    private FxTuning() { }

    /** Push the five stored percentages in; retunes the effect palettes and the particle pool. */
    public static void apply(int intensityPct, int brightnessPct, int depthPct, int colourPct, int particlesPct) {
        intensity = clamp01to2(intensityPct);
        brightness = clamp01to2(brightnessPct);
        depth = clamp01to2(depthPct);
        richness = clamp01to2(colourPct);
        particles = clamp01to2(particlesPct);
        EffectLook.retune();
    }

    /** Back to the shipped look. */
    public static void reset() {
        apply(DEFAULT, DEFAULT, DEFAULT, DEFAULT, DEFAULT);
    }

    /** 0.4.32: 0…200 % → 0…2. It used to clamp at 100 even though the field is called 01to2, so the sliders above
     *  100 % did nothing at all — that is why "increase" looked like it was only for show. */
    private static float clamp01to2(int pct) {
        if (pct < 0) pct = 0;
        if (pct > 200) pct = 200;
        return pct / 100f;
    }

    /** Ink-style helper: a colour desaturated and brightened by the current knobs (used by the palettes). */
    public static int tuneColor(int rgb) {
        int r = (rgb >> 16) & 255, g = (rgb >> 8) & 255, b = rgb & 255;
        int l = (int) Math.round(0.299f * r + 0.587f * g + 0.114f * b);
        float k = richness * 1.35f;
        r = (int) Math.round(Math.min(255, Math.max(0, l + (r - l) * k) * brightness));
        g = (int) Math.round(Math.min(255, Math.max(0, l + (g - l) * k) * brightness));
        b = (int) Math.round(Math.min(255, Math.max(0, l + (b - l) * k) * brightness));
        return (r << 16) | (g << 8) | b;
    }
}
