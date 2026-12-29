// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import android.graphics.Color;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * 0.4.30 — the matte and the loop maker for an imported clip.
 *
 * <h2>Why this replaced the per-frame keyer</h2>
 * 0.4.28 decided one key colour from frame 1 and then erased every pixel within a distance of it. On the user's own
 * clips that removed <em>parts of the subject</em>: a glow that matched its own background, and any closed hole
 * inside the animation, were cut out along with the background. Three things changed:
 *
 * <ol>
 *   <li><b>Motion protection.</b> All the frames are decoded before anything is erased, so per-pixel change over
 *       the clip is known. Background is still; the subject moves. A pixel whose change is well above the frame's
 *       median change is <em>never</em> erased, whatever its colour.</li>
 *   <li><b>Border flood fill.</b> Only background-coloured areas <em>connected to the frame edge</em> are removed.
 *       A hole in the middle of the subject is not connected to the edge, so it survives — this is the fix for
 *       "the eraser is eating major parts of the video".</li>
 *   <li><b>Per-frame background.</b> The background colour is re-measured on every frame (blended with the clip's
 *       global colour), so a clip whose background brightens as it pulses stays inside tolerance.</li>
 * </ol>
 *
 * <h2>The loop</h2>
 * The capture is 90 frames of the clip's first 3 s, but the clip's own cycle is usually shorter. Cutting at an
 * arbitrary point is why the loop end and start did not match. So the frames are compared against frame 1 and the
 * best cycle length is chosen from the lengths that tile 90 exactly (3.0 s, 1.5 s, 1.0 s, 0.6 s, 0.5 s), then that
 * cycle is repeated to fill the loop — seamless by construction, because the last frame of a cycle is one frame
 * step away from its first. When no cycle is found, the seam is cross-faded instead.
 */
final class ClipMatte {

    /** Erase strength, chosen per slot in the clip menu. */
    static final String ERASE_AUTO = "auto";
    static final String ERASE_STRONG = "strong";
    static final String ERASE_OFF = "off";
    /**
     * 0.4.32: "glow" — for an emissive subject on a dark background (the plasma clip). Alpha comes straight from
     * luminance with no flood fill and no circular window, so the glow keeps its own soft falloff and the dark sky
     * disappears completely. This is what a colour key could never do: the subject's own light is the matte.
     */
    static final String ERASE_GLOW = "glow";

    static final class Out {
        List<int[]> frames = new ArrayList<>();
        String keyType = ClipImporter.KEY_NONE;
        float keyedArea;
        float maxMotion;
        float meanMotion;
        int loopLen;
        float seam;
        String fill = "";
        String eraseMode = ERASE_AUTO;
        String guard = "";
        /** 0.4.32: playback rate of the shipped loop (30 fps unless a long cycle forced a slower one). */
        float fps = ClipFrames.DEFAULT_FPS;
        /** 0.4.32: how much of the frame the hand-painted mask covers (0 = no mask). */
        int maskedPct;
        /** 0.4.32: how much of the frame the motion statistics called "alive" (a diagnostic, not a mask). */
        int protectedPct;
        int sourceFrames;
    }

    private ClipMatte() { }

    /** Matte every captured frame, build the 90-slot loop and write it to {@code dir}. */
    static Out bake(List<int[]> raw, int n, String eraseMode, File dir) { return bake(raw, n, eraseMode, dir, null); }

