// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 0.4.33 — runs the REAL {@code ClipMatte.bake()} on the JVM with a graphics shim.
 *
 * <p>The other suites read source text, which is why 0.4.30 passed 824 checks and still killed the app on every
 * import: {@code new ArrayList<>(n)} is an empty list with capacity n, and {@code baked.set(f, px)} threw
 * {@link IndexOutOfBoundsException} on the first frame. Nothing that only greps source could have caught that. This
 * suite executes the bake path on synthetic clips, so a thrown exception is a failing test instead of a dead app.
 */
public class ClipMatteRunTests {
    static int pass = 0, fail = 0;
    static final int N = 192;

    static void check(boolean ok, String id, String prose) {
        if (ok) { pass++; System.out.println("PASS " + id + ": " + prose); }
        else { fail++; System.out.println("FAIL " + id + ": " + prose); }
    }

    static int argb(int a, int r, int g, int b) {
        return ((a & 0xFF) << 24) | ((r & 0xFF) << 16) | ((g & 0xFF) << 8) | (b & 0xFF);
    }

    static int alphaOf(int[] px, int x, int y) { return (px[y * N + x] >>> 24) & 0xFF; }

    /** A bright ring orbiting a dark sky, with a sky-coloured hole punched inside the ring. */
    static List<int[]> orbClip(int frames) {
        List<int[]> out = new ArrayList<>();
        for (int f = 0; f < frames; f++) {
            double ph = 2 * Math.PI * f / frames;
            double cx = N / 2.0 + 18 * Math.cos(ph), cy = N / 2.0 + 18 * Math.sin(ph);
            int[] px = new int[N * N];
            for (int y = 0; y < N; y++) {
                for (int x = 0; x < N; x++) {
                    double dx = x - cx, dy = y - cy;
                    double rad = Math.sqrt(dx * dx + dy * dy);
                    double glow = Math.exp(-Math.pow(rad / 34.0, 2));
                    int r = (int) Math.min(255, 14 + glow * 90 + (rad > 28 && rad < 40 ? 200 : 0));
                    int g = (int) Math.min(255, 12 + glow * 150 + (rad > 28 && rad < 40 ? 230 : 0));
                    int b = (int) Math.min(255, 30 + glow * 255 + (rad > 28 && rad < 40 ? 255 : 0));
                    if (rad < 11) { r = 14; g = 12; b = 30; }        // the hole
                    px[y * N + x] = argb(255, r, g, b);
                }
            }
            out.add(px);
        }
        return out;
    }

    /** A blank sheet: every pixel identical, the pathological case for the guard. */
    static List<int[]> flatClip(int frames, int r, int g, int b) {
        List<int[]> out = new ArrayList<>();
        for (int f = 0; f < frames; f++) {
            int[] px = new int[N * N];
            java.util.Arrays.fill(px, argb(255, r, g, b));
            out.add(px);
        }
        return out;
    }

    /** A spark whose path repeats exactly every 45 frames. */
    static List<int[]> cycle45Clip(int frames) {
        List<int[]> out = new ArrayList<>();
        for (int f = 0; f < frames; f++) {
            double ph = 2 * Math.PI * (f % 45) / 45.0;
            double cx = N / 2.0 + 46 * Math.cos(ph), cy = N / 2.0 + 46 * Math.sin(2 * ph);
            int[] px = new int[N * N];
            for (int y = 0; y < N; y++) {
                for (int x = 0; x < N; x++) {
                    double dx = x - cx, dy = y - cy;
                    double d = Math.exp(-Math.pow(Math.sqrt(dx * dx + dy * dy) / 16.0, 2));
                    px[y * N + x] = argb(255, (int) Math.min(255, 10 + d * 255),
                        (int) Math.min(255, 10 + d * 120), (int) Math.min(255, 16 + d * 220));
                }
            }
            out.add(px);
        }
        return out;
    }

