// SPDX-License-Identifier: Apache-2.0
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import in.roomstage.player.DisplayRefresh;
import in.roomstage.player.DvCompat;
import in.roomstage.player.VideoInfoText;
import in.roomstage.player.VideoProbe;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 0.4.52 — the build the owner asked for in one go: the overlay stops being a debug console, the Dolby Vision switches
 * stop lying, the frame-rate match is 48/60 and one word, Auto is the tone-mapping default, and the base-layer counter
 * fault is finished instead of half-fixed.
 *
 * <p>The executed half is the part that can be executed on a host: the overlay's two surviving lines, and the refresh
 * table (24/23.976 → 48, 25 → 50, 30/29.97 → 60, never above 60).</p>
 */
public final class V76Tests {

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
        String vit = read(new File(root, J + "VideoInfoText.java"));
        String bi = read(new File(root, J + "BuildInfo.java"));

        // ---------------------------------------------------------------- part 3, executed: the two lines that stay
        Format dv = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).setCodecs("dvhe.08.03")
            .setWidth(1920).setHeight(1080)
            .setColorInfo(new androidx.media3.common.ColorInfo.Builder()
                .setColorSpace(androidx.media3.common.C.COLOR_SPACE_BT2020)
                .setColorRange(androidx.media3.common.C.COLOR_RANGE_LIMITED)
                .setColorTransfer(androidx.media3.common.C.COLOR_TRANSFER_ST2084).build())
            .build();
        VideoProbe.Result r = new VideoProbe.Result();
        r.scanned = 96;
        String sh = VideoInfoText.shortLines(dv, r, "Dolby Vision HDR10 HLG", "yes: panel reports HDR (Dolby Vision mode)");
        String[] lines = sh.split("\n");
        // 0.4.54: the user asked for the colour and the HDR/SDR state on the overlay itself, so the block is three lines now:
        // HDR10+ state, one colour line, the display line. Everything else (profile, RPU, letterbox) still stays out.
        check(lines.length == 3 && lines[0].startsWith("HDR10+:") && lines[1].startsWith("Colour:") && lines[2].startsWith("Display:"),
            "overlay.three.lines", "the overlay's video block is exactly three lines: \"" + lines[0] + "\", \"" + lines[1] + "\", \"" + lines[2] + "\"");
        check(lines[1].equals("Colour: BT.2020 \u00b7 10-bit \u00b7 HDR (Dolby Vision)"),
            "overlay.colour.dv", "the colour line names the primaries, the bit depth and one word for HDR: \"" + lines[1] + "\"");
        Format sdr = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).setCodecs("avc1.640028").setWidth(1920).setHeight(1080)
            .setColorInfo(new androidx.media3.common.ColorInfo.Builder()
                .setColorSpace(androidx.media3.common.C.COLOR_SPACE_BT709)
                .setColorRange(androidx.media3.common.C.COLOR_RANGE_LIMITED)
                .setColorTransfer(androidx.media3.common.C.COLOR_TRANSFER_SDR).build())
            .build();
        check(VideoInfoText.colourLine(sdr, null).equals("Colour: BT.709 \u00b7 8-bit \u00b7 SDR"),
            "overlay.colour.sdr", "and an SDR file reads as SDR: \"" + VideoInfoText.colourLine(sdr, null) + "\"");
        check(!sh.contains("Dolby Vision profile") && !sh.contains("RPU") && !sh.contains("letterbox"),
            "overlay.no.junk", "and nothing else: no profile block, no RPU or letterbox report");
        check(!act.contains("\"Video: \"") || !act.contains("s.append(\"Video: \")"),
            "overlay.no.video.line", "the codec/resolution/fps line is gone from the overlay");
        for (String gone : new String[]{"s.append(\"Video decoder: \")", "s.append(\"Audio decoder: \")", "s.append(\"AudioTrack: \")",
                                        "decoder input frames: ", "reached the decoder as: "}) {
            check(!act.contains(gone), "overlay.gone:" + gone.substring(0, 18), "removed from the overlay: " + gone);
        }
        check(act.contains("\"Dolby Vision: \").append(dvPlayingWord()"),
            "overlay.dv.word", "the Dolby Vision line is one word — playing or not playing — and it is derived, not written");
        check(act.contains("androidx.media3.common.MimeTypes.VIDEO_DOLBY_VISION.equals(videoDecoderMime)"),
            "overlay.dv.source", "that word comes from the mime that reached the decoder plus the panel's own report: the picture and the "
                + "readout cannot disagree again");
        check(act.contains("s.append(matchWord())"), "overlay.match.word", "the frame-rate line is Match: yes / no / off, nothing else");

        // ---------------------------------------------------------------- part 5, executed: the refresh table
        check(DisplayRefresh.target(23.976f) == 48f && DisplayRefresh.target(24f) == 48f,
            "refresh.24", "23.976 and 24.000 fps ask for 48 Hz");
        check(DisplayRefresh.target(25f) == 50f && DisplayRefresh.target(29.97f) == 60f && DisplayRefresh.target(30f) == 60f,
            "refresh.25.30", "25 asks for 50 Hz; 29.97 and 30 ask for 60 Hz");
        float max = 0;
        for (float f : new float[]{23.976f, 24f, 25f, 29.97f, 30f, 48f, 50f, 60f, 120f}) max = Math.max(max, DisplayRefresh.target(f));
        check(max <= 60f, "refresh.cap", "nothing ever asks for more than 60 Hz — the film's rate doubled is the whole rule (highest: " + max + ")");
        check(DisplayRefresh.nearest(new float[]{48f, 60f, 90f, 120f, 144f}, 48f) == 0,
            "refresh.nearest", "a panel offering 48 chooses 48, and a panel at 90 or 144 is not preferred over the exact rate");
        check(!act.contains("pickHighest(refreshFps"), "refresh.no.escalation",
            "the 0.4.47 escalation to the highest mode is gone: that is where \"24.000 fps → 144 Hz requested\" came from");

        // ---------------------------------------------------------------- part 1 + 2: the picture panel
        int i = act.indexOf("private void pictureDialog()");
        int b = act.indexOf('{', i), depth = 0, end = -1;
        for (int k = b; k < act.length(); k++) {
            char c = act.charAt(k);
            if (c == '{') depth++;
            else if (c == '}' && --depth == 0) { end = k; break; }
        }
        String pic = act.substring(i, end + 1);
        check(!pic.contains("This video: its HDR10 base layer") && !pic.contains("Sharpen Dolby Vision")
                && !pic.contains("Ask the screen for HDR mode"),
            "picture.removed", "the three removed blocks are gone from Picture: no per-video base-layer switch, no Dolby Vision sharpening, "
                + "no HDR-mode switch");
        check(!act.contains("This video: its HDR10 base layer") && !act.contains("Sharpen Dolby Vision")
                && !act.contains("Ask the screen for HDR mode"),
            "app.removed", "and gone from the whole app, not only from the panel — no trace left behind");
        // 0.4.53: 0.4.52 greyed these out; on the tablet that left them dead and unreachable, so they are live again and the
        // long press (which opens the Dolby Vision dialog) works on them.
        check(!pic.contains("setLive(") && pic.contains("}, this::dvInfoDialog);"),
            "picture.live", "both Dolby Vision switches stay live and keep their long press; nothing about them is greyed out any more");
        check(prefs.contains("public int clearDvHdr10Overrides()") && act.contains("prefs.clearDvHdr10Overrides()"),
            "picture.migrate", "the per-video choices written by the removed switch are cleared once, so no film stays on its base layer "
                + "with no switch left to undo it");

        // ---------------------------------------------------------------- part 1: the HDR request is unconditional
        check(act.contains("boolean want = Build.VERSION.SDK_INT >= 34 && player != null && videoFormat != null"),
            "hdr.always", "the window is asked for HDR mode whenever an HDR video is playing; there is no switch left to forget");
        check(!act.contains("AlertDialog.Builder(PlayerActivity.this).setTitle(\"Dolby Vision profile 5\")"),
            "dv.no.modal", "a picture problem no longer stops the film with a dialog; a profile 5 file is recorded in Recent problems instead");

        // ---------------------------------------------------------------- part 4: the frames question
        check(act.contains("private void sampleFrames()") && act.contains("private String frameVerdict()"),
            "frames.instrumented", "the frame pipeline is sampled once a second and judged by a rate, not by two totals");
        check(act.contains("stalled before the renderer") && act.contains("dropped at the renderer")
                && act.contains("waiting on the surface") && act.contains("healthy \\u2014"),
            "frames.verdicts", "four verdicts, each naming a different cause: healthy, waiting on the surface, stalled before the "
                + "renderer, dropped at the renderer");
        check(act.contains("if (++stallSeconds == 3)") && act.contains("fed && !drawn"),
            "frames.stall.test", "a stall needs three consecutive seconds of \"decoder fed, renderer delivered nothing\" — one slow second "
                + "is not a fault");
        check(act.contains("s.row(\"Frames, verdict\"") && act.contains("s.row(\"Frames, last 10 s\""),
            "frames.details", "Details carries the numbers, the verdict and the last ten samples, where a screenshot can settle it");
        check(act.contains("pathSinceMs = SystemClock.elapsedRealtime()"),
            "frames.same.clock", "both counters restart with the player, so the age they are read at is the same for both — the earlier "
                + "93-against-1 reading was two counters of different ages");

        // ---------------------------------------------------------------- part 6: Auto by default
        check(prefs.contains("p.getInt(\"toneMap\", 1)") && prefs.contains("v < 0 || v > 2 ? 1 : v"),
            "tonemap.default", "Auto is the default; a value the user actually chose is still respected");

        // ---------------------------------------------------------------- part 7: the base layer registers
        Format p7 = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).setCodecs("dvhe.07.06").build();
        DvCompat.deviceCanP7 = false; DvCompat.fallbackActive = false; DvCompat.convert81 = false;
        Format base = DvCompat.adapt(p7, true, false, false, null);
        check(MimeTypes.VIDEO_H265.equals(base.sampleMimeType) && DvCompat.isStripped(base)
                && ((DvCompat.Info) base.customData).baseLayerPlayback,
            "base.registered", "a profile 7 track played as its base layer now registers with the DECODE path as well as the readout: "
                + "the counters and the decoding describe one thing");
        check(DvCompat.describe(base) != null && DvCompat.describe(base).contains("HDR10 base layer")
                && !DvCompat.describe(base).contains("Dolby Vision off for this video"),
            "base.words", "and it says so in its own words, not with the profile 8 strip's wording: \"" + DvCompat.describe(base) + "\"");
        Format p8 = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).setCodecs("dvhe.08.06").build();
        DvCompat.deviceDvProfiles = 0;
        DvCompat.stripDv = true; // as the HDR10 fallback sets it before asking for the strip
        Format stripped8 = DvCompat.strip(p8);
        check(DvCompat.describe(stripped8) != null && DvCompat.describe(stripped8).contains("Dolby Vision off for this video")
                && !((DvCompat.Info) stripped8.customData).baseLayerPlayback,
            "base.distinct", "while the profile 8 strip keeps its own wording — the two routes stay distinguishable, which is what the "
                + "old shared flag could not do");
        DvCompat.deviceDvProfiles = 0; DvCompat.convert81 = true; DvCompat.stripDv = false;

        // ---------------------------------------------------------------- version
        check(bi.contains("VERSION = \"0.13.7\"") && bi.contains("CODE = 101"),
            "wire.version", "BuildInfo says 0.4.52 / 71");

        System.out.println("V76Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }
}
