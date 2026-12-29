// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.video.breath;

/**
 * 0.13.0 step B: the asymmetry that keeps a picture from thrashing.
 *
 * <p><b>Expand fast, shrink slow.</b> Anything that suggests there is picture outside the rectangle we are currently
 * showing is acted on at once — one sample is enough — because being late means cropping something the viewer is
 * watching. Shrinking is the cosmetic direction, so it waits for {@link #K} consecutive agreeing samples plus a
 * dwell. Every rule here exists to make the two failure modes asymmetric in the right direction.</p>
 *
 * <p>Two corrections to the upstream spec are here, both found by reading it rather than by running it:</p>
 * <ul>
 *   <li><b>No stale start time.</b> A {@code BLACK} sample does not advance "last informative time", so after a long
 *   fade the next expand would carry a {@code startMs} tens of seconds in the past and the ease would be born already
 *   finished — a hard cut where a glide was promised. {@code startMs} is clamped to at most {@link #MAX_BACKDATE_MS}
 *   behind now.</li>
 *   <li><b>AMBIGUOUS means "show everything".</b> It is treated as evidence for the full frame, never ignored, so the
 *   failure of the detector always lands on the side of showing too much rather than too little.</li>
 * </ul>
 */
public final class RectTracker {

    public static final int K = 4;
    public static final int TOL = 1;
    public static final long SHRINK_DWELL_MS = 1500L;
    public static final long EVID_AGE_MS = 600L;
    public static final long MAX_BACKDATE_MS = 400L;
    private static final long NEVER = Long.MIN_VALUE / 4;

    /** What {@link #onSample} decided. */
    public static final class Event {
        public boolean changed, expand;
        public long startMs;
        public final int[] committed = new int[4];
        public String toString() {
            return (changed ? (expand ? "EXPAND" : "SHRINK") : "hold") + " to [" + committed[0] + "," + committed[1]
                    + "," + committed[2] + "," + committed[3] + "] from " + startMs + " ms";
        }
    }

    private final int[] committed = {0, 0, ActiveRectDetector.N, ActiveRectDetector.N};
    private final int[][] ring = new int[K][4];
    private final long[] ringT = new long[K];
    private int ringN;
    private long lastInfoMs = NEVER, lastChangeMs = NEVER;
    private final int[][] ev = new int[2][4];
    private final long[] evT = {NEVER, NEVER};
    private final int[] scratch = new int[4];
    private final Event out = new Event();

    public int[] committed() { return committed.clone(); }

    public long lastChangeMs() { return lastChangeMs; }

    public void reset() {
        System.arraycopy(FULL, 0, committed, 0, 4);
        ringN = 0;
        lastInfoMs = NEVER;
        lastChangeMs = NEVER;
        evT[0] = NEVER;
        evT[1] = NEVER;
    }

    private static final int[] FULL = {0, 0, ActiveRectDetector.N, ActiveRectDetector.N};

    /**
     * @param code one of {@link ActiveRectDetector#OK}, {@code BLACK}, {@code AMBIGUOUS}
     * @param rect the detector's rectangle (ignored unless the code is OK)
     */
    public Event onSample(long tMs, int code, int[] rect) {
        out.changed = false;
        out.expand = false;
        out.startMs = tMs;
        if (code == ActiveRectDetector.BLACK) {
            System.arraycopy(committed, 0, out.committed, 0, 4);
            return out;                                  // a fade tells us nothing: hold, and do not age the evidence
        }
        int[] r = rect;
        if (code != ActiveRectDetector.OK || rect == null) r = FULL;   // AMBIGUOUS: show everything

        boolean grows = r[0] < committed[0] - TOL || r[1] < committed[1] - TOL
                || r[2] > committed[2] + TOL || r[3] > committed[3] + TOL;
        if (grows) {
            union(committed, r, committed);
            ringN = 0;
            out.changed = true;
            out.expand = true;
            out.startMs = lastInfoMs == NEVER ? tMs : Math.max(lastInfoMs, tMs - MAX_BACKDATE_MS);
            lastChangeMs = tMs;
        } else {
            push(tMs, r);
            if (ringN == K && tMs - lastChangeMs >= SHRINK_DWELL_MS) {
                unionRing(scratch);
                boolean smaller = scratch[0] - committed[0] > TOL || scratch[1] - committed[1] > TOL
                        || committed[2] - scratch[2] > TOL || committed[3] - scratch[3] > TOL;
                if (smaller) {
                    System.arraycopy(scratch, 0, committed, 0, 4);
                    out.changed = true;
                    out.expand = false;
                    out.startMs = ringT[0];
                    lastChangeMs = tMs;
                    ringN = 0;
                }
            }
        }
        lastInfoMs = tMs;
        pushEvidence(tMs, r);
        System.arraycopy(committed, 0, out.committed, 0, 4);
        return out;
    }

    /** Union of up to two fresh evidence rectangles, or null when nothing is fresh enough to be worth trusting. */
    public int[] evidenceUnion(long tNow) {
        int[] u = null;
        for (int i = 0; i < 2; i++) {
            if (evT[i] == NEVER || tNow - evT[i] > EVID_AGE_MS) continue;
            if (u == null) { u = new int[4]; System.arraycopy(ev[i], 0, u, 0, 4); }
            else union(u, ev[i], u);
        }
        return u;
    }

    /** Seek, item change, rotation, viewport change: forget everything, show the full frame until told otherwise. */
    public boolean onDiscontinuity() {
        boolean wasNotFull = !(committed[0] == 0 && committed[1] == 0
                && committed[2] == ActiveRectDetector.N && committed[3] == ActiveRectDetector.N);
        reset();
        return wasNotFull;
    }

    private void push(long t, int[] r) {
        if (ringN == K) {
            for (int i = 1; i < K; i++) { System.arraycopy(ring[i], 0, ring[i - 1], 0, 4); ringT[i - 1] = ringT[i]; }
            ringN = K - 1;
        }
        System.arraycopy(r, 0, ring[ringN], 0, 4);
        ringT[ringN] = t;
        ringN++;
    }

    private void unionRing(int[] dst) {
        System.arraycopy(ring[0], 0, dst, 0, 4);
        for (int i = 1; i < ringN; i++) union(dst, ring[i], dst);
    }

    private void pushEvidence(long t, int[] r) {
        evT[0] = evT[1];
        System.arraycopy(ev[1], 0, ev[0], 0, 4);
        evT[1] = t;
        System.arraycopy(r, 0, ev[1], 0, 4);
    }

    static void union(int[] a, int[] b, int[] dst) {
        dst[0] = Math.min(a[0], b[0]);
        dst[1] = Math.min(a[1], b[1]);
        dst[2] = Math.max(a[2], b[2]);
        dst[3] = Math.max(a[3], b[3]);
    }
}
