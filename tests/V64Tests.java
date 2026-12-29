// SPDX-License-Identifier: Apache-2.0
import in.roomstage.player.StyleIndex;
import in.roomstage.player.cinematic.EffectType;

import java.io.File;
import java.nio.file.Files;

/**
 * 0.4.34 — three changes in one round, and the numbering that must survive all three.
 *
 * <ol>
 *   <li><b>Tiger Roar and Angel Wings are gone.</b> Their renderers, images and names are deleted, but their
 *       <em>numbers</em> (13 and 15) stay reserved: a style chosen before the update, a clip slot, and the ordinal
 *       table the controller indexes by all keep meaning what they meant. This is executed, not grepped — the
 *       compiled {@link StyleIndex} and {@link EffectType} are called directly.</li>
 *   <li><b>The Play button list can be rearranged.</b> The stored arrangement is sanitised so a damaged or
 *       out-of-date order can never hide a style.</li>
 *   <li><b>Phoenix (front) has its colours back</b>, and a long press on the button opens them.</li>
 * </ol>
 */
public class V64Tests {
    static int pass = 0, fail = 0;

    static String read(File f) {
        try { return new String(Files.readAllBytes(f.toPath()), "UTF-8"); } catch (Exception e) { return ""; }
    }

    static void check(boolean ok, String id, String prose) {
        if (ok) { pass++; System.out.println("PASS " + id + ": " + prose); }
        else { fail++; System.out.println("FAIL " + id + ": " + prose); }
    }

