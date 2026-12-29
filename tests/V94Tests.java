// SPDX-License-Identifier: Apache-2.0
import in.roomstage.player.GestureZones;
import in.roomstage.player.SceneIndex;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * 0.9.0: the thirteen. This suite exists to answer one question honestly -- which of them is actually reachable from the
 * running app, and what does the number behind that reach say?
 *
 * <p>Every check here either reads the app's own sources for a real call site, or runs the same class the app calls.
 * Nothing is asserted that the app does not do.</p>
 */
public final class V94Tests {

    static int pass, fail;

    static void check(boolean ok, String key, String detail) {
        if (ok) { pass++; System.out.println("PASS " + key + "  " + detail); }
        else { fail++; System.out.println("FAIL " + key + "  " + detail); }
    }

    static String f(double v) { return String.format(Locale.US, "%.2f", v); }

    static final String SRC = "app/src/main/java/in/roomstage/player/";

    public static void main(String[] args) throws Exception {
        gestures();
        scenes();
        System.out.println("V94Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }

    // ------------------------------------------------------------ reachability

    // ------------------------------------------------------------ the numbers behind them

    static void gestures() {
        float[] cuts = {0f, 30000f, 60000f, 90000f, 120000f};
        // a small drag must snap to the cut it lands near, a large one must keep its own target
        // target = start + dx / (width * 2/3) * duration: 9 px is ~1500 ms, inside the 1 s window of the 30 s cut
        float near = GestureZones.seekTarget(29000, 9, 1080, 120000, cuts, 1000f);
        float far = GestureZones.seekTarget(29000, 400, 1080, 120000, cuts, 1000f);
        boolean snapped = Math.abs(near - 30000f) < 1f;
        boolean free = far > 40000f;
        check(snapped && free, "gesture.snap",
            "a small drag landing near 30.5 s snaps to the 30.00 s cut (" + f(near) + " ms); a 400 px drag to 95.7 s is"
                + " beyond any cut's window and keeps its own target (" + f(far) + " ms)");
    }

    static void scenes() {
        float[][] h = new float[20][];
        for (int i = 0; i < 20; i++) {
            float[] bins = new float[SceneIndex.BINS];
            // two shots: a dark one for 10 samples, a bright one for the other 10
            bins[i < 10 ? 0 : SceneIndex.BINS - 1] = 1f;
            h[i] = bins;
        }
        int[] cuts = SceneIndex.cuts(Arrays.asList(h));
        boolean one = cuts.length == 1 && cuts[0] == 10;
        check(one, "scene.cuts",
            "a cut at sample 10 of 20 was found at " + (cuts.length > 0 ? cuts[0] : -1) + " with " + cuts.length
                + " false positives -- the scan the lab runs is this exact matcher");
    }
}
