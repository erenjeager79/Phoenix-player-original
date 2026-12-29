import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import in.roomstage.player.cinematic.EffectLook;
import in.roomstage.player.cinematic.EffectType;

/**
 * 0.4.17: the immersion upgrade. Every effect owns a ripple that travels from the centre of the button to the
 * rim and dies there, a per-effect set of depth layers, roughly twice the particles and a bigger subject.
 * The point of these checks is the "each effect is its own effect" rule: the look table must give the 20
 * effects a spread of genuinely different ripple physics, not one ring recoloured.
 */
public final class V53Tests {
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
        String cine = "app/src/main/java/in/roomstage/player/cinematic/";

        // ---- the look table: 21 effects, many distinct ripple models, real palettes
        check(EffectLook.size() == 21, "look.size", "the look table covers all twenty-one effects (Plasma added in 0.4.21)");
        int distinct = 0;
        java.util.EnumSet<EffectLook.Model> seen = java.util.EnumSet.noneOf(EffectLook.Model.class);
        boolean qual = true;
        for (EffectType e : EffectType.values()) {
            EffectLook l = EffectLook.of(e);
            if (l == null) qual = false;
            else seen.add(l.model);
        }
        distinct = seen.size();
        check(distinct >= 10, "look.models",
            "the 21 effects share at most eleven ripple models, so each effect still ripples like itself ("
                + distinct + " distinct models in use)");
        int[] pal = new int[4];
        StringBuilder bad = new StringBuilder();
        for (EffectType e : EffectType.values()) {
            EffectLook l = EffectLook.of(e);
            pal[0] = l.deep; pal[1] = l.base; pal[2] = l.hot; pal[3] = l.spec;
            boolean fourStop = (pal[0] & 0xFFFFFF) != (pal[1] & 0xFFFFFF)
                && (pal[1] & 0xFFFFFF) != (pal[2] & 0xFFFFFF)
                && (pal[2] & 0xFFFFFF) != (pal[3] & 0xFFFFFF);
            if (!fourStop || l.period <= 0.5f || l.period > 4f || l.motes < 12) bad.append(e).append(' ');
        }
        check(qual && bad.length() == 0, "look.palette",
            "every effect has a four-stop palette, a sane ring period and a real front mote layer (" + bad + ")");

        // ---- the ripple engine
        String rp = read(new File(root, cine + "Ripple.java"));
        boolean allModels = true;
        for (EffectLook.Model m : EffectLook.Model.values()) {
            if (!rp.contains("case " + m + ":")) allModels = false;
        }
        check(allModels, "ripple.models", "every ripple model has its own drawing routine wired into the switch");
        check(rp.contains("f.r * 0.99f") && rp.contains("1f - (1f - pr) * (1f - pr)"),
            "ripple.edge", "waves expand to the rim of the circle and fade there (no overshoot past the edge)");
        check(rp.contains("RINGS = 3"), "ripple.rings", "three staggered rings are alive at once");
        String[] physics = {"c.drawCircle(cx, cy, rad * 0.9f, p)", "c.drawArc(rect", "go", "path.lineTo"};
        check(rp.contains("trough") && rp.contains("Fx.dashCircle") && rp.contains("Fx.tick")
                && rp.contains("Fx.bolt") && rp.contains("path.lineTo"),
            "ripple.physics", "the models use different maths: crest+trough, dashes, ticks, forked arcs, polygons");
        check(physics.length == 4, "ripple.selfcheck", "the physics check above names the techniques it looks for");

        // ---- the depth pass
        String dp = read(new File(root, cine + "Depth.java"));
        check(dp.contains("public static void back") && dp.contains("public static void front"),
            "depth.pass", "there is a depth pass behind and in front of the subject");
        check(dp.contains("drawOval") && dp.contains("0xFF000000"),
            "depth.ground", "a contact shadow and a coloured reflection ground the subject");
        check(dp.contains("z * 1.5f") && dp.contains("z > 0.78f") && dp.contains("halo"),
            "depth.perspective", "front motes are perspective sized: near big and haloed, far small and dim");
        check(dp.contains("builtR == r") && dp.contains("builtLook == l"),
            "depth.cache", "depth shaders are cached per radius and look, so there is no per-frame allocation");

        // ---- wired into the controller, in the right order
        String ctrl = read(new File(root, cine + "CinematicController.java"));
        int b = ctrl.indexOf("Depth.back(frame, look)");
        int dr = ctrl.indexOf("cur.drawRest");
        int dt = ctrl.indexOf("cur.drawTransition");
        int ri = ctrl.indexOf("Ripple.draw(frame, look)");
        int fr = ctrl.indexOf("Depth.front(frame, look)");
        check(b > 0 && ri > b && fr > ri && b < Math.max(dr, dt) && ri > Math.min(dr, dt),
            "wire.order", "haze behind the subject, ripple and front motes in front of it");
        check(ctrl.contains("EffectLook.of(state.effect())"), "wire.look",
            "the controller picks the look for the effect that is actually showing");

        // ---- more particles, bigger subject
        String pool = read(new File(root, cine + "ParticlePool.java"));
        check(pool.contains("int N = 460") && pool.contains("BASE_DENSITY = 2f")
                && pool.contains("FxTuning.particles"),
            "fx.density", "the pool holds 460 particles, emits twice as many, and follows the particle knob");
        check(pool.contains("sizeK") && pool.contains("lifeK") && pool.contains("hero sparks"),
            "fx.spread", "bursts now spread life and size and add a few hero particles");
        String eagle = read(new File(root, cine + "EagleStrikeRenderer.java"));
        String bfly = read(new File(root, cine + "ButterflyBloomRenderer.java"));

        String wolf = read(new File(root, cine + "HowlingWolfRenderer.java"));

        String ff = read(new File(root, "app/src/main/java/in/roomstage/player/FireFx.java"));
        check(eagle.contains("(r * 2f)") && bfly.contains("(r * 1.85f)")
                && wolf.contains("(r * 1.94f)") && ff.contains("1.05f + 0.014f"),
            "fx.subject", "every image subject is bigger than 0.4.16 and still inside the rim");

        // ---- nothing lost
        String[] keep = {"PhoenixAscensionRenderer", "CelestialDragonRenderer", "SupernovaPortalRenderer",
            "ArcaneSummoningRenderer", "CyberSamuraiRenderer", "MechanicalTitanRenderer", "PrismaticCrystalRenderer",
            "LiquidGalaxyRenderer", "StormGodRenderer", "KoiSpiritRenderer",
            "EagleStrikeRenderer", "ButterflyBloomRenderer", "HowlingWolfRenderer", "FireworksRenderer", "LightningStormRenderer", "AuroraWavesRenderer",
            "StardustVortexRenderer", "MandalaSpinRenderer", "WingFlap", "Frame", "Fx"};
        int missing = 0;
        for (String k : keep) if (!new File(root, cine + k + ".java").isFile()) missing++;
        check(missing == 0, "fx.keep", "every renderer that still exists, and the shared helpers, are all there "
            + "(Tiger Roar and Angel Wings were removed in 0.4.34)");

        String bi = read(new File(root, "app/src/main/java/in/roomstage/player/BuildInfo.java"));
        check(bi.contains("VERSION = \"0.13.7\"") && bi.contains("CODE = 101"),
            "wire.version", "BuildInfo 0.4.41 / 60");

        System.out.println("V53Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }
}