    /** 0.4.32: {@code mask} is the hand-painted fix-up (1 = keep, 0 = erase, −1 = let the matte decide), or null. */
    static Out bake(List<int[]> raw, int n, String eraseMode, File dir, float[] mask) {
        Out out = new Out();
        out.eraseMode = eraseMode == null ? ERASE_AUTO : eraseMode;
        out.sourceFrames = raw.size();
        out.maskedPct = paintedPercent(mask);
        if (raw.isEmpty()) return out;

        motionStats(raw, n, out);
        protectMask(raw, n, out);     // a reported statistic; where to erase is decided by the time median below

        // ---- classify the background (majority vote over the clip, per-frame colours kept for adaptation) ----
        int frames = raw.size();
        String[] types = new String[frames];
        int[][] keys = new int[frames][];
        int[] votes = new int[6];   // none, green, blue, dark, bright, flat
        for (int f = 0; f < frames; f++) {
            int[] k = borderColour(raw.get(f), n);
            keys[f] = k;
            types[f] = classify(raw.get(f), n, k, null);
            votes[typeIndex(types[f])]++;
        }
        int best = 0;
        for (int i = 1; i < votes.length; i++) if (votes[i] > votes[best]) best = i;
        out.keyType = typeName(best);
        if (ERASE_OFF.equals(out.eraseMode)) out.keyType = ClipImporter.KEY_NONE;
        // "glow" is only meaningful for a dark background; anywhere else it degrades to the normal key
        boolean glow = ERASE_GLOW.equals(out.eraseMode)
            ? ClipImporter.KEY_DARK.equals(out.keyType) || ClipImporter.KEY_NONE.equals(out.keyType)
            : false;
        if (ERASE_GLOW.equals(out.eraseMode) && !glow) out.eraseMode = ERASE_AUTO;
        if (glow) out.keyType = ClipImporter.KEY_DARK;

        // the clip's own background colour = median of the per-frame medians
        int kr = 0, kg = 0, kb = 0;
        for (int f = 0; f < frames; f++) { kr += keys[f][0]; kg += keys[f][1]; kb += keys[f][2]; }
        kr /= frames; kg /= frames; kb /= frames;
        float keyLuma = 0.299f * kr + 0.587f * kg + 0.114f * kb;

        // 0.4.32: on "auto", an emissive subject on a dark background picks the glow matte by itself — this is the
        // plasma case, where the key used to leave a dark halo of sky around the animation.
        if (!glow && ERASE_AUTO.equals(out.eraseMode) && ClipImporter.KEY_DARK.equals(out.keyType)) {
            float bright = brightFraction(raw.get(0), n, 0.299f * kr + 0.587f * kg + 0.114f * kb);
            if (bright > 0.004f && bright < 0.60f) {
                glow = true;
                out.eraseMode = ERASE_AUTO + " (glow)";
            }
        }
        boolean keyed = !ClipImporter.KEY_NONE.equals(out.keyType);
        List<int[]> baked = new ArrayList<>(frames);   // capacity only — it starts EMPTY, so frames are added

        int totalKeyed = 0, counted = 0;
        float threshold = ERASE_STRONG.equals(out.eraseMode) ? 0.45f : 0.55f;
        // Where the background is, and where the subject is: one time-median per pixel over the whole clip. A pixel
        // that looks like background in most frames is background, so the subject passing over it does not make it
        // permanent — that is what left dark smears around the animation in the first version of this.
        float[] bgMedian = keyed ? timeMedianBgness(raw, n, kr, kg, kb, out.keyType) : null;
        boolean[] reachAll = keyed ? floodFromBorder(bgMedian, n, null, threshold) : null;

        // Guard, decided BEFORE a single frame is modified: if the key would leave essentially nothing behind, it
        // is the wrong decision and the clip stays a round window. (0.4.30 did this afterwards, re-reading frames it
        // had already released — that null pointer killed the app on import. It cannot run after the bake again.)
        if (keyed && !glow) {
            int removable = 0;
            for (int i = 0; i < n * n; i++) if (reachAll[i] && bgMedian[i] >= 0.90f) removable++;
            if (removable > 0.995f * (n * n)) {
                keyed = false;
                out.keyType = ClipImporter.KEY_NONE;
                out.keyedArea = 0f;
                out.guard = "the key would have erased "
                    + Math.round(100f * removable / (n * n)) + "% — kept a round window";
            }
        }

        for (int f = 0; f < frames; f++) {
            int[] px = raw.get(f);           // baked in place: half the peak memory of a clone per frame
            float[] a = new float[n * n];
            if (glow) {
                // luma matte: the subject's own light is the alpha, no flood, no window, no hole to punch
                for (int i = 0; i < n * n; i++) {
                    int col = px[i];
                    float l = 0.299f * Color.red(col) + 0.587f * Color.green(col) + 0.114f * Color.blue(col);
                    a[i] = smooth(glowLo(keyLuma), glowHi(keyLuma), l);
                }
                feather(a, n);
                if (mask != null) applyMask(a, mask, n);      // 0.4.32: hand-painted wins, before the paint
                paint(px, n, a, kr, kg, kb, keyLuma, ClipImporter.KEY_NONE);   // no decontamination: it is all light
                if (f == 0) {
                    int dark = 0;
                    for (float v : a) if (v < 0.5f) dark++;
                    out.keyedArea = dark / (float) (n * n);
                }
                totalKeyed += countFaded(a);
                counted++;
            } else if (keyed) {
                // adapt to this frame's own background, but never wander far from the clip's colour
                int fr = (keys[f][0] + kr) / 2, fg = (keys[f][1] + kg) / 2, fb = (keys[f][2] + kb) / 2;
                float[] k = bgness(px, n, fr, fg, fb, out.keyType);
                for (int i = 0; i < n * n; i++) {
                    // harden faint residue to zero: a halo that is only 15 % subject must not leave a ghost
                    float soft = smooth(0.12f, 0.55f, 1f - k[i]);
                    if (reachAll[i]) a[i] = soft;                    // background region: this frame decides
                    else a[i] = Math.max(soft, 0.93f);               // subject interior or a hole → keep it
                }
                erode(a, n);
                feather(a, n);
                if (mask != null) applyMask(a, mask, n);      // 0.4.32: hand-painted wins, before the paint
                paint(px, n, a, kr, kg, kb, keyLuma, out.keyType);
                if (f == 0) {
                    int dark = 0;
                    for (float v : a) if (v < 0.5f) dark++;
                    out.keyedArea = dark / (float) (n * n);
                }
                totalKeyed += countFaded(a); counted++;
            } else {
                Arrays.fill(a, 1f);
                softRim(a, n);
                if (mask != null) applyMask(a, mask, n);      // 0.4.32: hand-painted wins, before the paint
                paint(px, n, a, kr, kg, kb, keyLuma, out.keyType);
            }
            baked.add(px);
        }
        if (counted > 0) out.keyedArea = totalKeyed / (float) (counted * n * n);

        // ---- loop: cut at the clip's own cycle, then tile it to fill 90 slots ----
        out.frames = makeLoop(baked, n, out);

        for (int i = 0; i < out.frames.size(); i++) write(out.frames.get(i), n, new File(dir, ClipFrames.name(i)));
        return out;
    }

