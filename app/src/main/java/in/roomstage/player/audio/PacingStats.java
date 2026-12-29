// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.audio;

/**
 * A4-6 Pacing truth: p99 buffer-delivery jitter, computed on the audio thread without allocating.
 *
 * A 16-bucket histogram with fixed edges: every block does one subtract, one compare chain and one increment.
 * The 99th percentile is the upper edge of the bucket where the cumulative count crosses 99 %, which is enough
 * to say "stable" or "jittery" and to print a number the user can act on.
 */
public final class PacingStats {

    /** Bucket upper edges in milliseconds; the last bucket is "60 ms or worse". */
    public static final float[] EDGES = {0.5f, 1f, 1.5f, 2f, 3f, 4f, 6f, 8f, 10f, 12f, 16f, 20f, 25f, 30f, 40f, 60f};
    /** p99 at or below this is called stable. */
    public static final float STABLE_P99_MS = 16f;

    private final long[] hist = new long[EDGES.length + 1];
    private long blocks;
    private long worstNanos;
    private int sampleRate = 48000;

    public void setSampleRate(int sr) {
        if (sr > 0) sampleRate = sr;
    }

    public void reset() {
        java.util.Arrays.fill(hist, 0L);
        blocks = 0;
        worstNanos = 0L;
    }

    /**
     * One block arrived.
     *
     * @param frames  frames in the block
     * @param nanos   wall time since the previous block started
     */
    /** 0.13.7 (GOAL I, DG-3): a gap over this is a discontinuity (pause, seek, track change), not a block —
     *  counting it made the 0.13.6 dumps report a 28 s owner pause as the worst "block". */
    public static final long GAP_MS = 250L;

    public void onBlock(int frames, long nanos) {
        if (frames <= 0) return;
        if (nanos > GAP_MS * 1_000_000L) return;
        long expected = Math.round(frames * 1e9 / (double) sampleRate);
        long jitter = nanos - expected;
        if (jitter < 0) jitter = -jitter;
        if (nanos > worstNanos) worstNanos = nanos;
        float ms = jitter / 1e6f;
        int b = EDGES.length;
        for (int i = 0; i < EDGES.length; i++) {
            if (ms <= EDGES[i]) {
                b = i;
                break;
            }
        }
        hist[b]++;
        blocks++;
    }

    public long blocks() {
        return blocks;
    }

    /** p99 jitter in ms, 0 when there is not enough evidence yet. */
    public float p99Ms() {
        if (blocks < 32) return 0f;
        long need = Math.max(1L, Math.round(blocks * 0.99));
        long acc = 0;
        for (int i = 0; i < hist.length; i++) {
            acc += hist[i];
            if (acc >= need) return EDGES[Math.min(i, EDGES.length - 1)];
        }
        return EDGES[EDGES.length - 1];
    }

    public boolean stable() {
        return p99Ms() <= STABLE_P99_MS;
    }

    public String line() {
        if (blocks < 32) return "Pacing: measuring";
        return "Pacing: " + (stable() ? "stable" : "jittery") + " (p99 " + p99Ms() + " ms, worst block "
                + Math.round(worstNanos / 1e6f) + " ms)";
    }
}
