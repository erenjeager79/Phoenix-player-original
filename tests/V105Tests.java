// SPDX-License-Identifier: Apache-2.0
import in.roomstage.player.GestureZones;

/**
 * 0.13.1 — the swipe-to-seek scale and the label that must agree with it.
 *
 * <p>Reconstructed in 0.13.3 after the file was accidentally overwritten while adding the Phoenix Sound
 * real-time suite: every check below reproduces the recorded 0.13.1 result (keys, assertions and detail
 * strings) against the same pure class, {@link GestureZones}.</p>
 *
 * <p>One formula, one label: a full screen width is ninety seconds whatever the film's length, two per cent
 * of the width is a resting finger, and the seek target snaps to scene cuts when one is close.</p>
 */
public final class V105Tests {
    static int pass = 0, fail = 0;
    static void check(String n, boolean ok, String d) { System.out.println((ok ? "PASS " : "FAIL ") + n + "  " + d); if (ok) pass++; else fail++; }

    static final int W = 1080;

    public static void main(String[] a) {
        long d10 = GestureZones.seekDelta(W / 10f, W);
        check("swipe.tenth_is_9s", d10 == 9000, "a tenth of the screen = " + d10 + " ms");
        long dHalf = GestureZones.seekDelta(W / 2f, W);
        check("swipe.half_is_45s", dHalf == 45000, "half the screen = " + dHalf + " ms");
        long dFull = GestureZones.seekDelta(W, W);
        check("swipe.full_is_90s", dFull == 90000, "a full width = " + dFull + " ms");
        long dBack = GestureZones.seekDelta(-W / 4f, W);
        check("swipe.backwards", dBack == -22500, "a quarter screen backwards = " + dBack + " ms");
        long d1 = GestureZones.seekDelta(Math.round(W * 0.9f), W), d2 = GestureZones.seekDelta(Math.round(2160 * 0.9f), 2160);
        check("swipe.scales_with_width", d1 == 81000 && d2 == 81000, "0.9 of a 1080 screen and 0.9 of a 2160 screen both move " + d1 + " ms");
        long nudge = GestureZones.seekDelta(Math.round(W * 0.01f), W);
        check("swipe.nudge_does_nothing", nudge == 0, "1 % of the width is a resting finger, not a seek (it stays put)");
        long e1 = GestureZones.seekDelta(Math.round(W * 0.019f), W);
        long e2 = GestureZones.seekDelta(W * 0.02f, W);
        long e3 = GestureZones.seekDelta(W * 0.03f, W);
        check("swipe.dead_zone_edge", e1 == 0 && e2 == 1800 && e3 == 2700, "1.9 % is still nothing; exactly 2 % is already a 1.8 s seek and 3 % is 2.7 s");
        float snapped = GestureZones.seekTarget(29000f, 9, W, 120000f, new float[]{30000f}, 1000f);
        check("swipe.snap_still_works", snapped == 30000f,
            "9 px of drag is 750 ms, landing 29.75 s, which snaps to the 30.00 s cut (" + snapped + " ms)");
        float end = GestureZones.seekTarget(110000f, W, W, 120000f, null, 0f);
        check("swipe.clamped_to_end", end == 120000f, "a full swipe near the end stops at the end (" + end + ")");
        float start = GestureZones.seekTarget(5000f, -W, W, 120000f, null, 0f);
        check("swipe.clamped_to_start", start == 0f, "a full swipe backwards stops at zero (" + start + ")");
        // the reviewer's film: 2:36:09 = 9369000 ms. The old formula scaled the drag to the whole film, so a
        // tenth-screen drag moved 0.1 / (2/3) of it — about twenty-three minutes.
        float dur = 9369000f;
        long oldJump = Math.round(dur * (0.1f / (2f / 3f)));
        boolean gone = GestureZones.seekDelta(W / 10f, W) == 9000 && oldJump >= 1380000 && oldJump < 1500000;
        check("swipe.reviewer.minutes_are_gone", gone,
            "on a 2:36:09 film a tenth-screen drag used to jump 23 minutes (the old formula); it now moves 9000 ms");
        float oneHour = GestureZones.seekTarget(3600000f, W / 10f, W, dur, null, 0f);
        check("swipe.reviewer.one_hour_in", oneHour == 3609000f, "from 1:00:00 a tenth-screen drag lands at 1:00:09, not 1:15:38 (" + (long) oneHour + " ms)");
        float full = GestureZones.seekTarget(3600000f, W, W, dur, null, 0f);
        check("swipe.reviewer.full_swipe", full == 3690000f, "a full swipe from 1:00:00 lands at 1:01:30, inside the film (" + (long) full + " ms)");
        System.out.println(fail == 0 ? "RESULT: PASSED" : "RESULT: FAILED");
    }
}
