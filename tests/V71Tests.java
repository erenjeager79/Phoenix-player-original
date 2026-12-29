// SPDX-License-Identifier: Apache-2.0
import in.roomstage.player.DisplayRefresh;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 0.4.47 — the build the tablet's own screenshot asked for.
 *
 * <p>The 0.4.46 report read, verbatim: <code>24.000 fps → 48 Hz requested · the system kept 90 Hz (not a multiple: some
 * judder; the phone ignores app requests; even for this video: 48 Hz or 120 Hz or 144 Hz, if the phone's display
 * settings offer it)</code> and <code>showing HDR now: yes: panel reports HDR (Dolby Vision mode)</code>. Two things
 * follow, and both are in this build:</p>
 *
 * <ol>
 *   <li><b>the phone ignores the app's rate request, so asking for a nearer even rate would change nothing</b> — the
 *       escalation has to be to a mode the vendor actually offers. {@link DisplayRefresh#pickHighest} is real arithmetic
 *       and is tested here with the tablet's own numbers (24.000 and 23.976 fps against 60/90/120/144 Hz), not asserted as
 *       a string.</li>
 *   <li><b>the overlay could say the panel reports HDR but not whether the app had asked</b> — every branch of
 *       {@code updateHdrWindow()}'s condition now has its own sentence, and if none of them is the cause the request is
 *       made on the spot instead of being silently believed.</li>
 * </ol>
 */
public final class V71Tests {

    static int pass, fail;

    static void check(boolean ok, String key, String detail) {
        if (ok) { pass++; System.out.println("PASS " + key + "  " + detail); }
        else { fail++; System.out.println("FAIL " + key + "  " + detail); }
    }

    static String read(File f) throws Exception {
        return f.isFile() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : "";
    }

    static String method(String src, String sig) {
        int i = src.indexOf(sig);
        if (i < 0) return "";
        int j = src.indexOf("\n    }", i);
        return j < 0 ? src.substring(i) : src.substring(i, j);
    }

    static final float[] TAB = {60f, 90f, 120f, 144f}; // a typical tablet mode list, 90 Hz included

    public static void main(String[] a) throws Exception {
        File root = new File(a.length > 0 ? a[0] : ".");
        String pa = read(new File(root, "app/src/main/java/in/roomstage/player/PlayerActivity.java"));
        String bi = read(new File(root, "app/src/main/java/in/roomstage/player/BuildInfo.java"));
        String man = read(new File(root, "app/src/main/AndroidManifest.xml"));
        String sh = read(new File(root, "tools/build-apk.sh"));

        // ---------------------------------------------------------------- the arithmetic, on the tablet's numbers
        check(DisplayRefresh.pick(24.0f, TAB) == 2 && Math.abs(TAB[DisplayRefresh.pick(24.0f, TAB)] - 120f) < .01f,
            "refresh.pick.lowest", "24.000 fps still asks for the LOWEST exact multiple first (120 Hz), because that is the battery-cheap "
                + "correct answer when a phone honours it");
        check(DisplayRefresh.pickHighest(24.0f, TAB) == 3 && Math.abs(TAB[DisplayRefresh.pickHighest(24.0f, TAB)] - 144f) < .01f,
            "refresh.pick.highest24", "and the second ask is the highest exact multiple: 24.000 fps → 144 Hz (6 refreshes per frame)");
        check(Math.abs(TAB[DisplayRefresh.pickHighest(23.976f, TAB)] - 144f) < .01f,
            "refresh.pick.highest23976", "23.976 fps → 144 Hz too: 6 × 23.976 = 143.86, inside the 0.6 % tolerance, so one repeated "
                + "refresh every ~1000 s instead of every 0.27 s at 90 Hz");
        check(DisplayRefresh.pickHighest(50f, new float[]{60f, 90f, 144f}) < 0,
            "refresh.pick.highestNone", "with no multiple on offer it returns -1 and the app keeps the verdict instead of thrashing "
                + "through modes");
        check(!DisplayRefresh.isEven(24.0f, 90f) && DisplayRefresh.isEven(24.0f, 120f) && DisplayRefresh.isEven(24.0f, 144f),
            "refresh.isEven", "90 Hz for a 24.000 fps film is not even (3.75 refreshes per frame — the judder in the screenshot), "
                + "while 120 and 144 are");
        check(!DisplayRefresh.isEven(24.0f, 30f) && DisplayRefresh.isEven(23.976f, 120f),
            "refresh.isEvenBounds", "below the 45 Hz floor and inside it behave the same way the first ask uses, so the retry can never "
                + "disagree with the request about what \"even\" means");

        // ---------------------------------------------------------------- the escalation is wired, once
        String verify = method(pa, "private final Runnable refreshVerify");
        String esc = method(pa, "private void escalateRefresh(Display d, float now)");
        String refresh = method(pa, "private void applyRefresh()");
        check(verify.contains("escalateRefresh(d, now)"),
            "refresh.escalate.wired", "the verification pass escalates when the phone kept a rate that is not a multiple");
        // 0.4.52 (prompt part 5): the escalation no longer asks for a HIGHER mode — that is where "24.000 fps -> 144 Hz
        // requested" came from while the panel sat at 48 Hz, which is already right for a 24.000 fps film.
        check(esc.contains("if (refreshRetried) return;") && !esc.contains("pickHighest"),
            "refresh.escalate.once", "one retry per video and no escalation to a higher mode — no loop, no mode thrash");
        check(esc.contains("refreshTarget(refreshFps)") && esc.contains("asked again (the panel is at"),
            "refresh.escalate.same", "the retry re-asserts the SAME target (2x the film), and says so in one line");
        String df = read(new File(root, "app/src/main/java/in/roomstage/player/DisplayRefresh.java")); // 0.4.52: the table lives where it can be tested
        check(df.contains("public static float target(float fps)") && df.contains("if (t <= 48f) return 48f;")
                && df.contains("if (t <= 50f) return 50f;") && df.contains("return 60f;"),
            "refresh.target.table", "24/23.976 -> 48, 25 -> 50, 30/29.97 -> 60, and nothing above 60 whatever the panel offers");
        check(refresh.contains("refreshRetried = false"), "refresh.escalate.reset", "a new video gets its own first ask and its own single retry");

        // ---------------------------------------------------------------- the escape hatch when the vendor caps the app
        String disp = method(pa, "private void displayDialog()");
        check(disp.contains("this::openDisplaySettings") && method(pa, "private void openDisplaySettings()").contains("ACTION_DISPLAY_SETTINGS"),
            "refresh.settings.hatch", "long-pressing the match switch opens the phone's own display page: when HyperOS/MIUI caps an app's "
                + "rate, no request from inside the app can win and the user needs the page where the cap lives");
        check(disp.contains("high-refresh-rate list") && disp.contains("3.75 refreshes per frame"),
            "refresh.settings.text", "and the dialog says the measured case in the phone's own terms (24.000 fps at 90 Hz), instead of "
                + "a generic \"try the settings\"");

        // ---------------------------------------------------------------- the HDR request now explains itself
        String why = method(pa, "private String hdrAskWhy()");
        String[] branches = {
            "nothing has been decoded yet", "this video is not HDR", "this screen lists no HDR10/HLG", // 0.4.52: no switch any more
            "the decoder is tone-mapping to SDR", "the app's own stage is tone-mapping to SDR"};
        boolean allWhy = true;
        for (String b : branches) if (!why.contains(b)) { allWhy = false; System.out.println("  missing reason: " + b); }
        check(allWhy, "hdr.ask.everyReason", "each branch of the HDR-mode condition has its own sentence, so a screenshot can settle why the "
            + "request did or did not happen");
        check(why.contains("ui.post(PlayerActivity.this::updateHdrWindow)") && why.contains("asking now (the request had been missed)"),
            "hdr.ask.selfHeal", "if every condition passes and it still was not asked, the app asks on the spot and says so — a missed "
                + "request becomes visible and corrects itself instead of surviving as a quiet wrong answer");
        check(pa.contains("s.row(\"HDR mode request\", hdrAskWhy())") && pa.contains("\"HDR mode request: \""),
            "hdr.ask.shown", "the reason is printed in both places the HDR line is printed (info overlay and the status text)");
        check(method(pa, "private String hdrAskWhy()").contains("asked for HDR \\u00b7 "),
            "hdr.ask.asked", "when it was asked, the same row carries the panel's answer, so \"asked\" and \"what came back\" are one line");

        // ---------------------------------------------------------------- version
        check(bi.contains("VERSION = \"0.13.7\"") && bi.contains("CODE = 101") && man.contains("android:versionCode=\"101\"")
                && man.contains("android:versionName=\"0.13.7\"") && sh.contains("VCODE=101; VNAME=0.13.7"),
            "wire.version", "BuildInfo, the manifest and build-apk.sh all say 0.4.47 / 66");

        System.out.println("V71Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }
}
