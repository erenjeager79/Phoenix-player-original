// SPDX-License-Identifier: Apache-2.0
import in.roomstage.player.Prefs;
import in.roomstage.player.VideoGeometry;
import in.roomstage.player.video.breath.BreathRect;
import in.roomstage.player.video.breath.FramePump;

import java.util.ArrayDeque;
import java.util.Locale;

/**
 * 0.13.0 step A — the foundation for Aspect Breathing, Sound Compass and Chronophotograph Pause.
 *
 * <p>Nothing visible ships in this step. Two things are proved instead, because both would be silent failures later:</p>
 * <ul>
 *   <li><b>One frame clock.</b> Three features wanting animation must not become three invalidate loops. The pump keeps
 *   exactly one callback in flight, stops when the last client leaves, and survives a client that throws every frame.</li>
 *   <li><b>The unchanged picture is byte-identical.</b> This player fits the video by resizing its {@code SurfaceView}
 *   (the GL renderer draws one full-window quad), so a per-scene fit can only be expressed as a rectangle. The gate is
 *   that a full-frame window reproduces {@code VideoGeometry.rect(...)} exactly — same ints, not "close enough".</li>
 * </ul>
 */
public final class V100Tests {

    static int pass = 0, fail = 0;

    static void check(boolean ok, String key, String detail) {
        if (ok) { pass++; System.out.println("PASS " + key + "  " + detail); }
        else { fail++; System.out.println("FAIL " + key + "  " + detail); }
    }

    static String f(double v) { return String.format(Locale.US, "%.4f", v); }

    public static void main(String[] args) {
        pump();
        pumpIsolation();
        identity();
        windowMath();
        fit();
        eligible();
        System.out.println(resolved() ? "RESULT: PASSED" : "RESULT: FAILED");
    }

    static boolean resolved() { return fail == 0; }

    // ---------------------------------------------------------------- the frame clock

    /** A fake Choreographer: frame callbacks sit in a queue until the test runs them. */
    static final class FakeHost implements FramePump.Host {
        final ArrayDeque<Runnable> queue = new ArrayDeque<>();
        int posts, cancels;

        @Override public void postFrame(Runnable r) { posts++; queue.add(r); }

        @Override public void cancelFrame() { cancels++; queue.clear(); }

        int pending() { return queue.size(); }

        void frame() { Runnable r = queue.poll(); if (r != null) r.run(); }
    }

    static int ticksA, ticksB;

    static void pump() {
        FakeHost host = new FakeHost();
        FramePump p = new FramePump(host, 4);
        ticksA = 0;
        check(p.add("a", () -> ticksA++), "pump.add", "the first client starts the clock");
        check(p.isRunning() && host.pending() == 1, "pump.single",
            "one client, one callback in flight (posts " + host.posts + ", pending " + host.pending() + ")");
        int maxInFlight = 0;
        for (int i = 0; i < 200; i++) {
            maxInFlight = Math.max(maxInFlight, host.pending());
            host.frame();
            maxInFlight = Math.max(maxInFlight, host.pending());
        }
        check(maxInFlight == 1 && ticksA == 200, "pump.one_in_flight",
            "200 frames, never more than " + maxInFlight + " callback in flight, client ran " + ticksA + " times");
        check(!p.add("a", () -> { }), "pump.duplicate", "the same id cannot be added twice (the second add is refused)");
        check(p.remove("a") && !p.isRunning() && host.cancels == 1 && host.pending() == 0, "pump.stop",
            "the last client leaving cancels the clock (cancels " + host.cancels + ", pending " + host.pending() + ")");
        long postsBefore = host.posts;
        host.frame();
        check(host.posts == postsBefore && ticksA == 200, "pump.stopped_silent",
            "a stopped pump posts nothing more (posts " + host.posts + ")");
    }

    static void pumpIsolation() {
        FakeHost host = new FakeHost();
        FramePump p = new FramePump(host, 4);
        ticksB = 0;
        p.add("bad", () -> { throw new IllegalStateException("boom"); });
        p.add("good", () -> ticksB++);
        for (int i = 0; i < 20; i++) host.frame();
        check(ticksB == 20, "pump.isolation",
            "a client that throws every frame does not stop the clock: the other client still ran " + ticksB + " of 20");
        check(p.lastError() != null && p.lastError().startsWith("bad:"), "pump.error_visible",
            "the failure is recorded, not swallowed: " + p.lastError());
        p.stop();
    }

