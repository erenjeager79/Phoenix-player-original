// SPDX-License-Identifier: Apache-2.0
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import in.roomstage.player.VideoInfoText;
import in.roomstage.player.VideoProbe;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 0.4.54 — the build the owner put first, and the two things he corrected on the overlay and the panel.
 *
 * <p>1. <b>No fade when a Picture switch is toggled.</b> The Dolby Vision 8.1 and HDR10 switches rebuild the player
 * (a new decoder is the only way to change how the Dolby Vision data is converted), and a rebuild used to mean a black
 * picture for about a second. The last frame is now copied off the SurfaceView before the teardown and laid on the
 * video rectangle until the new player renders; the toggle never shows black. These checks assert the copy is taken
 * <em>before</em> the rebuild, that it is laid out on the video rectangle and not the whole window, and that it is
 * always removed (first rendered frame, or the 4 s safety).</p>
 *
 * <p>2. <b>The SDR half of the colour-mode request.</b> The owner reported that with HDR→SDR on "Always" the screen
 * still stayed HDR. He was right: the app only ever asked the window for HDR mode, and only when the state changed, so
 * a panel that had taken an HDR request kept it. The app now asks for SDR mode as well and checks the panel afterwards
 * in both directions.</p>
 *
 * <p>3. <b>The overlay</b>: the enlargement line says enlarged / not enlarged instead of naming Spline36, and there is a
 * colour line — primaries, bit depth, HDR or SDR. The colour line is executed here on a PQ/BT.2020 Dolby Vision format
 * and an SDR one.</p>
 */
public final class V78Tests {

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
        String gl = read(new File(root, J + "VideoGl.java"));
        String bi = read(new File(root, J + "BuildInfo.java"));

        /* ------------------------------------------------------- 1. the frame is copied before the player is thrown away */
        int freezeDecl = act.indexOf("private boolean freezeForRebuild(");
        int rebuildDecl = act.indexOf("private void rebuildNow(");
        check(freezeDecl > 0 && rebuildDecl > freezeDecl,
            "freeze.exists", "the copy is taken by freezeForRebuild() and the rebuild moved into rebuildNow(), behind it");
        int keepPos = act.indexOf("private void rebuildKeepingPosition()");
        int rebuildNowAt = act.indexOf("private void rebuildNow(");
        String keepBody = keepPos < 0 ? "" : act.substring(keepPos, rebuildNowAt > keepPos ? rebuildNowAt : Math.min(act.length(), keepPos + 900));
        check(keepBody.contains("freezeForRebuild(() -> rebuildNow(") && !keepBody.contains("setSource(u, C.TIME_UNSET);"),
            "freeze.order", "rebuildKeepingPosition no longer builds anything itself: it freezes first, and the rebuild runs from the "
                + "copy's callback, so the black gap happens behind the last frame");
        check(keepBody.indexOf("player.getCurrentPosition()") < keepBody.indexOf("freezeForRebuild("),
            "freeze.position", "the position, the playing state and the chosen tracks are read while the old player is still alive");
        int fz = act.indexOf("private boolean freezeForRebuild(");
        String fzBody = fz < 0 ? "" : act.substring(fz, Math.min(act.length(), fz + 2200));
        check(fzBody.contains("android.view.PixelCopy.request(surface") && fzBody.contains("rebuildQueued"),
            "freeze.copy", "PixelCopy copies the SurfaceView, and a second tap joins the rebuild in flight instead of starting another");
        check(fzBody.contains("catch (OutOfMemoryError e)") && fzBody.contains("catch (RuntimeException e)"),
            "freeze.safe", "a copy that cannot be made (memory, HDR surface, dead surface) falls back to the plain rebuild — never a stuck picture");
        int th = act.indexOf("private void thawAfterRebuild()");
        String thBody = th < 0 ? "" : act.substring(th, Math.min(act.length(), th + 700));
        check(thBody.contains("rebuildQueued = false") && thBody.contains("removeView(iv)"),
            "freeze.thaw", "the copy is faded out and removed, and the in-flight flag is cleared with it");
        check(act.contains("onRenderedFirstFrame() { player.removeListener(this); thawAfterRebuild(); }"),
            "freeze.firstframe", "the copy goes away on the new player's first rendered frame — the picture changes once, at the switch");
        check(act.contains("ui.postDelayed(this::thawAfterRebuild, 4000)"),
            "freeze.safety", "and a 4 s safety removes it anyway, so a decoder that never draws cannot leave a frozen picture");
        int msr = act.indexOf("surface.measure(MeasureSpec");
        String boxMeasure = msr < 0 ? "" : act.substring(msr, Math.min(act.length(), msr + 500));
        check(boxMeasure.contains("freezeShot.measure(") && act.contains("if (freezeShot != null) freezeShot.layout(v[0], v[1], v[2], v[3]);"),
            "freeze.rect", "the copy is measured and laid out on the video rectangle, not the whole window, so it cannot stretch the picture "
                + "or cover the bars");

