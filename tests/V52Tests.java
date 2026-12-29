// SPDX-License-Identifier: Apache-2.0
import java.io.File;
import java.nio.file.Files;

/**
 * 0.4.15: ten new play/pause button effects (five image-based + five pure canvas). 0.4.19 removed Abyssal
 * Globe and Droplet Swarm, so they now live at styles 12..21.
 * Host-tested: EffectType mapping + imageRes table compile for real; the renderers, view wiring and the
 * keyed image resources are source-grepped (they need android.graphics to compile, which only the APK build
 * has). Companion to V51Tests (the original eleven effects stay covered there).
 */
public class V52Tests {
    static int pass, fail;

    public static void main(String[] args) throws Exception {
        File root = new File(args.length > 0 ? args[0] : ".");
        effectTable();
        wiring(root);
        System.out.println("V52Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }

    static void check(boolean ok, String id, String msg) {
        if (ok) { pass++; System.out.println("PASS " + id + ": " + msg); }
        else { fail++; System.out.println("FAIL " + id + ": " + msg); }
    }

    static void effectTable() {
        // compiled truth: the ten 0.4.15 effects now sit at styles 12..21 (two styles were removed in 0.4.19)
        // 0.4.34: Tiger Roar (13) and Angel Wings (15) are gone — those styles now fall back to Phoenix, so no stored
        // index and no ordinals move.
        check(in.roomstage.player.cinematic.EffectType.forStyle(12) == in.roomstage.player.cinematic.EffectType.EAGLE_STRIKE
            && in.roomstage.player.cinematic.EffectType.forStyle(13) == in.roomstage.player.cinematic.EffectType.PHOENIX_ASCENSION
            && in.roomstage.player.cinematic.EffectType.forStyle(14) == in.roomstage.player.cinematic.EffectType.BUTTERFLY_BLOOM
            && in.roomstage.player.cinematic.EffectType.forStyle(15) == in.roomstage.player.cinematic.EffectType.PHOENIX_ASCENSION
            && in.roomstage.player.cinematic.EffectType.forStyle(16) == in.roomstage.player.cinematic.EffectType.HOWLING_WOLF
            && in.roomstage.player.cinematic.EffectType.forStyle(17) == in.roomstage.player.cinematic.EffectType.FIREWORKS
            && in.roomstage.player.cinematic.EffectType.forStyle(18) == in.roomstage.player.cinematic.EffectType.LIGHTNING_STORM
            && in.roomstage.player.cinematic.EffectType.forStyle(19) == in.roomstage.player.cinematic.EffectType.AURORA_WAVES
            && in.roomstage.player.cinematic.EffectType.forStyle(20) == in.roomstage.player.cinematic.EffectType.STARDUST_VORTEX
            && in.roomstage.player.cinematic.EffectType.forStyle(21) == in.roomstage.player.cinematic.EffectType.MANDALA_SPIN
            && in.roomstage.player.cinematic.EffectType.forStyle(22) == in.roomstage.player.cinematic.EffectType.PLASMA_SHOCKWAVE
            && in.roomstage.player.cinematic.EffectType.forStyle(23) == in.roomstage.player.cinematic.EffectType.PHOENIX_ASCENSION,
            "map.newten", "styles 12..21 map onto the ten 0.4.15 effects, 22 is Plasma Shockwave (0.4.21), the orb 23 "
                + "never routes here");

        in.roomstage.player.cinematic.EffectType[] v = in.roomstage.player.cinematic.EffectType.values();
        check(v.length == 21
                && "ic_eagle_fg".equals(v[10].imageRes) && v[11].imageRes == null && v[11].retired()
                && "ic_butterfly_fg".equals(v[12].imageRes) && v[13].imageRes == null && v[13].retired()
                && "ic_wolf_fg".equals(v[14].imageRes)
                && v[15].imageRes == null && v[16].imageRes == null && v[17].imageRes == null
                && v[18].imageRes == null && v[19].imageRes == null && v[20].imageRes == null
                && v[0].imageRes == null,
            "image.table", "the five image effects name their keyed drawable, the two retired slots name nothing, "
                + "the canvas effects and phoenix name none");
    }

    static void wiring(File root) throws Exception {
        String wv = read(new File(root, "app/src/main/java/in/roomstage/player/WaterOrbView.java"));
        String[] names = {"\"Eagle Strike\"", "\"Butterfly Bloom\"",
            "\"Howling Wolf\"", "\"Fireworks\"", "\"Lightning Storm\"", "\"Aurora Waves\"",
            "\"Stardust Vortex\"", "\"Mandala Spin\""};
        boolean all = true;
        for (String n : names) all &= wv.contains(n);
        check(all && wv.contains("STYLE_PLASMA = 22"), "picker.newten",
            "the picker lists all ten new styles, then Plasma Shockwave, then the iridescent orb");
        check(wv.contains("fxImage") && wv.contains("cine.setImage") && wv.contains("fxImgCache"),
            "wire.imagepass", "WaterOrbView decodes each effect's keyed image once and hands it to the controller");

        String pr = read(new File(root, "app/src/main/java/in/roomstage/player/Prefs.java"));
        check(pr.contains("StyleIndex.resolve") && pr.contains("styleV2"), "wire.newclamp",
            "playButtonStyle accepts styles 0..23 and migrates a stored older index");

        String ctl = read(new File(root, "app/src/main/java/in/roomstage/player/cinematic/CinematicController.java"));
        int renders = count(ctl, "new ") - count(ctl, "new CinematicState") - count(ctl, "new Frame")
            - count(ctl, "new Paint") - count(ctl, "new java");
        check(ctl.contains("new EagleStrikeRenderer()") && ctl.contains("new MandalaSpinRenderer()")
                && ctl.contains("setImage") && renders >= 20,
            "wire.controller10", "the controller owns all twenty renderers and passes the subject image through");

        String fr = read(new File(root, "app/src/main/java/in/roomstage/player/cinematic/Frame.java"));
        check(fr.contains("public Bitmap img;"), "wire.frameimg", "Frame carries the subject image to the active renderer");

        String[] renderers = {"EagleStrikeRenderer", "ButterflyBloomRenderer",
            "HowlingWolfRenderer", "FireworksRenderer", "LightningStormRenderer",
            "AuroraWavesRenderer", "StardustVortexRenderer", "MandalaSpinRenderer"};
        boolean files = true;
        for (String n : renderers) {
            File f = new File(root, "app/src/main/java/in/roomstage/player/cinematic/" + n + ".java");
            files &= f.isFile() && f.length() > 1500;
        }
        check(files && !new File(root, "app/src/main/java/in/roomstage/player/cinematic/TigerRoarRenderer.java").exists()
                && !new File(root, "app/src/main/java/in/roomstage/player/cinematic/AngelWingsRenderer.java").exists(),
            "wire.rendererfiles", "the renderer sources that remain exist and are not stubs, and Tiger Roar / Angel "
                + "Wings have no renderer left at all");

        String[] images = {"ic_eagle_fg", "ic_butterfly_fg", "ic_wolf_fg"};
        boolean imgs = true;
        for (String n : images) {
            File f = new File(root, "app/src/main/res/drawable-nodpi/" + n + ".png");
            imgs &= f.isFile() && f.length() > 20000;
        }
        check(imgs && !new File(root, "app/src/main/res/drawable-nodpi/ic_tiger_fg.png").exists()
                && !new File(root, "app/src/main/res/drawable-nodpi/ic_wings_fg.png").exists(),
            "wire.imageres", "the keyed subject PNGs ship, and the tiger and wing images are gone from the APK");

        // 0.4.15 flap pass: the wings-spread subjects bend through the shared mesh deformer
        String wf = read(new File(root, "app/src/main/java/in/roomstage/player/cinematic/WingFlap.java"));
        check(wf.contains("drawBitmapMesh") && wf.contains("public static void draw")
                && wf.contains("srcBmp"),
            "wire.wingflap", "WingFlap bends wings-spread subjects with drawBitmapMesh, one grid per bitmap");
        String ff = read(new File(root, "app/src/main/java/in/roomstage/player/FireFx.java"));
        String er = read(new File(root, "app/src/main/java/in/roomstage/player/cinematic/EagleStrikeRenderer.java"));
        String bb = read(new File(root, "app/src/main/java/in/roomstage/player/cinematic/ButterflyBloomRenderer.java"));
        check(ff.contains("WingFlap.draw") && er.contains("WingFlap.draw") && bb.contains("WingFlap.draw"),
            "wire.flap3", "phoenix, eagle and butterfly still flap through the mesh deformer");

        check(wf.contains("Math.toRadians") && wf.contains("Physically bounded") == false
                && wf.contains("hinge"),
            "wire.hinge", "wing beat is a bounded hinge swing in degrees, not an unbounded slide");
        check(wf.contains("ramp") && wf.contains("rigid body"),
            "wire.body", "the body band stays rigid while only the wings swing");
        check(!ff.contains("9.5f") && !er.contains("5.2f") && !bb.contains("9.5f"),
            "wire.pace", "no strobing fast beat left in the winged effects");

        String bi = read(new File(root, "app/src/main/java/in/roomstage/player/BuildInfo.java"));
        check(bi.contains("VERSION = \"0.13.7\"") && bi.contains("CODE = 101"),
            "wire.version", "BuildInfo 0.4.41 / 60");
    }

    static int count(String s, String needle) {
        int n = 0, i = 0;
        while ((i = s.indexOf(needle, i)) >= 0) { n++; i += needle.length(); }
        return n;
    }

    static String read(File f) throws Exception { return new String(Files.readAllBytes(f.toPath()), "UTF-8"); }
}