    // ---------------------------------------------------------------- the unchanged picture

    static void identity() {
        float[] full = BreathRect.full();
        int[] ws = {320, 800, 1080, 1920, 2400, 2880};
        int[] hs = {240, 600, 1080, 1200, 1800, 1920};
        float[] ars = {16f / 9f, 4f / 3f, 2.39f, 2.35f, 1920f * 0.9f / 1080f, 0f, -1f, Float.NaN};
        int cases = 0, bad = 0;
        for (int w : ws) for (int h : hs) for (float ar : ars) {
            int[] want = VideoGeometry.rect(w, h, ar, Prefs.ASPECT_FIT, 1f, 1f, 1f, 0f, 0f);
            int[] got = BreathRect.layout(w, h, ar, full);
            cases++;
            if (want[0] != got[0] || want[1] != got[1] || want[2] != got[2] || want[3] != got[3]) bad++;
        }
        check(bad == 0, "breath.identity",
            cases + " view sizes and source aspects (including 0, negative and NaN): a full window returns the original"
                + " rectangle exactly, " + bad + " differences");
    }

    static void windowMath() {
        float[] win = BreathRect.fromGrid(new int[]{0, 33, 256, 223});
        check(Math.abs(win[1] - 33 / 256f) < 1e-7 && Math.abs(win[3] - 223 / 256f) < 1e-7, "breath.fromGrid",
            "a 256-grid rect becomes fractions: v " + f(win[1]) + ".." + f(win[3]));
        float car = BreathRect.contentAr(1920f / 1080f, new float[]{0f, 0.128080f, 1f, 0.871920f});
        check(Math.abs(car - 2.39f) < 0.002f, "breath.contentAr",
            "a 2.39 window inside a 16:9 frame has a display aspect of " + f(car) + " (the bars are the shape)");
        check(BreathRect.contentAr(16f / 9f, new float[]{0f, 0f, 0f, 0f}) == 16f / 9f, "breath.contentAr.degenerate",
            "a zero-height window falls back to the frame aspect instead of dividing by zero");
        check(BreathRect.contentAr(Float.NaN, BreathRect.full()) == 16f / 9f, "breath.contentAr.nan",
            "a non-finite source aspect falls back to 16:9 exactly as VideoGeometry does, so a full window is 16:9");
        float carNaN = BreathRect.contentAr(Float.NaN, new float[]{0f, 0.1f, 1f, 0.9f});
        check(Math.abs(carNaN - (16f / 9f) / 0.8f) < 1e-5, "breath.contentAr.nan_window",
            "and a window on that fallback is shaped by the window: " + f(carNaN) + " = 16:9 / 0.8");
        float[] bad = BreathRect.fromGrid(new int[]{10, 10, 10, 10});
        check(BreathRect.isFull(bad), "breath.sliver",
            "a window too small to be a picture becomes the full frame, never a sliver crop");
    }

    // ---------------------------------------------------------------- the gain

