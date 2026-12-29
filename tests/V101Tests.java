// SPDX-License-Identifier: Apache-2.0
import in.roomstage.player.video.breath.ActiveRectDetector;
import in.roomstage.player.video.breath.AspectTable;
import in.roomstage.player.video.breath.BreathAnimator;
import in.roomstage.player.video.breath.FlapGuard;
import in.roomstage.player.video.breath.RectTracker;

import java.util.Locale;

/**
 * 0.13.0 step B — the four brains behind Aspect Breathing, tested without a phone.
 *
 * <p>Detection (what part of the frame is picture), tracking (when to believe it), the flap guard (when to stop
 * believing a film at all), the learned table (what this film looked like last time) and the ease.</p>
 */
public final class V101Tests {

    static int pass = 0, fail = 0;

    static void check(boolean ok, String key, String detail) {
        if (ok) { pass++; System.out.println("PASS " + key + "  " + detail); }
        else { fail++; System.out.println("FAIL " + key + "  " + detail); }
    }

    static String r(int[] a) { return a == null ? "null" : "[" + a[0] + "," + a[1] + "," + a[2] + "," + a[3] + "]"; }

    public static void main(String[] args) {
        detection();
        tracking();
        flap();
        table();
        animation();
        System.out.println(resolved() ? "RESULT: PASSED" : "RESULT: FAILED");
    }

    static boolean resolved() { return fail == 0; }

    // ---------------------------------------------------------------- detector

    static byte[] buf() { return new byte[ActiveRectDetector.N * ActiveRectDetector.N * 4]; }

    static void put(byte[] b, int x, int y, int v) { b[(y * ActiveRectDetector.N + x) * 4] = (byte) v; }

    static void rows(byte[] b, int top, int bottom, int v) {
        for (int y = top; y <= bottom; y++) for (int x = 0; x < ActiveRectDetector.N; x++) put(b, x, y, v);
    }

    static void detection() {
        int[] out = new int[4];
        ActiveRectDetector d = new ActiveRectDetector(buf());
        check(d.detect(false, out) == ActiveRectDetector.BLACK, "rect.black",
            "an all-black probe grid is BLACK, not a crop to nothing -- a fade holds the picture where it is");

        byte[] b = buf();
        put(b, 10, 10, 200); put(b, 11, 10, 200);
        ActiveRectDetector d2 = new ActiveRectDetector(b);
        check(d2.detect(false, out) == ActiveRectDetector.BLACK, "rect.speck",
            "two lit cells in one row are not content (SPECK demands more than 2), so the frame stays black");

        b = buf(); rows(b, 32, 223, 200);
        d2 = new ActiveRectDetector(b);
        int code = d2.detect(false, out);
        check(code == ActiveRectDetector.OK && out[0] == 0 && out[1] == 31 && out[2] == 256 && out[3] == 225,
            "rect.letterbox", "content on rows 32..223 becomes " + r(out) + " (one cell of padding each side)");

        b = buf(); rows(b, 78, 177, 200);
        d2 = new ActiveRectDetector(b);
        check(d2.detect(false, out) == ActiveRectDetector.AMBIGUOUS, "rect.too_thin",
            "a 100-row band is only 39 % of the grid: AMBIGUOUS, and the caller shows the whole frame");

        b = buf();
        for (int y = 0; y < 256; y++) for (int x = 40; x <= 215; x++) put(b, x, y, 200);
        d2 = new ActiveRectDetector(b);
        code = d2.detect(false, out);
        check(code == ActiveRectDetector.OK && out[0] == 39 && out[2] == 217, "rect.pillarbox",
            "content on columns 40..215 becomes " + r(out));

        b = buf(); rows(b, 32, 223, 200);
        put(b, 5, 10, 200); put(b, 6, 10, 200); put(b, 7, 10, 200);
        d2 = new ActiveRectDetector(b);
        code = d2.detect(false, out);
        check(code == ActiveRectDetector.OK && out[1] == 31, "rect.overlay_ignored",
            "a lit speck well above the picture is its own run of rows, not part of the picture (" + r(out) + ")");

        // the caption case, measured: a strip of rows in the letterbox, separated from the picture by black
        b = buf(); rows(b, 32, 223, 200);
        for (int y = 236; y <= 245; y++) for (int x = 40; x < 216; x++) put(b, x, y, 235);
        d2 = new ActiveRectDetector(b);
        code = d2.detect(false, out);
        check(code == ActiveRectDetector.OK && out[1] == 31 && out[3] == 225, "rect.caption_in_bar",
            "a caption burned into the bar does not move the picture at all: " + r(out));

        // but a dark line inside the picture is still one picture
        b = buf(); rows(b, 32, 223, 200);
        for (int x = 0; x < 256; x++) put(b, x, 120, 0);
        d2 = new ActiveRectDetector(b);
        code = d2.detect(false, out);
        check(code == ActiveRectDetector.OK && out[1] == 31 && out[3] == 225, "rect.dark_line_inside",
            "one dark row inside the picture does not split it in two: " + r(out));

        b = buf(); rows(b, 32, 223, 200);
        put(b, 5, 31, 25); put(b, 6, 31, 25); put(b, 7, 31, 25);
        d2 = new ActiveRectDetector(b);
        d2.detect(false, out);
        check(out[1] == 31, "rect.threshold_25", "value 25 is below the threshold, so nothing moves (" + out[1] + ")");

        b = buf(); rows(b, 32, 223, 200);
        put(b, 5, 31, 26); put(b, 6, 31, 26); put(b, 7, 31, 26);
        d2 = new ActiveRectDetector(b);
        d2.detect(false, out);
        check(out[1] == 30, "rect.threshold_26", "value 26 is at the threshold, so it counts (" + out[1] + ")");

        b = buf();
        put(b, 100, 100, 200); put(b, 101, 100, 200); put(b, 102, 100, 200);
        d2 = new ActiveRectDetector(b);
        check(d2.detect(false, out) == ActiveRectDetector.AMBIGUOUS, "rect.three_pixels",
            "three lit cells on their own are not a picture: AMBIGUOUS, full frame");

        // bottom-up probe buffers must give exactly the same answer
        byte[] flipped = buf();
        for (int y = 19; y <= 220; y++) for (int x = 0; x < 256; x++) put(flipped, x, 255 - y, 200);
        ActiveRectDetector d3 = new ActiveRectDetector(flipped);
        code = d3.detect(true, out);
        check(code == ActiveRectDetector.OK && out[1] == 18 && out[3] == 222, "rect.bottom_up",
            "a GL-ordered (bottom-up) buffer gives the same picture from the other end: " + r(out));
    }

