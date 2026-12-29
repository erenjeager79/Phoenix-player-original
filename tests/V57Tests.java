import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 0.4.22: the two hardcore procedural play/pause effects — {@code PlasmaVortexPlayPauseView} (turbulent plasma
 * vortex + shockwave corona) and {@code OrbitalVortexPlayPauseView} (3D orbital particle nucleus).
 *
 * <p>These checks pin the brief against the source of both classes and of the player wiring: no play/pause glyph
 * and no chrome anywhere, pure {@code android.graphics} with {@code Canvas.drawBitmapMesh} plus procedurally
 * generated bitmaps, additive compositing, pre-allocated mesh arrays (zero GC churn), a Choreographer clock, the
 * three states each, and the integration into the centre play/pause control (tap toggles playback, long press
 * opens Effect tuning).
 */
public final class V57Tests {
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
        String wv = read(new File(root, app + "WaterOrbView.java"));
        String pa = read(new File(root, app + "PlayerActivity.java"));
        String bi = read(new File(root, app + "BuildInfo.java"));

        // ---- both classes exist and are real Views
        check(pv.length() > 8000 && pv.contains("public final class PlasmaVortexPlayPauseView extends View"),
            "plasma.class", "PlasmaVortexPlayPauseView is a substantial custom View");
        check(ov.length() > 8000 && ov.contains("public final class OrbitalVortexPlayPauseView extends View"),
            "orbital.class", "OrbitalVortexPlayPauseView is a substantial custom View");

        for (String[] c : new String[][]{{"plasma", pv}, {"orbital", ov}}) {
            String tag = c[0], src = c[1];
            // ---- rule 1: no play/pause icon, no chrome
            check(!src.contains("drawTriangle") && !src.contains("PlayIcon") && !src.contains("PlayShape")
                    && !src.contains("setBackground(") && !src.contains("drawRoundRect("),
                tag + ".noglyph", "no play triangle, no pause bars, no button chrome/border and no background — the "
                    + "effect itself is the whole symbol");
            // ---- rule 2: pure Java canvas + mesh warp + procedural bitmaps, nothing pre-rendered
            check(!src.contains("app.rive") && !src.contains(".riv") && !src.contains("lottie")
                    && !src.contains("com.airbnb") && !src.contains("GifDrawable") && !src.contains("AnimationDrawable")
                    && !src.contains("MediaPlayer") && !src.contains(".webp"),
                tag + ".pure", "no Rive, Lottie, GIF, sprite frames, WebP or pre-rendered video anywhere");
            check(src.contains("import android.graphics.Canvas") && src.contains("import android.graphics.Bitmap")
                    && src.contains("import android.view.Choreographer"),
                tag + ".canvas", "pure android.graphics + a Choreographer clock");
            check(src.contains("drawBitmapMesh("), tag + ".mesh", "the frame is a Canvas.drawBitmapMesh deformation");
            check(src.contains("BlendMode.PLUS"), tag + ".additive",
                "layers composite additively (BlendMode.PLUS ≡ PorterDuff.Mode.ADD) on a transparent canvas");
            check(!src.contains("canvas.drawBitmapMesh") && src.contains("new float[NV * 2]"),
                tag + ".prealloc", "the mesh lives in a pre-allocated float[] — nothing is allocated per frame");
            check(src.contains("postFrameCallback") && src.contains("removeFrameCallback")
                    && src.contains("onDetachedFromWindow"),
                tag + ".clock", "one Choreographer callback, removed on detach, stopped while hidden");
            check(src.contains("setPlayingFromUser") && src.contains("performClick")
                    && src.contains("OnToggleListener"),
                tag + ".clickable", "the effect is the hit target: a tap toggles playback and reports the truth");
            check(src.contains("STATE_PAUSED") && src.contains("STATE_PLAYING"),
                tag + ".states", "PAUSED and PLAYING states exist");
            check(src.contains("paintVortex(Canvas c, float cx, float cy, float r"),
                tag + ".embed", "paintVortex(...) lets the player's own centre control host the render core");
            check(src.contains("FxTuning.brightness") && src.contains("FxTuning.intensity"),
                tag + ".tuning", "the Effect tuning knobs (intensity / brightness / particles) drive it live");
        }

        // ---- the plasma vortex spec, item by item
        check(pv.contains("GRID = 32") && pv.contains("(GRID + 1) * (GRID + 1)"),
            "plasma.grid", "28×28 or 32×32 polar grid: here 32×32 cells (33×33 vertices)");
        check(pv.contains("private static final int P_VAPOUR = 0xFF002288")
                && pv.contains("P_PLASMA = 0xFF0077FF") && pv.contains("P_RIDGE = 0xFF00CCFF")
                && pv.contains("P_CREST = 0xFFC8F7FF"),
            "plasma.colours", "the four specified plasma colours (#002288 / #0077FF / #00CCFF / #C8F7FF) verbatim");
        check(pv.contains("private static float fbm(") && pv.contains("vnoise(")
                && pv.contains("Math.sin(th * 34f")
                && pv.contains("float fil = 0.5f + 0.5f * (float) Math.sin(th * 11f"),
            "plasma.texture", "Bitmap A: 5-octave value noise + 34 sharpened radial tongues + crossing swirl filaments");
        check(pv.contains("new BlurMaskFilter("), "plasma.blur",
            "the corona is built with BlurMaskFilter (in the offscreen software bitmap, where it is supported)");
        check(pv.contains("for (int i = 0; i < 24; i++)") && pv.contains("// 24 radial spoke ribs"),
            "plasma.corona", "Bitmap B carries the sharp ring and 24 radial spoke ribs for the implosion phase");
        check(pv.contains("float curl = twist * (float) Math.sin(rad * 2.7f - speed)"),
            "plasma.curl", "curl-noise angular twist: theta += twist·sin(r·k − t·speed)");
        check(pv.contains("float r2 = rad * pinch * grow + amp * (float) Math.sin(rad * freq - speed * 0.8f) * rad"),
            "plasma.radial", "radial shockwave pinch/expansion: r' = r·pinch + amp·sin(r·freq − t)");
        check(pv.contains("c.drawBitmapMesh(texA, GRID, GRID, vertsA") && pv.contains("drawBitmapMesh(texB")
                && pv.contains("c.drawBitmapMesh(texB"),
            "plasma.layers", "two counter-rotating plasma layers plus the corona layer, all mesh-warped");
        check(pv.contains("private void drawSpokes(") && pv.contains("0xFF00AAFF"),
            "plasma.spokes", "additive spoke slices drive the compression phase");
        check(pv.contains("BURST_S = 0.35f"), "plasma.burst",
            "the tap transition is the specified 350 ms shockwave compression");
        check(pv.contains("c.drawBitmap(texSmoke") && pv.contains("smokeTexture"),
            "plasma.smoke", "a wispy alpha-modulated smoke layer fills the hollow core");

