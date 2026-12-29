// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

/**
 * 0.4.44 — which of the five delivered intro films a screen gets.
 *
 * <p>Pure maths, no Android types, so the host tests run the same function the phone runs and assert the
 * choice for a portrait phone, a landscape phone, a tablet in both orientations, a square window and a
 * screen no film matches exactly.
 *
 * <p>The rule is one line: pick the film whose aspect is nearest the screen's, measured as
 * {@code |ln(film / screen)|}. Nearest in log space is nearest in <em>shape</em>, so 9:16 is as close to
 * 9:16 as 16:9 is to 16:9 and an odd screen (2.2:1) lands on the film that leaves the least black.
 */
public final class IntroFilm {

    /** The five delivered films, largest shape first: portrait, wide, 4:3, square, 16:10. */
    public static final String[] ASSETS = {
        "intro_9x16.mp4", "intro_16x9.mp4", "intro_4x3.mp4", "intro_1x1.mp4", "intro_16x10.mp4"
    };
    public static final float[] ASPECTS = {9f / 16f, 16f / 9f, 4f / 3f, 1f, 16f / 10f};

    private IntroFilm() { }

    public static String assetFor(float w, float h) {
        float screen = w / Math.max(1f, h);
        int best = 0;
        double bestD = Double.MAX_VALUE;
        for (int i = 0; i < ASPECTS.length; i++) {
            double d = Math.abs(Math.log(ASPECTS[i] / screen));
            if (d < bestD) { bestD = d; best = i; }
        }
        return ASSETS[best];
    }

    /** The aspect the chosen film is cut for (width / height). */
    public static float aspectOf(String asset) {
        for (int i = 0; i < ASSETS.length; i++) if (ASSETS[i].equals(asset)) return ASPECTS[i];
        return 16f / 9f;
    }
}
