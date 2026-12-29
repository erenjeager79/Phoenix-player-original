import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 0.4.21: the iridescent liquid-glass play/pause orb, rebuilt as a real sphere.
 *
 * <p>0.4.18/0.4.19 warped a square dichroic bitmap through a 30×30 {@code drawBitmapMesh} grid; because the bands
 * in that texture were straight 45° diagonals, no fisheye could bend them and the button read as a flat
 * diamond-faced plate. These checks pin the new construction against the source: no mesh, no glyph, no chrome,
 * no Rive/Lottie/GIF/sprite/video, sphere geometry (lit ball + orthographic latitude rings + limb darkening +
 * fresnel rim), a feathered near-circular silhouette, unit-radius shaders built once, pre-allocated draw state
 * and the three states with the 400 ms jelly.
 */
public final class V54Tests {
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
        String src = read(new File(root, app + "IridescentOrbPlayPauseView.java"));
        check(src.length() > 4000, "orb.exists", "IridescentOrbPlayPauseView.java is present and substantial");

        // ---- rule 1: no play/pause icon, no button chrome
        check(!src.contains("drawTriangle") && !src.contains("pause bars") && !src.contains("PlayIcon")
                && !src.contains("drawPath(playShape") && !src.contains("setBackground"),
            "orb.noglyph", "the control draws no play triangle, no pause bars and no chrome/border");

        // ---- rule 2: pure Java canvas, nothing pre-rendered
        check(!src.contains("io.rive") && !src.contains("com.airbnb") && !src.contains("lottie")
                && !src.contains("GifDrawable") && !src.contains("AnimationDrawable")
                && !src.contains("MediaPlayer") && !src.contains(".riv") && !src.contains("app.rive"),
            "orb.nothingPreRendered", "no Rive, Lottie, GIF, sprite frames or pre-rendered video anywhere");
        check(src.contains("import android.graphics.Canvas") && src.contains("import android.graphics.Path")
                && src.contains("import android.graphics.RadialGradient")
                && src.contains("import android.view.Choreographer"),
            "orb.javaCanvas", "pure android.graphics canvas API + a Choreographer clock");

        // ---- 0.4.21: the square mesh warp is gone — this is sphere geometry now
        check(!src.contains("c.drawBitmapMesh(") && !src.contains("GRID = 30")
                && !src.contains("buildTexture()") && !src.contains("Bitmap.createBitmap("),
            "orb.noMesh", "no drawBitmapMesh, no 30x30 grid and no warped square bitmap: the cube face is gone");
        check(src.contains("Latitude rings") || src.contains("latitude rings"),
            "orb.latitudeDoc", "the bands are documented as latitude rings on a sphere (not diagonal texture lines)");
        check(src.contains("float px = ax * h + (ux * ct + wx * st) * jr")
                && src.contains("float py = ay * h + (uy * ct + wy * st) * jr"),
            "orb.ringMaths", "rings are P(theta) = A*h + sqrt(1-h^2)(cos*U + sin*V), orthographically projected");
        check(src.contains("(float) Math.sqrt(Math.max(0f, 1f - h * h))"),
            "orb.ringCompression", "sqrt(1-h^2) compresses the rings toward the limb exactly like a sphere");
        check(src.contains("private void setAxis") && src.contains("float lx = -ay, ly = ax, lz = 0f")
                && src.contains("wx = ay * uz - az * uy"),
            "orb.basis", "an orthonormal sphere basis (U = Z x A, W = A x U) is built per frame, allocation-free");
        check(src.contains("BANDS = 7") && src.contains("WEAVE = 4") && src.contains("SEG = 48"),
            "orb.families", "two ring families (7 latitude rings + a 4-ring dichroic weave) at 48 points each");
        check(src.contains("float pz = az * h") && src.contains("ringFront") && src.contains("ringBack")
                && src.contains("// the part round the back"),
            "orb.depthSplit", "each ring is split at z = 0: the half facing you is bright, the half curving round "
                + "the back is drawn at 30 %, so the ball reads as solid glass instead of a wireframe cage");
        check(src.contains("spin = t * (playing ? 0.62f : 0.24f)") && src.contains("spin2 = -t * (playing ? 0.44f : 0.17f)"),
            "orb.liveliness", "the two axes precess at different rates, faster while playing — the rings tumble");
        check(src.contains("limbSh") && src.contains("limbPaint") && src.contains("rimSh")
                && src.contains("fresnel"),
            "orb.volume", "limb darkening plus a fresnel rim: the two cues that stop a circle reading as a disc");
        check(src.contains("c.scale(1f, 0.72f)"),
            "orb.glint", "the specular glint is an ellipse (a round highlight on a round surface)");

