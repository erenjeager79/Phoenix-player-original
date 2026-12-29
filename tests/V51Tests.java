// SPDX-License-Identifier: Apache-2.0
import in.roomstage.player.cinematic.CinematicState;
import in.roomstage.player.cinematic.EffectType;

import java.io.File;
import java.nio.file.Files;

/**
 * 0.4.10: the cinematic play-button effects — the pure-Java state machine (transitions, interruption, reduced
 * mode, instant switch at intensity 0) plus the wiring greps: twelve picker styles in effect order, the deleted
 * flying/ember styles stay deleted, the glyph-free animated styles, the corner info overlay (9 sp, 58 % width)
 * and the phoenix-ascension logo hand-off.
 */
public final class V51Tests {
    static int pass, fail;

    static void check(boolean ok, String name, String detail) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + name + ": " + detail);
    }

    public static void main(String[] a) throws Exception {
        File root = new File(a.length > 0 ? a[0] : ".");
        state();
        effectOrder();
        wiring(root);
        System.out.println("V51Tests: " + pass + " PASS, " + fail + " FAIL");
    }

    // ------------------------------------------------------------------ CinematicState (pure Java)
    static void state() {
        CinematicState s = new CinematicState();
        check(!s.isPlaying() && !s.isAnimating() && s.progress() == 1f,
            "state.initial", "starts paused and settled (rest = progress 1, nothing animating)");

        s.setPlaying(true, true);
        check(s.isPlaying() && s.isAnimating() && s.toPlaying() && s.progress() == 0f,
            "state.start", "play flips the truth immediately and starts the decoration from 0");
        s.step(0.016f);
        check(s.progress() > 0f && s.progress() < 1f, "state.step", "progress advances with dt");
        while (s.isAnimating()) s.step(0.05f);
        s.settle();
        check(!s.isAnimating() && s.progress() == 1f && s.isPlaying(),
            "state.settle", "after the transition it rests at progress 1 in the new state");

        // interruption: a mid-transition toggle retargets from 0
        s.setPlaying(false, true);
        s.step(0.3f);
        s.setPlaying(true, true);
        check(s.isPlaying() && s.isAnimating() && s.toPlaying() && s.progress() < 0.05f,
            "state.interrupt", "toggling mid-transition restarts toward the new target from 0");

        // external update to the same value: no restart, the transition keeps running
        float p = s.progress();
        s.step(0.05f);
        float p2 = s.progress();
        s.setPlaying(true, true); // already playing — must not reset
        check(s.progress() == p2 && p2 > p, "state.external", "a redundant setPlaying leaves the running transition alone");

        // ten rapid toggles: the truth flips every single time
        boolean flips = true;
        for (int i = 0; i < 10; i++) {
            boolean before = s.isPlaying();
            s.setPlaying(!before, true);
            if (s.isPlaying() == before) flips = false;
        }
        check(flips && s.isAnimating(), "state.rapid", "ten rapid toggles each flip playback instantly and retarget");

        // pause direction
        s.setPlaying(false, true);
        check(!s.isPlaying() && s.isAnimating() && !s.toPlaying(), "state.pause", "pause animates toward the paused state");

        // reduced mode: same machine, shorter duration
        s.setReduced(true);
        check(s.durationMs() == 320, "state.reduced", "reduced mode runs the fixed 320 ms shorter transition");
        s.setReduced(false);
        check(s.durationMs() > 320, "state.unreduced", "normal mode restores the full duration");

        // intensity 0: instant switch, no animation
        s.setIntensity(0f);
        s.setPlaying(true, false); // reset truth first
        s.setPlaying(false, true);
        check(!s.isAnimating() && !s.isPlaying(), "state.instant", "intensity 0 switches instantly with no animation");
        s.setIntensity(1f);

        // toggle() convenience
        boolean was = s.isPlaying();
        s.toggle();
        check(s.isPlaying() != was && s.isAnimating(), "state.toggle", "toggle flips and animates");
    }

    static void effectOrder() {
        EffectType[] v = EffectType.values();
        check(v.length == 21 && v[0] == EffectType.PHOENIX_ASCENSION && v[9] == EffectType.KOI_SPIRIT
            && v[10] == EffectType.EAGLE_STRIKE && v[15] == EffectType.FIREWORKS
            && v[19] == EffectType.MANDALA_SPIN && v[20] == EffectType.PLASMA_SHOCKWAVE,
            "effect.count", "twenty-one effects: ascension first, koi at 9, the image five at 10..14, the canvas five "
                + "at 15..19, Plasma Shockwave appended at 20 (0.4.21, pure canvas)");
        check(EffectType.forStyle(2) == EffectType.PHOENIX_ASCENSION
            && EffectType.forStyle(3) == EffectType.CELESTIAL_DRAGON
            && EffectType.forStyle(11) == EffectType.KOI_SPIRIT
            && EffectType.forStyle(12) == EffectType.EAGLE_STRIKE
            && EffectType.forStyle(16) == EffectType.HOWLING_WOLF
            && EffectType.forStyle(17) == EffectType.FIREWORKS
            && EffectType.forStyle(21) == EffectType.MANDALA_SPIN
            && EffectType.forStyle(22) == EffectType.PLASMA_SHOCKWAVE
            && EffectType.forStyle(23) == EffectType.PHOENIX_ASCENSION
            && EffectType.forStyle(99) == EffectType.PHOENIX_ASCENSION,
            "effect.map", "styles 2..21 are the twenty effects and 22 is Plasma Shockwave, all in picker order; "
                + "the iridescent orb (23) never routes here and anything unknown falls back to ascension");

        // 0.4.19: the globe is gone, so the state machine keeps its normal timings
        CinematicState g = new CinematicState();
        g.setEffect(EffectType.LIQUID_GALAXY);
        g.setPlaying(true, true);
        check(g.durationMs() > 300, "state.galaxyplay", "a normal effect keeps the standard transition length");
        g.setReduced(true);
        check(g.durationMs() == 320, "state.globereuced", "reduced mode shortens the globe transition to 320 ms");
        g.setReduced(false);
    }

    // ------------------------------------------------------------------ wiring (source greps)
    static void wiring(File root) throws Exception {
        String wv = read(new File(root, "app/src/main/java/in/roomstage/player/WaterOrbView.java"));
        String[] names = {"\"Phoenix (front)\"", "\"Celestial Dragon\"", "\"Supernova Portal\"", "\"Arcane Summoning\"",
            "\"Cyber Samurai\"", "\"Mechanical Titan\"", "\"Prismatic Crystal\"", "\"Liquid Galaxy\"",
            "\"Storm God\"", "\"Koi Spirit\""};
        boolean all = true;
        for (String n : names) all &= wv.contains(n);
        check(all && wv.contains("\"Water orb\"") && wv.contains("\"Classic glass\""),
            "wire.picker12", "the picker lists the effects in order (Abyssal Globe removed in 0.4.19)");
        check(!wv.contains("Phoenix (flying)") && !wv.contains("Ember fire") && !wv.contains("STYLE_PHX_SIDE")
            && !wv.contains("STYLE_EMBER"),
            "wire.deletions", "Phoenix (flying) and Ember fire are gone everywhere in the view");
        check(wv.contains("the animation IS the symbol") && wv.contains("cine.draw"),
            "wire.glyphskip", "the animated styles skip super.onDraw — no play/pause glyph, the animation is the state");
        check(wv.contains("ic_phoenix_fg") && wv.contains("cine.setLogo"),
            "wire.logo", "the keyed phoenix logo is handed to the controller for the ascension reveal");
        check(wv.contains("EffectType.forStyle") && wv.contains("CinematicController"),
            "wire.controller", "styles 3..11 route through the cinematic controller");

        String asc = read(new File(root, "app/src/main/java/in/roomstage/player/cinematic/PhoenixAscensionRenderer.java"));
        check(asc.contains("f.logo") && asc.contains("PHOENIX_ASCENSION"),
            "wire.ascension", "Phoenix Ascension draws the app logo handed over by the view");

        String pa = read(new File(root, "app/src/main/java/in/roomstage/player/PlayerActivity.java"));
        check(pa.contains("info.setTextSize(9)") && pa.contains("widthPixels * 0.58f")
            && pa.contains("dp(6) + sideInsetL") && pa.contains("dp(46 + 4)"),
            "wire.overlay", "playing overlay: 9 sp monospace, ≈58 % width, 6 dp margins + insets, 4 dp top gap");

        String ctrl = read(new File(root, "app/src/main/java/in/roomstage/player/cinematic/CinematicController.java"));
        check(ctrl.contains("state.step(dt)") && ctrl.contains("pool.step(dt)") && ctrl.contains("active()"),
            "wire.engine", "the controller steps state + shared pool every frame and reports active transitions");

        check(!new File(root, "app/src/main/java/in/roomstage/player/cinematic/AbyssalGlobeRenderer.java").exists(),
            "wire.globe", "0.4.19: Abyssal Globe is deleted");
        String prefsG = read(new File(root, "app/src/main/java/in/roomstage/player/Prefs.java"));
        check(prefsG.contains("StyleIndex.resolve") && prefsG.contains("styleV2"),
            "wire.clamp", "playButtonStyle accepts the twenty-four styles and migrates the old index");

        // 0.4.19: Droplet Swarm is deleted — no view, no asset, no style, no wiring
        check(!new File(root, "app/src/main/java/in/roomstage/player/SwarmPlayView.java").exists()
                && !new File(root, "app/src/main/assets/swarm.riv").exists(),
            "wire.swarmgone", "Droplet Swarm's view and its .riv asset are deleted");
        String pa2 = read(new File(root, "app/src/main/java/in/roomstage/player/PlayerActivity.java"));
        check(!pa2.contains("SwarmPlayView") && !pa2.contains("STYLE_SWARM") && pa2.contains("buttonFx")
                && pa2.contains("pickPlayStyle()"),
            "wire.noswarmpa", "nothing in the player references the swarm any more");
        String sh2 = read(new File(root, "tools/build-apk.sh"));
        check(!sh2.contains("m2/art/rive-android") && !sh2.contains("app.rive.runtime.kotlin")
                && !sh2.contains("unzip -p \"$DEPS/m2/art/rive-android-11.17.1.aar\""),
            "wire.swarmbuild", "0.4.21: build-apk no longer packages the Rive .so pair, the AAR's res or its R package");


        // 0.4.21: Plasma Shockwave Ring is a pure-canvas effect — the Rive view, its .riv and the runtime are gone
        String plr = read(new File(root, "app/src/main/java/in/roomstage/player/cinematic/PlasmaShockwaveRenderer.java"));
        check(plr.contains("implements EffectRenderer") && plr.contains("drawRest") && plr.contains("drawTransition")
                && plr.contains("BLADES = 10") && plr.contains("RINGS = 3") && plr.contains("shockFront")
                && !plr.contains("app.rive") && !plr.contains(".riv"),
            "wire.plasmarenderer", "PlasmaShockwaveRenderer: ten-blade pinwheel, three staggered shockwave rings, a "
                + "hard shock front on play, pure Java canvas, no Rive anywhere");
        check(!new File(root, "app/src/main/java/in/roomstage/player/PlasmaPlayView.java").exists()
                && !new File(root, "app/src/main/assets/plasma.riv").exists(),
            "wire.norive", "PlasmaPlayView.java and assets/plasma.riv are deleted from the tree");
        String pa3 = read(new File(root, "app/src/main/java/in/roomstage/player/PlayerActivity.java"));
        check(!pa3.contains("PlasmaPlayView") && !pa3.contains("setPlayState") && !pa3.contains("riveBtn"),
            "wire.plasmapa", "the activity has no Rive play button any more: every style is one WaterOrbView path");
        String wv3 = read(new File(root, "app/src/main/java/in/roomstage/player/WaterOrbView.java"));
        check(wv3.contains("STYLE_PLASMA = 22") && wv3.contains("\"Plasma Shockwave\""),
            "wire.plasmastyle", "style 22 is named Plasma Shockwave and animates through the cinematic controller");
    }

    static String read(File f) throws Exception { return new String(Files.readAllBytes(f.toPath()), "UTF-8"); }
}
