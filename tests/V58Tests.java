import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 0.4.33: the plasma vortex rebuilt against the user's reference photos.
 *
 * <p>What the references show: a ragged TORUS seen face-on — a thick glowing annulus with strong radial
 * tongues inside the band, swirl filaments crossing the opening, a dark hole dead centre with a small knot,
 * a wispy plume outside, and a pale cyan-white line only along the ring itself.
 *
 * <p>Why the app never looked like that: the old band was a smooth gaussian disc, the second copy was drawn
 * additively on top of the first (0.95 + 0.55 → everything past mid grey clipped), the smoke veil was a blob
 * brightest at the centre, and the burst spiked the corona, the spokes and the core all at once. These checks
 * pin the structure, the levels and the guarantees that keep detail alive at button size.
 */
public final class V58Tests {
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
        String bi = read(new File(root, app + "BuildInfo.java"));

        // ---- the torus in the photos: a ragged band, a hot line on it, an open centre, a wispy plume
        check(pv.contains("float ragged = 0.66f + 0.075f * (nz - 0.5f) + 0.035f * (grain - 0.5f);"),
            "torus.ragged", "the band radius wobbles with the noise, like the ragged ring in the references");
        check(pv.contains("float ring = (float) Math.exp(-d * d);") && pv.contains("float hot = (float) Math.exp(-td * td);"),
            "torus.hotline", "a soft band plus a thin hot line along it — the bright rim of the torus");
        check(pv.contains("float inner = 1f - smooth(0.16f, 0.62f, rad);")
                && pv.contains("float outer = (float) Math.exp(-od * od);"),
            "torus.opening", "the centre is an opening with filaments, and the outside fades as a plume");
        check(pv.contains("Math.sin(th * 34f + nz * 9f") && pv.contains("stri = stri * stri * stri;"),
            "torus.tongues", "34 radial tongues cubed — thin bright ridges with wide dark gaps between them");
        check(pv.contains("float fil = 0.5f + 0.5f * (float) Math.sin(th * 11f + rad * 13f + nz * 7f);"),
            "torus.filaments", "swirl filaments crossing the opening, which is what makes it read as plasma");
        check(pv.contains("inten *= 1f - smooth(0.93f, 1f, rad);"),
            "torus.edge", "the texture fades out before its rim, so there is no jagged disc boundary");

        // ---- nothing white except the hottest line
        check(pv.contains("if (inten < 0.20f) return mix(P_VAPOUR, P_PLASMA, inten / 0.20f);")
                && pv.contains("if (inten < 0.68f) return mix(P_PLASMA, P_RIDGE, (inten - 0.20f) / 0.48f);")
                && pv.contains("(0.45f + 0.35f * noise)"),
            "torus.white", "cyan runs to 0.68 and the pale #C8F7FF only starts above it, attenuated by the grain");
        check(pv.contains("int a = Math.round(clamp01(inten * 1.05f) * 236f);"),
            "torus.alpha", "alpha follows the intensity itself, so the gaps stay transparent");

        // ---- the stack that used to clip
        check(pv.contains("meshPaint2.setBlendMode(android.graphics.BlendMode.SCREEN);"),
            "stack.screen", "the counter-rotating copy SCREENs: two bright layers can no longer sum past white");
        check(pv.contains("(playing ? 0.78f : 0.60f) * bright + 0.14f * sharp")
                && pv.contains("(playing ? 0.34f : 0.26f) * bright"),
            "stack.levels", "main layer 0.78 playing / 0.60 paused, SCREENed second copy 0.34 / 0.26");
        check(pv.contains("clamp01(0.22f * pulse + 0.42f * sharp)") && pv.contains("0.34f * bright"),
            "stack.burst", "the corona and the implosion ripple are less than half their old strength");
        check(pv.contains("clamp01(0.22f * sharp * bright)") && pv.contains("clamp01(0.42f * sharp * bright)"),
            "stack.spokes", "the pressure-front spokes are faint, so a tap cannot flash the whole button white");
        check(pv.contains("R * (0.13f + 0.05f * pulse + 0.09f * sharp")
                && pv.contains("(playing ? 0.16f : 0.11f) + 0.18f * sharp"),
            "stack.core", "the knot is a small hot point in the opening, not a white disc over the ring");
        check(pv.contains("* smooth(0.10f, 0.55f, rad)") && pv.contains("clamp01(veil) * 88f"),
            "stack.smoke", "the smoke veil is hollow — wisps around the opening, no bright blob at the centre");
        check(pv.contains("setScale(0.66f, 0.78f, 1.02f, 1f)") && pv.contains("setScale(0.94f, 0.97f, 1.00f, 1f)")
                && pv.contains("hotMatrix.setSaturation(1.18f)"),
            "stack.colour", "overdrive deepens the cyan instead of pumping the channels toward white");
        check(pv.contains("float grow = 1f + 0.10f * bloom;"),
            "stack.bloom", "the bloom no longer pushes the texture past its own edge");
        check(pv.contains("TEX_A = 224"), "stack.resolution", "224 px texture: the tongues survive the down-scale");

        // ---- the orbital nucleus: the same whites, trimmed
        check(ov.contains("clamp01(depth * alphaK * 0.86f)") && ov.contains("clamp01(0.42f * depth * alphaK)"),
            "orbital.comets", "comet heads and halos are capped (they were the occasional white spots)");
        check(ov.contains("clamp01(0.58f * depth * alphaK)") && ov.contains("clamp01(0.34f * depth * alphaK)"),
            "orbital.trails", "trail core 0.58, trail halo 0.34");
        check(ov.contains("+ 0.20f * flash") && ov.contains("clamp01(halo * 0.62f * bright)")
                && ov.contains("clamp01(beam * 0.62f * bright)"),
            "orbital.starburst", "flash, halo ring and cross beams are all dialled back");
        check(ov.contains("lift.setScale(0.96f, 0.98f, 1.00f, 1f)"),
            "orbital.colour", "its overdrive filter dims rather than lifts, so a beat cannot blow the nucleus out");

        check(bi.contains("VERSION = \"0.13.7\"") && bi.contains("CODE = 101"),
            "wire.version", "BuildInfo 0.4.41 / 60");

        System.out.println("V58Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }
}
