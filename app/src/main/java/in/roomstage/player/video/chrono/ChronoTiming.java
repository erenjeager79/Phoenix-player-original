// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.video.chrono;

/**
 * 0.13.0 step D (#14 Chronophotograph Pause): when the eight frames come from.
 *
 * <p>The point of a Marey plate is that the eight poses are <em>far enough apart to read</em>. Eight consecutive frames
 * of a 24 fps film are a third of a second, which shows a smeared blob rather than a run. Eight samples 150 ms apart
 * span a little over a second, which is the length of a stride — the pose changes enough to see the shape of the motion
 * and the ghosts sit behind each other instead of on top.</p>
 *
 * <p>Pure and time-injected: no Android, no clock, so the host suite pins it exactly.</p>
 */
public final class ChronoTiming {

    public static final int COUNT = 8;
    public static final long STEP_MS = 150L;

    private ChronoTiming() { }

    /** How much film the eight samples cover: {@code (COUNT-1) * STEP_MS}. */
    public static long spanMs() { return (COUNT - 1) * STEP_MS; }

    /**
     * Eight strictly increasing times ending at {@code tMs}. Near the start of a film the window slides forward rather
     * than going negative, so the study still has eight distinct frames — it just ends slightly after where the viewer
     * paused instead of being short of material.
     */
    public static void sampleTimes(long tMs, long[] out) {
        if (out == null || out.length < COUNT) throw new IllegalArgumentException("need " + COUNT + " slots");
        long start = tMs - spanMs();
        if (start < 0) start = 0;
        for (int i = 0; i < COUNT; i++) out[i] = start + i * STEP_MS;
    }

    /** One line for Details. */
    public static String describe() {
        return COUNT + " frames, " + STEP_MS + " ms apart, " + spanMs() + " ms of film";
    }
}