    // ---------------------------------------------------------------- tracker

    static final int[] A = {0, 31, 256, 225};
    static final int[] FULL = {0, 0, 256, 256};

    /** Drives a tracker to the point where it has committed {@code A} (K agreeing samples). */
    static RectTracker onA() {
        RectTracker t = new RectTracker();
        t.reset();
        for (long ms = 0; ms <= 600; ms += 200) t.onSample(ms, ActiveRectDetector.OK, A);
        return t;
    }

    static void tracking() {
        RectTracker t = new RectTracker();
        t.reset();
        RectTracker.Event e = null;
        boolean changedEarly = false;
        for (long ms : new long[]{0, 200, 400}) {
            e = t.onSample(ms, ActiveRectDetector.OK, A);
            if (e.changed) changedEarly = true;
        }
        check(!changedEarly && e != null && !e.changed, "track.warmup",
            "three agreeing samples do not commit a shrink: K=4 samples and a 1.5 s dwell are both required");
        e = t.onSample(600, ActiveRectDetector.OK, A);
        check(e.changed && !e.expand && e.startMs == 0, "track.shrink",
            "the fourth sample commits, and the ease starts at the first of the four (" + e.startMs + " ms)");

        e = t.onSample(800, ActiveRectDetector.OK, FULL);
        check(e.changed && e.expand && r(e.committed).equals(r(FULL)), "track.expand_one_sample",
            "one sample showing picture outside the rectangle expands immediately: " + e);

        boolean changed = false;
        for (long ms = 1000; ms <= 2200; ms += 200) if (t.onSample(ms, ActiveRectDetector.OK, A).changed) changed = true;
        check(!changed, "track.dwell_after_expand",
            "after an expand the dwell timer restarts, so re-shrinking cannot happen inside 1.5 s");
        e = t.onSample(2400, ActiveRectDetector.OK, A);
        check(e.changed && !e.expand, "track.shrink_again", "once the dwell passes, the shrink commits: " + e);

        t = onA();
        e = t.onSample(700, ActiveRectDetector.OK, new int[]{0, 29, 256, 225});
        check(e.changed && e.expand && e.committed[1] == 29, "track.expand_by_one",
            "a one-cell expansion is already worth acting on (TOL=1): " + r(e.committed));

        t = onA();
        boolean blackChanged2 = false;
        for (long ms = 700; ms < 5000; ms += 100) if (t.onSample(ms, ActiveRectDetector.BLACK, null).changed) blackChanged2 = true;
        check(!blackChanged2 && r(t.committed()).equals(r(A)), "track.black_holds",
            "500 ms of black changes nothing: a fade is not evidence, and the picture stays exactly where it was");

        t = onA();
        e = t.onSample(700, ActiveRectDetector.AMBIGUOUS, null);
        check(e.changed && e.expand && r(e.committed).equals(r(FULL)), "track.ambiguous_full",
            "an ambiguous sample asks for the whole frame rather than guessing a crop");

        t = onA();
        e = t.onSample(9000, ActiveRectDetector.OK, FULL);
        check(e.expand && e.startMs >= 9000 - RectTracker.MAX_BACKDATE_MS, "track.no_stale_start",
            "after 9 s of quiet the expand's start is clamped to " + e.startMs + " ms, not a stale 0 ms -- otherwise"
                + " the ease would arrive already finished and the picture would cut instead of glide");

        t.reset();
        t.onSample(1000, ActiveRectDetector.OK, A);
        t.onSample(1200, ActiveRectDetector.OK, FULL);
        int[] u = t.evidenceUnion(1500);
        int[] stale = t.evidenceUnion(1900);
        check(u != null && r(u).equals(r(FULL)) && stale == null, "track.evidence_age",
            "fresh evidence (" + r(u) + ") is usable for 600 ms and then lapses (" + r(stale) + ")");

        t = onA();
        boolean disc = t.onDiscontinuity();
        check(disc && r(t.committed()).equals(r(FULL)) && !t.onDiscontinuity(), "track.discontinuity",
            "a seek forgets the learned rectangle and shows everything; the second call reports no change");
    }