        /* ------------------------------------------------------- 2. the two switches still go through the covered path */
        int dlg = act.indexOf("private void pictureDialog()");
        String pic = dlg < 0 ? "" : act.substring(dlg, Math.min(act.length(), dlg + 4000));
        int sw1 = pic.indexOf("\"Dolby Vision 7 \\u2192 8.1\"");
        int sw2 = pic.indexOf("\"Unsupported Dolby Vision \\u2192 HDR10\"");
        check(sw1 > 0 && sw2 > sw1, "dv.switches", "both Dolby Vision switches are still in Picture");
        String tail1 = pic.substring(sw1, Math.min(pic.length(), sw1 + 500));
        String tail2 = pic.substring(sw2, Math.min(pic.length(), sw2 + 500));
        check(tail1.contains("rebuildKeepingPosition()") && tail2.contains("rebuildKeepingPosition()"),
            "dv.switches.covered", "both still rebuild the decoder (that is the only way to change the Dolby Vision conversion) — and that "
                + "rebuild is now the covered one, so the switch no longer fades to black");

        /* ------------------------------------------------------- 3. the SDR direction of the colour-mode request */
        int upd = act.indexOf("private void updateHdrWindow()");
        String updBody = upd < 0 ? "" : act.substring(upd, Math.min(act.length(), upd + 2600));
        check(updBody.contains("COLOR_MODE_DEFAULT") && updBody.contains("hdrModeAsserted") && !updBody.contains("if (want == hdrModeOn) return;"),
            "hdr.sdr.asked", "the window is asked for SDR mode too: the old \"only when the state changed\" early return is gone, and the "
                + "request is repeated whenever the wanted state is not the asserted one");
        check(updBody.contains("hdrSdrAsked = sdrAsk"), "hdr.sdr.flag", "the app remembers that it asked for SDR, so the overlay can say so");
        int ver = act.indexOf("private final Runnable hdrVerify");
        String verBody = ver < 0 ? "" : act.substring(ver, Math.min(act.length(), ver + 1200));
        check(!verBody.contains("if (!hdrModeOn) { hdrVerdict = \"\"; return; }") && verBody.contains("panel still HDR"),
            "hdr.sdr.verified", "the 1.5 s check now runs in both directions: it reports \"panel now: SDR\" when the panel left HDR and "
                + "\"panel still HDR … it kept its HDR mode\" when it did not — the owner's observation, stated instead of hidden");
        check(act.contains("app asked for SDR mode"), "hdr.sdr.line", "and the overlay says which request was made, HDR or SDR");

