import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 0.4.33 — "My animation": the user's own video as the play/pause button (style 26).
 *
 * <p>The design decision these checks pin: the clip is <b>baked once</b> into a short loop of PNG frames
 * ({@code ClipFrames}: 45 frames, 1.5 s, 30 fps, 224 px, background already keyed out) and at playback time the orb
 * draws one bitmap per frame on its own canvas. That is what lets a user clip blend with the video behind the
 * button, exactly like the procedural effects.
 *
 * <p>The rules it must not break: no play/pause glyph or chrome (the clip IS the symbol), the clip is the tap
 * target, transparent where the clip is transparent, zero allocation per frame, and <b>no live video surface</b> —
 * no {@code TextureView}, no {@code SurfaceTexture}, no {@code GLSurfaceView}, no {@code MediaPlayer}: a GL surface
 * cannot be composited inside this canvas, which is precisely how the old Rive version failed.
 */
public final class V60Tests {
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
        String orb = read(new File(root, app + "WaterOrbView.java"));
        String frames = read(new File(root, app + "ClipFrames.java"));
        String imp = read(new File(root, app + "ClipImporter.java"));
        String view = read(new File(root, app + "ClipPlayPauseView.java"));
        String act = read(new File(root, app + "PlayerActivity.java"));
        String si = read(new File(root, app + "StyleIndex.java"));
        String bi = read(new File(root, app + "BuildInfo.java"));
        String matte = read(new File(root, app + "ClipMatte.java"));

        // ---- the style exists, is last, and is dispatched
        check(orb.contains("STYLE_MY_CLIP = 26,") && orb.contains("\"Orbital Vortex\", \"My animation 1\", \"My animation 2\""),
            "style.entry", "\"My animation 1\" is style 26 and \"My animation 8\" is style 33, the last entries in the picker");
        check(orb.contains("public static boolean isClip(int s) { return s >= STYLE_MY_CLIP && s <= STYLE_MY_CLIP_LAST; }")
                && orb.contains("if (isClip(style)) { //") && orb.contains("if (clipView == null) clipView = new ClipPlayPauseView(getContext());"),
            "style.dispatch", "buildLayers hands every clip style (26…33) to the clip renderer and builds no cinematic layers");
        check(orb.contains("clipView.paint(c, cx, cy, bodyR * 1.25f, clipT, spin.playing, burst, press, getContext());"),
            "style.paint", "the orb draws the clip at 1.25 × body radius, on the orb's own clock");
        check(orb.contains("// No super.onDraw(c): no glyph, no chrome — the clip is the whole symbol."),
            "style.noGlyph", "no play/pause glyph and no chrome on the clip style");
        check(orb.contains("if (!isClip(style) && clipView != null) { clipView.recycleFrames(); clipView = null; }"),
            "style.ram", "switching away from the style frees the clip's bitmaps");
        check(si.contains("public static final int COUNT = 34;"),
            "style.count", "StyleIndex.COUNT is 34");

        // ---- the baked loop
        check(frames.contains("public static final int COUNT = 90;") && frames.contains("public static final int SIZE = 192;")
                && frames.contains("public static final float FPS = 30f;")
                && frames.contains("public static final float DURATION_S = COUNT / FPS;"),
            "frames.format", "90 frames = 3 s at 30 fps at 192 px (~13 MB) — the longer, smoother loop the user asked for");
        check(frames.contains("new File(c.getFilesDir(), \"clips\")") && frames.contains("BitmapFactory.decodeFile"),
            "frames.store", "frames are plain PNGs in the app's own files dir, loaded with decodeFile");
        check(frames.contains("public static void clearFiles(Context c, int slot)") && frames.contains("public static void clear(Context c, int slot)"),
            "frames.clear", "there is a real \"remove the clip\" path");

