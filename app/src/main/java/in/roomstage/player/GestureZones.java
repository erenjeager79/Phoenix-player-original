// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

/**
 * A6-3 "Two-Zone Gesture Grammar" -- a grammar, not a pile of gestures nobody discovers.
 *
 * <p>Left third: stepped brightness and volume at one percent, one haptic per step. Right two-thirds: seek that snaps
 * to scene boundaries so a scrub lands on a shot instead of inside one. No chrome at all while the film is playing --
 * a player that shows its buttons during the film is telling you it does not trust the film.</p>
 */
public final class GestureZones {

    public enum Zone { STEP, SEEK }

    /** The left third. 1/3 of the width, not "a third of the way to the middle". */
    public static Zone zoneOf(float x, int width) {
        if (width <= 0) throw new IllegalArgumentException("width <= 0");
        return x < width / 3f ? Zone.STEP : Zone.SEEK;
    }

    /** Steps for a horizontal drag in the left zone: one percent per percent of width dragged. */
    public static int stepPercent(float dx, int width) {
        if (width <= 0) throw new IllegalArgumentException("width <= 0");
        int pct = Math.round(dx * 100f / width);
        if (pct == 0 && Math.abs(dx) >= width * 0.005f) pct = dx < 0 ? -1 : 1;
        return pct;
    }

    /**
     * 0.13.1: how far a drag moves the picture. A full screen width is ninety seconds, always, whatever the film's
     * length.
     *
     * <p><b>What this replaced, and why.</b> Until 0.13.1 a drag was scaled to the <em>whole film</em>: two-thirds of the
     * screen was the entire duration. On a two and a half hour film that made a ten per cent drag jump
     * <b>twenty-three minutes</b>, and a full swipe jump past the end — while the number printed on screen said ninety
     * seconds, because the overlay and the seek were computed by two different formulas that had drifted apart. A
     * gesture that jumps by minutes when its own label says seconds is not a fine scrub; it is two bugs wearing one
     * coat. Now there is one formula, {@link #seekDelta}, and the label is its output, so they cannot drift again.</p>
     */
    public static final float SEEK_MS_PER_WIDTH = 90000f;

    /** The nudge that is not a seek: below two per cent of the width the finger is resting, not scrubbing. */
    public static final float SEEK_DEAD_ZONE = 0.02f;

    /** Milliseconds the picture moves for a horizontal drag of {@code dx} pixels across a {@code width}-pixel screen. */
    public static long seekDelta(float dx, int width) {
        if (width <= 0) throw new IllegalArgumentException("width <= 0");
        if (Math.abs(dx) < width * SEEK_DEAD_ZONE) return 0;
        return Math.round(dx * SEEK_MS_PER_WIDTH / width);
    }

    /**
     * Seek target for a horizontal drag in the right zone: {@link #seekDelta} from where the drag started, kept inside
     * the film, then snapped to the nearest scene boundary when one is within the window.
     */
    public static float seekTarget(float startMs, float dx, int width, float durationMs, float[] cutsMs, float snapWindowMs) {
        if (width <= 0) throw new IllegalArgumentException("width <= 0");
        float target = Math.max(0f, Math.min(durationMs, startMs + seekDelta(dx, width)));
        if (cutsMs == null) return target;
        float best = target;
        float bestD = Float.MAX_VALUE;
        for (float cut : cutsMs) {
            float d = Math.abs(cut - target);
            if (d < bestD) { bestD = d; best = cut; }
        }
        return bestD <= snapWindowMs ? best : target;
    }

    /** Zero chrome while playing; the controls come back when the film stops. */
    public static boolean chromeVisible(boolean playing) {
        return !playing;
    }

    /** One percent per unit, as the label the stepped zone shows. */
    public static String stepLabel(int channel, int basePercent, int deltaPercent) {
        int v = Math.max(0, Math.min(100, basePercent + deltaPercent));
        return (channel == 0 ? "Brightness " : "Volume ") + v + "%";
    }
}
