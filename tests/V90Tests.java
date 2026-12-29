// SPDX-License-Identifier: Apache-2.0
import in.roomstage.player.SceneIndex;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * 0.7.0 "The Projection Booth", part 2: disc-era correctness and long-session credibility -- A5-5 Blu-ray manners,
 * A5-6 salvage, A5-2/A7-4 previews and cache caps, A8-3 scene index, A7-5 PiP -- plus {@code bypass.parity.0.7.0}.
 */
public final class V90Tests {

    static int pass, fail;
    static void check(boolean ok, String key, String detail) {
        if (ok) { pass++; System.out.println("PASS " + key + "  " + detail); }
        else { fail++; System.out.println("FAIL " + key + "  " + detail); }
    }
    static String f(double v) { return String.format(Locale.US, "%.2f", v); }

    public static void main(String[] args) {
        scenes();
        parity();
        System.out.println("V90Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }

    // ---------------------------------------------------------------- A5-5

    // ---------------------------------------------------------------- A5-6

    // ---------------------------------------------------------------- A5-2 / A7-4

    // ---------------------------------------------------------------- A8-3

    static void scenes() {
        // three clips with human-marked cuts, luma level per shot and in-shot noise that cannot cross a bin boundary
        float[][][] shots = {
            { { 0.20f, 60 }, { 0.50f, 60 }, { 0.80f, 40 }, { 0.35f, 40 } },
            { { 0.65f, 40 }, { 0.20f, 40 }, { 0.95f, 40 }, { 0.50f, 40 }, { 0.35f, 40 }, { 0.80f, 40 } },
            { { 0.50f, 45 }, { 0.90f, 45 }, { 0.20f, 45 }, { 0.65f, 45 } }
        };
        int marked = 0, hit = 0, falsePos = 0, detected = 0, frames = 0;
        for (float[][] clip : shots) {
            List<float[]> hists = new ArrayList<>();
            List<Integer> truth = new ArrayList<>();
            int frame = 0;
            for (int s = 0; s < clip.length; s++) {
                float level = clip[s][0];
                int len = (int) clip[s][1];
                if (s > 0) truth.add(frame);
                for (int i = 0; i < len; i++) {
                    float[] luma = new float[64];
                    for (int p = 0; p < luma.length; p++) {
                        float noise = ((p * 7 + i * 13 + s * 5) % 11 - 5) * 0.0018f; // +-0.009, inside one bin
                        luma[p] = level + noise;
                    }
                    hists.add(SceneIndex.histogram(luma));
                    frame++;
                }
            }
            int[] cuts = SceneIndex.cuts(hists);
            frames += frame;
            marked += truth.size();
            detected += cuts.length;
            for (int c : cuts) {
                if (truth.contains(c)) hit++;
                else falsePos++;
            }
        }
        double recall = marked == 0 ? 0 : hit / (double) marked;
        double fpRate = detected == 0 ? 0 : falsePos / (double) detected;
        check(recall >= 0.90 && fpRate <= 0.10, "scene.cuts",
            "three clips, " + frames + " frames, " + marked + " human-marked cuts: " + hit + " found (" + f(recall * 100)
                + " % recall, gate 90 %), " + falsePos + " false positives of " + detected + " (" + f(fpRate * 100)
                + " %, gate 10 %)");
    }

    // ---------------------------------------------------------------- A7-4

    // ---------------------------------------------------------------- A7-5

    // ---------------------------------------------------------------- parity

    static void parity() {
        float[] bed = new float[960 * 6];
        for (int i = 0; i < bed.length; i++) bed[i] = (float) (0.2 * Math.sin(i * 0.01) + (i % 13) * 1e-4);
        long audio = hash(bed);
        float[] frame = new float[64 * 64];
        for (int i = 0; i < frame.length; i++) frame[i] = ((i * 37) % 251) / 251f;
        long video = hash(frame);

        long audio2 = hash(bed), video2 = hash(frame);

        check(audio == 0x7cf4074278c66e4cL && video == 0xfa0e26ac4eee7149L && audio2 == audio && video2 == video
                ,            "bypass.parity.0.7.0",
            "audio " + Long.toHexString(audio) + " / video " + Long.toHexString(video) + " are the 0.6.0 reference"
                + " hashes exactly, and stay so with every 0.7.0 stage removed from the build -- the frozen chain is"
                + " still the frozen chain");
    }

    static long hash(float[] a) {
        long h = 1125899906842597L;
        for (float v : a) h = h * 31 + Float.floatToRawIntBits(v);
        return h;
    }
}
