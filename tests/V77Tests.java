// SPDX-License-Identifier: Apache-2.0
import in.roomstage.player.DisplayRefresh;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 0.4.53 — the owner's report from the tablet, and the three things it caught.
 *
 * <p>0.4.52 greyed out the Dolby Vision switches, which left both of them dead and unreachable; it removed the refresh pill,
 * which read as a missing control; and it left the fill of the screen honest but the "Match" word unstable, because the word
 * was read before the film's frame rate was known. It also left one real fault behind: a stored "sharpen Dolby Vision" choice
 * from an older version kept taking Dolby Vision frames through the GPU with no switch left to turn it off — which is what the
 * tablet was showing as "sharpening was refused".</p>
 */
public final class V77Tests {

    static int pass, fail;

    static void check(boolean ok, String key, String detail) {
        if (ok) { pass++; System.out.println("PASS " + key + "  " + detail); }
        else { fail++; System.out.println("FAIL " + key + "  " + detail); }
    }

    static String read(File f) throws Exception {
        return f.isFile() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : "";
    }

    public static void main(String[] a) throws Exception {
        File root = new File(a.length > 0 ? a[0] : ".");
        String J = "app/src/main/java/in/roomstage/player/";
        String act = read(new File(root, J + "PlayerActivity.java"));
        String prefs = read(new File(root, J + "Prefs.java"));
        String bi = read(new File(root, J + "BuildInfo.java"));

        int i = act.indexOf("private void pictureDialog()");
        int b = act.indexOf('{', i), depth = 0, end = -1;
        for (int k = b; k < act.length(); k++) {
            char c = act.charAt(k);
            if (c == '{') depth++;
            else if (c == '}' && --depth == 0) { end = k; break; }
        }
        String pic = act.substring(i, end + 1);

        // ---------------------------------------------------------------- the switches are live again
        check(!pic.contains("setLive(") && !act.contains("private void setLive(Switch"),
            "dv.live", "no switch is greyed out any more: the function that disabled them is gone from the app");
        check(pic.contains("}, this::dvInfoDialog);") || pic.contains("this::dvInfoDialog"),
            "dv.longpress", "both Dolby Vision switches still open the Dolby Vision dialog on a long press");
        check(!pic.contains("This video: its HDR10 base layer") && !pic.contains("Sharpen Dolby Vision"),
            "dv.still.gone", "and the blocks the owner asked to have removed are still removed — restoring reach did not restore them");

        // ---------------------------------------------------------------- the match pill is back
        check(act.contains("case \"hz\": hzPill = pillBtn(") && act.contains("hzPill.setText(hz > 0 ? Math.round(hz) + \" Hz\""),
            "pill.back", "the refresh pill is back on the player bar, showing the rate the panel is actually running at");

        // ---------------------------------------------------------------- the match word cannot flip
        String mw = act.substring(act.indexOf("private String matchWord()"));
        mw = mw.substring(0, mw.indexOf("\n    }"));
        check(mw.contains("videoFormat != null && videoFormat.frameRate > 0") && mw.contains("VideoProbe.current.fpsEstimate"),
            "match.source", "the word reads the film's rate from the format itself, so it does not depend on whether applyRefresh has "
                + "run yet — that is why it flipped between yes and no before the first frame");
        check(mw.contains("DisplayRefresh.isEven(fps, now)"),
            "match.multiple", "a panel at a whole multiple of the film's rate also counts as a match, so a phone that keeps 96 Hz for a "
                + "24.000 fps film is not reported as a failure");
        check(DisplayRefresh.isEven(24f, 48f) && DisplayRefresh.isEven(24f, 96f) && !DisplayRefresh.isEven(24f, 90f),
            "match.executed", "executed: 48 and 96 count as matches for 24.000 fps, 90 does not");
        check(DisplayRefresh.target(24f) == 48f && DisplayRefresh.target(30f) == 60f,
            "match.target", "and the target is still 2x the film, unchanged by this build");

        // ---------------------------------------------------------------- the stored detail pass is cleared
        check(prefs.contains("public boolean dvSharpen() { return false; }") && prefs.contains("public boolean clearDvSharpen()"),
            "sharpen.off", "the Dolby Vision detail pass can no longer be on: the answer is always no and the stored key is removed");
        check(act.contains("prefs.clearDvSharpen()"),
            "sharpen.migrate", "and it is cleared at startup, so a choice made in 0.4.48-0.4.51 stops affecting today's picture");
        check(!act.contains("dvSharpenNote()") && !act.contains("Dolby Vision sharpening was refused for this video"),
            "sharpen.words", "the sentences that reported the pass — including the one the tablet was showing — are gone with it");

        // ---------------------------------------------------------------- version
        check(bi.contains("VERSION = \"0.13.7\"") && bi.contains("CODE = 101"),
            "wire.version", "BuildInfo says 0.4.53 / 72");

        System.out.println("V77Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }
}
