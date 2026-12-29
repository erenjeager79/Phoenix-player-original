// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * A8-3 "Scene Index" -- shot cuts from frame histograms, so every film gets the chapter experience it may not have.
 *
 * <p>A cut is a large, isolated change in the frame's colour distribution. Both words matter: large relative to the
 * shot's own noise, and isolated, because a fast pan changes the histogram every frame and a threshold that ignored that
 * would mark the whole film as cuts. The threshold is adaptive per clip (mean + k standard deviations) with a minimum
 * gap, which is what keeps recall high on hard cuts without spraying false positives through motion.</p>
 */
public final class SceneIndex {

    public static final int BINS = 8;
    public static final float K = 3f;
    public static final float MIN_DIST = 0.08f;
    public static final int MIN_GAP_FRAMES = 6;

    /** 8-bin luma histogram of one frame, normalised to sum 1. */
    public static float[] histogram(float[] luma) {
        float[] h = new float[BINS];
        for (float v : luma) {
            int b = (int) (Math.max(0f, Math.min(0.999f, v)) * BINS);
            h[b] += 1f;
        }
        for (int i = 0; i < BINS; i++) h[i] /= luma.length;
        return h;
    }

    /** Frame indices (1-based, the frame that starts the new shot) where a cut is called. */
    public static int[] cuts(List<float[]> histograms) {
        int n = histograms.size();
        if (n < 2) return new int[0];
        float[] d = new float[n];
        float sum = 0f;
        for (int i = 1; i < n; i++) {
            d[i] = distance(histograms.get(i - 1), histograms.get(i));
            sum += d[i];
        }
        float mean = sum / (n - 1);
        float var = 0f;
        for (int i = 1; i < n; i++) var += (d[i] - mean) * (d[i] - mean);
        float std = (float) Math.sqrt(var / Math.max(1, n - 1));
        float thr = Math.max(MIN_DIST, mean + K * std);
        List<Integer> out = new ArrayList<>();
        int last = -MIN_GAP_FRAMES;
        for (int i = 1; i < n; i++) {
            if (d[i] > thr && i - last >= MIN_GAP_FRAMES) {
                out.add(i);
                last = i;
            }
        }
        int[] r = new int[out.size()];
        for (int i = 0; i < r.length; i++) r[i] = out.get(i);
        return r;
    }

    static float distance(float[] a, float[] b) {
        float s = 0f;
        for (int i = 0; i < BINS; i++) s += Math.abs(a[i] - b[i]);
        return s / 2f; // 0 = identical, 1 = no overlap
    }

    public static String line(int[] cuts, int frames) {
        return String.format(Locale.US, "%d cuts over %d frames (%.1f s per shot at 24 fps)", cuts.length, frames,
            cuts.length == 0 ? frames / 24.0 : frames / 24.0 / (cuts.length + 1));
    }

    private SceneIndex() {
    }
}