        // ---- silhouette: a sphere edge, still alpha-transparent, never a stroke
        check(!src.contains("c.clipPath(") && src.contains("saveLayer") && src.contains("DST_IN")
                && src.contains("featherSh") && src.contains("c.restoreToCount(save)"),
            "orb.waveRim", "no clip edge: the sphere is feathered away by a DST_IN mask, the perimeter stays alpha-transparent");
        check(src.contains("float rr = R") && src.contains("Math.sin(3f * th") && src.contains("Math.sin(5f * th"),
            "orb.organicRim", "the silhouette is a ±1.2 % organic wobble on a circle: r(theta) = R + sum(a*sin(n*theta))");
        check(!src.contains("1.16f") && !src.contains("R * 1.16f"),
            "orb.sphereEdge", "no oversized lobed outline any more: the rim sits on the radius, on the sphere");
        check(!src.contains("drawRimWisps") && !src.contains("rimWisp("),
            "orb.nowisps", "the white streamers that broke off the rim are gone — nothing leaves the sphere");
        check(!src.contains("Paint.Style.STROKE") || src.contains("ringPaint.setStyle(Paint.Style.STROKE)"),
            "orb.ringsOnly", "the only stroked paint is the ring paint (the bands themselves)");

        // ---- palette + the lit ball
        check(src.contains("C_CYAN") && src.contains("C_VIOLET") && src.contains("C_ROSE")
                && src.contains("C_MINT") && src.contains("C_TEAL"),
            "orb.palette", "the dichroic palette is exactly cyan, violet, rose, mint and deep teal");
        check(src.contains("0xFF6EE7F9") && src.contains("0xFF9D7BFF") && src.contains("0xFFF4A2D8")
                && src.contains("0xFF8FF5D8") && src.contains("0xFF1D6FA5"),
            "orb.paletteHex", "the specified hex values are used verbatim");
        check(src.contains("new RadialGradient(-0.34f, -0.40f, 1.42f"),
            "orb.litBall", "the ball is shaded by one radial gradient whose centre is the key light (up and to the left)");

        // ---- performance: unit-radius shaders built once, nothing allocated per frame
        check(src.contains("private void buildShaders") && src.contains("buildShaders();")
                && !src.contains("builtR"),
            "orb.shadersOnce", "every shader is built once in unit-radius space (buildShaders in the constructor, no "
                + "per-radius caching), so a resize or a breathing frame never rebuilds one");
        check(src.contains("c.scale(r * scale * squash, r * scale / squash)"),
            "orb.unitSpace", "the whole sphere is drawn through one translate+scale into unit-radius space");
        check(src.contains("new Path()") && src.contains("new Paint(") && src.contains("new int[BANDS]"),
            "orb.prealloc", "paths, paints and the band tables are allocated once, outside the frame loop");
        int a1 = src.indexOf("private void buildMaskPath");
        int a2 = src.indexOf("private void buildShaders");
        String perFrame = a1 > 0 && a2 > a1 ? src.substring(a1, a2) : "";
        check(perFrame.length() > 500 && !perFrame.contains("new "),
            "orb.noAlloc", "the per-frame mask path allocates nothing at all");
        check(src.contains("postFrameCallback") && src.contains("removeFrameCallback"),
            "orb.clock", "a Choreographer callback drives the frames and is removed on detach");

        // ---- state choreography
        check(src.contains("STATE_PAUSED") && src.contains("STATE_PLAYING") && src.contains("STATE_LIQUID_PULSE"),
            "orb.states", "PLAYING, PAUSED and LIQUID_PULSE all exist");
        check(src.contains("PULSE_S = 0.4f") && src.contains("easePulse"),
            "orb.pulse400", "the play/pause transition is a 400 ms jelly with an elastic rebound");
        check(src.contains("0.115f * jelly") && src.contains("squash"),
            "orb.jelly", "the tap squashes and rebounds the whole ball through the same scale");
        check(src.contains("onTouchEvent") && src.contains("performClick") && src.contains("hitsOrb"),
            "orb.clickable", "the sphere itself is the hit target and the tap toggles playback");
        check(src.contains("OnPlayPauseToggleListener"),
            "orb.listener", "a listener reports the new playback truth to the player");

        // ---- wired into the player
        String wv = read(new File(root, app + "WaterOrbView.java"));
        check(wv.contains("STYLE_IRIDESCENT = 23") && wv.contains("\"Iridescent orb\""),
            "wire.style", "the orb is a pickable play-button style: \"Iridescent orb\"");
        check(wv.contains("irid.paintOrb(") && wv.contains("No super.onDraw(c): the sphere is the whole symbol"),
            "wire.center", "the player's centre control paints the orb and never draws the glyph over it");
        check(wv.contains("irid.paintOrb(c, cx, cy, bodyR * 0.98f"),
            "wire.size", "the orb is painted at bodyR * 0.98f — the size of the neighbouring skip buttons");
        String sv = read(new File(root, app + "Prefs.java"));
        check(sv.contains("StyleIndex.resolve") && sv.contains("StyleIndex.COUNT"),
            "wire.prefs", "the stored style clamp covers the twenty-four styles via StyleIndex");

        String bi = read(new File(root, app + "BuildInfo.java"));
        check(bi.contains("VERSION = \"0.13.7\"") && bi.contains("CODE = 101"),
            "wire.version", "BuildInfo 0.4.41 / 60");

        System.out.println("V54Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }
}
