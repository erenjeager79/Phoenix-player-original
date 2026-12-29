// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import android.graphics.drawable.GradientDrawable;

/**
 * 0.4.6 interface colours. Every colour of the player's own interface comes from here: the glass buttons and pills (accent
 * gradient, start and end), the pressed/active state, the side panel (gradient), text, icons, section titles, the seek bar,
 * the info overlay background and the rim of the glass. Each can be set on its own; presets fill all of them at once.
 *
 * <p>Colours are stored opaque (RGB) and the translucency is a separate setting (glass / panel / info opacity), so a
 * colour picked for a button keeps the "liquid glass" look. Gradient style: vertical, horizontal, diagonal or solid.
 * {@link #current} is read when a view is styled; {@link GlassUi#restyle} re-applies it to a live interface.
 * Pure Java except {@link #orientation()} (host-tested: encode/decode, presets, contrast).
 */
public final class UiTheme {
    public static final int GRADIENT_VERTICAL = 0, GRADIENT_HORIZONTAL = 1, GRADIENT_DIAGONAL = 2, GRADIENT_SOLID = 3, GRADIENT_RIBBON = 4;
    public static final String[] GRADIENT_NAMES = {"Vertical", "Horizontal", "Diagonal", "Solid (no gradient)", "Ribbon (multi-colour)"};
    /** 0.4.7: the ribbon gradient runs at this angle (degrees, rising to the right), like the water ribbons of the reference. */
    public static final float RIBBON_ANGLE = 20f;
    public static final int MAX_STOPS = 6;

    public String name = "Phoenix";
    public int accentA = 0xFF9D51A9, accentB = 0xFF7851A9;   // glass buttons / pills: gradient start, end
    public int panelA = 0xFF432550, panelB = 0xFF2A1A40;     // side panel: gradient start, end
    public int text = 0xFFFFFFFF, icon = 0xFFFFFFFF;         // labels, icons
    public int header = 0xFFF0E0FF, title = 0xFFD9B8E6;      // panel section headers, settings section titles
    public int seek = 0xFFFFFFFF, seekMark = 0xFFFFD25A;     // seek bar progress, A-B markers
    public int infoBg = 0xFF140A1E, rim = 0xFFFFFFFF;        // info overlay background, glass rim
    public int glassAlpha = 0xC0, panelAlpha = 0xE8, infoAlpha = 0xB0, rimAlpha = 0x66;
    public int gradient = GRADIENT_VERTICAL;
    /** 0.4.7 multi-stop gradients (null = the 2-colour gradient accentA -> accentB / panelA -> panelB). When set, the first and
     *  last stop are always equal to the start / end colours (the start / end slots edit them). */
    public int[] stops, panelStops;
    /** 0.4.7 glossy sheen band along the gradient (RGB, opacity 0 = none). */
    public int sheen = 0xFFFFFFFF, sheenAlpha = 0;

    /** The live theme. Replaced as a whole (never mutated while shown). */
    public static volatile UiTheme current = new UiTheme();

    public UiTheme copy() {
        UiTheme t = new UiTheme();
        t.name = name; t.accentA = accentA; t.accentB = accentB; t.panelA = panelA; t.panelB = panelB; t.text = text; t.icon = icon;
        t.header = header; t.title = title; t.seek = seek; t.seekMark = seekMark; t.infoBg = infoBg; t.rim = rim;
        t.glassAlpha = glassAlpha; t.panelAlpha = panelAlpha; t.infoAlpha = infoAlpha; t.rimAlpha = rimAlpha; t.gradient = gradient;
        t.stops = stops == null ? null : stops.clone(); t.panelStops = panelStops == null ? null : panelStops.clone();
        t.sheen = sheen; t.sheenAlpha = sheenAlpha;
        return t;
    }

    // ------------------------------------------------------------------ derived colours
    public static int withAlpha(int rgb, int a) { return (Math.max(0, Math.min(255, a)) << 24) | (rgb & 0xFFFFFF); }