    /**
     * Last-resort bake: no keying, no statistics — just the captured frames as a round window with the soft rim.
     * Called when the full matte throws, so a strange clip can still become a button instead of killing the app.
     */
    static Out fallback(List<int[]> raw, int n, File dir) { return fallback(raw, n, dir, null); }

    static Out fallback(List<int[]> raw, int n, File dir, float[] mask) {
        Out out = new Out();
        out.keyType = ClipImporter.KEY_NONE;
        out.eraseMode = ERASE_OFF;
        out.sourceFrames = raw.size();
        out.fill = "round window (the matte could not run on this clip)";
        List<int[]> baked = new ArrayList<>();
        for (int[] src : raw) {
            if (src == null) continue;
            int[] px = src.clone();
            float[] a = new float[n * n];
            Arrays.fill(a, 1f);
            softRim(a, n);
            if (mask != null) applyMask(a, mask, n);
            for (int i = 0; i < n * n; i++) {
                int col = px[i];
                px[i] = (Math.round(a[i] * 255f) << 24) | (col & 0x00FFFFFF);
            }
            baked.add(px);
        }
        if (baked.isEmpty()) return out;
        int bestL = Math.min(baked.size(), ClipFrames.COUNT);
        for (int i = 0; i < ClipFrames.COUNT; i++) out.frames.add(baked.get(i % bestL));
        out.loopLen = bestL;
        for (int i = 0; i < out.frames.size(); i++) write(out.frames.get(i), n, new File(dir, ClipFrames.name(i)));
        return out;
    }

    // ---- motion -----------------------------------------------------------------------------------------

    private static void motionStats(List<int[]> raw, int n, Out out) {
        float sum = 0f;
        int count = 0;
        int[] prev = null;
        int step = Math.max(1, raw.size() / 30);      // ≤30 samples is plenty for a statistic
        for (int f = 0; f < raw.size(); f += step) {
            int[] cur = lumaSample(raw.get(f), n, 24);
            if (prev != null) {
                long s = 0;
                for (int i = 0; i < cur.length; i++) s += Math.abs(cur[i] - prev[i]);
                float m = s / (float) cur.length;
                if (m > out.maxMotion) out.maxMotion = m;
                sum += m;
                count++;
            }
            prev = cur;
        }
        out.meanMotion = count == 0 ? out.maxMotion : sum / count;
    }

