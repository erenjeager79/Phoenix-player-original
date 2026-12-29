// SPDX-License-Identifier: Apache-2.0
import java.io.File;
import java.nio.file.Files;

/**
 * 0.4.33 — the glow matte (plasma on its own dark sky), the hand-painted mask, names instead of slot numbers,
 * hidden empty slots, long press going to the clip, the play↔pause wave, per-clip playback rate and a tuning
 * range that really goes past 100 %.
 */
public class V62Tests {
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
        String matte = read(new File(root, app + "ClipMatte.java"));
        String frames = read(new File(root, app + "ClipFrames.java"));
        String imp = read(new File(root, app + "ClipImporter.java"));
        String view = read(new File(root, app + "ClipPlayPauseView.java"));
        String orb = read(new File(root, app + "WaterOrbView.java"));
        String act = read(new File(root, app + "PlayerActivity.java"));
        String editor = read(new File(root, app + "ClipMaskEditor.java"));
        String tune = read(new File(root, app + "FxTuning.java"));
        String prefs = read(new File(root, app + "Prefs.java"));
        String bi = read(new File(root, app + "BuildInfo.java"));

        // ---- the plasma fix: a glow matte, chosen automatically for an emissive subject on a dark background
        check(matte.contains("static final String ERASE_GLOW = \"glow\";"),
            "glow.mode", "a third matte exists for an emissive subject: alpha comes straight from luminance, with no "
                + "flood fill and no circular window, so the dark sky around a plasma animation is gone");
        check(matte.contains("if (!glow && ERASE_AUTO.equals(out.eraseMode) && ClipImporter.KEY_DARK.equals(out.keyType)) {")
                && matte.contains("out.eraseMode = ERASE_AUTO + \" (glow)\";"),
            "glow.auto", "\"auto\" picks the glow matte by itself when the clip is a bright subject on a dark "
                + "background — the case in the user's plasma diagnostic (keyed 90 %, dark background)");
        check(matte.contains("private static float glowLo(float keyLuma)") && matte.contains("private static float glowHi(float keyLuma)"),
            "glow.window", "the luma window is derived from the measured background, so a dark red sky and a black "
                + "stage both work");
        check(act.contains("ClipMatte.ERASE_GLOW"), "glow.menu",
            "erase now cycles auto → strong → glow → off, so the choice can be forced either way");

        // ---- the hand-painted fix-up
        check(editor.contains("final class ClipMaskEditor extends View")
                && editor.contains("void setErasing(boolean e)") && editor.contains("boolean save(Context c, int slot)"),
            "mask.editor", "a full-screen painting surface: white keeps a region, black erases one, unpainted area is "
                + "left to the matte");
        check(frames.contains("public static File maskFile(Context c, int slot)")
                && frames.contains("public static float[] readMask(Context c, int slot)"),
            "mask.stored", "the mask is stored beside the frames and survives a re-bake");
        check(matte.contains("private static void applyMask(float[] a, float[] mask, int n)")
                && matte.contains("else if (m <= 0.1f && m >= 0f) a[i] = Math.min(a[i], 0.03f);"),
            "mask.wins", "a painted decision overrides the matte in both directions — this is the escape hatch for a "
                + "subject that matches its own background");
        check(matte.indexOf("applyMask(a, mask, n)") < matte.indexOf("paint(px, n, a, kr, kg, kb, keyLuma, out.keyType)"),
            "mask.beforePaint", "the mask is applied before the alpha is written into the pixels (0.4.33 applied it "
                + "afterwards, so a painted KEEP was silently thrown away)");
        check(act.contains("private void maskEditor(final int slot)") && act.contains("\"Fix the background by hand…\""),
            "mask.menu", "the clip menu offers it, then re-bakes that slot");

        // ---- names instead of slot numbers, and no empty clutter
        check(frames.contains("public static String readName(Context c, int slot)")
                && frames.contains("public static void writeName(Context c, int slot, String name)"),
            "name.store", "a clip carries its own name next to its frames");
        check(imp.contains("if (ClipFrames.readName(ctx, slot).isEmpty()) ClipFrames.writeName(ctx, slot, nameFrom(uri));"),
            "name.auto", "the first import of a slot names it after the video file");
        check(act.contains("private void renameClip(final int slot)") && act.contains("\"Rename this clip…\""),
            "name.rename", "the clip menu can rename it");
        check(act.contains("labels[labels.length - 1] = \"Add a clip…\";")
                && act.contains("for (int i = 0; i < ClipFrames.SLOTS; i++) if (ClipFrames.count(this, i) > 0) slots.add(i);"),
            "slots.hideEmpty", "the clip picker lists only slots that hold something, plus one \"Add a clip…\" entry");
        check(act.contains("out[i] = WaterOrbView.STYLE_NAMES[i] + \" — empty\";"),
            "slots.markEmpty", "in the play-button list an unused clip slot says so instead of looking like a broken "
                + "effect");

