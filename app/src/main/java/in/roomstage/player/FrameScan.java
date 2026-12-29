// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;

import java.util.Locale;

import in.roomstage.player.SceneIndex;

/**
 * The decoder side of A8-3: real frames, sampled across the film, turned into luma histograms the scene matcher
 * can read.
 *
 * <p>These are platform decodes ({@link MediaMetadataRetriever}), on a worker thread, bounded in count, so nothing here
 * allocates a dependency or touches the render loop.</p>
 */
public final class FrameScan {

    /** Sampling a long film at 5 s costs one decode every 5 s of film: 240 samples is 20 minutes of film. */
    public static final int MAX_SAMPLES = 240;

    public static final long DEFAULT_STEP_MS = 5000;

    /** Downscale for statistics: 32x18 is 576 pixels, enough for a luma histogram and cheap to compute. */
    public static final int STAT_W = 32, STAT_H = 18;

    private FrameScan() {
    }


    /**
     * A8-3: luma histograms sampled across the film, cut points from {@link SceneIndex}. The array is the sample grid,
     * so index i of the histograms is index i of the timeline.
     */
    public static float[][] sampleHistograms(String path, long durationMs, long stepMs) {
        if (durationMs <= 0) return new float[0][];
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        int n = (int) Math.min(MAX_SAMPLES, Math.max(2, durationMs / Math.max(1, stepMs)));
        float[][] out = new float[n][];
        try {
            r.setDataSource(path);
            for (int i = 0; i < n; i++) {
                long at = (long) (durationMs * (double) i / n);
                Bitmap b = r.getFrameAtTime(at * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                if (b == null) continue;
                float[] luma = lumaOf(b);
                b.recycle();
                out[i] = SceneIndex.histogram(luma);
            }
        } catch (Throwable t) {
            return new float[0][];
        } finally {
            try {
                r.release();
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    /** Cut points on the sample grid, or an empty array. */
    public static int[] scenes(String path, long durationMs, long stepMs) {
        float[][] h = sampleHistograms(path, durationMs, stepMs);
        if (h.length == 0) return new int[0];
        // a missing sample must not look like a shot change: carry the previous histogram forward
        float[][] filled = new float[h.length][];
        float[] last = null;
        for (int i = 0; i < h.length; i++) {
            if (h[i] != null) last = h[i];
            filled[i] = last != null ? last : new float[SceneIndex.BINS];
        }
        return SceneIndex.cuts(java.util.Arrays.asList(filled));
    }

    /** A4-1: the frame-repeat pattern, read at the film's own rate and handed to the tested detector. */
    public static float[] lumaOf(Bitmap b) {
        Bitmap s = Bitmap.createScaledBitmap(b, STAT_W, STAT_H, true);
        float[] out = new float[STAT_W * STAT_H];
        int[] px = new int[STAT_W * STAT_H];
        s.getPixels(px, 0, STAT_W, 0, 0, STAT_W, STAT_H);
        for (int i = 0; i < px.length; i++) {
            int p = px[i];
            out[i] = (0.2126f * ((p >> 16) & 0xFF) + 0.7152f * ((p >> 8) & 0xFF) + 0.0722f * (p & 0xFF)) / 255f;
        }
        if (s != b) s.recycle();
        return out;
    }

    /** The scrub time for a cache slot, so the preview and the cache agree on where a thumbnail lives. */
    public static String line(int[] cuts, long stepMs, int samples) {
        return String.format(Locale.US, "%d cuts found across %d samples every %d s", cuts.length, samples, stepMs / 1000);
    }
}
