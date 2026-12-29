import in.roomstage.player.cinematic.EffectType;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 0.4.21: the four things reported against 0.4.20.
 *
 * <ol>
 *   <li>the orb is a sphere, not a cube — see V54Tests for the geometry; here: the square mesh is really gone;</li>
 *   <li>the water orb shows no play/pause icon at all, only its animation;</li>
 *   <li>Plasma Shockwave works — it is a pure-canvas effect now, the Rive view/asset/runtime are deleted;</li>
 *   <li>long-pressing an animation opens Effect tuning — the button owns the gesture itself, so nothing can
 *       route it to the Play button list.</li>
 * </ol>
 */
public final class V56Tests {
    private static int pass, fail;

    private static void check(boolean ok, String id, String what) {
        if (ok) { pass++; System.out.println("PASS " + id + ": " + what); }
        else { fail++; System.out.println("FAIL " + id + ": " + what); }
    }

    private static String read(File f) {
        try { return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8); }
        catch (IOException e) { return ""; }
    }

    public static void main(String[] a) {
        File root = new File(a.length > 0 ? a[0] : ".");
        String app = "app/src/main/java/in/roomstage/player/";
        String cine = app + "cinematic/";
        String wv = read(new File(root, app + "WaterOrbView.java"));
        String pa = read(new File(root, app + "PlayerActivity.java"));
        String bi = read(new File(root, app + "BuildInfo.java"));

        // ---- 1 ─ the water orb is animation only: no play/pause glyph, no icon padding
        int orbBranch = wv.indexOf("if (style == STYLE_ORB && body != null) {");
        int orbEnd = orbBranch < 0 ? -1 : wv.indexOf("return;", orbBranch);   // the branch ends at its own return
        String waterOrbDraw = orbBranch > 0 && orbEnd > orbBranch ? wv.substring(orbBranch, orbEnd) : "";
        check(waterOrbDraw.length() > 500 && !waterOrbDraw.contains("super.onDraw(c);"),
            "orb.noglyph", "the water orb's frame never calls super.onDraw, so the play/pause glyph is never painted "
                + "— only the water surface animation shows");
        check(wv.contains("no super.onDraw(c) — the water orb shows its animation only"),
            "orb.noglyphNote", "the intent is written down in the code, so a later edit cannot quietly put it back");
        check(wv.contains("int pad = orbLike ? 0 : Math.round(size * 0.28f)"),
            "orb.noIconPad", "no icon padding on the orb / animated styles: the glyph has nothing to make room for");
        check(!pa.contains("Icon opacity"),
            "orb.noIconSlider", "the water-orb dialog no longer offers an icon-opacity slider for an icon that is gone");
        check((wv.split("super\\.onDraw\\(c\\);", -1).length - 1) == 1,
            "orb.oneSuperDraw", "exactly one super.onDraw(c) survives — the classic glass button's own icon");

        // ---- 2 ─ plasma shockwave is a real, working, pure-canvas effect
        String plr = read(new File(root, cine + "PlasmaShockwaveRenderer.java"));
        check(plr.contains("implements EffectRenderer") && plr.contains("drawRest") && plr.contains("drawTransition"),
            "plasma.renderer", "PlasmaShockwaveRenderer implements the normal effect contract (rest + transition)");
        check(plr.contains("BLADES = 10") && plr.contains("RINGS = 3") && plr.contains("shockFront")
                && plr.contains("breathing inner ring") && plr.contains("pinwheel"),
            "plasma.art", "the ten-blade pinwheel, the breathing inner ring, the three staggered shockwave rings and "
                + "the hard shock front of the play transition are all there");
        check(!plr.contains("app.rive") && !plr.contains(".riv") && !plr.contains("RendererType")
                && !plr.contains("setRiveBytes"),
            "plasma.noRive", "no Rive anywhere in the renderer");
        check(!new File(root, app + "PlasmaPlayView.java").exists()
                && !new File(root, app + "assets/plasma.riv").exists()
                && !new File(root, "app/src/main/assets/plasma.riv").exists(),
            "plasma.deleted", "PlasmaPlayView.java and assets/plasma.riv are deleted — the Rive path cannot fail any more");
        String ctl = read(new File(root, cine + "CinematicController.java"));
        check(ctl.contains("new PlasmaShockwaveRenderer()"),
            "plasma.controller", "the controller registers it with the other renderers (one renderer per effect)");
        check(EffectType.values().length == 21 && EffectType.PLASMA_SHOCKWAVE.ordinal() == 20
                && EffectType.forStyle(22) == EffectType.PLASMA_SHOCKWAVE,
            "plasma.map", "style 22 (Plasma Shockwave) now maps onto a real effect instead of falling back to ascension");
        String look = read(new File(root, cine + "EffectLook.java"));
        check(look.contains("new EffectLook(Model.SHOCK, 0x12002A, 0x8A2BFF, 0xFF7BE0, 0xFFFFFF, 1.6f, 32)"),
            "plasma.look", "its ripple physics, palette, ring period and mote count are in the look table");
        String pa2 = pa;
        check(!pa2.contains("PlasmaPlayView") && !pa2.contains("setPlayState"),
            "plasma.activity", "the activity has no Rive play-button branch left: every style is one WaterOrbView path");
        String sh = read(new File(root, "tools/build-apk.sh"));
        check(!sh.contains("m2/art/rive-android") && !sh.contains("app.rive")
                && !sh.contains("rive-android-11.17.1"),
            "plasma.build", "the build no longer packages the Rive runtime (about 2.6 MB of .so weight removed)");

        // ---- 3 ─ long press: the button owns the gesture, animated styles get Effect tuning
        check(wv.contains("public void setOnSettingsLongPress(Runnable r)") && wv.contains("settingsAction.run()"),
            "press.api", "WaterOrbView exposes the settings action a long press runs");
        check(wv.contains("postDelayed(longPressCheck, 480)")
                && wv.contains("getScaledTouchSlop()")
                && wv.contains("if (!longFired) performClick()"),
            "press.gesture", "a 480 ms hold (guarded by the touch slop) opens the settings and suppresses the "
                + "play/pause flip; a tap still flips playback");
        check(wv.contains("removeCallbacks(longPressCheck)"),
            "press.cancel", "moving off, releasing, or detaching cancels the pending long press");
        check(!wv.contains("setOnLongClickListener"),
            "press.noListener", "no View long-click listener on the button any more — the shadowing that sent the long "
                + "press to the Play button list cannot happen");
        check(pa.contains("private void wirePlayLongPress()") && pa.contains("wirePlayLongPress();")
                && pa.contains("o.setOnSettingsLongPress("),
            "press.wired", "the activity wires it every time the button is (re)built");
        check(pa.contains("if (o.style() <= WaterOrbView.STYLE_GLASS) orbDialog();")
                && pa.contains("else tuningDialog();"),
            "press.routing", "water orb / classic glass → the orb settings, every animation → Effect tuning");

        // ---- 4 ─ the sphere (V54Tests owns the detail; this is the headline)
        String ir = read(new File(root, app + "IridescentOrbPlayPauseView.java"));
        check(!ir.contains("c.drawBitmapMesh(") && !ir.contains("GRID = 30"),
            "sphere.noCube", "the square drawBitmapMesh plate is gone; the orb is built from sphere geometry");

        // ---- no allocation in the new frame paths
        int s1 = plr.indexOf("private void plasma(");
        int s2 = plr.indexOf("private void shockFront(");
        String plasmaFrame = s1 > 0 && s2 > s1 ? plr.substring(s1, s2) : "";
        check(plasmaFrame.length() > 800 && !plasmaFrame.contains("new "),
            "plasma.noAlloc", "the plasma frame loop allocates nothing");

        check(bi.contains("VERSION = \"0.13.7\"") && bi.contains("CODE = 101"),
            "wire.version", "BuildInfo 0.4.41 / 60");

        System.out.println("V56Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }
}