    // ---------------------------------------------------------------- flap guard

    static void flap() {
        FlapGuard g = new FlapGuard();
        g.reset();
        int[] x = {0, 40, 256, 216};
        int[] last = g.filter(0, A);
        last = g.filter(1000, x);
        last = g.filter(2000, A);
        last = g.filter(3000, x);
        last = g.filter(4000, A);
        check(r(last).equals(r(FULL)), "flap.lock",
            "four significant changes inside 6 s lock the picture to the full frame: " + r(last));
        check(g.lockCount() == 1 && !g.stuck(), "flap.first_lock_temporary", "the first lock is a 30 s timeout");
        last = g.filter(5000, x);
        check(r(last).equals(r(FULL)) && g.locked(5000), "flap.held", "while locked, a change cannot move the picture");
        g.filter(34000, FULL);                    // timeout over, the same film starts flapping again
        g.filter(35000, x);
        g.filter(36000, FULL);
        last = g.filter(37000, x);
        check(r(last).equals(r(FULL)) && g.stuck(), "flap.sticky",
            "a second lock is permanent for the film, so it cannot cycle crop/full/crop for its whole running time"
                + " (" + g.lockCount() + " locks, stuck=" + g.stuck() + ")");

        FlapGuard calm = new FlapGuard();
        calm.reset();
        calm.filter(0, A);
        calm.filter(2000, x);
        calm.filter(9000, A);
        calm.filter(15000, x);
        calm.filter(21000, A);
        check(!calm.locked(22000), "flap.spaced_out",
            "the same changes spread over half a minute never lock: a film that really changes shape is not punished");
    }

    // ---------------------------------------------------------------- learned table

    static void table() {
        AspectTable t = new AspectTable();
        t.setDuration(35000);
        t.begin(0, A);
        t.extend(10000);
        t.begin(10000, FULL);
        t.extend(20000);
        t.begin(30000, A);
        t.extend(35000);
        check(r(t.rectAt(5000)).equals(r(A)) && r(t.rectAt(10000)).equals(r(FULL)), "table.rectAt",
            "each segment answers for its own time span");
        check(t.rectAt(20000) == null && t.rectAt(25000) == null && t.rectAt(-1) == null, "table.gaps",
            "gaps are not bridged: between 20 s and 30 s the table says nothing and the live detector decides");
        check(t.nextStartAfter(0) == 10000 && t.nextStartAfter(10000) == 30000 && t.nextStartAfter(30000) == Integer.MAX_VALUE,
            "table.lookahead", "the next boundary is known in advance, which is what lets the ease start before a cut");

        boolean widened = t.expandAt(5000, new int[]{0, 10, 256, 225});
        check(widened && t.rectAt(5000)[1] == 10, "table.expandAt",
            "live evidence widens a learned segment: " + r(t.rectAt(5000)));

        byte[] b = t.toBytes();
        check(b.length == 12 + 16 * t.size(), "table.size", "a table serialises to 12 + 16 per segment = " + b.length + " bytes");
        AspectTable back = AspectTable.fromBytes(b, 35000);
        check(back != null && back.size() == t.size() && r(back.rectAt(5000)).equals(r(t.rectAt(5000))), "table.roundtrip",
            "and reads back identical");
        check(AspectTable.fromBytes(b, 90000) == null, "table.wrong_edit",
            "a table from a different edit of the film (duration off by more than 1 s) is refused");
        byte[] bad = b.clone(); bad[0] = 'X';
        check(AspectTable.fromBytes(bad, 35000) == null, "table.bad_magic", "foreign bytes are refused, not parsed");
        check(AspectTable.fromBytes(java.util.Arrays.copyOf(b, b.length - 4), 35000) == null, "table.truncated",
            "a truncated table is refused");

        AspectTable m = new AspectTable();
        m.begin(0, A); m.extend(1000);
        m.begin(1000, A); m.extend(2000);
        m.compact();
        check(m.size() == 1, "table.merge", "neighbouring identical segments merge (" + m.size() + " left)");

        AspectTable junk = new AspectTable();
        junk.begin(0, new int[]{5, 5, 5, 5});
        check(junk.size() == 0, "table.reject_bad_rect", "a rectangle with no area is refused at the door");
    }

