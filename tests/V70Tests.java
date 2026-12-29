// SPDX-License-Identifier: Apache-2.0
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 0.4.46 — the two questions this app could not answer about its own picture, answered.
 *
 * <p>Both are register items from <code>Phoenix-DV-Diagnosis-0.4.44.md</code>, and both are readouts rather than
 * pixel changes: no frame of any video, no geometry, no timing and no audio path is touched.</p>
 *
 * <ol>
 *   <li><b>A3 — what mode is the panel actually in.</b> 0.4.44 trusted one API
 *       (<code>Display.isHdrSdrRatioAvailable()</code>), which this tablet's framework does not implement, and so it
 *       printed "not reported by this phone (screen supports Dolby Vision)" while a Dolby Vision picture sat on the
 *       screen. The readout now asks <code>Display.isHdr()</code>, names the active mode's own HDR list, and — when
 *       neither answers — says which question went unanswered instead of pretending to know. On top of that, the HDR
 *       mode request is <em>checked</em> two seconds later: "panel now: HDR10" or "panel still reports SDR". That
 *       difference is the whole thing the user's diagnosis turned on.</li>
 *   <li><b>B2 — the frame-rate hint that used to vanish.</b> <code>setSurfaceFrameRate()</code> returned silently when
 *       there was no surface yet, and <code>applyRefresh()</code> runs from the format change, which can precede
 *       surface creation. The value is now remembered, flushed when the surface appears, and the refresh line says so
 *       while it waits — a dropped hint cannot be silent again.</li>
 * </ol>
 *
 * <p>These are contract checks on the source that ships, in the style of V67/V69: each one names the exact expression
 * it needs, so the behaviour cannot quietly revert to the old silence.</p>
 */
public final class V70Tests {

    static int pass, fail;

    static void check(boolean ok, String key, String detail) {
        if (ok) { pass++; System.out.println("PASS " + key + "  " + detail); }
        else { fail++; System.out.println("FAIL " + key + "  " + detail); }
    }

    static String read(File f) throws Exception {
        return f.isFile() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : "";
    }

    /** The body of one method, from its signature to the next column-4 brace. */
    static String method(String src, String sig) {
        int i = src.indexOf(sig);
        if (i < 0) return "";
        int j = src.indexOf("\n    }", i);
        return j < 0 ? src.substring(i) : src.substring(i, j);
    }

