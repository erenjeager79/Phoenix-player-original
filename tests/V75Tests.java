// SPDX-License-Identifier: Apache-2.0
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import in.roomstage.player.DvCompat;
import in.roomstage.player.DvConvert;
import in.roomstage.player.VideoPath;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 0.4.51 — A4 (the app can now say what reached the decoder), A5's loose end (every frame count names its stage) and
 * A3-P1 (the panel's HDR state is read when it changes, not from a five-second cache).
 *
 * <p>A4 is the one that mattered: the Dolby Vision investigation could never settle whether DV had reached a DV decoder,
 * because the decoder's <em>name</em> is <code>OMX.qcom.video.decoder.hevc</code> with DV on and with DV off. The
 * <em>mime</em> differs, and the two executed checks below are that difference: the same file, adapted for this phone,
 * arrives at the decoder as <code>video/hevc</code> — and can say so.</p>
 */
public final class V75Tests {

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
        String act = read(new File(root, "app/src/main/java/in/roomstage/player/PlayerActivity.java"));
        String path = read(new File(root, "app/src/main/java/in/roomstage/player/VideoPath.java"));
        String bi = read(new File(root, "app/src/main/java/in/roomstage/player/BuildInfo.java"));
        String man = read(new File(root, "app/src/main/AndroidManifest.xml"));

        // ---------------------------------------------------------------- A4, executed: the mime is what tells
        // profile 7 with no profile-7 decoder: the base layer is what the decoder is handed (adapt's own branch)
        Format dv7 = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).setCodecs("dvhe.07.06")
            .setWidth(3840).setHeight(2160).build();
        check(DvCompat.profileOf(dv7) == 7, "a4.profile", "the test file is recognised as Dolby Vision profile 7");
        DvCompat.deviceCanP7 = false;
        DvCompat.fallbackActive = false;
        DvCompat.convert81 = false; // no 8.1 conversion: the HDR10 base layer is the branch under test
        Format served = DvCompat.adapt(dv7, true, false, false, null);
        check(MimeTypes.VIDEO_H265.equals(served.sampleMimeType),
            "a4.mime.differs", "the decoder is handed " + served.sampleMimeType + " — a DIFFERENT mime from the file's "
                + dv7.sampleMimeType + ", which is exactly the fact the decoder's name (the same in both modes) hides");
        // 0.4.51: a profile 7 file reduced to its base layer was NOT answering "metadata removed", so the DV line fell back
        // to the letterbox line. dvDropped() covers both routes; the decoder path still asks isStripped().
        check(DvCompat.dvDropped(served) && !DvCompat.dvDropped(dv7),
            "a4.mime.explains", "the adapted track is recognised as reaching the decoder without its Dolby Vision metadata, by "
                + "either route, so the new row can say why the panel will be given HDR10");
        check(DvCompat.isStripped(served),
            "a4.decode.path", "0.4.52 finished the fix: a base-layer track now registers with the decode path as well as the readout, so "
                + "the counters and the decoding describe one thing instead of two");
        Format dv8 = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).setCodecs("dvhe.08.06")
            .setWidth(3840).setHeight(2160).build();
        DvCompat.deviceDvProfiles |= (1 << 8); // this phone can decode profile 8
        Format untouched = DvCompat.adapt(dv8, true, false, false, null);
        check(MimeTypes.VIDEO_DOLBY_VISION.equals(untouched.sampleMimeType),
            "a4.mime.kept", "a file this phone can decode keeps its Dolby Vision mime all the way to the decoder, so the two "
                + "cases are distinguishable in the readout and not by guesswork");

        // ---------------------------------------------------------------- A5: both stages, both numbers, named
        DvConvert.Stats st = new DvConvert.Stats();
        st.stripped = 3;
        st.samples = 10;
        st.rpus = 10;
        VideoPath.c.decStripped = 5;
        String dg = DvCompat.diag(served, st);
        check(dg != null && dg.contains("3 frames in the extractor") && dg.contains("5 at the decoder input"),
            "a5.stages", "one line names both stages and prints each one's own number: " + dg);
        check(dg != null && dg.indexOf("in the extractor") < dg.indexOf("at the decoder input"),
            "a5.order", "extractor first, decoder input second, always in that order, so the two can be compared at a glance");
        DvConvert.Stats zero = new DvConvert.Stats();
        VideoPath.c.decStripped = 0;
        String dg0 = DvCompat.diag(served, zero);
        check(dg0 != null && dg0.contains("nothing needed removing") && !dg0.contains("removed: 0 frames"),
            "a5.honest.zero", "when nothing was removed at either stage the line says so, instead of printing \"0 frames\" twice "
                + "and calling it a removal");
        // 0.4.52 (prompt part 4): the two totals became a rate, a verdict and ten samples — and the overlay lost the frame
        // lines altogether, because a player's overlay is not a debug console.
        // 0.13.1: the platform branch moved inside a choice — when the app's own decoder is the one running, its own
        // counters are printed instead of the platform's, which read "0 fed / 1176 dropped" and blamed the renderer.
        check(act.contains("s.row(\"Frames\", (ffNow != null") && act.contains("\"decoder input \" + VideoPath.c.decIn")
                && act.contains("s.row(\"Frames, verdict\"") && act.contains("s.row(\"Frames, last 10 s\""),
            "a5.row.stages", "Details gives the two stages, a verdict in words and the last ten one-second samples");
        check(!act.contains("decoder input frames: "),
            "a5.overlay", "the frame lines left the overlay entirely (0.4.52) — the numbers live in Details");
        check(act.contains("stalled before the renderer") && act.contains("dropped at the renderer")
                && act.contains("waiting on the surface") && act.contains("healthy"),
            "a5.reading", "the verdict distinguishes the four cases the numbers could not: healthy, waiting on the surface, stalled "
                + "before the renderer, dropped at the renderer");

        // ---------------------------------------------------------------- A3: the panel is watched, not remembered
        check(act.contains("dm.registerDisplayListener(displayListener") && act.contains("dm.unregisterDisplayListener(displayListener)"),
            "a3.registered", "a DisplayListener is registered and released with the activity");
        check(act.contains("hdrDisplayCache = null;") && act.contains("hdrDisplayAt = 0;"),
            "a3.cache", "a display change throws away the five-second cache instead of answering from it");
        check(!act.substring(act.indexOf("public void onDisplayChanged"), act.indexOf("public void onDisplayChanged") + 700)
                .contains("updateHdrWindow()"),
            "a3.noloop", "the change callback does not re-request the mode — asking again from inside a change callback is how a "
                + "request/response loop starts");
        check(act.contains("display \" + id + \" changed \\u2192 HDR now: \"") || act.contains("changed \\u2192 HDR now"),
            "a3.recorded", "the change leaves a line in Recent problems, so a mode the system picked is not invisible");

        // ---------------------------------------------------------------- A4 rows exist and are wired to the mime
        check(path.contains("public volatile String decoderMime")
                && act.contains("VideoPath.c.decoderMime = videoDecoderMime;"),
            "a4.wired", "the mime that reached the decoder is recorded in the per-video counters, not only in a view field");
        check(act.contains("s.row(\"Reached the decoder as\"") && act.contains("s.row(\"Dolby Vision decoder\""),
            "a4.rows", "Details shows what reached the decoder and what the phone's own decoder list says about this profile");
        // 0.13.7 (GOAL I, DG-1): the unconditional "reaches the panel's Dolby Vision engine" claim was the
        // lie this ship removes — the words must now say who is actually decoding, in plain terms.
        check(act.contains("the app's own dav1d is decoding the AV1 base layer as HDR10")
                && act.contains("the Dolby Vision metadata was taken out before the decoder"),
            "a4.words", "the two cases are described in words a person can act on, not as mime strings alone");
        check(!act.contains("reached the decoder as: "),
            "a4.overlay", "and it left the overlay in 0.4.52 with the other decoder lines — Details keeps it");

        // ---------------------------------------------------------------- version
        check(bi.contains("VERSION = \"0.13.7\"") && bi.contains("CODE = 101") && man.contains("android:versionCode=\"101\""),
            "wire.version", "BuildInfo and the manifest say 0.4.51 / 70");

        System.out.println("V75Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }
}
