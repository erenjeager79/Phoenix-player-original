// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

/**
 * 0.4.8 water-orb customisation (long-press the centre play button, like Interface colours): the 8 band colours of the
 * surface, the pale stripe, the foam rim and the glow, the spin speed, the effect intensities, the water / icon opacity and
 * the effect toggles. Colours are opaque (RGB); opacity is separate, so a picked colour keeps the liquid look.
 *
 * <p>Stored as {@code OB1|name|hex…|f=…} in Prefs under {@code orbTheme}. Unknown or damaged codes give the default look
 * (0.4.7's orb), so an upgrade never changes the button. {@link #current} is read when the view is styled;
 * {@link WaterOrbView#themeChanged()} re-applies it to the live button. Pure Java except none (host-tested: encode / decode,
 * presets, defaults).
 */
public final class OrbTheme {
    /** Slots: the 8 surface bands (top to bottom), then the thin highlight stripe, the foam rim and the glow. */
    public static final String[] SLOT_NAMES = {
        "Band 1 · pale ice (top)", "Band 2", "Band 3", "Band 4", "Band 5", "Band 6", "Band 7", "Band 8 · deep (bottom)",
        "Highlight stripe", "Foam rim", "Glow"};
    /** The 0.4.7 reference palette (WaterOrb.PALETTE): measured from the marked screenshot. */
    public static final int[] DEFAULT_BANDS = {
        0xFFBBD0E1, 0xFF9CB7D1, 0xFF8BA5C3, 0xFF7A9BC0, 0xFF6E88AD, 0xFF5E7AA5, 0xFF516691, 0xFF3A4A73};
    public static final int DEFAULT_STRIPE = 0xFFD6E3EE, DEFAULT_FOAM = 0xFFE8F0F6, DEFAULT_GLOW = 0xFFFFFFFF;

    public String name = "Aqua (reference)";
    public int[] bands = DEFAULT_BANDS.clone();
    public int stripe = DEFAULT_STRIPE, foam = DEFAULT_FOAM, glow = DEFAULT_GLOW;
    /** Seconds per full turn (3–15; 0.4.7 = 6). */
    public float turnSeconds = 6f;
    /** Ripple / caustics intensity 0–100 (0.4.8 default 50). */
    public int ripple = 50;
    /** Glow strength 0–100 (0.4.8 default 50). */
    public int glowStrength = 50;
    /** Water body opacity 40–100 % (default 100). */
    public int waterOpacity = 100;
    /** Play / pause icon opacity 20–100 % — the 0.4.8 request: default 70, not full white. */
    public int iconAlpha = 70;
    public boolean caustics = true, bubbles = true, wobble = true, tapRipples = true, foamShimmer = true, tail = true;

    /** The live theme. Replaced as a whole (never mutated while shown). */
    public static volatile OrbTheme current = new OrbTheme();

    public OrbTheme copy() {
        OrbTheme t = new OrbTheme();
        t.name = name; t.bands = bands.clone(); t.stripe = stripe; t.foam = foam; t.glow = glow;
        t.turnSeconds = turnSeconds; t.ripple = ripple; t.glowStrength = glowStrength;
        t.waterOpacity = waterOpacity; t.iconAlpha = iconAlpha;
        t.caustics = caustics; t.bubbles = bubbles; t.wobble = wobble; t.tapRipples = tapRipples;
        t.foamShimmer = foamShimmer; t.tail = tail;
        return t;
    }

    public int slot(int i) { return i < 8 ? bands[i] : i == 8 ? stripe : i == 9 ? foam : glow; }

    public void slot(int i, int c) {
        c |= 0xFF000000;
        if (i < 8) bands[i] = c; else if (i == 8) stripe = c; else if (i == 9) foam = c; else glow = c;
        name = "Custom";
    }

    // ------------------------------------------------------------------ presets
    /** Builds a preset from a 3-colour ramp (top / middle / bottom) expanded to the 8 bands. */
    private static OrbTheme preset(String name, int top, int mid, int bottom, int foam) {
        OrbTheme t = new OrbTheme();
        t.name = name;
        for (int i = 0; i < 8; i++) {
            float f = i / 7f;
            t.bands[i] = f < 0.5f ? UiTheme.mix(top, mid, f * 2) : UiTheme.mix(mid, bottom, (f - 0.5f) * 2);
        }
        t.foam = foam;
        t.stripe = UiTheme.lighten(foam, .25f);
        return t;
    }