    /** Mix towards white by f (0..1). */
    public static int lighten(int c, float f) {
        int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
        r += Math.round((255 - r) * f); g += Math.round((255 - g) * f); b += Math.round((255 - b) * f);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    /** a mixed with b by f (0 = a, 1 = b), opaque. */
    public static int mix(int a, int b, float f) {
        int r = Math.round(((a >> 16) & 0xFF) * (1 - f) + ((b >> 16) & 0xFF) * f), g = Math.round(((a >> 8) & 0xFF) * (1 - f) + ((b >> 8) & 0xFF) * f),
            bl = Math.round((a & 0xFF) * (1 - f) + (b & 0xFF) * f);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }

    public static int darken(int c, float f) {
        int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
        r = Math.round(r * (1 - f)); g = Math.round(g * (1 - f)); b = Math.round(b * (1 - f));
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    /** Glass colours (ARGB) for normal / active (pressed, "on") / centre (play button). */
    public int[] glass(boolean active, boolean center) {
        int b = gradient == GRADIENT_SOLID ? accentA : accentB;
        if (center) return new int[]{withAlpha(lighten(accentA, .35f), glassAlpha - 0x20), withAlpha(lighten(b, gradient == GRADIENT_SOLID ? .35f : .15f), glassAlpha - 0x20)};
        if (active) return new int[]{withAlpha(lighten(accentA, .30f), Math.min(255, glassAlpha + 0x20)), withAlpha(lighten(b, .30f), Math.min(255, glassAlpha + 0x20))};
        return new int[]{withAlpha(accentA, glassAlpha), withAlpha(b, glassAlpha)};
    }

    public int[] panel() { return new int[]{withAlpha(panelA, panelAlpha), withAlpha(gradient == GRADIENT_SOLID ? panelA : panelB, panelAlpha)}; }

    /** 0.4.7: a multi-stop ribbon is drawn (style Ribbon and stops present). */
    public boolean ribbon() { return gradient == GRADIENT_RIBBON && stops != null && stops.length >= 2; }

    /** 0.4.7: all glass colours (ARGB) for the ribbon style, same lightening / opacity rules as {@link #glass}. */
    public int[] glassStops(boolean active, boolean center) {
        if (!ribbon()) return glass(active, center);
        int[] o = new int[stops.length];
        for (int i = 0; i < o.length; i++) {
            int c = stops[i];
            o[i] = center ? withAlpha(lighten(c, .12f), glassAlpha - 0x10) : active ? withAlpha(lighten(c, .25f), Math.min(255, glassAlpha + 0x20)) : withAlpha(c, glassAlpha);
        }
        return o;
    }

    /** 0.4.7: side panel colours (ARGB): the panel stops for the ribbon style, else {@link #panel}. */
    public int[] panelColors() {
        if (gradient != GRADIENT_RIBBON || panelStops == null || panelStops.length < 2) return panel();
        int[] o = new int[panelStops.length];
        for (int i = 0; i < o.length; i++) o[i] = withAlpha(panelStops[i], panelAlpha);
        return o;
    }

    /**
     * 0.4.7: light text / icons on a ribbon with a light streak can fall below 3:1 at that stop (Aqua Deep: #EEF3FA on
     * #89A7D1 = 2.2:1, and no light colour reaches 3:1 there); then text and icons get a soft dark shadow. The gradient colours
     * are never changed.
     */
    public boolean textShadow() { return ribbon() && minContrast(text, stops) < 3.0; }

    /** 0.4.7: sheen colour (ARGB) or 0 when there is none. */
    public int sheenColor() { return sheenAlpha <= 0 ? 0 : withAlpha(sheen, sheenAlpha); }

    /** 0.4.7: 2 or more colours spread evenly (positions for a LinearGradient). */
    public static float[] positions(int n) { float[] p = new float[n]; for (int i = 0; i < n; i++) p[i] = n == 1 ? 0 : i / (float) (n - 1); return p; }

    /** 0.4.7: the lowest contrast of a colour against every stop (contrast checks of the ribbon presets). */
    public static double minContrast(int c, int[] stops) { double m = Double.MAX_VALUE; for (int s : stops) m = Math.min(m, contrast(c, s)); return m; }

    public int rimColor(boolean active) { return active ? withAlpha(rim, Math.min(255, rimAlpha * 2)) : withAlpha(rim, rimAlpha); }

    public int info() { return withAlpha(infoBg, infoAlpha); }

    /** Text on a light fill (the A-B letters on a filled ring, the seek bar thumb). */
    public int onLight() { return darken(accentB, .55f); }

    public GradientDrawable.Orientation orientation() {
        switch (gradient) {
            case GRADIENT_HORIZONTAL: return GradientDrawable.Orientation.LEFT_RIGHT;
            case GRADIENT_DIAGONAL: return GradientDrawable.Orientation.TL_BR;
            default: return GradientDrawable.Orientation.TOP_BOTTOM;
        }
    }

    /** WCAG relative luminance (0..1). */
    public static double luminance(int c) {
        double[] v = {((c >> 16) & 0xFF) / 255.0, ((c >> 8) & 0xFF) / 255.0, (c & 0xFF) / 255.0};
        for (int i = 0; i < 3; i++) v[i] = v[i] <= 0.03928 ? v[i] / 12.92 : Math.pow((v[i] + 0.055) / 1.055, 2.4);
        return 0.2126 * v[0] + 0.7152 * v[1] + 0.0722 * v[2];
    }

    public static double contrast(int a, int b) {
        double la = luminance(a), lb = luminance(b);
        return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
    }

    /** Readable text colour (white or near-black) for a fill. */
    public static int readableOn(int fill) { return contrast(0xFFFFFFFF, fill) >= contrast(0xFF16121C, fill) ? 0xFFFFFFFF : 0xFF16121C; }

    // ------------------------------------------------------------------ presets
    static UiTheme preset(String name, int a, int b, int pA, int pB, int title, int seek) {
        UiTheme t = new UiTheme();
        t.name = name; t.accentA = a; t.accentB = b; t.panelA = pA; t.panelB = pB; t.title = title; t.header = lighten(title, .45f); t.seek = seek;
        t.infoBg = darken(pB, .45f);
        return t;
    }

    public static final UiTheme[] PRESETS;
    static {
        UiTheme light = preset("Pearl (light)", 0xFFF2EEF7, 0xFFD9D2E6, 0xFFF6F3FA, 0xFFE4DDEE, 0xFF6B3F8C, 0xFF6B3F8C);
        light.text = 0xFF1E1726; light.icon = 0xFF2B2135; light.header = 0xFF5A3A78; light.rim = 0xFF000000; light.rimAlpha = 0x30;
        light.glassAlpha = 0xD8; light.panelAlpha = 0xF2; light.infoBg = 0xFFF6F3FA; light.infoAlpha = 0xD0; light.seekMark = 0xFFC2410C;
        UiTheme amoled = preset("AMOLED black", 0xFF202020, 0xFF0A0A0A, 0xFF121212, 0xFF000000, 0xFFBDBDBD, 0xFFFFFFFF);
        amoled.glassAlpha = 0xD0; amoled.panelAlpha = 0xF4; amoled.infoBg = 0xFF000000; amoled.rimAlpha = 0x40;
        UiTheme mono = preset("Frosted glass", 0xFFFFFFFF, 0xFFDCDCDC, 0xFF3A3A40, 0xFF1E1E22, 0xFFE0E0E0, 0xFFFFFFFF);
        mono.glassAlpha = 0x40; mono.rimAlpha = 0x80; mono.panelAlpha = 0xD8;
        PRESETS = new UiTheme[]{
            new UiTheme(),
            preset("Midnight blue", 0xFF3D6FD8, 0xFF2A4BA0, 0xFF1F2E57, 0xFF121B36, 0xFFAFC6FF, 0xFFFFFFFF),
            preset("Ocean teal", 0xFF1FA2A6, 0xFF137A86, 0xFF14404A, 0xFF0B262E, 0xFF9FE6E3, 0xFFE9FFFE),
            preset("Emerald", 0xFF2FA866, 0xFF1D7F4B, 0xFF173F2C, 0xFF0C2519, 0xFFA6E8C2, 0xFFF0FFF5),
            preset("Sunset", 0xFFF08A4B, 0xFFD9486A, 0xFF4A2032, 0xFF2B1320, 0xFFFFC9A8, 0xFFFFF4EC),
            preset("Crimson", 0xFFD2384A, 0xFF9B1E33, 0xFF46151F, 0xFF280B12, 0xFFFFB3BD, 0xFFFFF1F2),
            preset("Rose gold", 0xFFE3A49A, 0xFFB7766F, 0xFF4A2F2D, 0xFF2C1C1B, 0xFFF6D3CB, 0xFFFFF6F3),
            preset("Amber", 0xFFE8A23A, 0xFFB9721C, 0xFF46331A, 0xFF2A1E0E, 0xFFFFDFA6, 0xFFFFF8EA),
            preset("Graphite", 0xFF6E7381, 0xFF4B4F5A, 0xFF2D3038, 0xFF1A1C21, 0xFFD3D7E0, 0xFFFFFFFF),
            amoled, mono, light,
            aquaFrost(), aquaDeep(),
        };
    }

    /** 0.4.7 "Aqua Frost": the upper water ribbon of the reference (frosted, icy, light glass with dark text). */
    static UiTheme aquaFrost() {
        UiTheme t = new UiTheme();
        t.name = "Aqua Frost";
        t.stops = new int[]{0xFF97BFE6, 0xFFA2CAE7, 0xFFCFDDE9, 0xFFA9C2E7, 0xFF858DB6, 0xFF79A1BD};
        t.panelStops = new int[]{0xFFA9C2E7, 0xFFB5D3E9, 0xFF858DB6};
        t.accentA = t.stops[0]; t.accentB = t.stops[5]; t.panelA = t.panelStops[0]; t.panelB = t.panelStops[2];
        t.sheen = 0xFFE6EEF5; t.sheenAlpha = 0x8C; // ~55 %
        t.rim = 0xFFD1E1EC; t.rimAlpha = 0xA0;
        t.seek = 0xFF7585B8; t.seekMark = 0xFFCFDDE9;
        t.text = 0xFF1B2440; t.icon = 0xFF1B2440; t.header = 0xFF1B2440; t.title = 0xFF2A3566;
        t.infoBg = 0xFFE3ECF5; t.infoAlpha = 0xD0;
        t.glassAlpha = 0xF0; t.panelAlpha = 0xF4; // light glass: nearly opaque so the dark text stays readable over video
        t.gradient = GRADIENT_RIBBON;
        return t;
    }

    /** 0.4.7 "Aqua Deep": the lower water ribbon (deep navy with mauve-grey reflections, light text). */
    static UiTheme aquaDeep() {
        UiTheme t = new UiTheme();
        t.name = "Aqua Deep";
        t.stops = new int[]{0xFF3C4175, 0xFF89A7D1, 0xFF7B81A3, 0xFF595884, 0xFF203692, 0xFF0F1834};
        t.panelStops = new int[]{0xFF203692, 0xFF1E2C6B, 0xFF0F1834};
        t.accentA = t.stops[0]; t.accentB = t.stops[5]; t.panelA = t.panelStops[0]; t.panelB = t.panelStops[2];
        t.sheen = 0xFF89A7D1; t.sheenAlpha = 0x73; // ~45 %
        t.rim = 0xFF5A6BA3; t.rimAlpha = 0xB0;
        t.seek = 0xFF354898; t.seekMark = 0xFF90ADD2;
        t.text = 0xFFEEF3FA; t.icon = 0xFFEEF3FA; t.header = 0xFFDCE6F7; t.title = 0xFFB9CBEA;
        t.infoBg = 0xFF0F1834; t.infoAlpha = 0xC8;
        t.glassAlpha = 0xE8; t.panelAlpha = 0xF0;
        t.gradient = GRADIENT_RIBBON;
        return t;
    }

    public static UiTheme presetNamed(String n) { for (UiTheme t : PRESETS) if (t.name.equals(n)) return t.copy(); return null; }

    /** Back to the Phoenix colours (the 0.3.0 - 0.4.5 look). */
    public static UiTheme reset() { return new UiTheme(); }

    // ------------------------------------------------------------------ storage ("v1|name|hex…")
    public String encode() {
        StringBuilder s = new StringBuilder("v1|").append(name.replace('|', ' '));
        for (int v : ints()) s.append('|').append(Integer.toHexString(v));
        // 0.4.7: optional fields after the 17 of v1 (0.4.6 reads the first 17 and ignores these): stops, panel stops, sheen
        if (stops != null) s.append("|s=").append(hexList(stops));
        if (panelStops != null) s.append("|p=").append(hexList(panelStops));
        if (sheenAlpha > 0) s.append("|h=").append(Integer.toHexString(sheen & 0xFFFFFF)).append(',').append(Integer.toHexString(sheenAlpha));
        return s.toString();
    }

    private int[] ints() {
        return new int[]{accentA, accentB, panelA, panelB, text, icon, header, title, seek, seekMark, infoBg, rim, glassAlpha, panelAlpha, infoAlpha, rimAlpha, gradient};
    }

    public static UiTheme decode(String s) {
        if (s == null || !s.startsWith("v1|")) return new UiTheme();
        try {
            String[] p = s.split("\\|", -1);
            if (p.length < 19) return new UiTheme();
            int[] v = new int[17];
            for (int i = 0; i < 17; i++) v[i] = (int) Long.parseLong(p[i + 2], 16);
            UiTheme t = new UiTheme();
            t.name = p[1];
            t.accentA = v[0]; t.accentB = v[1]; t.panelA = v[2]; t.panelB = v[3]; t.text = v[4]; t.icon = v[5]; t.header = v[6]; t.title = v[7];
            t.seek = v[8]; t.seekMark = v[9]; t.infoBg = v[10]; t.rim = v[11];
            t.glassAlpha = clamp(v[12], 0x20, 0xFF); t.panelAlpha = clamp(v[13], 0x60, 0xFF); t.infoAlpha = clamp(v[14], 0x00, 0xFF); t.rimAlpha = clamp(v[15], 0, 0xFF);
            t.gradient = clamp(v[16], 0, GRADIENT_RIBBON);
            for (int i = 19; i < p.length; i++) { // 0.4.7 optional fields
                String f = p[i];
                if (f.startsWith("s=")) t.stops = parseList(f.substring(2));
                else if (f.startsWith("p=")) t.panelStops = parseList(f.substring(2));
                else if (f.startsWith("h=")) { String[] h = f.substring(2).split(","); if (h.length == 2) { t.sheen = 0xFF000000 | (int) Long.parseLong(h[0], 16); t.sheenAlpha = clamp((int) Long.parseLong(h[1], 16), 0, 0xFF); } }
            }
            if (t.stops != null) { t.stops[0] = t.accentA; t.stops[t.stops.length - 1] = t.accentB; }
            if (t.panelStops != null) { t.panelStops[0] = t.panelA; t.panelStops[t.panelStops.length - 1] = t.panelB; }
            if (t.gradient == GRADIENT_RIBBON && t.stops == null) t.gradient = GRADIENT_HORIZONTAL; // nothing to draw a ribbon with
            return t;
        } catch (RuntimeException e) { return new UiTheme(); }
    }

    static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }

    private static String hexList(int[] a) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < a.length; i++) { if (i > 0) b.append(','); b.append(Integer.toHexString(a[i] & 0xFFFFFF)); }
        return b.toString();
    }

    /** "rrggbb,rrggbb,..." -> 2..6 opaque colours, or null. */
    private static int[] parseList(String s) {
        String[] p = s.split(",");
        if (p.length < 2 || p.length > MAX_STOPS) return null;
        int[] o = new int[p.length];
        for (int i = 0; i < p.length; i++) o[i] = 0xFF000000 | (int) Long.parseLong(p[i].trim(), 16);
        return o;
    }

    public static String hex(int c) { return String.format("#%06X", c & 0xFFFFFF); }

    /** "#RRGGBB" / "RRGGBB" / "#RGB" to opaque ARGB, or null. */
    public static Integer parseHex(String s) {
        if (s == null) return null;
        s = s.trim();
        if (s.startsWith("#")) s = s.substring(1);
        if (s.length() == 3) s = "" + s.charAt(0) + s.charAt(0) + s.charAt(1) + s.charAt(1) + s.charAt(2) + s.charAt(2);
        if (s.length() == 8) s = s.substring(2);
        if (s.length() != 6) return null;
        try { return 0xFF000000 | Integer.parseInt(s, 16); } catch (NumberFormatException e) { return null; }
    }

    /**
     * Horizontal room a rounded screen corner of radius R takes at height y from the top/bottom edge: R - sqrt(R^2 - (R - y)^2)
     * (0 at y >= R). Used to keep the end buttons of the glass rows off the corners.
     */
    public static int cornerX(int radius, int edge) {
        if (radius <= 0 || edge >= radius) return 0;
        double y = radius - Math.max(0, edge);
        return (int) Math.ceil(radius - Math.sqrt((double) radius * radius - y * y));
    }

    // ------------------------------------------------------------------ editable slots (for the custom picker)
    public static final String[] SLOT_NAMES = {"Buttons \u00b7 gradient start", "Buttons \u00b7 gradient end", "Side panel \u00b7 gradient start",
        "Side panel \u00b7 gradient end", "Text", "Icons", "Panel section headers", "Settings section titles", "Seek bar progress",
        "A-B markers", "Info overlay background", "Glass rim"};

    public int slot(int i) {
        switch (i) {
            case 0: return accentA; case 1: return accentB; case 2: return panelA; case 3: return panelB; case 4: return text; case 5: return icon;
            case 6: return header; case 7: return title; case 8: return seek; case 9: return seekMark; case 10: return infoBg; default: return rim;
        }
    }

    public void slot(int i, int c) {
        c |= 0xFF000000;
        switch (i) {
            case 0: accentA = c; if (stops != null) stops[0] = c; break; // 0.4.7: start / end slots edit the first / last stop
            case 1: accentB = c; if (stops != null) stops[stops.length - 1] = c; break;
            case 2: panelA = c; if (panelStops != null) panelStops[0] = c; break;
            case 3: panelB = c; if (panelStops != null) panelStops[panelStops.length - 1] = c; break;
            case 4: text = c; break; case 5: icon = c; break; case 6: header = c; break; case 7: title = c; break;
            case 8: seek = c; break; case 9: seekMark = c; break; case 10: infoBg = c; break; default: rim = c; break;
        }
        name = "Custom";
    }
}
