// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

/**
 * 0.4.36: where the phoenix and the title sit, for any screen.
 *
 * <p>Pure maths, no Android types, so the host tests can run the same function the device runs and assert, for a
 * phone portrait, a phone landscape, a tablet portrait and a tablet landscape, that nothing is cropped and that the
 * title really does sit immediately under the tail.
 *
 * <p>The rules the layout has to satisfy, in order of priority:
 * <ol>
 *   <li>the whole bird fits — head, both wing tips, the complete tail;</li>
 *   <li>the title sits directly below the tail, never overlapping it and never far from it;</li>
 *   <li>the title is one line (a single box, one aspect ratio, never wrapped);</li>
 *   <li>the pair stays inside the safe area, centred as one composition;</li>
 *   <li>and it fills the screen it is on, without the huge empty margins that a naive "fit width" leaves on a tall
 *       phone.</li>
 * </ol>
 */
public final class IntroLayout {

    /**
     * 0.4.37: the title now <b>touches</b> the tail. The bird's bitmap ends on a soft fire glow, and the title artwork
     * starts with its own halo, so a gap of a hair under zero would let the two glows overlap into a smudge; 4 px of
     * bird height puts the lettering on the tail and keeps them distinct.
     */
    static final float GAP_K = 0.004f;
    /** Title width, as a fraction of the bird's width. */
    static final float TITLE_K = 0.74f;
    /** Never less than this much of the screen height under/over the composition. */
    static final float V_MARGIN = 0.055f;
    /** Never wider than this fraction of the usable width (leaves the embers room at the sides). */
    static final float H_LIMIT = 0.96f;
    /** Vertical bias: a little above centre reads as more composed than dead centre. */
    static final float BIAS = 0.55f;

    private IntroLayout() { }

    /**
     * @return {birdX, birdY, birdW, birdH, titleX, titleY, titleW, titleH} in pixels
     */
    public static float[] compose(float w, float h, float inL, float inT, float inR, float inB,
                                  float birdAspect, float titleAspect) {
        float[] r = new float[8];
        float usableW = Math.max(1f, w - inL - inR);
        float usableH = Math.max(1f, h - inT - inB);
        float availH = usableH * (1f - 2f * V_MARGIN);
        float availW = usableW * H_LIMIT;

        // height budget: bird + gap + title, with gap and title both tied to the bird's width
        float perW = (1f + GAP_K) / birdAspect + TITLE_K / titleAspect;
        float birdW = availH / perW;
        if (birdW > availW) birdW = availW;
        float birdH = birdW / birdAspect;

        float titleW = birdW * TITLE_K;
        if (titleW > availW) titleW = availW;                    // never wider than the screen
        float titleH = titleW / titleAspect;

        float gap = birdH * GAP_K;
        float blockH = birdH + gap + titleH;

        // if the title had to be clamped the block may now be shorter than budgeted: recentre it, don't stretch
        float top = inT + (usableH - blockH) * BIAS;
        if (top < inT) top = inT;

        r[0] = inL + (usableW - birdW) / 2f;
        r[1] = top;
        r[2] = birdW;
        r[3] = birdH;
        r[4] = inL + (usableW - titleW) / 2f;
        r[5] = top + birdH + gap;
        r[6] = titleW;
        r[7] = titleH;
        return r;
    }

    /** Gap actually used, in px — the tests assert this stays "immediately below", not across the room. */
    public static float gapOf(float[] boxes) { return boxes[5] - (boxes[1] + boxes[3]); }
}