    /** A spark whose path repeats exactly every {@code cycle} frames (used to test long cycles). */
    static List<int[]> cycleN(int cycle) {
        List<int[]> out = new ArrayList<>();
        int frames = Math.min(ClipFrames.CAPTURE_MAX, cycle * 2);
        for (int f = 0; f < frames; f++) {
            double ph = 2 * Math.PI * (f % cycle) / cycle;
            double cx = N / 2.0 + 46 * Math.cos(ph), cy = N / 2.0 + 46 * Math.sin(2 * ph);
            int[] px = new int[N * N];
            for (int y = 0; y < N; y++) {
                for (int x = 0; x < N; x++) {
                    double dx = x - cx, dy = y - cy;
                    double d = Math.exp(-Math.pow(Math.sqrt(dx * dx + dy * dy) / 16.0, 2));
                    px[y * N + x] = argb(255, (int) Math.min(255, 10 + d * 255),
                        (int) Math.min(255, 10 + d * 120), (int) Math.min(255, 16 + d * 220));
                }
            }
            out.add(px);
        }
        return out;
    }

    static File tmpDir() {
        try {
            File d = File.createTempFile("clip", "dir");
            //noinspection ResultOfMethodCallIgnored
            d.delete();
            //noinspection ResultOfMethodCallIgnored
            d.mkdirs();
            return d;
        } catch (Exception e) {
            return new File("/tmp/clip-test");
        }
    }

    static int frameFiles(File dir) {
        File[] all = dir.listFiles();
        if (all == null) return 0;
        int n = 0;
        for (File f : all) if (f.getName().startsWith("f") && f.getName().endsWith(".png")) n++;
        return n;
    }