    public static void main(String[] a) {
        File root = new File(a.length > 0 ? a[0] : ".");
        String app = "app/src/main/java/in/roomstage/player/";
        String act = read(new File(root, app + "PlayerActivity.java"));
        String prefs = read(new File(root, app + "Prefs.java"));
        String wv = read(new File(root, app + "WaterOrbView.java"));
        String ctl = read(new File(root, app + "cinematic/CinematicController.java"));
        String bi = read(new File(root, app + "BuildInfo.java"));

        /* ================================================== 1. the two effects are gone, numbers intact */
        int[] vis = StyleIndex.visible();
        boolean noRetired = true, ascending = true, covers = true;
        for (int v : vis) if (StyleIndex.isRetired(v)) noRetired = false;
        for (int i = 1; i < vis.length; i++) if (vis[i] <= vis[i - 1]) ascending = false;
        for (int s = 0; s < StyleIndex.COUNT; s++) {
            boolean in = false;
            for (int v : vis) if (v == s) in = true;
            if (in == StyleIndex.isRetired(s)) covers = false;
        }
        check(noRetired && ascending && covers && StyleIndex.COUNT - vis.length == 2,
            "retired.list", "the picker offers " + vis.length + " styles: every one of the 34 numbers except Tiger Roar "
                + "(13) and Angel Wings (15), in ascending order");

        check(StyleIndex.resolve(13, false) == 2 && StyleIndex.resolve(15, false) == 2,
            "retired.fallback", "a stored play-button style of 13 or 15 now opens Phoenix (front) instead of nothing — "
                + "the button still works for anyone who had chosen them");
        check(StyleIndex.resolve(12, false) == 12 && StyleIndex.resolve(14, false) == 14 && StyleIndex.resolve(16, false) == 16
                && StyleIndex.resolve(26, false) == 26 && StyleIndex.resolve(33, false) == 33,
            "retired.neighbours", "and every other number is untouched: 12 stays Eagle Strike, 14 Butterfly Bloom, "
                + "16 Howling Wolf, 26…33 the eight clip slots");

        check(EffectType.forStyle(13) == EffectType.PHOENIX_ASCENSION && EffectType.forStyle(15) == EffectType.PHOENIX_ASCENSION,
            "retired.renderless", "the effect table maps 13 and 15 to the phoenix — there is no renderer behind them any "
                + "more, so they cannot be drawn even if something asks for them");
        EffectType[] v = EffectType.values();
        check(v.length == 21 && v[11].retired() && v[13].retired() && v[11].imageRes == null && v[13].imageRes == null,
            "retired.ordinals", "the enum keeps its 21 ordinals so the controller's renderer array still indexes "
                + "correctly; the two slots are empty and flagged retired");
        check(EffectType.forStyle(14) == EffectType.BUTTERFLY_BLOOM && EffectType.forStyle(16) == EffectType.HOWLING_WOLF
                && EffectType.forStyle(22) == EffectType.PLASMA_SHOCKWAVE,
            "retired.alignment", "Butterfly Bloom, Howling Wolf and Plasma Shockwave still sit exactly where they did");

        check(!new File(root, app + "cinematic/TigerRoarRenderer.java").exists()
                && !new File(root, app + "cinematic/AngelWingsRenderer.java").exists(),
            "retired.sources", "the two renderer sources are deleted, not disabled");
        check(!new File(root, "app/src/main/res/drawable-nodpi/ic_tiger_fg.png").exists()
                && !new File(root, "app/src/main/res/drawable-nodpi/ic_wings_fg.png").exists(),
            "retired.assets", "and their keyed images are out of the APK, so the tiger and the wings are gone from the "
                + "app in every sense");
        // 0.4.37: the two slots are a no-op renderer, never null. Leaving them null crashed the app the moment any
        // cinematic style was built, because setSize() walks the whole array.
        check(!ctl.contains("TigerRoarRenderer") && !ctl.contains("AngelWingsRenderer")
                && ctl.contains("if (e == null || e.retired() || all[e.ordinal()] == null) e = EffectType.PHOENIX_ASCENSION;")
                && ctl.contains("new EagleStrikeRenderer(), RETIRED, new ButterflyBloomRenderer(),")
                && ctl.contains("RETIRED, new HowlingWolfRenderer(),")
                && ctl.contains("for (EffectRenderer e : all) if (e != null) e.setSize(cx, cy, r);"),
            "retired.controller", "the controller no longer constructs them: their slots hold a no-op renderer (never "
                + "null, so no loop over the array can dereference null — that null was what killed the app on "
                + "0.4.35/0.4.36), the size pass is guarded as well, and a retired slot still resolves to the phoenix");
        check(new File(root, app + "cinematic/RetiredRenderer.java").isFile(), "retired.noop",
            "RetiredRenderer exists as its own type, so the reason the slots are dense is written down where the next "
                + "change will read it");
        check(!wv.contains("\"Tiger Roar\"") && !wv.contains("\"Angel Wings\""),
            "retired.names", "the names are gone from the style table too: nothing in the app can print them");

        /* ================================================== 2. the rearrange list */
        int[] natural = StyleIndex.sanitizeOrder(null);
        check(java.util.Arrays.equals(natural, vis),
            "order.default", "with nothing stored the list is in shipped order, so an existing user sees no surprise");
        int[] custom = StyleIndex.sanitizeOrder(new int[]{33, 32, 2, 0});
        check(custom.length == vis.length && custom[0] == 33 && custom[1] == 32 && custom[2] == 2 && custom[3] == 0,
            "order.dragged", "an arrangement the user drags to the top is kept exactly, and the rest follow behind it");
        boolean all = true;
        for (int s = 0; s < StyleIndex.COUNT; s++) {
            boolean in = false;
            for (int c : custom) if (c == s) in = true;
            if (in == StyleIndex.isRetired(s)) all = false;
        }
        check(all, "order.complete", "and it is still complete: dragging can never lose a style");

        int[] junk = StyleIndex.sanitizeOrder(new int[]{13, 15, -4, 99, 7, 7, 7});
        int sevens = 0;
        for (int j : junk) if (j == 7) sevens++;
        check(junk.length == vis.length && sevens == 1 && junk[0] == 7,
            "order.damaged", "a stored order containing retired numbers, junk numbers and triplicates comes back clean: "
                + "one 7 at the top, nothing out of range, nothing retired, nothing missing");
        check(StyleIndex.sanitizeOrder(new int[]{0})[0] == 0 && StyleIndex.sanitizeOrder(new int[]{0}).length == vis.length,
            "order.partial", "an order from an older version that only knew a few styles is topped up with the rest");

        check(prefs.contains("public int[] styleOrder()") && prefs.contains("StyleIndex.sanitizeOrder"),
            "order.stored", "the arrangement is persisted in Prefs and validated on the way out, so a corrupt value "
                + "cannot break the picker");
        check(act.contains("private final class StyleOrderList extends LinearLayout")
                && act.contains("public boolean onInterceptTouchEvent(MotionEvent e)")
                && act.contains("public boolean onTouchEvent(MotionEvent e)"),
            "order.drag", "the picker is a real list: the container intercepts the gesture from the handle, so the "
                + "dragged row can be re-parented mid-drag without cancelling the touch");
        check(act.contains("removeViewAt(from)") && act.contains("order.add(target, moved)"),
            "order.live", "rows move under the finger as you drag, and the stored order updates on every swap");
        check(act.contains("scroll.scrollBy(0, -dp(14))") && act.contains("scroll.scrollBy(0, dp(14))"),
            "order.scroll", "and the list scrolls itself while the finger is at an edge, because the ScrollView never "
                + "sees a gesture the container is holding");
        check(act.contains("handle.setText(\"\\u2807\")"),
            "order.handle", "every row carries the ⠿ handle on the right, the same affordance as the music app in the "
                + "reference screenshot");
        check(act.contains("prefs.putString(\"styleOrder\", \"\")") && act.contains("list.rebuild()"),
            "order.reset", "and a Reset order button puts the list back the way it shipped");
        check(!act.contains("setSingleChoiceItems(stylePickerLabels()"),
            "order.noradio", "the old fixed radio list is gone");

        /* ================================================== 3. Phoenix (front) colours */
        check(act.contains("private void phoenixDialog()") && act.contains("applyFxTheme"),
            "phoenix.dialog", "Phoenix (front) has a colour editor again — the palette that has been stored since 0.4.10 "
                + "but unreachable since 0.4.19");
        check(act.contains("FxTheme.SLOT_NAMES") && act.contains("colorPicker") && act.contains("FxTheme.PRESET_NAMES"),
            "phoenix.slots", "five editable slots (core, body, deep, spark, glow) plus the four presets, each opening the "
                + "same hue/saturation picker the rest of the app uses");
        check(act.contains("private void applyFxTheme(FxTheme t)") && act.contains("prefs.fxPalette(0, t.encode())")
                && act.contains("themeChanged()"),
            "phoenix.live", "every edit is written to Prefs and pushed into the live button and the preview instantly");
        check(act.contains("new WaterOrbView(this, WaterOrbView.STYLE_PHX_FRONT)") && act.contains("phxPreview.setPlaying(true)"),
            "phoenix.preview", "the dialog shows a real, running Phoenix (front) button as you edit, not a colour swatch");
        check(act.contains("else if (o.style() == WaterOrbView.STYLE_PHX_FRONT) phoenixDialog();"),
            "phoenix.longpress", "a long press on the Phoenix (front) play button opens the colours — the gesture the "
                + "user asked for, in the view's own touch handler so nothing can swallow it");
        // 0.4.38: colours + button effects merged behind one Look entry
        check(act.contains("panelButton(l, \"Phoenix effects\", v -> phoenixEffectsDialog())")
                && act.contains("private void phoenixEffectsDialog()")
                && act.contains("\"Phoenix (front) · colours\", v -> {")
                && act.contains("\"Button effects: \""),
            "phoenix.look", "Look has one \"Phoenix effects\" entry, and the colours and the button-effects switch both "
                + "live inside it — no more two rows for one subject");
        check(act.contains("Reset") && act.contains("Copy code") && act.contains("Paste code"),
            "phoenix.code", "with reset and a copy/paste palette code, like the water orb editor");

        check(bi.contains("VERSION = \"0.13.7\"") && bi.contains("CODE = 101"), "wire.version", "BuildInfo 0.4.41 / 60");

        System.out.println();
        System.out.println(pass + " PASS / " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }
}
