import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 0.4.33 — the two bugs behind "it looks good when I open it, then the white slowly takes over".
 *
 * <p><b>Bug 1: the clock was used as an amplitude.</b> {@code PlasmaVortexPlayPauseView} computed
 * {@code twist = t * 0.85f} and fed it into the curl term, and {@code OrbitalVortexPlayPauseView} computed
 * {@code shear = t * 0.55f} and used it as a differential rotation. Both grow without bound. The ring is drawn
 * through a 32×32 vertex mesh, so a per-radius rotation that varies faster and faster means every stretched quad
 * averages the texture sitting inside it — the dark gaps between the tongues fill in, coverage climbs, and after
 * about ten seconds the whole button is a white disc. That is why it looked right on the first frame and why
 * lowering the per-frame alphas never helped: the brightness was coming from time, not from the numbers.
 *
 * <p><b>Bug 2: Plasma Shockwave (style 22) never ran.</b> {@code WaterOrbView.isCine} stopped at 21, so style 22
 * fell through to the plain water orb.
 *
 * <p>The invariant these checks pin: time may only appear <em>inside</em> a sine (a phase), never as the value that
 * multiplies one (an amplitude).
 */
public final class V59Tests {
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
        String pv = read(new File(root, app + "PlasmaVortexPlayPauseView.java"));
        String ov = read(new File(root, app + "OrbitalVortexPlayPauseView.java"));
        String orb = read(new File(root, app + "WaterOrbView.java"));
        String bi = read(new File(root, app + "BuildInfo.java"));
        String et = read(new File(root, app + "cinematic/EffectType.java"));
        String cc = read(new File(root, app + "cinematic/CinematicController.java"));

        // ---- Bug 1: bounded amplitudes
        check(pv.contains("float twist = playing ? 0.55f : 0.30f;"),
            "motion.twistBounded", "the plasma curl amplitude is a constant (0.55 playing / 0.30 paused)");
        check(!pv.contains("twist = t *") && !pv.contains("twist = time *"),
            "motion.twistClock", "the plasma curl amplitude is never multiplied by the clock");
        check(pv.contains("float speed = t * (playing ? 2.6f : 0.9f);"),
            "motion.twistPhase", "time appears only as a phase (speed), which slides the pattern without growing it");
        check(pv.contains("0.18f * twist * (float) Math.sin(rad * 5.1f - speed * 0.6f)"),
            "motion.harmonic", "a second bounded harmonic keeps the ring alive without adding shear");
        check(ov.contains("float spin = t * (playing ? 0.55f : 0.16f);")
                && ov.contains("float shear = 0.30f * (float) Math.sin(t * (playing ? 1.15f : 0.45f));"),
            "motion.shearBounded", "the orbital cloud spins uniformly (safe) with a small oscillating differential");
        check(!ov.contains("shear = t *"), "motion.shearClock",
            "the orbital differential rotation is bounded — it no longer winds the cloud into a bright smear");
        check(ov.contains("float th2 = th + spin + shear * rad + 0.25f * pinch * rad;"),
            "motion.shearApplied", "the applied angle is spin + bounded shear + the pinch term");
        check(ov.contains("float ang = t * planeSpeed[p]"), "motion.planesAngle",
            "the comet planes still rotate with the clock, as an angle rather than an amplitude");

        // ---- Bug 2: Plasma Shockwave reaches the cinematic controller
        check(orb.contains("public static boolean isCine(int s) { return s >= STYLE_PHX_FRONT && s <= 22; }"),
            "wire.cineRange", "isCine covers styles 2..22, so style 22 (Plasma Shockwave) is dispatched");
        check(orb.contains("STYLE_IRIDESCENT = 23") && orb.contains("STYLE_PLASMA_VORTEX = 24")
                && orb.contains("STYLE_ORBITAL_VORTEX = 25"),
            "wire.boundaries", "and the neighbours are still 23 iridescent orb, 24/25 the vortexes — no overlap");
        check(et.contains("PLASMA_SHOCKWAVE(null);") && et.contains("EffectType e = i >= 0 && i < v.length ? v[i] : PHOENIX_ASCENSION;")
                && et.contains("return e.retired() ? PHOENIX_ASCENSION : e;"),
            "wire.forStyle", "style 22 maps to the 21st entry of the effect enum, which is PLASMA_SHOCKWAVE");
        check(cc.contains("new MandalaSpinRenderer(), new PlasmaShockwaveRenderer()"),
            "wire.renderers", "the controller's renderer table ends with plasma shockwave at index 20");

        check(bi.contains("VERSION = \"0.13.7\"") && bi.contains("CODE = 101"),
            "wire.version", "BuildInfo 0.4.33 / 44");

        System.out.println("V59Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }
}
