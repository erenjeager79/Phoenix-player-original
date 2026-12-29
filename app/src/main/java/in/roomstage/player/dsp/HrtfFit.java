// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.dsp;

import java.util.Locale;

/**
 * A1-4 HRTF fit by ear: three questions, one deterministic profile.
 *
 * The SADIE D1 grid is fixed (24 azimuths x 13 elevations) and frozen. What differs between listeners is not
 * the grid but which cell feels right: elevation, how wide the head is, and how bright the front is. So the test
 * does not resample the grid, it picks three axes of the existing renderer:
 *
 *   elevation bias  -10..+10 deg  (Q1: where does a centred voice seem to come from)
 *   width           0.72..1.28    (Q2: does the image feel too wide or too narrow)
 *   trim            -3..+3 dB     (Q3: is the front too quiet or too loud against the surrounds)
 *
 * The 0.5.0 axes were +/-6 deg, 0.85..1.15 and +/-2 dB. Measured, that was 0.2 dB of surround change and 2 dB of
 * level: technically present, below the threshold of noticing, which is a broken feature however well it tests.
 * The axes below are the smallest that are clearly audible on the fold path and the binaural path.
 *
 * 3 x 3 x 3 = 27 answer sets, each mapped to exactly one profile, by construction, with no lookup table to
 * drift out of date. The profile round-trips through a single settings string.
 */
public final class HrtfFit {

    /** Question texts, so the UI and the test agree on what was asked. */
    public static final String[] QUESTIONS = {
            "A centred voice sounds:",
            "The image feels:",
            "The front feels:"
    };

    public static final String[] ANSWERS = {"0", "1", "2"};

    /**
     * The three answers to each question, as the listener actually hears them. In 0.5.0 the dialog showed
     * "first / second / third", which is not a question -- nobody can answer it, so A1-4 was unreachable in
     * practice even though the profile code worked. These labels are the words in {@link #QUESTIONS}, and the UI
     * shows them verbatim, so the test and the screen cannot drift apart.
     */
    public static final String[][] OPTIONS = {
            {"Sounds high", "Sounds level", "Sounds low"},
            {"Too wide", "Just right", "Too narrow"},
            {"Front too quiet", "Just right", "Front too loud"}
    };

    public static final class Preset {
        public final float elevBiasDeg;
        public final float width;
        public final float trimDb;

        Preset(float elevBiasDeg, float width, float trimDb) {
            this.elevBiasDeg = elevBiasDeg;
            this.width = width;
            this.trimDb = trimDb;
        }

        public String name() {
            return "Elev " + Math.round(elevBiasDeg) + " deg / width " + width + " / trim " + trimDb + " dB";
        }

        @Override
        public String toString() {
            return encode(this);
        }
    }

    private HrtfFit() {
    }

    /** Nearest elevation bias, degrees. */
    public static float elevBias(int q1) {
        check(q1);
        return q1 == 0 ? 10f : q1 == 2 ? -10f : 0f;
    }

    /** Width multiplier. */
    public static float width(int q2) {
        check(q2);
        return q2 == 0 ? 0.72f : q2 == 2 ? 1.28f : 1f;
    }

    /** Trim in dB. */
    public static float trim(int q3) {
        check(q3);
        return q3 == 0 ? 3f : q3 == 2 ? -3f : 0f;
    }

    /** The one deterministic mapping. Same answers in, same preset out, forever. */
    public static Preset choose(int q1, int q2, int q3) {
        return new Preset(elevBias(q1), width(q2), trim(q3));
    }

    /** 0..26, the canonical id of an answer set. */
    public static int id(int q1, int q2, int q3) {
        return q1 * 9 + q2 * 3 + q3;
    }

    public static Preset byId(int id) {
        if (id < 0 || id > 26) throw new IllegalArgumentException("id out of range: " + id);
        return choose(id / 9, (id % 9) / 3, id % 3);
    }