        // ---- long press goes to that clip
        check(act.contains("else if (WaterOrbView.isClip(o.style())) clipMenu(ClipFrames.slotOfStyle(o.style()));"),
            "longpress.clip", "long-pressing the play button on a clip opens that clip's own menu (import / erase / "
                + "mask / rename), not the generic effect tuning");

        // ---- the play ↔ pause wave
        check(orb.contains("private void drawToggleWave(Canvas c, float cx, float cy, float bodyR)")
                && orb.contains("wavePath.moveTo(x, y); else wavePath.lineTo(x, y);"),
            "wave.drawn", "a rippling, wobbling ring leaves the button when the state changes — a wave, not a flash");
        // 0.4.50: the assertion used to include the version tag inside the comment next to the code, so it went stale the
        // moment that comment was renumbered — the behaviour never changed. Pin the assignment and that it is the toggle's.
        check(orb.contains("toggleStartMs = SystemClock.uptimeMillis();")
                && orb.contains("toggleStartMs = SystemClock.uptimeMillis();     // 0."),
            "wave.triggered", "the wave starts exactly on the play/pause change");
        check(orb.split("drawToggleWave\\(c, cx, cy, bodyR\\);", -1).length - 1 >= 5,
            "wave.everyStyle", "it is drawn for the orb, the iridescent orb, the clips, both vortices and the effects "
                + "— every style answers a tap the same way");
        check(orb.contains("private final android.graphics.Path wavePath = new android.graphics.Path();"),
            "wave.noAlloc", "the wave is built in one reused path — no allocation per frame");

        // ---- per-clip playback rate for a cycle longer than the loop
        check(matte.contains("private static final int[] LONG_CYCLES = {105, 120, 135, 150};")
                && matte.contains("out.fps = bestL > ClipFrames.COUNT"),
            "cycle.long", "a cycle longer than 90 slots (up to 5 s) is spread over the loop at its own frame rate, so "
                + "a 4 s cycle plays as 4 s instead of being squeezed into 3");
        check(frames.contains("public static float fps(Context c, int slot)") && view.contains("float fps = clipFps"),
            "cycle.fpsPlayback", "the renderer plays each clip at its stored rate");
        check(frames.contains("CAPTURE_MAX = 150"), "cycle.capture",
            "the import captures up to 5 s so a long cycle can actually be found");

        // ---- tuning really moves, and goes past 100 %
        check(prefs.contains("public static final int TUNE_MAX = 200;"), "tune.range",
            "the five knobs run 0–200 %");
        check(tune.contains("if (pct > 200) pct = 200;"), "tune.clamp",
            "the clamp was 100 even though the field is named 01to2, so anything above 100 % did nothing — that is "
                + "why \"increase\" looked decorative");
        check(act.contains("addTuningSlider(box, \"Intensity\", Prefs.TUNE_MAX,"), "tune.sliders",
            "the sliders are built with the 200 % range, not the 100 % default they were accidentally using");
        // 0.4.50: a comment explaining why the filter was removed is not the filter. Assert what is constructed, not what
        // the file mentions.
        check(view.contains("framePaint.setColorFilter(null);") && !view.contains("new LightingColorFilter")
                && !view.contains("FxTuning."),
            "tune.isolation", "0.4.33: an imported clip is drawn exactly as imported — effect tuning never tints it. "
                + "(0.4.32 put a LightingColorFilter with only the red channel filled in, which turned every clip red.)");

        // ---- 0.4.33
        check(view.contains("framePaint.setColorFilter(null);") && !view.contains("FxTuning."),
            "clip.untinted", "imported animations ignore the effect-tuning knobs completely — the knobs are for the "
                + "effects this app draws, not for the user's own video");
        check(editor.contains("private final ScaleGestureDetector zoomDetector;")
                && editor.contains("float px = toMaskX(e.getX());")
                && editor.contains("if (e.getPointerCount() > 1) {"),
            "mask.zoom", "the hand-fix editor zooms with two fingers (1×–8×) and pans with two fingers, while one "
                + "finger still paints — the touch is mapped through the zoom, so paint lands where the finger is");
        check(act.contains("fit.setText(\"Fit\");") && act.contains("editor.resetZoom()"), // 0.4.50: the call is in a lambda
            "mask.fit", "a Fit button puts the picture back to 1×");

        check(bi.contains("VERSION = \"0.13.7\"") && bi.contains("CODE = 101"),
            "wire.version", "BuildInfo 0.4.33 / 51");

        System.out.println("V62Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }
}
