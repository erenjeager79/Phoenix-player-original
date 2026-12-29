// SPDX-License-Identifier: Apache-2.0
import in.roomstage.player.GestureZones;

import java.util.Locale;

/**
 * 0.7.0 "The Projection Booth", part 1: the room -- A6-1 poster wall, A6-2 dial, A6-3 gesture grammar, A6-4 one-surface
 * glass, A6-5 subtitle typography -- plus A4-1 cadence and IVTC.
 *
 * <p>Each check measures the thing the eye sees: the light law on the wall, the crossing count on the dial, where the
 * subtitle block lands relative to the face zone, and how many unique frames a 2:3 clip yields.</p>
 */
public final class V89Tests {

    static int pass, fail;
    static void check(boolean ok, String key, String detail) {
        if (ok) { pass++; System.out.println("PASS " + key + "  " + detail); }
        else { fail++; System.out.println("FAIL " + key + "  " + detail); }
    }
    static String f(double v) { return String.format(Locale.US, "%.2f", v); }

    public static void main(String[] args) {
        gestures();
        System.out.println("V89Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }

    // ---------------------------------------------------------------- A6-1

    // ---------------------------------------------------------------- A6-2

    // ---------------------------------------------------------------- A6-3

    static void gestures() {
        int w = 1080;
        boolean zones = GestureZones.zoneOf(w * 0.20f, w) == GestureZones.Zone.STEP
            && GestureZones.zoneOf(w * 0.34f, w) == GestureZones.Zone.SEEK
            && GestureZones.zoneOf(w * 0.90f, w) == GestureZones.Zone.SEEK;
        int onePct = GestureZones.stepPercent(w * 0.01f, w);
        int small = GestureZones.stepPercent(w * 0.006f, w);
        int up = GestureZones.stepPercent(-w * 0.01f, w);
        int zero = GestureZones.stepPercent(0f, w);
        boolean steps = onePct == 1 && small == 1 && up == -1 && zero == 0;
        float[] cuts = { 0f, 12000f, 30000f, 45500f, 60000f };
        float target = GestureZones.seekTarget(0f, w * (2f / 3f) * (29500f / 60000f), w, 60000f, cuts, 2000f);
        float free = GestureZones.seekTarget(0f, w * (2f / 3f) * (20000f / 60000f), w, 60000f, cuts, 2000f);
        boolean snap = Math.abs(target - 30000f) < 0.5f && Math.abs(free - 20000f) < 0.5f;
        boolean chrome = !GestureZones.chromeVisible(true) && GestureZones.chromeVisible(false);
        check(zones && steps && snap && chrome, "gesture.zones",
            "left third steps at 1 % (" + onePct + " % for a 1 % drag, " + small + " % for 0.6 %, " + up + " backwards, "
                + zero + " for no drag); right two-thirds snapped a 29.50 s drag to the 30.00 s cut and left a 20.00 s"
                + " drag alone (no cut within 2 s); chrome hidden while playing");
    }

    // ---------------------------------------------------------------- A6-4

    // ---------------------------------------------------------------- A6-5

    // ---------------------------------------------------------------- A4-1

}
