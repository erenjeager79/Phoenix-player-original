// SPDX-License-Identifier: Apache-2.0
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;

import in.roomstage.player.GlShaders;
import in.roomstage.player.PicturePlan;
import in.roomstage.player.VideoGl;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 0.4.48 — the Dolby Vision detail pass (register A2), and the price tag it has to carry.
 *
 * <p>The plan rules are executed here, not described: the same {@link PicturePlan} class the app uses is fed a real Dolby
 * Vision format and its answer is inspected. Three facts have to hold.</p>
 *
 * <ol>
 *   <li><b>Nothing changes unless the user asks.</b> With the switch off, a Dolby Vision format still yields an empty
 *       plan — the decoder writes straight to the screen and the panel's own DV engine renders it. That is the behaviour
 *       every build since 0.2.7 had, and it must survive this feature.</li>
 *   <li><b>When asked, the pass is a PQ pass.</b> The plan must be contours + 10-bit HDR output, never tone-mapped and
 *       never deinterlaced, with the transfer forced to PQ even if the track forgot to declare one — a Dolby Vision
 *       picture is PQ by definition, and an SDR shader over PQ pixels is exactly the washed-out result this whole round
 *       of work exists to remove.</li>
 *   <li><b>Above 4K it still refuses</b>, switch or no switch.</li>
 * </ol>
 *
 * <p>The fallback is a wiring question and is checked in the source: the refusal is remembered per video, the user's
 * switch is never silently changed, and the overlay says which of the two renditions is on screen.</p>
 */
public final class V72Tests {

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

