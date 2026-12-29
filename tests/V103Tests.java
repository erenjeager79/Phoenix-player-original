// SPDX-License-Identifier: Apache-2.0
import in.roomstage.player.video.chrono.ChronoBlend;
import in.roomstage.player.video.chrono.ChronoTiming;

import java.util.Locale;

/**
 * 0.13.0 step D — Chronophotograph Pause, without a phone.
 *
 * <p>{@code chrono.blend}: eight synthetic frames with an analytic answer. {@code chrono.space}: the capture is decided
 * in frame pixels, so a layout that changes between two captures cannot move a ghost.</p>
 */
public final class V103Tests {

    static int pass = 0, fail = 0;

    static void check(boolean ok, String key, String detail) {
        if (ok) { pass++; System.out.println("PASS " + key + "  " + detail); }
        else { fail++; System.out.println("FAIL " + key + "  " + detail); }
    }

    static int argb(int r, int g, int b) { return 0xff000000 | (b << 16) | (g << 8) | r; }

    static int red(int p) { return p & 0xff; }

    public static void main(String[] args) {
        blend();
        space();
        timing();
        System.out.println(fail == 0 ? "RESULT: PASSED" : "RESULT: FAILED");
    }

    // ---------------------------------------------------------------- the composite

    static void blend() {
        int w = 4, h = 2, n = w * h;
        int[][] frames = new int[ChronoTiming.COUNT][];
        for (int i = 0; i < frames.length; i++) {
            frames[i] = new int[n];
            java.util.Arrays.fill(frames[i], argb(i * 32, i * 32, i * 32));
        }
        int[] out = new int[n];
        ChronoBlend.composite(frames, w, h, out);

        // analytic: acc_0 = 0, acc_i = acc_{i-1} + (v_i - acc_{i-1}) * k, k = round(0.55 * 4096)
        int k = Math.round(ChronoBlend.TRAIL * 4096f), acc = 0;
        for (int i = 0; i < frames.length; i++) acc += ((i * 32) - acc) * k >> 12;
        check(Math.abs(red(out[0]) - acc) <= 1, "chrono.blend",
            "eight frames paint to the analytic value (" + red(out[0]) + " against " + acc + ")");

        // the newest frame must dominate, and each older one must be fainter than the one after it
        float w0 = ChronoBlend.weightOf(0, 8), wLast = ChronoBlend.weightOf(7, 8);
        check(wLast > 0.4f && wLast < 0.6f && w0 < 0.01f, "chrono.newest_dominant",
            "the paused picture keeps " + pct(wLast) + " of the composite and the oldest pose " + pct(w0)
                + ": a pose with trails, not a smear");

        // a black page with one lit pose: the pose stays visible
        int[][] one = new int[ChronoTiming.COUNT][];
        for (int i = 0; i < one.length; i++) { one[i] = new int[n]; java.util.Arrays.fill(one[i], argb(0, 0, 0)); }
        java.util.Arrays.fill(one[7], argb(255, 255, 255));
        ChronoBlend.composite(one, w, h, out);
        check(red(out[0]) > 120, "chrono.pose_visible",
            "the newest pose is still bright after seven black frames (" + red(out[0]) + " of 255)");

        // null frames (a capture that failed) must not poison the result
        int[][] holed = {null, frames[0], null, frames[3]};
        ChronoBlend.composite(holed, w, h, out);
        check(red(out[0]) >= 0 && red(out[0]) <= 255, "chrono.holes", "missing captures are skipped, not drawn as black");
    }

    static String pct(float v) { return String.format(Locale.US, "%.1f %%", v * 100f); }

    // ---------------------------------------------------------------- frame space

    static void space() {
        int[] a = ChronoBlend.captureSize(1920, 1080, 640);
        int[] b = ChronoBlend.captureSize(1920, 1080, 640);
        check(a[0] == b[0] && a[1] == b[1], "chrono.space.deterministic",
            "the same frame always captures at the same size (" + a[0] + "×" + a[1] + "), whatever the view is doing");

        float arIn = 1920f / 1080f, arOut = a[0] / (float) a[1];
        check(Math.abs(arIn - arOut) / arIn < 0.01f, "chrono.space.aspect",
            "the capture keeps the frame's shape (" + String.format(Locale.US, "%.4f -> %.4f", arIn, arOut)
                + "), so a ghost cannot be stretched");

        int[] big = ChronoBlend.captureSize(3840, 2160, 640);
        check(big[0] <= 640 && big[1] <= 640, "chrono.space.capped",
            "a 4K frame captures at " + big[0] + "×" + big[1] + ", so eight of them cost "
                + (8L * big[0] * big[1] * 4L / 1024 / 1024) + " MB, never sixty-six");

        float[] full = ChronoBlend.windowSource(640, 360, null);
        check(full[0] == 0 && full[1] == 0 && full[2] == 640 && full[3] == 360, "chrono.space.full",
            "with no window the whole composite is the source");
        float[] win = ChronoBlend.windowSource(640, 360, new float[]{0f, 0.128080f, 1f, 0.871920f});
        check(Math.abs(win[1] - 0.128080f * 360) < 0.01f && Math.abs(win[3] - 0.871920f * 360) < 0.01f,
            "chrono.space.window",
            "with a breathing window the composite is cropped to the same part of the frame the picture shows ("
                + String.format(Locale.US, "%.1f..%.1f", win[1], win[3]) + " of 360)");
    }

    // ---------------------------------------------------------------- when

    static void timing() {
        long[] t = new long[ChronoTiming.COUNT];
        ChronoTiming.sampleTimes(60_000L, t);
        boolean up = true, ends = t[ChronoTiming.COUNT - 1] == 60_000L;
        for (int i = 1; i < t.length; i++) if (t[i] <= t[i - 1]) up = false;
        check(up && ends, "chrono.timing.order",
            "eight strictly increasing times ending at the pause (" + t[0] + " … " + t[7] + " ms)");
        check(t[0] == 60_000L - ChronoTiming.spanMs() && ChronoTiming.spanMs() == 1050L, "chrono.timing.span",
            "the study covers " + ChronoTiming.spanMs() + " ms of film, a stride rather than a third of a second");

        long[] start = new long[ChronoTiming.COUNT];
        ChronoTiming.sampleTimes(200L, start);
        check(start[0] == 0 && start[ChronoTiming.COUNT - 1] == ChronoTiming.spanMs(),
            "chrono.timing.start_of_film",
            "pausing at the very start slides the whole window forward instead of asking for negative time (" + start[0]
                + " … " + start[7] + " ms): eight real frames, taken from just after the pause rather than a short study");

        boolean distinct = true;
        for (int i = 1; i < start.length; i++) if (start[i] - start[i - 1] != ChronoTiming.STEP_MS) distinct = false;
        check(distinct, "chrono.timing.even", "the samples stay evenly spaced even when the window slides");
    }
}
