// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

/** 0.2.4 subtitle text style choices (pure constants; index 0 / defaults = the fixed look of 0.1.0-0.2.3). */
public final class SubtitleStyle {
    private SubtitleStyle() { }

    public static final int[] COLORS = {0xFFFFFFFF, 0xFFFFE14D, 0xFF8FE3F0, 0xFFA8E6A3, 0xFFC8C8C8};
    public static final String[] COLOR_NAMES = {"White", "Yellow", "Cyan", "Green", "Light grey"};
    public static final int[] OUTLINE_COLORS = {0xFF000000, 0xFF303030, 0xFF0A1A40};
    public static final String[] OUTLINE_NAMES = {"Black", "Dark grey", "Dark blue"};
    /** Android font families available on every device. */
    public static final String[] FONTS = {"sans-serif", "serif", "monospace", "sans-serif-condensed"};
    public static final String[] FONT_NAMES = {"Sans", "Serif", "Mono", "Condensed"};
    /** Outline stroke width as a fraction of the text size (0.1.0-0.2.3 used 0.12). */
    public static final float DEFAULT_OUTLINE = .12f, MAX_OUTLINE = .30f;

    public static int color(int i) { return COLORS[clamp(i, COLORS.length)]; }
    public static int outlineColor(int i) { return OUTLINE_COLORS[clamp(i, OUTLINE_COLORS.length)]; }
    public static String font(int i) { return FONTS[clamp(i, FONTS.length)]; }
    public static float outline(float f) { return Float.isFinite(f) ? Math.max(0f, Math.min(MAX_OUTLINE, f)) : DEFAULT_OUTLINE; }

    static int clamp(int i, int n) { return i < 0 || i >= n ? 0 : i; }
}