    public static final OrbTheme[] PRESETS;
    static {
        OrbTheme aqua = new OrbTheme(); // the reference: exact 0.4.7 bands
        OrbTheme deep = preset("Deep Ocean", 0xFF9CC4E8, 0xFF3E6FA8, 0xFF0E1B3A, 0xFFD8ECF8);
        deep.ripple = 65; deep.glowStrength = 40;
        OrbTheme pearl = preset("Pearl", 0xFFFFFFFF, 0xFFE8E4F0, 0xFFB9B4CC, 0xFFFFFFFF);
        pearl.bands[0] = 0xFFFDFEFF; pearl.waterOpacity = 92; pearl.ripple = 35;
        OrbTheme sunset = preset("Sunset", 0xFFFFE0C2, 0xFFF08A5A, 0xFF7A2E64, 0xFFFFF1E4);
        sunset.ripple = 55;
        OrbTheme emerald = preset("Emerald", 0xFFCFF5E4, 0xFF35A877, 0xFF0E3B2E, 0xFFE4FFF4);
        OrbTheme amethyst = preset("Amethyst", 0xFFEEDCFF, 0xFF9A6BD8, 0xFF2E1A54, 0xFFF6ECFF);
        PRESETS = new OrbTheme[]{aqua, deep, pearl, sunset, emerald, amethyst};
    }

    public static OrbTheme presetNamed(String n) { for (OrbTheme t : PRESETS) if (t.name.equals(n)) return t.copy(); return null; }

    /** Back to the 0.4.7 reference look. */
    public static OrbTheme reset() { return new OrbTheme(); }

    // ------------------------------------------------------------------ storage ("OB1|name|hex…|f=…")
    public String encode() {
        StringBuilder s = new StringBuilder("OB1|").append(name.replace('|', ' '));
        for (int i = 0; i < 8; i++) s.append('|').append(Integer.toHexString(bands[i] & 0xFFFFFF));
        s.append('|').append(Integer.toHexString(stripe & 0xFFFFFF));
        s.append('|').append(Integer.toHexString(foam & 0xFFFFFF));
        s.append('|').append(Integer.toHexString(glow & 0xFFFFFF));
        s.append("|f=").append(Math.round(turnSeconds * 10)).append(',').append(ripple).append(',').append(glowStrength)
            .append(',').append(waterOpacity).append(',').append(iconAlpha);
        s.append("|t=").append(flags());
        return s.toString();
    }

    private int flags() {
        return (caustics ? 1 : 0) | (bubbles ? 2 : 0) | (wobble ? 4 : 0) | (tapRipples ? 8 : 0)
            | (foamShimmer ? 16 : 0) | (tail ? 32 : 0);
    }

    public static boolean isCode(String s) { return s != null && s.startsWith("OB1|"); }

    /** Damaged / foreign codes give the default look (never a broken orb). */
    public static OrbTheme decode(String s) {
        if (!isCode(s)) return new OrbTheme();
        try {
            String[] p = s.split("\\|", -1);
            if (p.length < 14) return new OrbTheme();
            OrbTheme t = new OrbTheme();
            t.name = p[1].isEmpty() ? "Custom" : p[1];
            for (int i = 0; i < 8; i++) t.bands[i] = 0xFF000000 | (int) Long.parseLong(p[2 + i], 16);
            t.stripe = 0xFF000000 | (int) Long.parseLong(p[10], 16);
            t.foam = 0xFF000000 | (int) Long.parseLong(p[11], 16);
            t.glow = 0xFF000000 | (int) Long.parseLong(p[12], 16);
            for (int i = 13; i < p.length; i++) {
                String f = p[i];
                if (f.startsWith("f=")) {
                    String[] v = f.substring(2).split(",");
                    if (v.length >= 5) {
                        t.turnSeconds = clamp(v[0], 30, 150) / 10f;
                        t.ripple = clamp(v[1], 0, 100);
                        t.glowStrength = clamp(v[2], 0, 100);
                        t.waterOpacity = clamp(v[3], 40, 100);
                        t.iconAlpha = clamp(v[4], 20, 100);
                    }
                } else if (f.startsWith("t=")) {
                    int fl = Integer.parseInt(f.substring(2));
                    t.caustics = (fl & 1) != 0; t.bubbles = (fl & 2) != 0; t.wobble = (fl & 4) != 0;
                    t.tapRipples = (fl & 8) != 0; t.foamShimmer = (fl & 16) != 0; t.tail = (fl & 32) != 0;
                }
            }
            return t;
        } catch (RuntimeException e) { return new OrbTheme(); }
    }

    private static int clamp(String v, int lo, int hi) { return Math.max(lo, Math.min(hi, Integer.parseInt(v.trim()))); }

    static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }
}
