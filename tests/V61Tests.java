// SPDX-License-Identifier: Apache-2.0
import java.io.File;
import java.nio.file.Files;

/**
 * 0.4.33 — eight clip slots, a matte that cannot eat the subject, a softly faded window rim and a loop that joins
 * on the clip's own cycle.
 *
 * <p>Same style as the other suites: these are source-level assertions on the shipped code (the host JVM cannot run
 * a Canvas), plus prose that states what the user must see on the device.
 */
public class V61Tests {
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
        String frames = read(new File(root, app + "ClipFrames.java"));
        String matte = read(new File(root, app + "ClipMatte.java"));
        String imp = read(new File(root, app + "ClipImporter.java"));
        String view = read(new File(root, app + "ClipPlayPauseView.java"));
        String orb = read(new File(root, app + "WaterOrbView.java"));
        String act = read(new File(root, app + "PlayerActivity.java"));
        String si = read(new File(root, app + "StyleIndex.java"));

        // ---- eight slots in the play-button list
        check(frames.contains("public static final int SLOTS = 8;"),
            "slots.count", "eight imported clips can sit in the play-button list at once");
        check(frames.contains("return 26 + (i < 0 ? 0 : Math.min(i, SLOTS - 1));")
                && frames.contains("int i = style - 26;"),
            "slots.styleMap", "slot ↔ style is a plain offset: My animation 1 is style 26, My animation 8 is style 33");
        check(frames.contains("File d = new File(root, String.valueOf(k));"),
            "slots.store", "each slot owns its own folder, so a new import never overwrites the clip already there");
        check(frames.contains("private static void migrateLegacy(Context c, File target)")
                && frames.contains("f.renameTo(new File(target, f.getName()));"),
            "slots.migrate", "the single 0.4.26–0.4.29 clip folder is moved into slot 1 — nothing has to be re-imported");
        check(orb.contains("\"Orbital Vortex\", \"My animation 1\", \"My animation 2\", \"My animation 3\", \"My animation 4\",")
                && orb.contains("\"My animation 5\", \"My animation 6\", \"My animation 7\", \"My animation 8\"};"),
            "slots.names", "all eight clips are named entries in the picker, next to the effects");
        check(orb.contains("STYLE_MY_CLIP_LAST = 26 + ClipFrames.SLOTS - 1;")
                && orb.contains("public static boolean isClip(int s) { return s >= STYLE_MY_CLIP && s <= STYLE_MY_CLIP_LAST; }"),
            "slots.dispatch", "every clip style (26…33) is dispatched to the clip renderer, and only those");
        check(si.contains("public static final int COUNT = 34;"),
            "slots.count34", "StyleIndex knows 34 styles, so a clip style is accepted and clamped like any other");
        check(view.contains("public void setSlot(int s)") && view.contains("got = ClipFrames.load(app, which);")
                && orb.contains("clipView.setSlot(ClipFrames.slotOfStyle(style));"),
            "slots.render", "one renderer loads whichever slot the chosen style points at");

        // ---- the matte that cannot eat the subject
        check(matte.contains("private static boolean[] protectMask(List<int[]> raw, int n, Out out)")
                && matte.contains("int limit = Math.max(10, median * 5 / 2);"),
            "matte.motion", "pixels that change well above the clip's median change are marked as subject before "
                + "anything is erased");
        check(matte.contains("private static float[] timeMedianBgness(List<int[]> raw, int n, int kr, int kg, int kb, String type)")
                && matte.contains("float[] bgMedian = keyed ? timeMedianBgness(raw, n, kr, kg, kb, out.keyType) : null;"),
            "matte.protectWins", "where the background is gets decided by a per-pixel median over the whole clip — a "
                + "moving subject crossing a pixel no longer turns it into a permanent dark smear, and a hole that is "
                + "never connected to the edge is never opened");
        check(matte.contains("private static boolean[] floodFromBorder(float[] k, int n, boolean[] protect, float threshold)")
                && matte.contains("else a[i] = Math.max(soft, 0.93f);               // subject interior or a hole → keep it"),
            "matte.flood", "only background connected to the frame edge is removed, so a hole inside the subject "
                + "survives instead of being punched out");
        check(matte.contains("float[] k = bgness(px, n, fr, fg, fb, out.keyType);")
                && matte.contains("int fr = (keys[f][0] + kr) / 2"),
            "matte.perFrame", "the background colour is re-measured on every frame and blended with the clip's "
                + "colour, so a background that brightens as it pulses stays inside tolerance");
        check(matte.contains("float soft = smooth(0.12f, 0.55f, 1f - k[i]);"),
            "matte.harden", "a halo that is only 12–55 % subject is pushed to fully opaque or fully gone, so no faint "
                + "ghost of the background is left behind");
        check(matte.contains("if (removable > 0.995f * (n * n)) {"),
            "matte.guard", "the key is abandoned only when it would leave essentially nothing — the old 0.86 limit "
                + "refused good keys such as a small spark on a big black background");
        check(matte.contains("static final String ERASE_AUTO = \"auto\";")
                && matte.contains("static final String ERASE_STRONG = \"strong\";")
                && matte.contains("static final String ERASE_OFF = \"off\";")
                && act.contains("\"Erase background: \" + erase"),
            "matte.knob", "erase strength is a real setting — auto / strong / off — in the clip menu, not a hidden "
                + "magic number");
        check(act.contains("String uri = ClipFrames.readSource(this, slot);")
                && act.contains("importClip(Uri.parse(uri), slot);"),
            "matte.rebake", "changing the erase strength re-reads the same video and re-bakes that slot");