    static void fit() {
        // iQOO Z9: 2400x1080, a 2.39 scene inside a 16:9 frame
        float[] win = new float[]{0f, 0.128080f, 1f, 0.871920f};
        int[] before = BreathRect.layout(2400, 1080, 16f / 9f, BreathRect.full());
        int[] after = BreathRect.layout(2400, 1080, 16f / 9f, win);
        double gain = (after[2] - after[0]) / (double) (before[2] - before[0]);
        check(Math.abs(gain - 1.25) < 0.005, "breath.gain_z9",
            "2400x1080 view, 2.39 window: picture width " + (before[2] - before[0]) + " -> " + (after[2] - after[0])
                + " px (x" + f(gain) + ", the spec's x1.25)");
        check(after[0] == 0 && after[2] == 2400, "breath.fill_width",
            "the window fills the width and is centred (" + after[0] + ".." + after[2] + ", height " + (after[3] - after[1]) + ")");
        int centred = (after[1] + after[3]) / 2;
        check(Math.abs(centred - 540) <= 1, "breath.centred", "vertically centred: midline " + centred + " of 1080");

        // a crop must be a ZOOM: the frame keeps its shape, and the picture inside gets bigger
        double frameArBefore = (before[2] - before[0]) / (double) (before[3] - before[1]);
        double frameArAfter = (after[2] - after[0]) / (double) (after[3] - after[1]);
        check(Math.abs(frameArAfter - frameArBefore) / frameArBefore < 0.01, "breath.crop_not_stretch",
            "the surface keeps the frame's shape (" + f(frameArBefore) + " -> " + f(frameArAfter) + "), so the picture is"
                + " never squeezed: a crop is a zoom, not a re-fit");
        double pictureBefore = (before[3] - before[1]) * (win[3] - win[1]);
        double pictureAfter = (after[3] - after[1]) * (win[3] - win[1]);
        check(pictureAfter > pictureBefore * 1.2, "breath.picture_bigger",
            "the 2.39 picture itself is " + f(pictureBefore) + " -> " + f(pictureAfter) + " px tall (x"
                + f(pictureAfter / pictureBefore) + "), which is the thing the viewer sees");

        // Pad 6: 2880x1800, 16:10 -> the honest limit, no gain for a 16:9 container
        int[] padBefore = BreathRect.layout(2880, 1800, 16f / 9f, BreathRect.full());
        double contentBefore = (padBefore[3] - padBefore[1]) * (win[3] - win[1]);   // the picture already inside those bars
        int[] padAfter = BreathRect.layout(2880, 1800, 16f / 9f, win);
        // 0.13.0 correction: the returned rectangle is the FRAME (the surface), not the content, so the picture inside it
        // is the window's share of that rectangle. Reading it as if it were the content rect was the step-A mistake.
        double contentAfter = (padAfter[3] - padAfter[1]) * (win[3] - win[1]);
        check(Math.abs(contentAfter - contentBefore) / contentBefore < 0.01, "breath.no_gain_pad6",
            "2880x1800 view: the 2.39 picture is " + f(contentAfter) + " px tall against " + f(contentBefore)
                + " px of the untouched frame -- x1.0, exactly as the spec's honest limit says");

        // never smaller than the unchanged picture, for any window
        int worse = 0;
        for (int y = 0; y <= 100; y += 5) for (int hgt = 40; hgt <= 100; hgt += 10) {
            int v0 = y, v1 = Math.min(256, y + hgt);
            if (v1 - v0 < 13) continue;
            float[] w2 = BreathRect.fromGrid(new int[]{0, v0, 256, v1});
            int[] a2 = BreathRect.layout(2400, 1080, 16f / 9f, w2);
            int[] b2 = BreathRect.layout(2400, 1080, 16f / 9f, BreathRect.full());
            double g2 = (a2[2] - a2[0]) / (double) (b2[2] - b2[0]);
            if (g2 < 0.999) worse++;
        }
        check(worse == 0, "breath.never_shrink",
            "every window of at least 5 % height on a 20:9 view gives a picture at least as large as today's (" + worse + " worse)");
    }

    // ---------------------------------------------------------------- when it stands down

    static void eligible() {
        check(BreathRect.eligible(Prefs.ASPECT_FIT, 1f, 1f, 0f, 0f, false), "breath.eligible.default",
            "the untouched fit is the only state where breathing may act");
        check(!BreathRect.eligible(Prefs.ASPECT_16_9, 1f, 1f, 0f, 0f, false), "breath.eligible.preset",
            "any geometry preset stands it down");
        check(!BreathRect.eligible(Prefs.ASPECT_FIT, 1.2f, 1f, 0f, 0f, false), "breath.eligible.zoom",
            "a pinch zoom stands it down");
        check(!BreathRect.eligible(Prefs.ASPECT_FIT, 1f, 1f, 0.1f, 0f, false), "breath.eligible.pan",
            "a pan stands it down");
        check(!BreathRect.eligible(Prefs.ASPECT_FIT, 1f, 1f, 0f, 0f, true), "breath.eligible.crop",
            "the one-shot black-bar crop stands it down");
        check(!BreathRect.eligible(Prefs.ASPECT_ORIGINAL, 1f, 1f, 0f, 0f, false), "breath.eligible.original",
            "ASPECT_ORIGINAL (native pixel size) is a choice, not the default, so it stands it down too");
    }
}
