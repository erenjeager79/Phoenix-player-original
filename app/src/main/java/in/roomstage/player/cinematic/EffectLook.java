// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.cinematic;

/**
 * One row per effect: the physics model its ripple and depth layers use, plus a four-stop palette
 * (deep shadow → base → hot accent → specular white). Deliberately hand-tuned per effect so no two
 * effects share the same wave behaviour and colour recipe — a koi ripples like ink in water, the wolf
 * like frost, the storm like electricity.
 */
public final class EffectLook {

    /** Ripple physics — each model is its own maths, not a recolour of one ring. */
    public enum Model {
        WATER,      // crest + trailing trough + caustic shimmer
        FLAME,      // ragged licking arcs, hot at the crest, wisps behind
        SHOCK,      // hard white front + dust ring behind
        ELECTRIC,   // tick ring + forked micro-arcs off the crest
        INK,        // soft diffusion: many faint wide strokes
        FROST,      // crystal ticks pointing outward, cold, snow motes
        RUNIC,      // dashed glyph ring, rotating
        SCAN,       // digital sweep segment + block steps
        DUST,       // ring made of motes, shedding outward
        FACETED,    // polygon ring, dispersion hues per segment
        ORBITAL,    // spiral-modulated radius, orbital dust
        POLLEN,     // slow floating motes, harmonic drift
        HOLY,       // triple soft halo + god rays
        CURTAIN     // half-circle curtain arcs, aurora fall
    }

    public final Model model;
    /** Shipped palette (never mutated) and the tuned palette the renderers actually read. */
    private final int oDeep, oBase, oHot, oSpec;
    public int deep, base, hot, spec;
    /** Ring period in seconds at full playback speed. */
    public final float period;
    /** Front parallax mote count (the near layer that sells depth). */
    public final int motes;

    private EffectLook(Model model, int deep, int base, int hot, int spec, float period, int motes) {
        this.model = model;
        this.oDeep = deep; this.oBase = base; this.oHot = hot; this.oSpec = spec;
        this.deep = deep; this.base = base; this.hot = hot; this.spec = spec;
        this.period = period;
        this.motes = motes;
    }

    /** Order must match {@link EffectType#values()}. */
    private static final EffectLook[] T = {
        // PHOENIX_ASCENSION
        new EffectLook(Model.FLAME, 0x2A0A02, 0xFF7A1E, 0xFFC24D, 0xFFFFFFF0, 1.9f, 30),
        // CELESTIAL_DRAGON
        new EffectLook(Model.RUNIC, 0x03261E, 0x1FA97A, 0x7FE6C0, 0xEFFFF7, 2.6f, 24),
        // SUPERNOVA_PORTAL
        new EffectLook(Model.SHOCK, 0x1A0230, 0x7A2BFF, 0xFF6BD6, 0xFFFFFF, 1.7f, 34),
        // ARCANE_SUMMONING
        new EffectLook(Model.RUNIC, 0x12052E, 0x5B3BFF, 0xB79BFF, 0xF2ECFF, 2.9f, 26),
        // CYBER_SAMURAI
        new EffectLook(Model.SCAN, 0x001019, 0x00D0FF, 0x9BF6FF, 0xFFFFFF, 1.5f, 22),
        // MECHANICAL_TITAN
        new EffectLook(Model.DUST, 0x140F0A, 0x9A6B2E, 0xE8B45A, 0xFFF3D6, 2.8f, 18),
        // PRISMATIC_CRYSTAL
        new EffectLook(Model.FACETED, 0x0A1030, 0x39A9FF, 0xFF7AE0, 0xFFFFFF, 2.4f, 28),
        // LIQUID_GALAXY
        new EffectLook(Model.ORBITAL, 0x05010F, 0x3B1E8C, 0xFF5CF0, 0xFFF3FF, 3.1f, 36),
        // STORM_GOD
        new EffectLook(Model.ELECTRIC, 0x060914, 0x2E6BFF, 0x9BC8FF, 0xFFFFFF, 1.5f, 30),
        // KOI_SPIRIT
        new EffectLook(Model.INK, 0x02121F, 0x2E9BFF, 0xFFD98A, 0xFFFFFF, 2.5f, 26),
        // EAGLE_STRIKE
        new EffectLook(Model.DUST, 0x120C05, 0xB07B2E, 0xEAD9B4, 0xFFFFFF, 2.1f, 24),
        // RETIRED_A — was Tiger Roar; the slot stays so the look table keeps its ordinals (0.4.34)
        new EffectLook(Model.SHOCK, 0x1A0A00, 0xE0631A, 0xFFC35A, 0xFFF2D0, 1.8f, 28),
        // BUTTERFLY_BLOOM
        new EffectLook(Model.POLLEN, 0x03101A, 0x2FA8FF, 0x8BE0FF, 0xFFFFFF, 2.4f, 30),
        // RETIRED_B — was Angel Wings; the slot stays so the look table keeps its ordinals (0.4.34)
        new EffectLook(Model.HOLY, 0x1A1508, 0xFFD24D, 0xFFF3B0, 0xFFFFFF, 3f, 26),
        // HOWLING_WOLF
        new EffectLook(Model.FROST, 0x040A14, 0x2E5B8C, 0x9BD8FF, 0xFFFFFF, 2.6f, 34),
        // FIREWORKS
        new EffectLook(Model.DUST, 0x14030A, 0xFF3B6B, 0xFFC46B, 0xFFFFFF, 1.6f, 36),
        // LIGHTNING_STORM
        new EffectLook(Model.ELECTRIC, 0x050A16, 0x4B7BFF, 0xB9D4FF, 0xFFFFFF, 1.4f, 30),
        // AURORA_WAVES
        new EffectLook(Model.CURTAIN, 0x02141A, 0x1FE0A0, 0x7BFFD0, 0xEFFFFA, 3.4f, 24),
        // STARDUST_VORTEX
        new EffectLook(Model.ORBITAL, 0x0A0616, 0x7A5CFF, 0xC7B6FF, 0xFFFFFF, 3.2f, 38),
        // MANDALA_SPIN
        new EffectLook(Model.RUNIC, 0x1A0A12, 0xFF5C8C, 0xFFC46B, 0xFFFFFF, 2.2f, 24),
        // PLASMA_SHOCKWAVE (0.4.21)
        new EffectLook(Model.SHOCK, 0x12002A, 0x8A2BFF, 0xFF7BE0, 0xFFFFFF, 1.6f, 32)
    };

    /**
     * 0.4.19: colour richness and brightness are applied to every palette in place. Called once at startup and
     * again whenever the Effect tuning sliders move — the renderers then just read {@link #base} etc.
     */
    public static void retune() {
        for (EffectLook l : T) {
            l.deep = in.roomstage.player.FxTuning.tuneColor(l.oDeep);
            l.base = in.roomstage.player.FxTuning.tuneColor(l.oBase);
            l.hot = in.roomstage.player.FxTuning.tuneColor(l.oHot);
            l.spec = l.oSpec;   // the specular white stays white, whatever the knobs say
        }
    }

    public static EffectLook of(EffectType e) {
        int i = e == null ? 0 : e.ordinal();
        return T[i >= 0 && i < T.length ? i : 0];
    }

    public static int size() { return T.length; }
}