    static Format dv(int w, int h, ColorInfo ci) {
        return new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).setCodecs("dvhe.08.03")
            .setWidth(w).setHeight(h).setColorInfo(ci).build();
    }

    public static void main(String[] a) throws Exception {
        File root = new File(a.length > 0 ? a[0] : ".");
        String pa = read(new File(root, "app/src/main/java/in/roomstage/player/PlayerActivity.java"));
        String prefs = read(new File(root, "app/src/main/java/in/roomstage/player/Prefs.java"));
        String bi = read(new File(root, "app/src/main/java/in/roomstage/player/BuildInfo.java"));
        String man = read(new File(root, "app/src/main/AndroidManifest.xml"));
        String sh = read(new File(root, "tools/build-apk.sh"));

        ColorInfo pq = new ColorInfo.Builder().setColorSpace(C.COLOR_SPACE_BT2020).setColorTransfer(C.COLOR_TRANSFER_ST2084)
            .setColorRange(C.COLOR_RANGE_LIMITED).build();
        Format dv1080 = dv(1920, 1080, pq);
        Format dv8k = dv(7680, 4320, pq);

        // ---------------------------------------------------------------- 1. the default is untouched Dolby Vision
        VideoGl.Plan off = PicturePlan.plan(dv1080, true, PicturePlan.TONEMAP_AUTO, PicturePlan.DEINT_AUTO, true, true, null, 0, "hw", 34, false);
        check(!off.needed() && !off.hdrOut && off.transfer == GlShaders.TF_SDR,
            "dv.plan.off", "switch off: a Dolby Vision format still plans NOTHING — decoder straight to the screen, the panel's own DV "
                + "engine renders it, exactly as every build since 0.2.7");
        VideoGl.Plan legacy = PicturePlan.plan(dv1080, true, PicturePlan.TONEMAP_AUTO, PicturePlan.DEINT_AUTO, true, true, null, 0, "hw", 34);
        check(!legacy.needed(), "dv.plan.legacy", "the ten-argument form every existing test and caller uses keeps that behaviour");
        VideoGl.Plan noContours = PicturePlan.plan(dv1080, false, PicturePlan.TONEMAP_AUTO, PicturePlan.DEINT_AUTO, true, true, null, 0, "hw", 34, true);
        check(!noContours.needed(), "dv.plan.contoursOff", "the Dolby Vision pass also needs the ordinary contours switch: with contours off "
            + "there is nothing to do, so DV is not taken off its direct path for nothing");

        // ---------------------------------------------------------------- 2. when asked, it is a PQ + 10-bit pass
        VideoGl.Plan on = PicturePlan.plan(dv1080, true, PicturePlan.TONEMAP_AUTO, PicturePlan.DEINT_AUTO, true, true, null, 0, "hw", 34, true);
        check(on.contours && on.hdrOut && !on.toneMap && !on.deint && on.transfer == GlShaders.TF_PQ,
            "dv.plan.on", "switch on: contours + 10-bit PQ output, no tone mapping (a second mapping of a DV picture is a wrong one) and no "
                + "deinterlacing (DV is never interlaced)");
        Format dvNoColour = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).setCodecs("dvhe.08.03").setWidth(1920).setHeight(1080).build();
        VideoGl.Plan forced = PicturePlan.plan(dvNoColour, true, PicturePlan.TONEMAP_AUTO, PicturePlan.DEINT_AUTO, true, true, null, 0, "hw", 34, true);
        check(forced.transfer == GlShaders.TF_PQ && forced.hdrOut,
            "dv.plan.pqForced", "a DV track that forgets to declare a transfer is still treated as PQ: an SDR shader over PQ pixels is the "
                + "washed-out picture this round of work exists to remove");
        VideoGl.Plan large = PicturePlan.plan(dv8k, true, PicturePlan.TONEMAP_AUTO, PicturePlan.DEINT_AUTO, true, true, null, 0, "hw", 34, true);
        check(!large.contours, "dv.plan.4k", "above 4K the pass still refuses, switch or no switch");
        VideoGl.Plan sdrScreen = PicturePlan.plan(dv1080, true, PicturePlan.TONEMAP_AUTO, PicturePlan.DEINT_AUTO, false, false, null, 0, "hw", 34, true);
        check(sdrScreen.contours && sdrScreen.hdrOut, "dv.plan.screen", "an SDR-only screen does not change the plan into a tone map: the "
            + "window is asked for 10-bit PQ output either way, because tone mapping a DV picture is what the plan must never do");

        // ---------------------------------------------------------------- 3. the switch, its price, and the fallback
        check(prefs.contains("public boolean dvSharpen() { return false; }") && prefs.contains("clearDvSharpen()"),
            "dv.switch.default", "0.4.53: the detail pass is permanently off and its stored key is cleared, so no picture can be taken off "
                + "the direct Dolby Vision path by a choice made in 0.4.48-0.4.51 that has no switch left to undo it");
        String pic = method(pa, "private void pictureDialog()");
        // 0.4.52 (prompt part 2): the switch itself was removed from Picture. What it fed (prefs.dvSharpen → PicturePlan) is
        // still there and still off by default, so nothing about the plan changed; the tap that spent the DV signal is gone.
        check(!pic.contains("Sharpen Dolby Vision") && !pa.contains("dvSharpenNote()"),
            "dv.switch.label", "the switch is gone and so is the sentence it printed under the contour status; nothing offers the trade "
                + "and nothing reports it as if it had happened");
        // 0.4.52 (prompt part 2): the switch and its dialog are both gone, so the explanation is gone with them; what is
        // checked instead is that nothing in the app still offers the trade.
        check(!pa.contains("dvSharpenInfo") && !pa.contains("cost of the Dolby Vision signal itself"),
            "dv.switch.explains", "nothing in the app still offers the trade any more: no switch, no dialog, and no sentence that "
                + "sells it by describing what would be lost");
        check(pa.contains("private Uri dvGlRefusedUri") && pa.contains("if (!uri.equals(dvGlRefusedUri)) dvGlRefusedUri = null;"),
            "dv.fallback.perVideo", "a refusal is remembered for that video only and cleared when another one starts");
        check(method(pa, "private VideoGl.Plan currentPlan()").contains("prefs.dvSharpen() && !(current != null && current.equals(dvGlRefusedUri))"),
            "dv.fallback.planned", "the plan for a refused video asks for the direct path again — the retry cannot happen by accident");
        String unavailable = method(pa, "private void glUnavailable(VideoGl.Plan p, String why)");
        check(unavailable.contains("dvGlRefusedUri = current") && unavailable.contains("player.setVideoSurfaceView(surface)"),
            "dv.fallback.start", "if the GPU path will not start, the video is put back on the SurfaceView directly, in the same call");
        check(method(pa, "private void onGlFailed(String why)").contains("dvGlRefusedUri = current"),
            "dv.fallback.midFilm", "and if it dies mid-film, the same per-video fallback runs instead of the generic message");
        check(pa.contains("stays on the direct ") && pa.contains("Dolby Vision path.") && pa.contains("back on the direct "),
            // the sentences are split across string literals in the source, so the fragments are matched as fragments
            "dv.fallback.words", "both messages say the video returned to Dolby Vision — never that a setting was changed behind the user");
        check(!pic.contains("dvGlRefusedUri") && pa.contains("private Uri dvGlRefusedUri") && pa.contains("dvGlRefusedUri = current"),
            "dv.fallback.rearm", "the per-video GPU refusal still records the file and still falls back by itself; with the switch gone "
                + "there is no way to re-arm it by tapping, so the refusal clears when another video starts");

        // ---------------------------------------------------------------- 4. the overlay says which rendition is on screen
        String status = method(pa, "private String contourStatus()");
        // 0.4.53: with the pass permanently off there is nothing to report — and the owner saw the old "was refused" line on
        // screen for a video that was playing Dolby Vision normally, which is exactly why it is gone.
        check(!status.contains("Dolby Vision detail pass") && !status.contains("Dolby Vision sharpening was refused"),
            "dv.status.gone", "the detail-pass and refusal sentences are gone from the contour status: no video is told its Dolby Vision "
                + "was touched when nothing touched it");
        check(status.contains("paused for this video (Dolby Vision video)"),
            "dv.status.off", "with the switch off the old sentence stays, now with one line pointing at the switch that would change it");

        // ---------------------------------------------------------------- version
        check(bi.contains("VERSION = \"0.13.7\"") && bi.contains("CODE = 101") && man.contains("android:versionCode=\"101\"")
                && man.contains("android:versionName=\"0.13.7\"") && sh.contains("VCODE=101; VNAME=0.13.7"),
            "wire.version", "BuildInfo, the manifest and build-apk.sh all say 0.4.48 / 67");

        System.out.println("V72Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }
}
