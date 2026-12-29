// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import java.util.Locale;

/**
 * A8-6 "The Six Questions" -- a decision table, not a chatbot.
 *
 * <p>Users ask six things: why is it quiet, dark, stuttering, warm, out of sync, and not Dolby Vision. Each of those has
 * a small set of facts that already exist in this app, and each fact set maps to one sentence and one fix. There is no
 * generation here: every sentence is a constant from the table with measured numbers in it, so the answer can never
 * invent a cause it did not measure.</p>
 */
public final class SixQuestions {

    public static final String FIX_NONE = "none";
    public static final String FIX_EVENING = "evening-mode";
    public static final String FIX_TONE_MAP = "tone-map";
    public static final String FIX_REFRESH = "match-refresh";
    public static final String FIX_SHED = "shed-stage";
    public static final String FIX_AV_SYNC = "subtitle-sync";
    public static final String FIX_DV_FALLBACK = "dv-hdr10";

    public static final String[] QUESTIONS = {
        "Why is it quiet?", "Why is it dark?", "Why does it stutter?", "Why is it warm?",
        "Why is it out of sync?", "Why is it not Dolby Vision?"
    };

    public static final String NOTHING_WRONG = "Nothing in this session matches a known cause.";

    /** The facts the app already has. Nothing here is inferred; every field is measured somewhere else. */
    public static final class Facts {
        public float loudnessLufs = -23f;
        public int contentPeakNits = 1000;
        public int panelNits = 250;
        public boolean toneMapped;
        public int droppedFrames;
        public float p99Ms = 8f;
        public float batteryTempC = 30f;
        public float avOffsetMs;
        public boolean dvTitle;
        public boolean dvShowing;
    }

    public static final class Answer {
        public final int question;
        public final String sentence;
        public final String fix;

        Answer(int question, String sentence, String fix) {
            this.question = question;
            this.sentence = sentence;
            this.fix = fix;
        }
    }

    public static Answer ask(int q, Facts f) {
        switch (q) {
            case 0:
                if (f.loudnessLufs < -27f)
                    return new Answer(q, String.format(Locale.US, "The programme measures %.1f LUFS, which is quiet even for a"
                        + " film at night.", f.loudnessLufs), FIX_EVENING);
                return new Answer(q, NOTHING_WRONG, FIX_NONE);
            case 1:
                if (f.panelNits > 0 && f.contentPeakNits > f.panelNits * 3 / 2)
                    return new Answer(q, String.format(Locale.US, "The title peaks at %d nits and this panel reports %d, so"
                        + " the highlights were folded down%s.", f.contentPeakNits, f.panelNits,
                        f.toneMapped ? " by the tone curve" : ""), FIX_TONE_MAP);
                return new Answer(q, NOTHING_WRONG, FIX_NONE);
            case 2:
                if (f.droppedFrames > 0 || f.p99Ms > 12f)
                    return new Answer(q, String.format(Locale.US, "%d frames were dropped with a p99 frame time of %.1f ms.",
                        f.droppedFrames, f.p99Ms), FIX_REFRESH);
                return new Answer(q, NOTHING_WRONG, FIX_NONE);
            case 3:
                if (f.batteryTempC >= 38f)
                    return new Answer(q, String.format(Locale.US, "The battery is at %.0f C, which is where this phone starts"
                        + " reducing clocks.", f.batteryTempC), FIX_SHED);
                return new Answer(q, NOTHING_WRONG, FIX_NONE);
            case 4:
                if (Math.abs(f.avOffsetMs) > 40f)
                    return new Answer(q, String.format(Locale.US, "Sound is %s ms away from picture.", Math.round(f.avOffsetMs)),
                        FIX_AV_SYNC);
                return new Answer(q, NOTHING_WRONG, FIX_NONE);
            default:
                if (f.dvTitle && !f.dvShowing)
                    return new Answer(q, "This is a Dolby Vision title playing as HDR10, which is the safe fallback.", FIX_DV_FALLBACK);
                return new Answer(q, NOTHING_WRONG, FIX_NONE);
        }
    }

    public static Answer[] all(Facts f) {
        Answer[] a = new Answer[QUESTIONS.length];
        for (int i = 0; i < a.length; i++) a[i] = ask(i, f);
        return a;
    }

    /** True when this sentence came from the table rather than being assembled from arbitrary text. */
    public static boolean fromTable(String sentence) {
        return NOTHING_WRONG.equals(sentence) || sentence.startsWith("The programme measures")
            || sentence.startsWith("The title peaks at") || sentence.startsWith("Sound is")
            || sentence.startsWith("The battery is at") || sentence.startsWith("This is a Dolby Vision title")
            || sentence.matches("\\d+ frames were dropped with a p99 frame time of [0-9.]+ ms\\.");
    }

    private SixQuestions() {
    }
}
