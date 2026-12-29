// SPDX-License-Identifier: Apache-2.0
import in.roomstage.player.FxTheme;

import java.io.File;
import java.nio.file.Files;

/**
 * 0.4.10: the fire play-button effects reworked — Phoenix (front) only (the flying phoenix and ember fire are
 * gone), the FX1| palette codes (host-tested for real: encode / decode / damage fallback), the twelve-way style
 * picker and the wiring that keeps the water orb and the 0.4.7/0.4.8 contracts intact.
 */
public final class V50Tests {
    static int pass, fail;

    static void check(boolean ok, String name, String detail) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + name + ": " + detail);
    }

    public static void main(String[] a) throws Exception {
        File root = new File(a.length > 0 ? a[0] : ".");
        fxTheme();
        wiring(root);
        System.out.println("V50Tests: " + pass + " PASS, " + fail + " FAIL");
    }

    // ------------------------------------------------------------------ FxTheme (pure Java)
    static void fxTheme() {
        for (int i = 0; i < FxTheme.PRESET_NAMES.length; i++) {
            FxTheme p = FxTheme.preset(i);
            FxTheme d = FxTheme.decode(p.encode());
            boolean ok = d.name.equals(p.name);
            for (int k = 0; k < 5 && ok; k++) ok = d.c[k] == p.c[k];
            check(ok, "fx.preset." + i, p.name + " survives the FX1| code round trip");
        }
        FxTheme bad = FxTheme.decode("garbage|not-a-code");
        check(bad.name.equals(FxTheme.PRESET_NAMES[0]) && bad.c[0] == 0xFFFFE9A8,
            "fx.damage", "a damaged or missing code falls back to gold fire (the logo colours)");
        FxTheme t = FxTheme.preset(1);
        t.slot(0, 0x112233);
        check(t.slot(0) == 0xFF112233 && t.slot(9) == t.c[0] && FxTheme.live.length == 1,
            "fx.slot", "slot set keeps the alpha, out-of-range reads core; live[] holds the one fire palette");
    }

    // ------------------------------------------------------------------ wiring (source greps)
    static void wiring(File root) throws Exception {
        String wv = read(new File(root, "app/src/main/java/in/roomstage/player/WaterOrbView.java"));
        check(wv.contains("STYLE_PHX_FRONT = 2") && !wv.contains("STYLE_PHX_SIDE") && !wv.contains("STYLE_EMBER")
            && wv.contains("\"Phoenix (front)\"") && !wv.contains("\"Phoenix (flying)\"") && !wv.contains("\"Ember fire\"")
            && wv.contains("isFx") && wv.contains("FireFx"),
            "wire.styles", "the flying + ember styles are gone; Phoenix (front) still builds through FireFx");
        check(wv.contains("style != STYLE_GLASS") && wv.contains("spin.playing ? 1.55f : 0.65f"),
            "wire.contract", "fire draws only while visible like the orb: shared clock, calm when paused, squeeze + ripple");

        String fx = read(new File(root, "app/src/main/java/in/roomstage/player/FireFx.java"));
        check(fx.contains("ic_phoenix_fg") && fx.contains("keyed") && fx.contains("recoloured"),
            "wire.front", "Phoenix (front) is the app's own logo, keyed off its background, recoloured to the palette");
        check(!fx.contains("drawSide") && !fx.contains("drawEmber") && fx.contains("bird()"),
            "wire.frontonly", "flying + ember renderers deleted; bird() hands the keyed logo to the ascension reveal");

        String pa = read(new File(root, "app/src/main/java/in/roomstage/player/PlayerActivity.java"));
        // 0.4.19: the colour presets are replaced by one "Effect tuning" screen with five live knobs
        // 0.4.34: the picker is the draggable list (StyleOrderList), no longer an AlertDialog radio list
        check(pa.contains("pickPlayStyle") && pa.contains("private final class StyleOrderList extends LinearLayout")
            && !pa.contains("fxColorsDialog") && !pa.contains("setSingleChoiceItems(FxTheme.PRESET_NAMES")
            && pa.contains("panelButton(l, \"Effect tuning") && pa.contains("pushTuning()")
            && pa.contains("\"Play button: \"") && pa.contains("FxTheme.decode(prefs.fxPalette"),
            "wire.picker", "Look has the rearrangable style picker + Effect tuning (and, since 0.4.34, the phoenix "
                + "colour editor is back as its own entry)");

        String pr = read(new File(root, "app/src/main/java/in/roomstage/player/Prefs.java"));
        check(pr.contains("StyleIndex.resolve") && pr.contains("STYLE_NAMES.length") && pr.contains("fxPalette")
                && pr.contains("buttonFx") && pr.contains("styleV2"),
            "wire.prefs", "playButtonStyle accepts the twenty-four styles, migrates old indices, keeps Button effects");
    }

    static String read(File f) throws Exception { return new String(Files.readAllBytes(f.toPath()), "UTF-8"); }
}
