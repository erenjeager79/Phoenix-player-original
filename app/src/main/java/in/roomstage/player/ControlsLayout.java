// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 0.4.7 customisable player controls (like PLAYit / MX Player): which button sits in which zone and in which order, zone
 * sizes, spacing, bottom-bar alignment, separate portrait / landscape layouts, a versioned layout code, the overflow rule
 * (buttons that don't fit move into More, last first) and an undo stack. Pure Java (host-tested); the activity builds the
 * views from it.
 */
public final class ControlsLayout {
    // ------------------------------------------------------------------ zones
    public static final int TOP_LEFT = 0, TOP_RIGHT = 1, CENTER = 2, BOTTOM_LEFT = 3, BOTTOM_RIGHT = 4, ZONES = 5;
    public static final String[] ZONE_KEYS = {"tl", "tr", "c", "bl", "br"};
    public static final String[] ZONE_NAMES = {"Top bar \u00b7 left", "Top bar \u00b7 right", "Centre row", "Bottom bar \u00b7 left", "Bottom bar \u00b7 right"};

    // ------------------------------------------------------------------ buttons
    public static final int KIND_CIRCLE = 0, KIND_PILL = 1, KIND_TITLE = 2, KIND_PLAY = 3;

    /** One control: stable id (used in layout codes), label, look, home zone, must-keep, estimated pill width (dp). */
    public static final class Button {
        public final String id, label;
        public final int kind, home;
        public final boolean mustKeep;
        public final float pillDp;
        Button(String id, String label, int kind, int home, boolean mustKeep, float pillDp) {
            this.id = id; this.label = label; this.kind = kind; this.home = home; this.mustKeep = mustKeep; this.pillDp = pillDp;
        }
    }

    /** Every control of 0.4.6, in the 0.4.6 order of each zone. */
    public static final Button[] BUTTONS = {
        new Button("back", "Back", KIND_CIRCLE, TOP_LEFT, true, 0),
        new Button("title", "Title", KIND_TITLE, TOP_LEFT, false, 0),
        new Button("chapter", "Clock / chapter", KIND_PILL, TOP_RIGHT, false, 112),
        new Button("sound", "Phoenix Sound", KIND_CIRCLE, TOP_RIGHT, false, 0),
        new Button("audio", "Audio track", KIND_CIRCLE, TOP_RIGHT, false, 0),
        new Button("subs", "Subtitles", KIND_CIRCLE, TOP_RIGHT, false, 0),
        new Button("details", "Details", KIND_CIRCLE, TOP_RIGHT, false, 0),
        new Button("more", "More (panel)", KIND_CIRCLE, TOP_RIGHT, true, 0),
        new Button("rew", "\u221210 s", KIND_CIRCLE, CENTER, false, 0),
        new Button("play", "Play / pause", KIND_PLAY, CENTER, true, 0),
        new Button("fwd", "+10 s", KIND_CIRCLE, CENTER, false, 0),
        new Button("mode", "Sound mode", KIND_CIRCLE, BOTTOM_LEFT, false, 0),
        new Button("lock", "Lock", KIND_CIRCLE, BOTTOM_LEFT, false, 0),
        new Button("rotate", "Rotate", KIND_CIRCLE, BOTTOM_LEFT, false, 0),
        new Button("speed", "Speed", KIND_CIRCLE, BOTTOM_LEFT, false, 0),
        new Button("repeat", "Repeat", KIND_CIRCLE, BOTTOM_LEFT, false, 0),
        new Button("ab", "A-B repeat", KIND_CIRCLE, BOTTOM_LEFT, false, 0),
        new Button("camera", "Screenshot", KIND_CIRCLE, BOTTOM_RIGHT, false, 0),
        new Button("sync", "Sync / delay", KIND_CIRCLE, BOTTOM_RIGHT, false, 0),
        new Button("zoom", "Zoom / crop", KIND_CIRCLE, BOTTOM_RIGHT, false, 0),
        new Button("pip", "Picture-in-picture", KIND_CIRCLE, BOTTOM_RIGHT, false, 0),
        new Button("fit", "Fit / aspect", KIND_CIRCLE, BOTTOM_RIGHT, false, 0),
        new Button("sparkle", "Picture (sparkle)", KIND_CIRCLE, BOTTOM_RIGHT, false, 0),
        new Button("hz", "Hz pill", KIND_PILL, BOTTOM_RIGHT, false, 84),
    };

    public static Button button(String id) { for (Button b : BUTTONS) if (b.id.equals(id)) return b; return null; }

    public static boolean mustKeep(String id) { Button b = button(id); return b != null && b.mustKeep; }

    /** The play button stays in the centre row (it can move left / right of the other centre buttons). */
    public static boolean allowedIn(String id, int zone) {
        if (zone < 0 || zone >= ZONES) return false;
        if ("play".equals(id)) return zone == CENTER;
        if ("title".equals(id)) return zone == TOP_LEFT || zone == TOP_RIGHT; // the flexible pill lives in the top bar
        return true;
    }

    // ------------------------------------------------------------------ sizes
    public static final int SCALE_MIN = 70, SCALE_MAX = 150, SCALE_STEP = 5, PLAY_MIN = 56, PLAY_MAX = 120, PLAY_DEFAULT = 76;
    public static final float MIN_TOUCH_DP = 44, BAR_BUTTON_DP = 46, CENTER_BUTTON_DP = 50, TITLE_MIN_DP = 120;
    public static final int SPACING_COMPACT = 0, SPACING_NORMAL = 1, SPACING_WIDE = 2;
    public static final String[] SPACING_NAMES = {"Compact", "Normal", "Wide"};
    /** Margin on each side of a bar button (dp) and the gap between centre buttons (dp), per spacing. Normal = 0.4.6. */
    public static final float[] BAR_MARGIN = {2, 4, 8}, CENTER_GAP = {16, 28, 40};

    public static int clampScale(int s) { s = Math.max(SCALE_MIN, Math.min(SCALE_MAX, s)); return Math.round(s / (float) SCALE_STEP) * SCALE_STEP; }
    public static int clampPlay(int dp) { return Math.max(PLAY_MIN, Math.min(PLAY_MAX, dp)); }

    /** Drawn size and touch size (never below {@link #MIN_TOUCH_DP}) of a round button. */
    public static float drawnDp(float base, int scale) { return base * scale / 100f; }
    public static float touchDp(float drawn) { return Math.max(MIN_TOUCH_DP, drawn); }

    // ------------------------------------------------------------------ one layout (one orientation)
    public static final class Layout {
        public final List<List<String>> zones = new ArrayList<>();
        public int scaleTop = 100, scaleBottom = 100, scaleCenter = 100, playDp = PLAY_DEFAULT;
        public boolean sameSize;
        public int spacing = SPACING_NORMAL;
        /** Bottom bar: false = split (left group + right group, 0.4.6), true = centred. */
        public boolean centred;

        public Layout() { for (int i = 0; i < ZONES; i++) zones.add(new ArrayList<>()); }

        public Layout copy() {
            Layout l = new Layout();
            for (int i = 0; i < ZONES; i++) l.zones.get(i).addAll(zones.get(i));
            l.scaleTop = scaleTop; l.scaleBottom = scaleBottom; l.scaleCenter = scaleCenter; l.playDp = playDp;
            l.sameSize = sameSize; l.spacing = spacing; l.centred = centred;
            return l;
        }

        public int scale(int zone) {
            if (sameSize) return scaleTop;
            return zone == TOP_LEFT || zone == TOP_RIGHT ? scaleTop : zone == CENTER ? scaleCenter : scaleBottom;
        }

        public int zoneOf(String id) { for (int i = 0; i < ZONES; i++) if (zones.get(i).contains(id)) return i; return -1; }

        /** Buttons in no zone (they are in More), in the order of {@link #BUTTONS}. */
        public List<String> removed() {
            List<String> r = new ArrayList<>();
            for (Button b : BUTTONS) if (zoneOf(b.id) < 0) r.add(b.id);
            return r;
        }

        /** Sends a button to More. Must-keep buttons stay: false. */
        public boolean remove(String id) {
            if (mustKeep(id)) return false;
            int z = zoneOf(id);
            if (z < 0) return false;
            zones.get(z).remove(id);
            return true;
        }

        /** Puts a button into a zone at index (clamped; -1 = end); moves it when it is elsewhere. False when not allowed. */
        public boolean place(String id, int zone, int index) {
            if (button(id) == null || !allowedIn(id, zone)) return false;
            int from = zoneOf(id);
            if (from >= 0) {
                int fi = zones.get(from).indexOf(id);
                zones.get(from).remove(id);
                if (from == zone && index > fi) index--;
            }
            List<String> z = zones.get(zone);
            if (index < 0 || index > z.size()) index = z.size();
            z.add(index, id);
            return true;
        }

        /** Adds a removed button back: at the end of its home zone. */
        public boolean add(String id) {
            Button b = button(id);
            return b != null && zoneOf(id) < 0 && place(id, b.home, -1);
        }

        String encode() {
            StringBuilder s = new StringBuilder();
            for (int i = 0; i < ZONES; i++) {
                if (i > 0) s.append('/');
                s.append(ZONE_KEYS[i]).append(':').append(String.join(",", zones.get(i)));
            }
            s.append("/sz:").append(scaleTop).append(',').append(scaleBottom).append(',').append(scaleCenter).append(',').append(playDp)
                .append(',').append(sameSize ? 1 : 0).append(',').append(spacing).append(',').append(centred ? 1 : 0);
            return s.toString();
        }

        /** Parses one layout; unknown ids ignored, duplicates dropped, must-keep buttons put back. Null when damaged. */
        static Layout decode(String s) {
            if (s == null || s.isEmpty()) return null;
            Layout l = new Layout();
            boolean[] seenZone = new boolean[ZONES];
            boolean sizes = false;
            for (String part : s.split("/", -1)) {
                int c = part.indexOf(':');
                if (c < 0) return null;
                String key = part.substring(0, c), val = part.substring(c + 1);
                if (key.equals("sz")) {
                    String[] v = val.split(",", -1);
                    if (v.length < 7) return null;
                    try {
                        l.scaleTop = clampScale(Integer.parseInt(v[0])); l.scaleBottom = clampScale(Integer.parseInt(v[1]));
                        l.scaleCenter = clampScale(Integer.parseInt(v[2])); l.playDp = clampPlay(Integer.parseInt(v[3]));
                        l.sameSize = "1".equals(v[4]); l.spacing = Math.max(0, Math.min(2, Integer.parseInt(v[5]))); l.centred = "1".equals(v[6]);
                    } catch (NumberFormatException e) { return null; }
                    sizes = true;
                    continue;
                }
                int z = Arrays.asList(ZONE_KEYS).indexOf(key);
                if (z < 0) continue; // a zone of a later version: ignored
                seenZone[z] = true;
                if (val.isEmpty()) continue;
                for (String id : val.split(",")) {
                    String t = id.trim();
                    if (button(t) == null || l.zoneOf(t) >= 0 || !allowedIn(t, z)) continue; // unknown / duplicate / not allowed
                    l.zones.get(z).add(t);
                }
            }
            for (boolean b : seenZone) if (!b) return null;
            if (!sizes) return null;
            l.repair();
            return l;
        }

        /** Missing must-keep buttons go back to their 0.4.6 place (Play between the centre buttons). */
        void repair() {
            Layout d = defaults();
            for (Button b : BUTTONS) {
                if (!b.mustKeep || zoneOf(b.id) >= 0) continue;
                List<String> home = d.zones.get(b.home);
                int idx = home.indexOf(b.id);
                List<String> z = zones.get(b.home);
                // after the buttons that come before it in the default order, if present
                int at = 0;
                for (int i = 0; i < idx; i++) { int k = z.indexOf(home.get(i)); if (k >= 0) at = k + 1; }
                if ("play".equals(b.id)) at = Math.min(z.size(), Math.max(0, z.indexOf("rew") + 1));
                z.add(Math.min(at, z.size()), b.id);
            }
        }

        @Override public boolean equals(Object o) { return o instanceof Layout && ((Layout) o).encode().equals(encode()); }
        @Override public int hashCode() { return encode().hashCode(); }
    }

    /** The 0.4.6 layout (every button in its 0.4.6 place, 0.4.6 sizes). */
    public static Layout defaults() {
        Layout l = new Layout();
        for (Button b : BUTTONS) l.zones.get(b.home).add(b.id);
        return l;
    }

    // ------------------------------------------------------------------ both orientations + code
    public static final String CODE_PREFIX = "PL1";

    public static final class Config {
        public Layout landscape = defaults(), portrait = defaults();
        /** "Use the same layout in portrait". */
        public boolean samePortrait = true;

        public Layout forOrientation(boolean portraitNow) { return portraitNow && !samePortrait ? portrait : landscape; }

        public Config copy() { Config c = new Config(); c.landscape = landscape.copy(); c.portrait = portrait.copy(); c.samePortrait = samePortrait; return c; }

        /** Turning "same layout" off starts portrait as a copy of landscape. */
        public void setSamePortrait(boolean same) {
            if (samePortrait && !same) portrait = landscape.copy();
            samePortrait = same;
        }

        public String encode() { return CODE_PREFIX + "|" + (samePortrait ? 1 : 0) + "|" + landscape.encode() + "|" + portrait.encode(); }

        @Override public boolean equals(Object o) { return o instanceof Config && ((Config) o).encode().equals(encode()); }
        @Override public int hashCode() { return encode().hashCode(); }
    }

    /** Layout code -> config; anything damaged or unknown -> the default (the 0.4.6 layout). */
    public static Config decode(String code) {
        Config c = new Config();
        if (code == null) return c;
        String[] p = code.trim().split("\\|", -1);
        if (p.length < 4 || !p[0].equals(CODE_PREFIX)) return c;
        Layout land = Layout.decode(p[2]), port = Layout.decode(p[3]);
        if (land == null) return new Config();
        c.landscape = land;
        c.portrait = port != null ? port : land.copy();
        c.samePortrait = !"0".equals(p[1]);
        return c;
    }

    public static boolean isCode(String s) { return s != null && s.trim().startsWith(CODE_PREFIX + "|"); }

    // ------------------------------------------------------------------ overflow ("never clipped")
    /** What is shown in each zone at a width, and what moved into More because it didn't fit (layout order). */
    public static final class Fit {
        public final List<List<String>> shown = new ArrayList<>();
        public final List<String> overflow = new ArrayList<>();
        /** The title pill's width (dp) after shrinking (0 when not shown). */
        public float titleDp;
        Fit() { for (int i = 0; i < ZONES; i++) shown.add(new ArrayList<>()); }
        public boolean isShown(String id) { for (List<String> z : shown) if (z.contains(id)) return true; return false; }
    }

    /** Width (dp) a button takes in a zone, margins included; the title counts with its minimum width. */
    public static float slotDp(Layout l, String id, int zone) {
        Button b = button(id);
        if (b == null) return 0;
        float m = BAR_MARGIN[l.spacing];
        int sc = l.scale(zone);
        if (zone == CENTER) {
            if (b.kind == KIND_PLAY) return touchDp(l.playDp) + CENTER_GAP[l.spacing];
            float base = b.kind == KIND_CIRCLE ? CENTER_BUTTON_DP : b.kind == KIND_TITLE ? TITLE_MIN_DP : b.pillDp;
            return touchDp(drawnDp(base, sc)) + CENTER_GAP[l.spacing];
        }
        switch (b.kind) {
            case KIND_TITLE: return TITLE_MIN_DP + 2 * m;
            case KIND_PILL: return b.pillDp * sc / 100f + 2 * m;
            case KIND_PLAY: return touchDp(l.playDp) + 2 * m;
            default: return touchDp(drawnDp(BAR_BUTTON_DP, sc)) + 2 * m;
        }
    }

    /**
     * Which buttons fit a bar of {@code widthDp} (after cutout / corner insets). The title shrinks first (to
     * {@link #TITLE_MIN_DP}); then, per bar, the last removable buttons of the right group move into More, then those of the
     * left group (the title last of all). Must-keep buttons always stay. Centre row: from the end.
     */
    public static Fit fit(Layout l, float widthDp) {
        Fit f = new Fit();
        for (int i = 0; i < ZONES; i++) f.shown.get(i).addAll(l.zones.get(i));
        fitBar(l, f, widthDp, TOP_LEFT, TOP_RIGHT);
        fitBar(l, f, widthDp, BOTTOM_LEFT, BOTTOM_RIGHT);
        fitBar(l, f, widthDp, CENTER, -1);
        // title width: what is left in the top bar
        int tz = f.shown.get(TOP_LEFT).contains("title") ? TOP_LEFT : f.shown.get(TOP_RIGHT).contains("title") ? TOP_RIGHT : -1;
        if (tz >= 0) f.titleDp = TITLE_MIN_DP + Math.max(0, widthDp - need(l, f, TOP_LEFT, TOP_RIGHT));
        // overflow in layout order
        List<String> ov = new ArrayList<>(f.overflow);
        f.overflow.clear();
        for (int z = 0; z < ZONES; z++) for (String id : l.zones.get(z)) if (ov.contains(id)) f.overflow.add(id);
        return f;
    }

    private static float need(Layout l, Fit f, int a, int b) {
        float n = 0;
        for (String id : f.shown.get(a)) n += slotDp(l, id, a);
        if (b >= 0) for (String id : f.shown.get(b)) n += slotDp(l, id, b);
        if (a == CENTER) n -= CENTER_GAP[l.spacing]; // n buttons have n-1 gaps
        return n;
    }

    private static void fitBar(Layout l, Fit f, float w, int left, int right) {
        while (need(l, f, left, right) > w + 0.01f) {
            String victim = null;
            int vz = -1;
            int[] order = right >= 0 ? new int[]{right, left} : new int[]{left};
            for (int z : order) { // last removable button of the right group, then of the left group; the title last
                List<String> s = f.shown.get(z);
                for (int i = s.size() - 1; i >= 0 && victim == null; i--) {
                    String id = s.get(i);
                    if (!mustKeep(id) && !"title".equals(id)) { victim = id; vz = z; }
                }
                if (victim != null) break;
            }
            if (victim == null) for (int z : order) if (f.shown.get(z).contains("title")) { victim = "title"; vz = z; break; }
            if (victim == null) return; // only must-keep buttons left
            f.shown.get(vz).remove(victim);
            f.overflow.add(victim);
        }
    }

    // ------------------------------------------------------------------ undo
    /** Last {@link #MAX} steps (layout codes) for "Undo". */
    public static final class Undo {
        public static final int MAX = 10;
        private final java.util.ArrayDeque<String> stack = new java.util.ArrayDeque<>();

        /** Remember the state before a change (consecutive duplicates are skipped; the oldest step drops after MAX). */
        public void push(String code) {
            if (code == null || code.equals(stack.peekLast())) return;
            stack.addLast(code);
            while (stack.size() > MAX) stack.removeFirst();
        }

        /** The state before the last change, or null when there is none. */
        public String undo() { return stack.pollLast(); }
        public int size() { return stack.size(); }
        public void clear() { stack.clear(); }
    }

    /** Human list of zones -> ids (diagnostics / report). */
    public static Map<String, List<String>> describe(Layout l) {
        Map<String, List<String>> m = new LinkedHashMap<>();
        for (int i = 0; i < ZONES; i++) m.put(ZONE_NAMES[i], new ArrayList<>(l.zones.get(i)));
        m.put("More", l.removed());
        return m;
    }
}