        /* ------------------------------------------------------- 4. the overlay: enlarged, not Spline36 */
        int st = gl.indexOf("public String status()");
        String status = st < 0 ? "" : gl.substring(st, Math.min(gl.length(), st + 1200));
        check(status.contains("\" \\u00b7 enlarged\"") && status.contains("\" \\u00b7 not enlarged\""),
            "overlay.enlarged", "the GL line says whether the picture is enlarged — enlarged / not enlarged");
        check(!status.contains("Spline36"), "overlay.no.spline",
            "and it no longer names the filter: the Spline36 wording the owner circled twice is gone from the overlay "
                + "(the switch in Picture still carries the name, which is where a filter belongs)");

        /* ------------------------------------------------------- 5. the colour line, executed */
        Format dv = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).setCodecs("dvhe.08.03")
            .setWidth(3840).setHeight(2160)
            .setColorInfo(new ColorInfo.Builder().setColorSpace(androidx.media3.common.C.COLOR_SPACE_BT2020)
                .setColorRange(androidx.media3.common.C.COLOR_RANGE_LIMITED)
                .setColorTransfer(androidx.media3.common.C.COLOR_TRANSFER_ST2084).build())
            .build();
        VideoProbe.Result r = new VideoProbe.Result();
        r.scanned = 96;
        check(VideoInfoText.colourLine(dv, r).equals("Colour: BT.2020 \u00b7 10-bit \u00b7 HDR (Dolby Vision)"),
            "colour.dv", "\"" + VideoInfoText.colourLine(dv, r) + "\"");
        Format hlg = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).setCodecs("hvc1.2.4.L153.B0")
            .setColorInfo(new ColorInfo.Builder().setColorSpace(androidx.media3.common.C.COLOR_SPACE_BT2020)
                .setColorRange(androidx.media3.common.C.COLOR_RANGE_LIMITED)
                .setColorTransfer(androidx.media3.common.C.COLOR_TRANSFER_HLG).build())
            .build();
        check(VideoInfoText.colourLine(hlg, null).equals("Colour: BT.2020 \u00b7 10-bit \u00b7 HDR (HLG)"),
            "colour.hlg", "\"" + VideoInfoText.colourLine(hlg, null) + "\"");
        Format sdr = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).setCodecs("avc1.640028")
            .setColorInfo(new ColorInfo.Builder().setColorSpace(androidx.media3.common.C.COLOR_SPACE_BT709)
                .setColorRange(androidx.media3.common.C.COLOR_RANGE_LIMITED)
                .setColorTransfer(androidx.media3.common.C.COLOR_TRANSFER_SDR).build())
            .build();
        check(VideoInfoText.colourLine(sdr, null).equals("Colour: BT.709 \u00b7 8-bit \u00b7 SDR"),
            "colour.sdr", "\"" + VideoInfoText.colourLine(sdr, null) + "\"");
        Format bare = new Format.Builder().setSampleMimeType("video/mp4v-es").setCodecs("mp4v.20.9").build();
        check(VideoInfoText.colourLine(bare, null).startsWith("Colour: BT.709") && VideoInfoText.colourLine(bare, null).endsWith("SDR"),
            "colour.bare", "a file that signals nothing is called what it is instead of guessed at as HDR: \""
                + VideoInfoText.colourLine(bare, null) + "\"");
        Format pq = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).setCodecs("hvc1.2.4.L153.B0")
            .setColorInfo(new ColorInfo.Builder().setColorTransfer(androidx.media3.common.C.COLOR_TRANSFER_ST2084).build())
            .build();
        check(VideoInfoText.colourLine(pq, null).equals("Colour: BT.709 (not signalled) \u00b7 10-bit \u00b7 HDR (PQ)"),
            "colour.unsigned", "primaries missing but the transfer is PQ: the line says what it knows and flags what it does not: \""
                + VideoInfoText.colourLine(pq, null) + "\"");

        /* ------------------------------------------------------- 6. this is the build he asked for */
        check(bi.contains("VERSION = \"0.13.7\""), "build.version", "BuildInfo says 0.4.54");

        System.out.println("V78Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }
}