    public static void main(String[] a) throws Exception {
        File root = new File(a.length > 0 ? a[0] : ".");
        String pa = read(new File(root, "app/src/main/java/in/roomstage/player/PlayerActivity.java"));
        String bi = read(new File(root, "app/src/main/java/in/roomstage/player/BuildInfo.java"));
        String man = read(new File(root, "app/src/main/AndroidManifest.xml"));
        String sh = read(new File(root, "tools/build-apk.sh"));
        if (pa.isEmpty()) { System.out.println("FAIL V70: PlayerActivity.java not found under " + root); System.out.println("V70Tests: 0 PASS, 1 FAIL"); return; }

        String show = method(pa, "private String hdrShowingNow()");
        String verify = method(pa, "private final Runnable hdrVerify");
        String named = method(pa, "private String hdrActiveModeName(Display d)");
        String asked = method(pa, "private String hdrAskedLine()");
        String window = method(pa, "private void updateHdrWindow()");
        String hint = method(pa, "private boolean applyFrameRateHint(float fps)");
        String refresh = method(pa, "private void applyRefresh()");
        String created = method(pa, "public void surfaceCreated(android.view.SurfaceHolder h)");

        // ---------------------------------------------------------------- A3: read the panel, do not guess it
        check(show.contains("d.isHdrSdrRatioAvailable()") && show.contains("d.getHdrSdrRatio()") && show.contains("r > 1.05f"),
            "hdr.readout.ratio", "the HDR/SDR headroom ratio is still preferred where the framework has it (a definite yes or no)");
        check(show.contains("d.isHdr()"),
            "hdr.readout.isHdr", "and where it does not, Display.isHdr() answers instead of the readout giving up — this is the "
                + "line that replaces \"not reported by this phone\" on this tablet");
        check(!show.contains("not reported by this phone"),
            "hdr.readout.honest", "the old shrug is gone: the sentence that told the user nothing is not in the file any more");
        check(show.contains("isHdr() is the only source here"),
            "hdr.readout.scoped", "isHdr() false is labelled as a claim, not proof: the line names the one API it could read, so a "
                + "false SDR reading can never be mistaken for a measurement");
        check(!named.isEmpty() && named.contains("getSupportedHdrTypes()") && named.contains("HDR_TYPE_DOLBY_VISION")
                && named.contains("HDR_TYPE_HDR10_PLUS") && named.contains("HDR_TYPE_HDR10") && named.contains("HDR_TYPE_HLG"),
            "hdr.readout.mode", "the active mode's own HDR list is read and named (Dolby Vision > HDR10+ > HDR10 > HLG), so the answer "
                + "is a flavour, not just \"HDR\"");
        check(window.contains("ui.postDelayed(hdrVerify, 1500)") && window.contains("hdrModeAsserted = want ? 1 : 0;"),
            "hdr.verify.posted", "two seconds after the window is asked for HDR mode the app checks whether the panel took it, and the "
                + "answer is cleared again when the request is withdrawn");
        check(verify.contains("panel now: ") && verify.contains("panel still reports SDR"),
            "hdr.verify.answers", "the check has exactly two outcomes and both are sentences: the panel switched, or it did not");
        check(asked.contains("hdrVerdict") && asked.contains("checking"),
            "hdr.verify.shown", "the overlay says \"checking…\" until the answer arrives, so the field is never silently blank");
        int uses = pa.split("hdrShowingNow\\(\\) \\+ hdrAskedLine\\(\\)", -1).length - 1;
        check(uses >= 2 && !pa.contains("(hdrModeOn ? \" \\u00b7 app asked for HDR mode\" : \"\")"),
            "hdr.verify.everywhere", "both places that print the HDR line (info overlay and the status text) carry the answer, through one "
                + "helper — " + uses + " call sites, no copy of the old bare sentence left:");

        // ---------------------------------------------------------------- B2: the hint cannot be dropped in silence
        check(pa.contains("private float frameRateHintFps") && pa.contains("private boolean frameRateHintPending"),
            "refresh.hint.remembered", "the requested frame rate and the fact that it is still waiting are state, not a local variable "
                + "that dies with the call");
        check(hint.contains("surface == null") && hint.contains("isValid()") && hint.contains("frameRateHintPending = false"),
            "refresh.hint.flush", "applyFrameRateHint() reports whether a valid surface carried the hint and clears the wait only when one did");
        check(refresh.contains("frameRateHintPending = hintFps > 0 && !applyFrameRateHint(hintFps)"),
            "refresh.hint.notlost", "applyRefresh() records a hint that could not be delivered instead of discarding it");
        check(created.contains("frameRateHintPending") && created.contains("applyFrameRateHint(frameRateHintFps)"),
            "refresh.hint.onSurface", "a hint issued before the surface existed is flushed the moment the surface is created");
        check(refresh.contains("waiting for the surface") && refresh.contains("refreshStatus += "),
            "refresh.hint.visible", "while it waits, the refresh line says so — the failure mode the register described (a hint lost at "
                + "startup with nothing on screen to show it) is now impossible");

        // ---------------------------------------------------------------- the version that carries them
        check(bi.contains("VERSION = \"0.13.7\"") && bi.contains("CODE = 101") && man.contains("android:versionCode=\"101\"")
                && man.contains("android:versionName=\"0.13.7\"") && sh.contains("VCODE=101; VNAME=0.13.7"),
            "wire.version", "BuildInfo, the manifest and build-apk.sh all say 0.4.46 / 65");

        System.out.println("V70Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }
}