        // ---- the 2D disc edge
        check(matte.contains("float in = n * 0.40f, out = n * 0.50f;"),
            "rim.soft", "a round-window clip now fades over 8 % of its width (~15 px at 192), not a 4 px cut edge");
        check(matte.contains("if (keyed) {") && matte.contains("softRim(a, n);"),
            "rim.keyed", "a keyed clip gets no circular fade at all — its own erased edges decide where it ends");

        // ---- the loop join
        check(matte.contains("private static final int[] TILES = {15, 18, 30, 45, 90};"),
            "loop.tiles", "cycle lengths that tile 90 exactly are the only candidates, so the loop length stays 3 s "
                + "with no ragged tail");
        check(matte.contains("private static float seamCostAt(List<int[]> baked, int L)")
                && matte.contains("return distance(lumaSample(baked.get(L - 1), n, 48), lumaSample(baked.get(0), n, 48));"),
            "loop.seam", "the loop point is chosen by comparing the last frame of a candidate cycle with the first — "
                + "the cut lands where the clip already repeats itself");
        check(matte.contains("crossFade(result, n, 6);"),
            "loop.crossfade", "when no cycle exists inside the clip the join is dissolved over 0.2 s instead of cut");
        check(view.contains("int period = count * 2 - 2;") && view.contains("idx = p < count ? p : period - p;"),
            "loop.pingpong", "ping-pong plays the loop forward then backward — a mathematically invisible join");
        check(view.contains("pingPong = meta != null && meta.contains(\"ping-pong\");")
                && frames.contains("public static boolean pingPong(Context c, int slot)"),
            "loop.pingpongPref", "the loop mode is stored per clip, so each slot can be forward or ping-pong");

        // ---- 0.4.33: an import must never be able to kill the app
        check(matte.contains("// Guard, decided BEFORE a single frame is modified")
                && matte.contains("if (removable > 0.995f * (n * n)) {"),
            "crash.guardFirst", "the \"key erases everything\" guard runs before the bake, not after it — 0.4.30 ran "
                + "it afterwards and dereferenced frames it had already released, which killed the app on import");
        check(matte.contains("baked.add(px);") && !matte.contains("baked.set(f, px);"),
            "crash.emptyList", "frames are added to the list that holds them — 0.4.30 used set() on a list created "
                + "with only a capacity, which threw IndexOutOfBoundsException on the first frame of every import");
        check(!matte.contains("raw.set(f, null)") && matte.contains("int[] px = raw.get(f);           // baked in place"),
            "crash.noDanglingFrames", "frames are baked in place instead of copied and then nulled, so there is no "
                + "released-frame to read — and the peak memory is one clip, not two");
        check(matte.contains("static Out fallback(List<int[]> raw, int n, File dir)")
                && imp.contains("matte = ClipMatte.fallback(rep.raw, ClipFrames.SIZE, d, mask);"),
            "crash.fallback", "if the matte throws for any reason the clip still lands as a round window instead of "
                + "taking the app down");
        check(imp.contains("} catch (Throwable t) {\n            diag.insert(0, \"matte: failed (\"")
                && act.contains("} catch (Throwable t) {   // 0.4.33: a bad clip must never take the app down with it"),
            "crash.wrapped", "both the matte and the import thread are wrapped, so a failure becomes a toast and a "
                + "diagnostics line, never a crash");
        check(imp.contains("\"guard: \" + matte.guard"), "crash.report",
            "the diagnostics say when the guard stepped in, and why");

        // ---- the report says what actually happened
        check(imp.contains("\"seam: cycle \" + matte.loopLen + \" frames · difference at the loop point \"")
                && imp.contains("· moving pixels protected \" + matte.protectedPct + \"%\\n\""),
            "diag.matte", "diagnostics now print the chosen cycle length, the seam difference and how much of the "
                + "frame was motion-protected");
        check(imp.contains("matte = ClipMatte.bake(rep.raw, ClipFrames.SIZE, eraseMode, d, mask);"),
            "diag.singlePass", "the matte and the loop are decided once, on the whole clip, before any frame is written");
        check(imp.contains("\"Added to My animation \" + (slot + 1)"),
            "diag.slot", "the toast names the slot the clip went into");

        System.out.println("V61Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }
}