    // ---------------------------------------------------------------- the ease

    static void animation() {
        check(Math.abs(BreathAnimator.ease(0.25) - 0.0625) < 1e-12 && Math.abs(BreathAnimator.ease(0.5) - 0.5) < 1e-12
                && Math.abs(BreathAnimator.ease(0.75) - 0.9375) < 1e-12, "anim.ease",
            "the curve is the spec's 4t^3 / mirror (0.25 -> 0.0625, 0.5 -> 0.5, 0.75 -> 0.9375)");

        BreathAnimator a = new BreathAnimator(7);
        float[] full = {0f, 0f, 1f, 1f};
        float[] target = {0f, 0.128080f, 1f, 0.871920f};
        a.snapTo(full);
        a.retarget(1000, target, 400, 7);
        float[] s0 = a.sample(1000).clone();
        float[] s1 = a.sample(1100).clone();
        float[] s2 = a.sample(1200).clone();
        float[] s3 = a.sample(1400).clone();
        float[] s4 = a.sample(2000).clone();
        check(Math.abs(s0[1] - 0f) < 1e-6 && Math.abs(s3[1] - target[1]) < 1e-5 && Math.abs(s4[1] - target[1]) < 1e-5,
            "anim.endpoints", "starts where it was, is exactly at the target at 400 ms and stays there");

        boolean monotone = true;
        float prev = -1;
        for (int ms = 1000; ms <= 1400; ms += 10) {
            float v = a.sample(ms)[1];
            if (v < prev - 1e-7) monotone = false;
            prev = v;
        }
        check(monotone, "anim.monotone", "the top edge never goes backwards during an ease");
        double hMid = s2[3] - s2[1];
        double hGeo = Math.sqrt(1.0 * (target[3] - target[1]));
        check(Math.abs(hMid - hGeo) < 0.002, "anim.half_way",
            "at 200 ms the height is the geometric mean of start and target (" + String.format(Locale.US, "%.4f", hMid)
                + " vs " + String.format(Locale.US, "%.4f", hGeo) + "): even motion, not even numbers");

        // retarget mid-flight: from where it is now, not from the old target
        BreathAnimator m = new BreathAnimator(7);
        m.snapTo(full);
        m.retarget(1000, target, 400, 7);
        float[] atHalf = m.sample(1200).clone();
        m.retarget(1200, full, 400, 7);
        float[] back = m.sample(1200).clone();
        check(Math.abs(back[1] - atHalf[1]) < 1e-4, "anim.retarget_continuous",
            "a retarget mid-ease starts from the current position (" + String.format(Locale.US, "%.4f", back[1])
                + " vs " + String.format(Locale.US, "%.4f", atHalf[1]) + ")");
        check(Math.abs(m.sample(1600)[1]) < 1e-5, "anim.retarget_lands", "and lands back on the full frame");

        // the three snap rules
        a.snapTo(target);
        a.retarget(2000, new float[]{0f, 0.1281f, 1f, 0.8718f}, 400, 7);
        check(!a.isAnimating(2000), "anim.snap_tiny", "a difference too small to see snaps instead of animating");
        a.retarget(2100, full, 400, 99);
        check(!a.isAnimating(2100), "anim.snap_viewport", "a viewport change snaps: easing into a moving viewport looks broken");
        a.retarget(2200, target, 0, 99);
        check(!a.isAnimating(2200), "anim.snap_calm", "duration 0 (Calm / Remove animations) is instant");

        // no jump between adjacent frames
        BreathAnimator c = new BreathAnimator(1);
        c.snapTo(full);
        c.retarget(0, target, 400, 1);
        double worst = 0;
        float lastV = c.sample(0)[1];
        for (int ms = 16; ms <= 400; ms += 16) {
            float v = c.sample(ms)[1];
            worst = Math.max(worst, Math.abs(v - lastV));
            lastV = v;
        }
        check(worst < 0.02, "anim.no_jump",
            "no 16 ms step moves the edge more than " + String.format(Locale.US, "%.4f", worst)
                + " of the frame: the ease cannot look like a cut");
    }
}
