// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.video.breath;

/**
 * 0.13.0 step B: the circuit breaker for a film that keeps changing its mind.
 *
 * <p>The upstream input for this was captions burned into the letterbox. Those are now handled at the source — a caption
 * is a separate band of rows, not part of the picture, so the detector ignores it (see
 * {@link ActiveRectDetector#GAP_ROWS}) and the picture never moves for it. This guard remains as the backstop for
 * anything that does oscillate: an overlay that touches the picture edge, a broken film, a detector fighting itself.
 * Four significant changes inside six seconds locks to the full frame for 30 s.</p>
 *
 * <p><b>Correction (mine):</b> a 30 s timeout turns that into a visible cycle — crop, flap, 30 s of full frame, crop
 * again, flap again — for the whole film. Here the <b>second</b> lock is permanent for the session: once a file has
 * proved twice that it flaps, it keeps the full frame and stops costing the viewer anything. The Details line says
 * {@code locked=sticky} so the state is visible rather than mysterious.</p>
 */
public final class FlapGuard {

    // 4 changes inside 6 s. The upstream numbers were 3 inside 20 s, which a legitimate variable-aspect film (a scene
    // that really does change shape) can reach, and the punishment is losing the feature for 30 s -- or for good, on
    // the second offence. No director holds a shape for less than about two seconds, so four changes inside six
    // seconds cannot be photography, only an oscillation.
    public static final int CHANGES = 4;
    public static final long WINDOW_MS = 6_000L;
    public static final long LOCK_MS = 30_000L;
    public static final int SIGNIFICANT = 2;

    private final long[] times = new long[CHANGES + 1];
    private int n;
    private final int[] last = new int[4];
    private boolean have;
    private long lockedUntil = Long.MIN_VALUE / 4;
    private boolean stuck;
    private int lockCount;
    private final int[] out = new int[4];

    public boolean stuck() { return stuck; }

    public boolean locked(long tMs) { return stuck || tMs < lockedUntil; }

    public int lockCount() { return lockCount; }

    public void reset() {
        n = 0;
        have = false;
        lockedUntil = Long.MIN_VALUE / 4;
        stuck = false;
        lockCount = 0;
    }

    /** @return the rectangle to act on: the target, or the full frame while locked. */
    public int[] filter(long tMs, int[] target) {
        if (lockedUntil > Long.MIN_VALUE / 4 && tMs >= lockedUntil) {
            lockedUntil = Long.MIN_VALUE / 4;    // the timeout expired: start counting again from nothing
            n = 0;
        }
        if (!have) {
            System.arraycopy(target, 0, last, 0, 4);
            have = true;
            System.arraycopy(target, 0, out, 0, 4);
            return out;
        }
        boolean significant = Math.abs(target[0] - last[0]) > SIGNIFICANT || Math.abs(target[1] - last[1]) > SIGNIFICANT
                || Math.abs(target[2] - last[2]) > SIGNIFICANT || Math.abs(target[3] - last[3]) > SIGNIFICANT;
        if (significant) {
            System.arraycopy(target, 0, last, 0, 4);
            if (!locked(tMs)) {
                if (n == times.length) { for (int i = 1; i < n; i++) times[i - 1] = times[i]; n--; }
                times[n++] = tMs;
                if (n >= CHANGES && tMs - times[0] <= WINDOW_MS) {
                    lockCount++;
                    n = 0;
                    if (lockCount >= 2) stuck = true;          // proved twice: stop trying for this file
                    else lockedUntil = tMs + LOCK_MS;
                }
            }
        }
        if (locked(tMs)) {
            out[0] = 0; out[1] = 0; out[2] = ActiveRectDetector.N; out[3] = ActiveRectDetector.N;
            return out;
        }
        System.arraycopy(target, 0, out, 0, 4);
        return out;
    }
}
