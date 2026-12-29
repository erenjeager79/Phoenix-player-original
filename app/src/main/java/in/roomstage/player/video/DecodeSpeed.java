// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.video;

import java.util.Locale;

/**
 * 0.13.1 — can this decoder keep up with this film, in one number and one sentence.
 *
 * <p>The number is <em>real-time factor</em>: how many seconds of film the decoder produces per second of wall clock.
 * One means it just keeps up, two means it is twice as fast as it needs to be. It is the honest way to state a decoding
 * problem, because it compares the decoder against the film rather than against a number of frames that might have been
 * counted at a different stage.</p>
 */
public final class DecodeSpeed {
    private DecodeSpeed() { }

    /** Seconds of film per second of wall clock; 0 when there is nothing to divide. */
    public static float realTime(float msPerFrame, float fps) {
        if (!(msPerFrame > 0) || !(fps > 0)) return 0f;
        return 1000f / (msPerFrame * fps);
    }

    /**
     * 0.13.7 (GOAL I, DG-2): the recent rate of a cumulative counter — the slope between the first and last
     * sample of the current epoch. A counter reset (the player was rebuilt, the counters restart) ends the
     * epoch: samples before the last decrease are never spliced with samples after it. -1 when the window is
     * under a second; quoting a rate from less would be inventing precision.
     */
    public static float recentRate(long[] timesMs, long[] counts) {
        if (timesMs == null || counts == null || timesMs.length != counts.length || timesMs.length < 2) return -1f;
        int start = timesMs.length - 1;
        while (start > 0 && counts[start] >= counts[start - 1]) start--;
        if (start == timesMs.length - 1) return -1f;
        long span = timesMs[timesMs.length - 1] - timesMs[start];
        if (span < 1000) return -1f;
        return (counts[counts.length - 1] - counts[start]) * 1000f / span;
    }

    /**
     * 0.13.7 (GOAL I, DG-7): the verdict including the cost of drawing each picture on the screen. The decode-only
     * verdict said "keeps up" over a 29.7 ms drawing copy that was dropping a third of the frames (Jolt dump);
     * when counting drawing changes the answer, the sentence says so and names both costs.
     */
    public static String verdict(float msPerFrame, float fps, float drawingMs) {
        if (drawingMs <= 5f) return verdict(msPerFrame, fps);
        float rtfTotal = realTime(msPerFrame + drawingMs, fps);
        if (rtfTotal >= 0.95f) return verdict(msPerFrame, fps);
        return String.format(Locale.US, "cannot keep up once drawing is counted — decoding %.1f ms a frame plus %.1f ms"
            + " drawing each picture on the screen, against the %.0f ms this film allows (%.2f\\u00d7): it plays at about"
            + " %.0f frames a second. The drawing is the screen copy this decoder makes; decoding itself may be fast",
            msPerFrame, drawingMs, 1000f / fps, rtfTotal, fps * rtfTotal);
    }

    /** The plain sentence for Details. Never claims a measurement it does not have. */
    public static String verdict(float msPerFrame, float fps) {
        float rtf = realTime(msPerFrame, fps);
        if (rtf <= 0) return "not measured yet — play the film for a few seconds";
        if (rtf >= 1.2f)
            return String.format(Locale.US, "keeps up — %.1f ms a frame against the %.0f ms this film allows (%.1f\u00d7)",
                msPerFrame, 1000f / fps, rtf);
        if (rtf >= 0.95f)
            return String.format(Locale.US, "on the edge — %.1f ms a frame against the %.0f ms allowed (%.2f\u00d7): expect the"
                + " odd dropped frame", msPerFrame, 1000f / fps, rtf);
        return String.format(Locale.US, "cannot keep up — this decoder takes %.0f ms a frame and a %.0f fps film allows %.0f ms"
            + " (%.2f\u00d7): it plays at about %.0f frames a second, as a slideshow with steady sound. This is the phone's limit,"
            + " not a setting: a 1080p copy of the same film will play smoothly.",
            msPerFrame, fps, 1000f / fps, rtf, fps * rtf);
    }
}
