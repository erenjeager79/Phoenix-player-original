// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

/**
 * 0.4.10 fire palette for the Phoenix (front) play-button style (the flying + ember styles are gone; the
 * cinematic effects carry their own colours). Five slots: {@code core} (the hottest colour), {@code body},
 * {@code deep}, {@code spark} and {@code glow}. Preset-driven like {@link OrbTheme}, stored in Prefs
 * ({@code fxPalette0}) as an {@code FX1|name|hex…} code; a damaged or missing code gives the gold-fire default,
 * so an upgrade never changes the button.
 *
 * <p>{@link #live} is read when the button is styled; {@link WaterOrbView#themeChanged()} re-applies it to the live
 * button. Pure Java — host-tested (encode / decode round trip, presets, defaults).
 */
public final class FxTheme {
    /** Slots: core (hottest), body, deep, spark, glow. */
    public static final String[] SLOT_NAMES = {"Core (hottest)", "Body", "Deep", "Spark", "Glow"};
    public static final String[] PRESET_NAMES = {"Gold fire", "Blue fire", "Rose fire", "Green fire"};

    public String name = PRESET_NAMES[0];
    public int[] c = {0xFFFFE9A8, 0xFFFF8A1E, 0xFF8A1E06, 0xFFFFC24D, 0xFFFFB347};

    /** The live palettes: index 0 = Phoenix front (the only fire palette left). */
    public static volatile FxTheme[] live = {preset(0)};

    public FxTheme copy() {
        FxTheme t = new FxTheme();
        t.name = name;
        t.c = c.clone();
        return t;
    }

    public int slot(int i) { return c[i >= 0 && i <= 4 ? i : 0]; }

    public void slot(int i, int color) {
        c[i >= 0 && i <= 4 ? i : 0] = color | 0xFF000000;
        name = "Custom";
    }

    // ------------------------------------------------------------------ presets
    public static FxTheme preset(int i) {
        FxTheme t = new FxTheme();
        if (i == 1) { // blue fire — the classic gas-flame inversion
            t.name = PRESET_NAMES[1];
            t.c = new int[]{0xFFE4F7FF, 0xFF3FA9FF, 0xFF0B2E6B, 0xFF9BD8FF, 0xFF5AB8FF};
        } else if (i == 2) { // rose fire
            t.name = PRESET_NAMES[2];
            t.c = new int[]{0xFFFFE1EE, 0xFFFF4D8A, 0xFF7A0B33, 0xFFFFA3C4, 0xFFFF7AAE};
        } else if (i == 3) { // green fire
            t.name = PRESET_NAMES[3];
            t.c = new int[]{0xFFE8FFD9, 0xFF6BD94A, 0xFF134D1E, 0xFFB8F58E, 0xFF8AE06B};
        } else { // gold fire — the app logo's own colours
            t.name = PRESET_NAMES[0];
            t.c = new int[]{0xFFFFE9A8, 0xFFFF8A1E, 0xFF8A1E06, 0xFFFFC24D, 0xFFFFB347};
        }
        return t;
    }

    // ------------------------------------------------------------------ code
    public String encode() {
        StringBuilder b = new StringBuilder("FX1|").append(name);
        for (int col : c) b.append('|').append(String.format(java.util.Locale.US, "%08X", col));
        return b.toString();
    }

    public static FxTheme decode(String s) {
        if (s == null) return preset(0);
        try {
            String[] p = s.split("\\|", -1);
            if (p.length != 7 || !"FX1".equals(p[0])) return preset(0);
            FxTheme t = new FxTheme();
            t.name = p[1].isEmpty() ? "Custom" : p[1];
            for (int i = 0; i < 5; i++) t.c[i] = (int) Long.parseLong(p[2 + i], 16) | 0xFF000000;
            return t;
        } catch (RuntimeException e) {
            return preset(0);
        }
    }
}