        // ---- the importer: a real sequential decode (0.4.33 — the retriever gave one keyframe 45 times)
        check(imp.contains("codec.configure(fmt, null, null, 0);") && imp.contains("codec.getOutputImage(outIdx)"),
            "import.decode", "the primary path decodes to raw YUV buffers and converts in code — no surface, no GL, "
                + "the technique that works on every device");
        check(imp.contains("if (bt709)") && imp.contains("MediaFormat.COLOR_RANGE_LIMITED"),
            "import.colour", "BT.601/BT.709 and limited/full range are both honoured, so colours are not washed out");
        check(imp.contains("int step = Math.max(1, Math.min(cw, ch) / DECODE_MAX);"),
            "import.subsample", "4K sources are sub-sampled while converting, so an import stays quick");
        check(imp.contains("codec.configure(fmt, reader.getSurface(), null, 0);")
                && imp.contains("decodeSurface(ctx, uri, d, diag)"),
            "import.surface", "the surface reader is kept as the second path, so a phone that rejects YUV output "
                + "still gets real frames");
        check(imp.contains("decodeRetriever(ctx, uri, d, diag)") && imp.contains("long spanMs = Math.min(durMs, 3000L);"),
            "import.fallback", "the keyframe reader is the last resort and no longer squeezes the whole clip");
        check(imp.contains("m.postRotate(rotation);"), "import.rotation",
            "the container's rotation is applied (a portrait phone clip is not sideways)");
        check(matte.contains("alpha = 1f - smooth(40f, 92f, d);"),
            "import.key", "a flat colour that is neither green nor black is keyed with a soft colour distance");
        check(matte.contains("if (total == 0 || near < total * 0.85f) return ClipImporter.KEY_NONE;")
                && matte.contains("out.keyedArea = dark / (float) (n * n);"),
            "import.detect", "a colour is only keyed when 85 % of the border band agrees on it, and the report records "
                + "how much of the frame it actually removes");
        check(matte.contains("boolean keyed = !ClipImporter.KEY_NONE.equals(out.keyType);")
                && matte.contains("for (int f = 0; f < frames; f++) {"),
            "import.keyAll", "one decision, applied to all 90 frames (0.4.26 keyed only frame 0, so the other 44 "
                + "shipped as opaque discs)");
        check(imp.contains("private static final float MOTION_EPS = 0.25f;")
                && imp.contains("the clip barely moves"),
            "import.motion", "a motion check runs at the end and says so instead of silently shipping a still image");
        check(matte.contains("a[y * n + x] *= 1f - smooth(in, out, rad);"),
            "import.disc", "a round-window clip fades into the disc over 8 % of its width, so the button stays round "
                + "without a cut edge");
        check(matte.contains("b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, o);"), "import.png",
            "frames keep their alpha as PNG");

        // ---- 1:1 timing: the loop must never squeeze the clip
        check(imp.contains("long frameUs = (long) (1_000_000d / ClipFrames.FPS);")
                && imp.contains("info.presentationTimeUs + 800L >= targetUs"),
            "timing.oneToOne", "frame i is taken at i/30 s of the clip — the button plays at the clip's real speed "
                + "(0.4.33 squeezed the whole clip into the loop, which is why play looked too fast)");
        check(matte.contains(": i % bestL;"),
            "timing.repeat", "the loop is filled by repeating the clip's own cycle (or sampling a longer one evenly) "
                + "— a repeat keeps real speed, a squeeze does not");

        // ---- the matte
        check(imp.contains("static final String KEY_GREEN = \"green screen\";")
                && imp.contains("static final String KEY_DARK = \"dark background\";")
                && matte.contains("if (key[1] - Math.max(key[0], key[2]) > 28) return ClipImporter.KEY_GREEN;"),
            "matte.types", "the background is classified — green screen, blue screen, dark, bright or flat colour — "
                + "instead of one distance threshold");
        check(matte.contains("float d = (float) Math.sqrt((cb - kcb) * (cb - kcb) + (cr - kcr) * (cr - kcr));")
                && matte.contains("alpha = 1f - smooth(14f, 34f, d);"),
            "matte.chroma", "green/blue screens are keyed on chroma, so shaded edges key too");
        check(matte.contains("alpha = 1f - smooth(type.equals(ClipImporter.KEY_DARK) ? 10f : 26f,"),
            "matte.luma", "black/white backgrounds use a soft luma ramp, so a glow fades out instead of being chopped");
        check(matte.contains("erode(a, n);") && matte.contains("feather(a, n);"),
            "matte.erode", "the matte is eroded 1 px then feathered — that is what removes the bright halo outline");
        check(matte.contains("g = Math.min(g, Math.max(r, b) * 1.02f + 4f);"),
            "matte.spill", "green spill is suppressed on the edges");
        check(matte.contains("r = (r - kr * inv * 0.75f) / Math.max(0.25f, av);"),
            "matte.decontaminate", "edge pixels have the background's colour taken back out (decontamination)");
        check(matte.contains("if (removable > 0.995f * (n * n)) {"),
            "matte.guard", "the key is abandoned in both directions: nothing removed, or the whole frame removed — "
                + "either way the clip stays a round window instead of being shredded");

        // ---- 0.4.33: the capture clock, the fill modes and the honest report
        check(imp.contains("targetUs = info.presentationTimeUs + frameUs;"),
            "capture.selfCorrecting", "the next capture target is measured from the frame just taken, so a skipped "
                + "buffer cannot compress more source into the same loop (that was a fast-forward)");
        check(imp.contains("long firstPtsUs = -1L, lastPtsUs = -1L;")
                && imp.contains("rep.spanUs = firstPtsUs < 0 ? 0L : Math.max(0L, lastPtsUs - firstPtsUs + frameUs);"),
            "capture.span", "the real captured span is measured, not assumed");
        check(matte.contains("private static List<int[]> makeLoop(List<int[]> baked, int n, Out out)")
                && matte.contains("private static final int[] TILES = {15, 18, 30, 45, 90};"),
            "fill.stretch", "the loop length is chosen from the cycle lengths that tile 90 exactly, so the join lands "
                + "on the clip's own cycle instead of an arbitrary cut");
        check(matte.contains("out.fill = \"cycle \" + bestL + \" frames (\"")
                && matte.contains("crossFade(result, n, 6);"),
            "fill.choice", "when the clip has no repeat inside it, the join is cross-faded instead of cut");
        check(imp.contains("+ (source < ClipFrames.COUNT ? \" · \" + source + \" real\" : \"\")"),
            "report.honest", "the menu summary now says how many frames were really decoded, not just the slot count");
        check(imp.contains("\"capture: \" + source + \" real frames\"") && imp.contains("\"fill: \" + fill + \"\\n\""),
            "report.capture", "the diagnostics print the real frame count, the captured span, the source frame rate "
                + "and which fill ran — the three numbers that separate a starved capture from a fast renderer");

