// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.cinematic;

/**
 * The cinematic play/pause effects. Order matches WaterOrbView.STYLE_NAMES[2..] (picker order), so style 2 is
 * ordinal 0 and style 22 (Plasma Shockwave, appended in 0.4.21) is ordinal 20.
 */
public enum EffectType {
    PHOENIX_ASCENSION(null), CELESTIAL_DRAGON(null), SUPERNOVA_PORTAL(null), ARCANE_SUMMONING(null),
    CYBER_SAMURAI(null), MECHANICAL_TITAN(null), PRISMATIC_CRYSTAL(null), LIQUID_GALAXY(null),
    STORM_GOD(null), KOI_SPIRIT(null),
    EAGLE_STRIKE("ic_eagle_fg"),
    /** 0.4.34: Tiger Roar (style 13) and Angel Wings (style 15) were removed. The two slots stay in the enum so that
     *  every ordinal — and with it every style number — keeps its meaning; they are never selectable and never drawn. */
    RETIRED_A(null), BUTTERFLY_BLOOM("ic_butterfly_fg"), RETIRED_B(null), HOWLING_WOLF("ic_wolf_fg"),
    FIREWORKS(null), LIGHTNING_STORM(null), AURORA_WAVES(null), STARDUST_VORTEX(null), MANDALA_SPIN(null),
    /** 0.4.21: pure-canvas Plasma Shockwave Ring (it used to be a Rive file that failed on device). */
    PLASMA_SHOCKWAVE(null);

    /** Keyed subject image in res/drawable-nodpi, or null for the pure-canvas effects. */
    public final String imageRes;

    EffectType(String imageRes) { this.imageRes = imageRes; }

    /**
     * WaterOrbView style → effect: styles 0/1 are the water orb and classic glass, style 2 is Phoenix (front),
     * the twenty 0.4.15 effects follow as styles 3..21 in picker order and style 22 is Plasma Shockwave.
     * 0.4.19 removed Abyssal Globe and Droplet Swarm, so every style after them shifted down — Prefs migrates
     * the stored index once (see StyleIndex).
     * The Iridescent orb (23) is not a cinematic effect and never routes here; any unknown style falls back
     * to Ascension.
     */
    public static EffectType forStyle(int style) {
        EffectType[] v = values();
        int i = style - 2;
        EffectType e = i >= 0 && i < v.length ? v[i] : PHOENIX_ASCENSION;
        return e.retired() ? PHOENIX_ASCENSION : e;
    }

    /** A number kept for compatibility whose effect no longer exists. */
    public boolean retired() { return this == RETIRED_A || this == RETIRED_B; }
}
