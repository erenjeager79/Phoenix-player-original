// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 0.4.50 (register C1): one id per player session, so the frame counters can never be quietly wrong.
 *
 * <p>The audit found the video-path state (<code>VideoPath.c</code>, <code>VideoProbe.current</code>,
 * <code>DvConvert.stats</code>) stored per process while the app can hold two players at once — the activity's and the
 * background {@code PlaybackService}'s. Both write the same counters, so an overlay could show one player's frames next
 * to the other player's format, and a reset from the wrong side wiped both.</p>
 *
 * <p>This class gives every player start a fresh id. A reset only clears the counters when the caller still owns the
 * current session ({@link VideoPath#reset(long)}), and every screen that prints the counters can ask who they belong to
 * ({@link #owns(long)}) and say so instead of presenting another session's numbers as this video's. It is the audit's
 * cheaper answer (A2) rather than the full move of the state into a session object (P1) — that refactor is still open,
 * and this makes its absence visible rather than silent.</p>
 */
public final class Session {

    private static final AtomicLong SEQ = new AtomicLong();
    private static volatile long current;

    private Session() { }

    /** Starts a session: a new id, and every per-video counter cleared. Returns the id to keep. */
    public static long begin() {
        current = SEQ.incrementAndGet();
        VideoProbe.reset(current);
        return current;
    }

    /** The id of the session that currently owns the counters (0 before the first begin()). */
    public static long current() { return current; }

    /** Does this id still own the counters? A false answer means another player has taken them over since. */
    public static boolean owns(long id) { return id != 0 && id == current; }
}
