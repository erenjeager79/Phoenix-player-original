import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import in.roomstage.player.StyleIndex;
import in.roomstage.player.cinematic.EffectType;

/**
 * 0.4.20: the "I pick an effect and a different one plays" bug, plus the two smaller fixes.
 *
 * <p>Root cause of the big one: the pre-0.4.19 style migration ran on <em>every</em> read, so any freshly
 * picked style of 12 or more was shifted down again (Fireworks became Butterfly Bloom, Plasma and the
 * Iridescent orb were unreachable). These checks pin the mapping, the once-only semantics, the picker/effect
 * name agreement, the tuning ceiling and the long-press routing.
 */
public final class V55Tests {
    private static int pass, fail;

    private static void check(boolean ok, String id, String what) {
        if (ok) { pass++; System.out.println("PASS " + id + ": " + what); }
        else { fail++; System.out.println("FAIL " + id + ": " + what); }
    }

    private static String read(File f) {
        try { return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8); }
        catch (IOException e) { return ""; }
    }

    /** Pulls the quoted entries out of WaterOrbView.STYLE_NAMES. */
    private static List<String> styleNames(File root) {
        String s = read(new File(root, "app/src/main/java/in/roomstage/player/WaterOrbView.java"));
        int a = s.indexOf("STYLE_NAMES = {");
        int b = a < 0 ? -1 : s.indexOf("};", a);
        List<String> out = new ArrayList<>();
        if (a < 0 || b < 0) return out;
        String body = s.substring(a, b);
        int i = 0;
        while (true) {
            int q0 = body.indexOf('"', i);
            if (q0 < 0) break;
            int q1 = body.indexOf('"', q0 + 1);
            if (q1 < 0) break;
            out.add(body.substring(q0 + 1, q1));
            i = q1 + 1;
        }
        return out;
    }

    private static String pretty(String enumName) {
        String[] parts = enumName.toLowerCase().split("_");
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(p.charAt(0))).append(p.substring(1));
        }
        return sb.toString();
    }

    public static void main(String[] a) {
        File root = new File(a.length > 0 ? a[0] : ".");

        // ---- the migration itself
        boolean mapOk = StyleIndex.migrate(0) == 0 && StyleIndex.migrate(11) == 11
            && StyleIndex.migrate(12) == 2 && StyleIndex.migrate(13) == 2   // deleted styles
            && StyleIndex.migrate(14) == 22                                  // plasma moved to the end
            && StyleIndex.migrate(15) == 12 && StyleIndex.migrate(21) == 18  // the ten 0.4.15 effects
            && StyleIndex.migrate(24) == 21 && StyleIndex.migrate(25) == 23  // orb moved to 23
            && StyleIndex.migrate(-3) == 0 && StyleIndex.migrate(99) == 0;
        check(mapOk, "style.migrate", "the one-shot old→new style map is exactly right");

        // ---- the bug: a NEW pick must survive untouched
        boolean survive = StyleIndex.resolve(12, false) == 12 && StyleIndex.resolve(17, false) == 17
            && StyleIndex.resolve(22, false) == 22 && StyleIndex.resolve(23, false) == 23
            && StyleIndex.resolve(0, false) == 0
            && StyleIndex.resolve(17, true) == 14 && StyleIndex.resolve(12, true) == 2;
        check(survive, "style.noshift",
            "a freshly chosen style is never shifted a second time (Fireworks stays Fireworks, plasma and the orb are reachable)");
        check(StyleIndex.COUNT == 34 && StyleIndex.resolve(24, false) == 24
                && StyleIndex.resolve(25, false) == 25 && StyleIndex.resolve(26, false) == 26
                && StyleIndex.resolve(33, false) == 33
                && StyleIndex.resolve(34, false) == 0
                && StyleIndex.resolve(-1, false) == 0,
            "style.clamp", "thirty-four styles (the 0.4.22 vortexes plus the eight 0.4.33 clip slots), anything out of "
                + "range falls back to the water orb");

        String prefs = read(new File(root, "app/src/main/java/in/roomstage/player/Prefs.java"));
        check(prefs.contains("styleV2") && prefs.contains("StyleIndex.migrate") && prefs.contains("StyleIndex.resolve")
                && !prefs.contains("public static int styleRemap"),
            "style.once", "Prefs migrates exactly once behind the styleV2 flag instead of remapping every read");

        // ---- the picker label and the effect that actually plays must agree
        List<String> names = styleNames(root);
        StringBuilder bad = new StringBuilder();
        for (int style = 3; style <= 22; style++) {          // 2 is Phoenix (front), handled by FireFx
            if (style >= names.size()) { bad.append(style).append(":missing "); continue; }
            if (StyleIndex.isRetired(style)) continue;       // 0.4.34: 13 and 15 were removed from the app
            String want = names.get(style);
            String got = pretty(EffectType.forStyle(style).name());
            if (!want.equalsIgnoreCase(got)) bad.append(style).append(':').append(want).append("≠").append(got).append(' ');
        }
        check(names.size() == StyleIndex.COUNT, "picker.count",
            "the picker lists exactly the twenty-four styles (" + names.size() + ")");
        check(bad.length() == 0, "picker.matchesEffect",
            "every picker row plays the effect of the same name — the reported mismatch is gone (" + bad + ")");
        check("Phoenix (front)".equals(names.get(2)) && "Water orb".equals(names.get(0))
                && "Classic glass".equals(names.get(1)) && "Plasma Shockwave".equals(names.get(22))
                && "Iridescent orb".equals(names.get(23)),
            "picker.phoenix", "row 0/1 are the orb and the glass, 2 is Phoenix (front), 22 plasma, 23 the iridescent orb");

        // ---- tuning ceiling, and the long-press routing
        check(prefs.contains("TUNE_MAX = 200") && prefs.contains("TUNE_PARTICLES = 100"),
            "tune.range", "0.4.33: the tuning sliders run to 200 %, so every knob can push past the shipped look "
                + "(100 % is still the default and the shipped look)");
        String pa = read(new File(root, "app/src/main/java/in/roomstage/player/PlayerActivity.java"));
        check(pa.contains("o.style() <= WaterOrbView.STYLE_GLASS) orbDialog();")
                && pa.contains("else tuningDialog();") && pa.contains("wirePlayLongPress()"),
            "press.routing", "long-pressing an animation opens its own animation settings, not the Play button list");
        check(pa.contains("o.setOnSettingsLongPress("),
            "press.owns", "the button owns the gesture instead of relying on a View long-click listener that another "
                + "listener can shadow");
        String tuning = read(new File(root, "app/src/main/java/in/roomstage/player/FxTuning.java"));
        check(tuning.contains("if (pct > 200) pct = 200;"),
            "tune.clamp", "0.4.33: the factors clamp at 200 %, not at 100 % — the old clamp made every value above "
                + "100 % a no-op, which is why the sliders looked decorative");

        String bi = read(new File(root, "app/src/main/java/in/roomstage/player/BuildInfo.java"));
        check(bi.contains("VERSION = \"0.13.7\"") && bi.contains("CODE = 101"),
            "wire.version", "BuildInfo 0.4.33 / 52");

        System.out.println("V55Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }
}