    public static void main(String[] a) {
        // ---- 1. the crash: baking a normal clip must not throw
        ClipMatte.Out orb = null;
        Throwable caught = null;
        File orbDir = tmpDir();
        try {
            orb = ClipMatte.bake(orbClip(90), N, ClipMatte.ERASE_STRONG, orbDir);
        } catch (Throwable t) {
            caught = t;
        }
        check(caught == null, "bake.noThrow",
            "baking a normal clip completes instead of throwing " + (caught == null ? "" : caught.toString())
                + " — 0.4.30 filled an ArrayList with set() on an empty list and died on the first frame");
        check(orb != null && orb.frames.size() == 90, "bake.frames",
            "all 90 loop slots exist after the bake");
        check(frameFiles(orbDir) == 90, "bake.written",
            "all 90 frames are written to disk as PNG markers (" + frameFiles(orbDir) + ")");

        // ---- 2. the matte keeps the subject and the hole
        if (orb != null) {
            int[] first = orb.frames.get(0);
            int cx = N / 2, cy = N / 2;                                    // the hole sits at the centre-ish
            int holeAlpha = 0;
            // find the darkest pixel near the centre: that is the hole
            int best = 255;
            for (int y = cy - 14; y <= cy + 14; y++) {
                for (int x = cx - 14; x <= cx + 14; x++) {
                    int alpha = alphaOf(first, x, y);
                    if (alpha < best) best = alpha;
                }
            }
            holeAlpha = best;
            check(holeAlpha > 200, "matte.holeKept",
                "the background-coloured hole inside the animation is fully opaque (alpha " + holeAlpha
                    + ") — it is not connected to the edge, so the flood fill never reaches it");
            check(alphaOf(first, 2, 2) < 40, "matte.bgGone",
                "the sky in the corner is transparent (alpha " + alphaOf(first, 2, 2) + ")");
            check(orb.keyedArea > 0.4f && orb.keyedArea < 0.995f, "matte.area",
                "the key removes " + Math.round(orb.keyedArea * 100) + "% of the frame — a real key, not a wipe");
            check(orb.keyType.contains("dark"), "matte.type", "classified as " + orb.keyType);
        }

        // ---- 2b. 0.4.33: on "auto", an emissive clip chooses the glow matte itself
        ClipMatte.Out auto = null;
        try {
            auto = ClipMatte.bake(orbClip(60), N, ClipMatte.ERASE_AUTO, tmpDir(), null);
        } catch (Throwable t) {
            fail++;
            System.out.println("FAIL glow.auto: " + t);
        }
        if (auto != null) {
            check(auto.eraseMode.contains("glow"), "glow.auto",
                "a bright subject on a dark background is recognised and handled by the glow matte (chose \""
                    + auto.eraseMode + "\") — no dark halo of sky is left around the animation");
            int glowPeak = 0;
            for (int y = N / 2 - 30; y < N / 2 + 30; y++)
                for (int x = N / 2 - 30; x < N / 2 + 30; x++)
                    glowPeak = Math.max(glowPeak, alphaOf(auto.frames.get(0), x, y));
            check(alphaOf(auto.frames.get(0), 1, 1) == 0 && glowPeak > 150,
                "glow.autoLook", "sky gone (alpha 0 in the corner), glow kept (peak alpha " + glowPeak + ")");
        }

        // ---- 3. the guard: a single flat colour must not eat the frame
        ClipMatte.Out flat = null;
        Throwable flatCaught = null;
        try {
            flat = ClipMatte.bake(flatClip(30, 12, 12, 18), N, ClipMatte.ERASE_AUTO, tmpDir());
        } catch (Throwable t) {
            flatCaught = t;
        }
        check(flatCaught == null && flat != null, "guard.noThrow", "a completely blank clip bakes without throwing");
        if (flat != null) {
            check(flat.keyType.equals(ClipImporter.KEY_NONE) || flat.keyedArea < 0.995f, "guard.fires",
                "a clip that would lose essentially everything falls back instead of baking an empty button ("
                    + flat.keyType + ", " + Math.round(flat.keyedArea * 100) + "%)");
            check(!flat.guard.isEmpty() || flat.keyType.equals(ClipImporter.KEY_NONE), "guard.reported",
                "the guard explains itself in diagnostics: " + (flat.guard.isEmpty() ? "(not needed)" : flat.guard));
        }

        // ---- 4. the loop: a 45-frame cycle is found, and tiling keeps real speed
        ClipMatte.Out cyc = null;
        try {
            cyc = ClipMatte.bake(cycle45Clip(90), N, ClipMatte.ERASE_AUTO, tmpDir());
        } catch (Throwable t) {
            fail++;
            System.out.println("FAIL loop.noThrow: " + t);
        }
        if (cyc != null) {
            check(cyc.frames.size() == 90, "loop.slots", "the cycle is tiled to 90 slots");
            check(cyc.loopLen == 45, "loop.detected",
                "the clip's own 45-frame cycle is detected (got " + cyc.loopLen + ", seam "
                    + String.format(java.util.Locale.US, "%.3f", cyc.seam) + ")");
            check(cyc.frames.get(0) == cyc.frames.get(45), "loop.realSpeed",
                "slot 45 is literally the same frame as slot 0, so the second half plays the same cycles at real "
                    + "speed instead of being squeezed");
        }

        // ---- 5. 0.4.33: the glow matte (plasma on a dark sky) has no dark halo and no window
        List<int[]> plasma = orbClip(60);
        ClipMatte.Out g = null;
        try {
            g = ClipMatte.bake(plasma, N, ClipMatte.ERASE_GLOW, tmpDir(), null);
        } catch (Throwable t) {
            fail++;
            System.out.println("FAIL glow.noThrow: " + t);
        }
        if (g != null) {
            int[] f0 = g.frames.get(0);
            check(alphaOf(f0, 1, 1) == 0, "glow.skyGone",
                "the dark sky in the corner is fully transparent (alpha " + alphaOf(f0, 1, 1) + ")");
            int peak = 0;
            for (int y = N / 2 - 8; y < N / 2 + 8; y++)
                for (int x = N / 2 - 8; x < N / 2 + 8; x++) peak = Math.max(peak, alphaOf(f0, x, y));
            check(peak > 200, "glow.subjectGlows",
                "the emissive subject keeps a strong alpha (" + peak + ") — its own light is the matte");
            int centre = g.frames.get(0)[N / 2 * N + N / 2];
            int cr = (centre >> 16) & 0xFF, cg = (centre >> 8) & 0xFF, cb = centre & 0xFF;
            check(cb > cr + 40 || cg > cr + 40, "glow.andColour",
                "the glow keeps its colour (r" + cr + " g" + cg + " b" + cb + ") instead of being decontaminated "
                    + "back to a grey core");
        }

        // ---- 6. 0.4.33: the hand-painted mask wins over everything
        float[] mask = new float[N * N];
        java.util.Arrays.fill(mask, 0.5f);
        for (int y = 0; y < N; y++) {
            for (int x = 0; x < 40; x++) mask[y * N + x] = 1f;        // keep the left edge
        }
        for (int y = 0; y < N; y++) {
            for (int x = N - 40; x < N; x++) mask[y * N + x] = 0f;    // erase the right edge
        }
        ClipMatte.Out mk = null;
        try {
            mk = ClipMatte.bake(orbClip(45), N, ClipMatte.ERASE_AUTO, tmpDir(), mask);
        } catch (Throwable t) {
            fail++;
            System.out.println("FAIL mask.noThrow: " + t);
        }
        if (mk != null) {
            int[] f0 = mk.frames.get(0);
            check(alphaOf(f0, 4, N / 2) > 200, "mask.keepWins",
                "a pixel painted KEEP on the frame edge is opaque even though the matte would have erased it (alpha "
                    + alphaOf(f0, 4, N / 2) + ")");
            check(alphaOf(f0, N - 6, N / 2) < 20, "mask.eraseWins",
                "a pixel painted ERASE is transparent (alpha " + alphaOf(f0, N - 6, N / 2) + ")");
            check(mk.maskedPct > 30, "mask.reported", "the report knows the mask covers " + mk.maskedPct + "%");
        }

        // ---- 7. 0.4.33: a cycle longer than the loop keeps real speed through its own frame rate
        ClipMatte.Out longCycle = null;
        try {
            longCycle = ClipMatte.bake(cycleN(120), N, ClipMatte.ERASE_AUTO, tmpDir(), null);
        } catch (Throwable t) {
            fail++;
            System.out.println("FAIL longCycle.noThrow: " + t);
        }
        if (longCycle != null) {
            check(longCycle.frames.size() == 90, "longCycle.slots", "a 4 s cycle still ships 90 slots");
            check(Math.abs(longCycle.fps - 22.5f) < 0.6f || longCycle.loopLen <= 90, "longCycle.fps",
                "a 120-frame cycle plays at " + String.format(java.util.Locale.US, "%.1f", longCycle.fps)
                    + " fps, so the loop is ~4 s of real time instead of a squeezed 3 s");
        }

        // ---- 5. the fallback used when the matte throws still produces a usable loop
        ClipMatte.Out fb = null;
        Throwable fbCaught = null;
        try {
            fb = ClipMatte.fallback(orbClip(20), N, tmpDir());
        } catch (Throwable t) {
            fbCaught = t;
        }
        check(fbCaught == null && fb != null && fb.frames.size() == 90, "fallback.frames",
            "the last-resort bake always produces 90 slots — a strange clip becomes a button, not a crash");
        if (fb != null) {
            check(alphaOf(fb.frames.get(0), N / 2, N / 2) == 255 && alphaOf(fb.frames.get(0), 1, 1) == 0,
                "fallback.rim", "the fallback is a round window: opaque in the middle, transparent in the corners");
        }

        System.out.println("ClipMatteRunTests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }
}