    /**
     * Per-pixel motion statistic: how much a pixel changes relative to the rest of the frame. Reported, and used to
     * judge how much of the clip is alive.
     */
    private static boolean[] protectMask(List<int[]> raw, int n, Out out) {
        boolean[] protect = new boolean[n * n];
        int frames = raw.size();
        if (frames < 4) return protect;
        int[] mn = new int[n * n], mx = new int[n * n];
        int[] first = lumaFull(raw.get(0), n);
        System.arraycopy(first, 0, mn, 0, n * n);
        System.arraycopy(first, 0, mx, 0, n * n);
        int step = Math.max(1, frames / 12);
        for (int f = step; f < frames; f += step) {
            int[] l = lumaFull(raw.get(f), n);
            for (int i = 0; i < n * n; i++) {
                if (l[i] < mn[i]) mn[i] = l[i];
                if (l[i] > mx[i]) mx[i] = l[i];
            }
        }
        int[] range = new int[n * n];
        for (int i = 0; i < n * n; i++) range[i] = mx[i] - mn[i];
        int[] sorted = range.clone();
        Arrays.sort(sorted);
        int median = sorted[sorted.length / 2];
        int limit = Math.max(10, median * 5 / 2);     // 2.5× the frame's median change
        int hit = 0;
        for (int i = 0; i < n * n; i++) {
            if (range[i] > limit) { protect[i] = true; hit++; }
        }
        out.protectedPct = Math.round(100f * hit / (n * n));
        return protect;
    }

    /** Per-pixel median of "looks like background" across the clip — the map the flood fill works on. */
    private static float[] timeMedianBgness(List<int[]> raw, int n, int kr, int kg, int kb, String type) {
        int stride = Math.max(1, raw.size() / 15);
        List<float[]> samples = new ArrayList<>();
        for (int f = 0; f < raw.size(); f += stride) {
            int[] px = raw.get(f);
            if (px == null) continue;
            samples.add(bgness(px, n, kr, kg, kb, type));
        }
        float[] median = new float[n * n];
        if (samples.isEmpty()) return median;
        float[] vals = new float[samples.size()];
        for (int i = 0; i < n * n; i++) {
            for (int s = 0; s < samples.size(); s++) vals[s] = samples.get(s)[i];
            Arrays.sort(vals);
            median[i] = vals[vals.length / 2];
        }
        return median;
    }

    // ---- background classification -----------------------------------------------------------------------

    /** Median colour of the border band — the same idea as 0.4.28, but per frame. */
    private static int[] borderColour(int[] px, int n) {
        int band = Math.max(2, n / 50);
        int cap = 4 * band * n;
        int[] rs = new int[cap], gs = new int[cap], bs = new int[cap];
        int c = 0;
        for (int y = 0; y < n && c < cap; y++) {
            for (int x = 0; x < n && c < cap; x++) {
                if (x >= band && x < n - band && y >= band && y < n - band) continue;
                int col = px[y * n + x];
                rs[c] = Color.red(col);
                gs[c] = Color.green(col);
                bs[c] = Color.blue(col);
                c++;
            }
        }
        if (c < 8) return new int[]{0, 0, 0};
        Arrays.sort(rs, 0, c);
        Arrays.sort(gs, 0, c);
        Arrays.sort(bs, 0, c);
        return new int[]{rs[c / 2], gs[c / 2], bs[c / 2]};
    }