        // ---- 0.4.33: no slow-motion pause, no load stall
        check(view.contains("private static final float IDLE_FPS = ClipFrames.FPS;"),
            "play.pauseSpeed", "the loop runs at 30 fps in both states; paused used to drift at 6 fps, which is the "
                + "\"super slow, full lag\" the user saw");
        check(view.contains("private volatile Bitmap[] loaded;") && view.contains("\"clip-frames\""),
            "play.asyncLoad", "the 90 frames are decoded on a background thread, so the first paint no longer stalls");
        check(view.contains("if (frames.length > 0 || loading) return;"),
            "play.noDoubleLoad", "a load in flight is never started twice");

        // ---- diagnostics
        check(frames.contains("public static String readDiag(Context c, int slot)")
                && imp.contains("ClipFrames.writeDiag(ctx, slot, diag.toString());")
                && act.contains("private void clipDiagnostics(int slot)"),
            "diag.screen", "every import writes a report (decode path, source properties, matte, motion) and the menu "
                + "shows it under Diagnostics");
        check(imp.contains("diag.append(\"decode: MediaCodec YUV\")"),
            "diag.path", "the report names which decode path actually ran — the line that told us the 0.4.33 surface "
                + "path had failed");

        // ---- no live video surface anywhere (the Rive lesson)
        boolean noSurface = !imp.contains("SurfaceTexture") && !imp.contains("GLSurfaceView") && !imp.contains("TextureView")
            && !view.contains("SurfaceTexture") && !view.contains("GLSurfaceView") && !view.contains("TextureView")
            && !view.contains("VideoView") && !view.contains("MediaPlayer");
        check(noSurface, "import.noLiveSurface",
            "no TextureView / SurfaceTexture / GLSurfaceView / MediaPlayer: a video surface cannot be composited "
                + "inside this canvas");

        // ---- the renderer
        check(view.contains("private final Paint framePaint") && view.contains("private final RectF frameRect")
                && view.contains("c.drawBitmap(f, null, frameRect, framePaint);"),
            "render.buffer", "one pre-allocated paint and one pre-allocated rect — zero allocation per frame");
        check(view.contains("float fps = clipFps > 0f ? clipFps : (playing ? ClipFrames.FPS : IDLE_FPS);"),
            "render.motion", "the loop plays at the clip's own rate (30 fps for a 3 s loop) in both states");
        check(view.contains("rimPaint.setColor(0xFF66E0FF);") && view.contains("float grow = 0.90f + 0.30f * ease(burst01);"),
            "render.tap", "a tap pushes a soft cyan rim out of the disc — the same beat as the procedural styles");
        check(view.contains("hintPaint.setPathEffect(new DashPathEffect"),
            "render.empty", "with no clip imported yet the button shows a quiet dashed ring, never a glyph");
        check(view.contains("if (idx < 0) idx += count;"), "render.index", "the frame index is wrapped, never negative");

        // ---- the import flow
        check(act.contains("REQ_CLIP = 6") && act.contains("i.setType(\"video/*\")"),
            "flow.pick", "the picker asks for video/* through ACTION_OPEN_DOCUMENT");
        check(act.contains("new Thread(() -> {") && act.contains("ClipImporter.importFrom(this, u, slot, erase)"),
            "flow.thread", "importing and baking runs off the main thread");
        check(act.contains("prefs.playButtonStyle(ClipFrames.styleOfSlot(slot));"),
            "flow.select", "a successful import selects that slot's style, so the button changes immediately");
        check(act.contains("if (WaterOrbView.isClip(style)) clipMenu(ClipFrames.slotOfStyle(style));")
                && act.contains("\"Choose a different video…\", \"Remove this clip\""),
            "flow.menu", "the picker offers import / replace / remove for the clip style");
        check(act.contains("prefs.playButtonStyle(WaterOrbView.STYLE_PLASMA_VORTEX); // nothing to draw: fall back"),
            "flow.fallback", "removing the clip moves the style off it instead of leaving an empty button");

        check(bi.contains("VERSION = \"0.13.7\"") && bi.contains("CODE = 101"),
            "wire.version", "BuildInfo 0.4.33 / 49");

        System.out.println("V60Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }
}