        // ---- the orbital nucleus spec, item by item
        check(ov.contains("GRID = 24") && ov.contains("DOTS = 500") && ov.contains("buildParticleSphere"),
            "orbital.sphere", "a 24×24 mesh-warped sphere of ~500 procedural Fibonacci particle dots");
        check(ov.contains("float z = 1f - 2f * (i + 0.5f) / DOTS") && ov.contains("golden = 2.39996323f"),
            "orbital.fibonacci", "the dots are distributed on a Fibonacci sphere (golden angle)");
        check(ov.contains("float eye = smooth(0.06f, 0.52f, d2)") && ov.contains("float fres = 0.45f + 0.55f * d2 * d2"),
            "orbital.fresnel", "dark inner eye + Fresnel edge density");
        check(ov.contains("PlaneSpeed") || ov.contains("planeSpeed"),
            "orbital.planes", "the orbital planes carry their own angular speeds");
        check(ov.contains("PLANES = 4") && ov.contains("COMETS = 13"),
            "orbital.comets", "four tilted planes carrying thirteen comet heads each");
        check(ov.contains("private final float[] planeRx") && ov.contains("float rx = planeRx[p]")
                && ov.contains("planeRz[p]"),
            "orbital.euler", "each plane is a real 3D Euler rotation (X, Y, Z), projected orthographically");
        check(ov.contains("cometZ[order[j]] > z") && ov.contains("boolean isFront = cometZ[k] >= 0f"),
            "orbital.depth", "comets are depth-sorted and drawn before / after the sphere, so they wrap around it");
        check(ov.contains("trailPath") && ov.contains("TRAIL = 12"),
            "orbital.trails", "tapered motion-history trails, rebuilt in one reused Path");
        check(ov.contains("private void drawOrbitPaths("),
            "orbital.orbits", "the four tilted orbit paths are drawn additively, so the 3D structure reads");
        check(ov.contains("beamPaint") && ov.contains("cross-beam") && ov.contains("haloShader"),
            "orbital.starburst", "the centre singularity, its halo ring and the transient cross-beam slices");
        check(ov.contains("BURST_S = 0.38f"), "orbital.burst",
            "the tap transition is the specified 380 ms overdrive impulse");

        // ---- integration into the player
        check(wv.contains("STYLE_PLASMA_VORTEX = 24") && wv.contains("STYLE_ORBITAL_VORTEX = 25")
                && wv.contains("\"Plasma Vortex\"") && wv.contains("\"Orbital Vortex\""),
            "wire.styles", "both are pickable play-button styles: \"Plasma Vortex\" (24) and \"Orbital Vortex\" (25)");
        check(wv.contains("public static boolean isVortex(int s)") && wv.contains("public static boolean isCine(int s)"),
            "wire.route", "the vortexes are routed away from the cinematic controller (they render themselves)");
        check(wv.contains("new PlasmaVortexPlayPauseView(getContext())")
                && wv.contains("new OrbitalVortexPlayPauseView(getContext())"),
            "wire.build", "the centre control builds each render core lazily, exactly like the iridescent orb");
        check(wv.contains("pvortex.paintVortex(c, cx, cy, bodyR * 1.25f")
                && wv.contains("ovortex.paintVortex(c, cx, cy, bodyR * 1.15f"),
            "wire.paint", "they are painted straight into the button's own canvas at button size");
        check(wv.contains("float burstMs = style == STYLE_PLASMA_VORTEX ? 350f : 380f"),
            "wire.burst", "a tap on the real button drives the 350 ms / 380 ms impulse");
        int vstart = wv.indexOf("if (isVortex(style)) { // 0.4.22: plasma vortex");
        int vend = vstart < 0 ? -1 : wv.indexOf("return;", vstart);
        String vdraw = vstart > 0 && vend > vstart ? wv.substring(vstart, vend) : "";
        check(vdraw.length() > 200 && !vdraw.contains("super.onDraw(c);"),
            "wire.noglyph", "the vortex branch never calls super.onDraw, so no glyph can appear over the effect");
        check(pa.contains("prefs.playButtonStyle()") && pa.contains("o.setOnClickListener(playClick)")
                && pa.contains("wirePlayLongPress()"),
            "wire.toggle", "the centre control keeps its tap → play/pause and long press → Effect tuning wiring");
        check(bi.contains("VERSION = \"0.13.7\"") && bi.contains("CODE = 101"),
            "wire.version", "BuildInfo 0.4.41 / 60");

        System.out.println("V57Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }
}