    /** Which kind of background that colour is; {@code null} area means "just classify". */
    private static String classify(int[] px, int n, int[] key, Object unused) {
        int band = Math.max(2, n / 50);
        int near = 0, total = 0;
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                if (x >= band && x < n - band && y >= band && y < n - band) continue;
                int col = px[y * n + x];
                int dr = Color.red(col) - key[0], dg = Color.green(col) - key[1], db = Color.blue(col) - key[2];
                if (dr * dr + dg * dg + db * db <= 2500) near++;    // within 50 of the border colour
                total++;
            }
        }
        if (total == 0 || near < total * 0.85f) return ClipImporter.KEY_NONE;
        float l = 0.299f * key[0] + 0.587f * key[1] + 0.114f * key[2];
        if (key[1] - Math.max(key[0], key[2]) > 28) return ClipImporter.KEY_GREEN;
        if (key[2] - Math.max(key[0], key[1]) > 28) return ClipImporter.KEY_BLUE;
        if (l < 62f) return ClipImporter.KEY_DARK;
        if (l > 205f) return ClipImporter.KEY_BRIGHT;
        return ClipImporter.KEY_FLAT;
    }

    private static int typeIndex(String t) {
        if (ClipImporter.KEY_GREEN.equals(t)) return 1;
        if (ClipImporter.KEY_BLUE.equals(t)) return 2;
        if (ClipImporter.KEY_DARK.equals(t)) return 3;
        if (ClipImporter.KEY_BRIGHT.equals(t)) return 4;
        if (ClipImporter.KEY_FLAT.equals(t)) return 5;
        return 0;
    }

    private static String typeName(int i) {
        switch (i) {
            case 1: return ClipImporter.KEY_GREEN;
            case 2: return ClipImporter.KEY_BLUE;
            case 3: return ClipImporter.KEY_DARK;
            case 4: return ClipImporter.KEY_BRIGHT;
            case 5: return ClipImporter.KEY_FLAT;
            default: return ClipImporter.KEY_NONE;
        }
    }

    /** 1 = this pixel looks like the background, 0 = certainly subject. Soft ramps, as in 0.4.28. */
    private static float[] bgness(int[] px, int n, int kr, int kg, int kb, String type) {
        float[] k = new float[n * n];
        float keyLuma = 0.299f * kr + 0.587f * kg + 0.114f * kb;
        float kcb = -0.1687f * kr - 0.3313f * kg + 0.5f * kb;
        float kcr = 0.5f * kr - 0.4187f * kg - 0.0813f * kb;
        for (int i = 0; i < n * n; i++) {
            int col = px[i];
            int r = Color.red(col), g = Color.green(col), b = Color.blue(col);
            float alpha;
            if (ClipImporter.KEY_GREEN.equals(type) || ClipImporter.KEY_BLUE.equals(type)) {
                float cb = -0.1687f * r - 0.3313f * g + 0.5f * b;
                float cr = 0.5f * r - 0.4187f * g - 0.0813f * b;
                float d = (float) Math.sqrt((cb - kcb) * (cb - kcb) + (cr - kcr) * (cr - kcr));
                alpha = 1f - smooth(14f, 34f, d);
            } else if (ClipImporter.KEY_DARK.equals(type) || ClipImporter.KEY_BRIGHT.equals(type)) {
                float l = 0.299f * r + 0.587f * g + 0.114f * b;
                float d = Math.abs(l - keyLuma);
                alpha = 1f - smooth(type.equals(ClipImporter.KEY_DARK) ? 10f : 26f,
                    type.equals(ClipImporter.KEY_DARK) ? 64f : 86f, d);
            } else {
                int dr = r - kr, dg = g - kg, db = b - kb;
                float d = (float) Math.sqrt(dr * dr + dg * dg + db * db);
                alpha = 1f - smooth(40f, 92f, d);
            }
            k[i] = alpha < 0f ? 0f : alpha > 1f ? 1f : alpha;
        }
        return k;
    }

    /**
     * Only background connected to the frame edge is removable: flood outward from the border through pixels that
     * look like the background and are not protected by motion. Holes inside the subject are never reached.
     */
    private static boolean[] floodFromBorder(float[] k, int n, boolean[] protect, float threshold) {
        if (protect == null) protect = new boolean[n * n];
        boolean[] reach = new boolean[n * n];
        int[] stack = new int[n * n];
        int top = 0;
        for (int x = 0; x < n; x++) {
            for (int y : new int[]{0, n - 1}) {
                int i = y * n + x;
                if (!reach[i] && k[i] >= threshold && !protect[i]) { reach[i] = true; stack[top++] = i; }
            }
        }
        for (int y = 0; y < n; y++) {
            for (int x : new int[]{0, n - 1}) {
                int i = y * n + x;
                if (!reach[i] && k[i] >= threshold && !protect[i]) { reach[i] = true; stack[top++] = i; }
            }
        }
        while (top > 0) {
            int i = stack[--top];
            int x = i % n, y = i / n;
            if (x > 0) top = push(reach, stack, top, i - 1, k, protect, threshold);
            if (x < n - 1) top = push(reach, stack, top, i + 1, k, protect, threshold);
            if (y > 0) top = push(reach, stack, top, i - n, k, protect, threshold);
            if (y < n - 1) top = push(reach, stack, top, i + n, k, protect, threshold);
        }
        return reach;
    }

    private static int push(boolean[] reach, int[] stack, int top, int i, float[] k, boolean[] protect,
                            float threshold) {
        if (reach[i] || k[i] < threshold || protect[i]) return top;
        reach[i] = true;
        stack[top] = i;
        return top + 1;
    }

    // ---- painting the matte back into the pixels ----------------------------------------------------------

    private static void paint(int[] px, int n, float[] a, int kr, int kg, int kb, float keyLuma, String type) {
        boolean keyed = !ClipImporter.KEY_NONE.equals(type);
        float bgLuma = keyLuma;
        for (int i = 0; i < n * n; i++) {
            int col = px[i];
            float r = Color.red(col), g = Color.green(col), b = Color.blue(col);
            float av = a[i];
            if (keyed && av > 0.02f && av < 0.98f) {
                // take the background's colour back out of the edge pixels, then kill any spill
                float inv = 1f - av;
                r = (r - kr * inv * 0.75f) / Math.max(0.25f, av);
                g = (g - kg * inv * 0.75f) / Math.max(0.25f, av);
                b = (b - kb * inv * 0.75f) / Math.max(0.25f, av);
                if (ClipImporter.KEY_GREEN.equals(type)) g = Math.min(g, Math.max(r, b) * 1.02f + 4f);
                else if (ClipImporter.KEY_BLUE.equals(type)) b = Math.min(b, Math.max(r, g) * 1.02f + 4f);
                else if (ClipImporter.KEY_DARK.equals(type)) r = Math.max(r, bgLuma * 0.15f);
            }
            px[i] = (Math.round(clamp01(av) * 255) << 24) | (clamp8(r) << 16) | (clamp8(g) << 8) | clamp8(b);
        }
    }

    /**
     * 0.4.32: the hand-painted fix-up wins over everything the matte decided — white keeps a region whatever its
     * colour, black removes one whatever the flood fill thought.
     */
    private static void applyMask(float[] a, float[] mask, int n) {
        for (int i = 0; i < n * n && i < mask.length; i++) {
            float m = mask[i];
            if (m >= 0.9f) a[i] = Math.max(a[i], 0.97f);
            else if (m <= 0.1f && m >= 0f) a[i] = Math.min(a[i], 0.03f);
        }
    }

    private static int paintedPercent(float[] mask) {
        if (mask == null) return 0;
        int c = 0;
        for (float m : mask) if (m >= 0.9f || (m <= 0.1f && m >= 0f)) c++;
        return Math.round(100f * c / mask.length);
    }

    /** How much of the frame is clearly brighter than the background — the test for "emissive subject". */
    private static float brightFraction(int[] px, int n, float keyLuma) {
        float hi = glowHi(keyLuma);
        int c = 0;
        for (int i = 0; i < n * n; i++) {
            int col = px[i];
            float l = 0.299f * Color.red(col) + 0.587f * Color.green(col) + 0.114f * Color.blue(col);
            if (l > hi) c++;
        }
        return c / (float) (n * n);
    }

    /** Luma window for the glow matte: everything at or below the background's own level goes, everything well
     *  above it stays. Derived from the measured background so it adapts to a dark red sky or a black stage. */
    private static float glowLo(float keyLuma) { return Math.max(4f, keyLuma + 6f); }

    private static float glowHi(float keyLuma) { return Math.max(26f, keyLuma + 52f); }

    private static int countFaded(float[] a) {
        int c = 0;
        for (float v : a) if (v < 0.5f) c++;
        return c;
    }

    /**
     * 0.4.30: the window rim. A round-window clip (nothing keyed) fades over 8 % of the width — about 15 px at
     * 192 — instead of the old 4 px, which read as a flat 2D disc. A keyed clip gets no circular fade at all:
     * its own erased edges decide where it ends.
     */
    private static void softRim(float[] a, int n) {
        float half = n * 0.5f;
        float in = n * 0.40f, out = n * 0.50f;
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                float dx = x - half, dy = y - half;
                float rad = (float) Math.sqrt(dx * dx + dy * dy);
                a[y * n + x] *= 1f - smooth(in, out, rad);
            }
        }
    }

    // ---- the loop ----------------------------------------------------------------------------------------

    /** Cycle lengths that tile 90 exactly — any of them gives a seamless 3 s loop at 30 fps. */
    private static final int[] TILES = {15, 18, 30, 45, 90};
    /**
     * 0.4.32: cycles that are longer than the 90 slots. They cannot be tiled, but they can be spread: the 90 slots
     * cover the whole cycle and the loop stores its own frame rate, so the clip still plays at its real speed (a
     * 4 s cycle becomes nearly 4 s of loop at ~22.5 fps). This is the fix for "my clip's cycle is longer than
     * three seconds", where the only options used to be a cross-fade or a shortened cycle.
     */
    private static final int[] LONG_CYCLES = {105, 120, 135, 150};

    private static List<int[]> makeLoop(List<int[]> baked, int n, Out out) {
        int frames = baked.size();
        List<int[]> result = new ArrayList<>(ClipFrames.COUNT);

        // A cycle length is accepted only when its join is (a) small in absolute terms and (b) much smaller than
        // the joins at neighbouring lengths — i.e. a genuine local minimum. Without (b) a nearly static clip would
        // "loop" every 15 frames, which silently plays the clip faster.
        int bestL = Math.min(frames, ClipFrames.COUNT);
        float step = meanStep(baked);          // how much one normal frame of this clip changes
        for (int L : TILES) {
            if (L >= frames) continue;
            float c = seamCostAt(baked, L);
            // the join has to look like no more than one normal frame advance, or it is not a cycle at all
            if (c <= 1.6f * step + 0.0005f && c <= 0.03f) { bestL = L; break; }
        }
        if (bestL == Math.min(frames, ClipFrames.COUNT)) {         // no 3 s-or-shorter cycle: try a longer one
            for (int L : LONG_CYCLES) {
                if (L >= frames) continue;
                float c = seamCostAt(baked, L);
                if (c <= 1.6f * step + 0.0005f && c <= 0.03f) { bestL = L; break; }
            }
        }
        out.loopLen = bestL;
        out.fps = bestL > ClipFrames.COUNT
            ? ClipFrames.FPS * ClipFrames.COUNT / bestL        // spread a long cycle over the slots, real speed
            : ClipFrames.FPS;

        for (int i = 0; i < ClipFrames.COUNT; i++) {
            int src = bestL > ClipFrames.COUNT
                ? (int) Math.round((double) i * bestL / ClipFrames.COUNT)   // sample the long cycle evenly
                : i % bestL;
            if (src >= baked.size()) src = baked.size() - 1;
            result.add(baked.get(src));
        }

        boolean cycled = bestL < frames;
        boolean faded = false;
        if (cycled) {
            out.fill = "cycle " + bestL + " frames ("
                + String.format(Locale.US, "%.2f", bestL / ClipFrames.FPS)
                + " s) " + (bestL > ClipFrames.COUNT
                    ? String.format(Locale.US, "spread over 90 slots at %.1f fps", out.fps)
                    : "tiled to 3 s") + " — the loop point is the clip's own cycle";
        } else if (frames >= ClipFrames.COUNT) {
            out.fill = "none (capture filled the loop)";
            crossFade(result, n, 6);      // no cycle found → dissolve the join instead of cutting it
            faded = true;
            out.fill = "cross-faded join (no repeat inside the clip, 0.2 s dissolve at the loop point)";
        } else {
            out.fill = "cycled (" + frames + " real frames repeated to fill 3 s)";
        }
        out.seam = cycled ? seamCostAt(baked, bestL) : joinCost(result, n);
        return result;
    }

    /** How much frame {@code L-1} looks like frame 0 — small means {@code L} could be the clip's real cycle. */
    private static float seamCostAt(List<int[]> baked, int L) {
        int n = ClipFrames.SIZE;
        if (L < 1 || L > baked.size()) return Float.MAX_VALUE;
        return distance(lumaSample(baked.get(L - 1), n, 48), lumaSample(baked.get(0), n, 48));
    }

    /** The clip's own speed: the average change between one frame and the next. */
    private static float meanStep(List<int[]> baked) {
        int n = ClipFrames.SIZE;
        if (baked.size() < 2) return 0f;
        int stride = Math.max(1, baked.size() / 30);
        float sum = 0f;
        int cnt = 0;
        for (int f = 0; f + 1 < baked.size(); f += stride) {
            sum += distance(lumaSample(baked.get(f), n, 48), lumaSample(baked.get(f + 1), n, 48));
            cnt++;
        }
        return cnt == 0 ? 0f : sum / cnt;
    }

    /** The join the shipped loop actually has: the last slot wrapped to the first. */
    private static float joinCost(List<int[]> loop, int n) {
        if (loop.size() < 2) return 0f;
        return distance(lumaSample(loop.get(loop.size() - 1), n, 48), lumaSample(loop.get(0), n, 48));
    }

    private static float distance(int[] a, int[] b) {
        long s = 0;
        for (int i = 0; i < a.length; i++) s += Math.abs(a[i] - b[i]);
        return s / (float) a.length / 255f;
    }

    /** Blend the tail into the head so the wrap-around is a dissolve rather than a cut. */
    private static void crossFade(List<int[]> loop, int n, int k) {
        int count = loop.size();
        if (count <= 2 * k) return;
        List<int[]> head = new ArrayList<>(k);
        for (int i = 0; i < k; i++) head.add(loop.get(i).clone());
        for (int t = 0; t < k; t++) {
            int i = count - k + t;
            int[] tail = loop.get(i).clone();
            int[] first = head.get(t);
            float w = (t + 1) / (float) (k + 1);
            int[] mixed = new int[n * n];
            for (int p = 0; p < n * n; p++) {
                int c1 = tail[p], c2 = first[p];
                int aa = Math.round(Color.alpha(c1) * (1 - w) + Color.alpha(c2) * w);
                int rr = Math.round(Color.red(c1) * (1 - w) + Color.red(c2) * w);
                int gg = Math.round(Color.green(c1) * (1 - w) + Color.green(c2) * w);
                int bb = Math.round(Color.blue(c1) * (1 - w) + Color.blue(c2) * w);
                mixed[p] = (aa << 24) | (rr << 16) | (gg << 8) | bb;
            }
            loop.set(i, mixed);
        }
    }

    // ---- small helpers -----------------------------------------------------------------------------------

    private static int[] lumaSample(int[] px, int n, int g) {
        int step = Math.max(1, n / g);
        int[] out = new int[g * g];
        for (int y = 0; y < g; y++) {
            for (int x = 0; x < g; x++) {
                int col = px[(y * step) * n + (x * step)];
                out[y * g + x] = (Color.red(col) * 77 + Color.green(col) * 151 + Color.blue(col) * 28) >> 8;
            }
        }
        return out;
    }

    private static int[] lumaFull(int[] px, int n) {
        int[] out = new int[n * n];
        for (int i = 0; i < n * n; i++) {
            int col = px[i];
            out[i] = (Color.red(col) * 77 + Color.green(col) * 151 + Color.blue(col) * 28) >> 8;
        }
        return out;
    }

    static void erode(float[] a, int n) {
        float[] out = new float[n * n];
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                float m = 1f;
                for (int dy = -1; dy <= 1; dy++) {
                    int yy = y + dy;
                    if (yy < 0 || yy >= n) continue;
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = x + dx;
                        if (xx < 0 || xx >= n) continue;
                        float v = a[yy * n + xx];
                        if (v < m) m = v;
                    }
                }
                out[y * n + x] = m;
            }
        }
        System.arraycopy(out, 0, a, 0, n * n);
    }

    static void feather(float[] a, int n) {
        float[] out = new float[n * n];
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                float s = 0f;
                int c = 0;
                for (int dy = -1; dy <= 1; dy++) {
                    int yy = y + dy;
                    if (yy < 0 || yy >= n) continue;
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = x + dx;
                        if (xx < 0 || xx >= n) continue;
                        s += a[yy * n + xx];
                        c++;
                    }
                }
                out[y * n + x] = s / c;
            }
        }
        System.arraycopy(out, 0, a, 0, n * n);
    }

    static float smooth(float a, float b, float x) {
        if (b <= a) return x >= b ? 1f : 0f;
        float t = (x - a) / (b - a);
        if (t < 0f) t = 0f;
        else if (t > 1f) t = 1f;
        return t * t * (3f - 2f * t);
    }

    private static float clamp01(float v) { return v < 0f ? 0f : v > 1f ? 1f : v; }

    private static int clamp8(float v) { return v < 0f ? 0 : v > 255f ? 255 : Math.round(v); }

    private static void write(int[] px, int n, File f) {
        android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(n, n,
            android.graphics.Bitmap.Config.ARGB_8888);
        b.setPixels(px, 0, n, 0, 0, n, n);
        try {
            FileOutputStream o = new FileOutputStream(f);
            b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, o);
            o.close();
        } catch (Exception ignored) { }
        b.recycle();
    }
}