    public static String encode(Preset p) {
        return "FIT1," + p.elevBiasDeg + "," + p.width + "," + p.trimDb;
    }

    /** Returns null for anything that is not a profile this version wrote. */
    public static Preset decode(String s) {
        if (s == null) return null;
        String[] a = s.split(",");
        if (a.length != 4 || !"FIT1".equals(a[0])) return null;
        try {
            float e = Float.parseFloat(a[1]);
            float w = Float.parseFloat(a[2]);
            float t = Float.parseFloat(a[3]);
            if (!Float.isFinite(e) || !Float.isFinite(w) || !Float.isFinite(t)) return null;
            if (e < -10f || e > 10f || w < 0.72f || w > 1.28f || t < -3f || t > 3f) return null;
            return new Preset(e, w, t);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /** The profile used when nobody has taken the test: neutral, and identical to 0.4.54 behaviour. */
    public static Preset neutral() {
        return new Preset(0f, 1f, 0f);
    }

    public static boolean isNeutral(Preset p) {
        return p == null || (p.elevBiasDeg == 0f && p.width == 1f && p.trimDb == 0f);
    }

    /**
     * Writes a profile into a scene, using only parameters the frozen renderer already obeys: width (0..1),
     * trim (-18..0 dB) and the elevation of every source. The neutral profile leaves a freshly built Scene.movie
     * exactly as it was, so choosing nothing is bit-identical to 0.4.54.
     */
    public static void apply(in.roomstage.cinema.Scene s, Preset p) {
        if (s == null) return;
        Preset q = p == null ? neutral() : p;
        s.width = in.roomstage.cinema.Scene.clamp(0.8f * q.width, 0f, 1f);
        s.trim = in.roomstage.cinema.Scene.clamp(-6f + q.trimDb, -18f, 0f);
        if (q.elevBiasDeg == 0f) return;
        int l = in.roomstage.cinema.Scene.LISTENER;
        for (int i = 0; i < s.x.length; i++) {
            if (i == l) continue;
            double dx = s.x[i] - s.x[l], dy = s.y[i] - s.y[l], dz = s.z[i] - s.z[l];
            double r = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (r < 1e-6) continue;
            double az = Math.atan2(-dx, dz);
            double el = Math.atan2(dy, Math.hypot(dx, dz)) + Math.toRadians(q.elevBiasDeg);
            el = Math.max(Math.toRadians(-80), Math.min(Math.toRadians(80), el));
            double horizontal = r * Math.cos(el);
            s.x[i] = s.x[l] + (float) (-horizontal * Math.sin(az));
            s.z[i] = s.z[l] + (float) (horizontal * Math.cos(az));
            s.y[i] = s.y[l] + (float) (r * Math.sin(el));
        }
    }

    /** One line a person can read back: what the three axes were set to. */
    public static String describe(Preset p) {
        Preset q = p == null ? neutral() : p;
        return String.format(Locale.US, "elevation %+.0f\u00b0, width %.2f, trim %+.1f dB",
                q.elevBiasDeg, q.width, q.trimDb);
    }

    /**
     * The audible form of a profile: two short band-limited bursts ({@link Audition}), so the three axes can be heard
     * the listener is actually wearing before anything is saved.
     *
     * <p>The bursts are real headphone cues, not a beep: two independent noise sources are cross-fed by an amount
     * set by {@link #width} (narrow image = high cross-feed = high L/R correlation), the pair is tilted by
     * {@link #elevBiasDeg} (raising the source brightens it, lowering it darkens it), and the front burst carries
     * {@link #trimDb}. The first burst is the front image, the second is the width cue. Deterministic: same seed,
     * same samples, so the test can measure exactly what the listener hears.</p>
     */
    public static final int PREVIEW_MS = Audition.FIT_MS;

    public static float[] preview(Preset p, int sampleRate) {
        return Audition.fit(p, sampleRate);
    }

    private static void check(int q) {
        if (q < 0 || q > 2) throw new IllegalArgumentException("answer out of range: " + q);
    }
}
