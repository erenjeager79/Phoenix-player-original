import in.roomstage.player.DisplayRefresh;
import in.roomstage.player.VideoProbe;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/**
 * 0.2.7.1 host tests (device feedback on 0.2.7, Xiaomi Pad 6):
 *  - frame rate from millisecond MKV timestamps (29.970 was read as 30.303 -> no refresh match);
 *  - deinterlaced output is matched at the field rate (59.94), not the frame rate (30 Hz would drop every second field);
 *  - the CPU-drawn surface fix (software decoder -> GL / hardware decoder) and the software-decoder fallback are wired.
 */
public class V271Tests {
    static int pass, fail;

    static void check(boolean ok, String name, String what) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + name + ": " + what);
    }

    /** Presentation times as an MKV muxer writes them: whole milliseconds (TimecodeScale 1 ms). */
    static long[] mkvTimes(double fps, int n, boolean decodeOrderBFrames) {
        long[] t = new long[n];
        for (int i = 0; i < n; i++) t[i] = Math.round(i * 1000.0 / fps) * 1000L;
        if (decodeOrderBFrames) // I P B B P B B ... order (P before its B frames), as the extractor delivers them
            for (int i = 1; i + 2 < n; i += 3) { long p = t[i + 2]; t[i + 2] = t[i + 1]; t[i + 1] = t[i]; t[i] = p; }
        return t;
    }

    static boolean near(float a, float b) { return Math.abs(a - b) < 0.0015f; }

    public static void main(String[] a) throws Exception {
        String root = a.length > 0 ? a[0] : ".";
        int n = 49;
        float f2997 = VideoProbe.estimateFps(mkvTimes(30000 / 1001.0, n, false), n);
        float f23976 = VideoProbe.estimateFps(mkvTimes(24000 / 1001.0, n, true), n);
        float f5994 = VideoProbe.estimateFps(mkvTimes(60000 / 1001.0, n, true), n);
        float f25 = VideoProbe.estimateFps(mkvTimes(25, n, true), n);
        float f50 = VideoProbe.estimateFps(mkvTimes(50, n, false), n);
        check(near(f2997, 29.97f) && near(f23976, 23.976f) && near(f5994, 59.94f) && near(f25, 25f) && near(f50, 50f), "FPS.mkv-ms",
            String.format("whole-millisecond MKV times: 29.970 -> %.3f (0.2.7: 30.303), 23.976 -> %.3f, 59.940 -> %.3f, 25 -> %.3f, 50 -> %.3f", f2997, f23976, f5994, f25, f50));
        // the 0.2.6.3 B-frame-gap case: first frames in decode order missing (gap of 2 frames)
        long[] gap = mkvTimes(30000 / 1001.0, n, false);
        long[] g2 = new long[n - 1];
        for (int i = 0, j = 0; i < n; i++) if (i != 3) g2[j++] = gap[i];
        float fg = VideoProbe.estimateFps(g2, n - 1);
        check(near(fg, 29.97f), "FPS.gap", String.format("29.97 with one frame missing near the start (a 2-frame gap) -> %.3f", fg));

        float[] pad6 = {120.00001f, 144.00002f, 90.0f, 60.000004f, 50.0f, 48.000004f, 30.000002f};
        int frame = DisplayRefresh.pick(29.97f, pad6), field = DisplayRefresh.pick(59.94f, pad6), f25i = DisplayRefresh.pick(50f, pad6), bad = DisplayRefresh.pick(30.303f, pad6);
        check(frame >= 0 && pad6[frame] == 60.000004f && field >= 0 && pad6[field] == 60.000004f && f25i >= 0 && pad6[f25i] == 50f && bad < 0, "REFRESH.field-rate",
            "Pad 6 modes: 29.97 fps -> 60 Hz, deinterlaced 1080i60 (59.94 pictures/s) -> 60 Hz, 1080i50 deinterlaced -> 50 Hz; the 0.2.7 misread 30.303 matched nothing (as on the device)");
        String v = DisplayRefresh.verdict(59.94f, 60f, 144f, pad6), v24 = DisplayRefresh.verdict(23.976f, 48f, 144f, pad6);
        check(v.contains("judder") && v.contains("even for this video: 60 Hz or 120 Hz") && !v24.contains("judder") && DisplayRefresh.evenRates(25f, pad6).equals("50 Hz"),
            "REFRESH.tip", "0.2.8: 144 Hz kept for 59.94 -> names the even rates from the screen's own modes, lowest first (Pad 6 settings offer 60): " + v);
        check(in.roomstage.player.VideoInfoText.bitDepth(new androidx.media3.common.Format.Builder().setSampleMimeType(androidx.media3.common.MimeTypes.VIDEO_VC1).build()) == 8
                && in.roomstage.player.VideoInfoText.bitDepth(new androidx.media3.common.Format.Builder().setSampleMimeType(androidx.media3.common.MimeTypes.VIDEO_MPEG2).build()) == 8
                && in.roomstage.player.VideoInfoText.bitDepth(new androidx.media3.common.Format.Builder().setSampleMimeType(androidx.media3.common.MimeTypes.VIDEO_H265).build()) == -1,
            "INFO.bitdepth-8", "0.2.8: VC-1 / MPEG-2 (software decoder) show 8-bit instead of \"bit depth ?\"; HEVC without codecs info stays unknown");

        String pa = new String(Files.readAllBytes(Paths.get(root, "app/src/main/java/in/roomstage/player/PlayerActivity.java")), StandardCharsets.UTF_8);
        String dec = new String(Files.readAllBytes(Paths.get(root, "app/src/main/java/in/roomstage/player/video/FfVideoDecoder.java")), StandardCharsets.UTF_8);
        String ff = new String(Files.readAllBytes(Paths.get(root, "app/src/main/java/in/roomstage/player/video/FfVideo.java")), StandardCharsets.UTF_8);
        check(dec.contains("FfVideo.markCpuDrawn(surface)") && ff.contains("WeakHashMap") && pa.contains("FfVideo.forgetCpuDrawn(h.getSurface())"), "SURFACE.track",
            "surfaces the software decoder locked are remembered, and forgotten when the surface is destroyed");
        check(pa.contains("if (need && viewCpu) { recreateViewSurface(); return; }") && pa.contains("if (newPlayer && viewCpu)")
                && pa.contains("!(newPlayer && vglInputCpu)") && pa.contains("surface.setVisibility(View.INVISIBLE)") && pa.contains("if (recreating) return;"),
            "SURFACE.recreate", "GL pipeline or a new player never gets a CPU-drawn surface: SurfaceView surface recreated first, GL input surface replaced");
        check(pa.contains("why.startsWith(\"window\") && !glWindowRetried"), "SURFACE.retry", "a GL window failure is retried once on a fresh surface before contours are switched off");
        check(pa.contains("if (trySoftwareDecoderAfter(e)) return;") && pa.contains("ERROR_CODE_DECODER_INIT_FAILED") && pa.contains("swForced.add(current.toString());"),
            "FALLBACK.sw", "a failing phone video decoder (VC-1 / MPEG-2 / H.264) falls back to the software decoder once per video");
        check(pa.contains("if (fieldRate) fps = fps * 2;") && pa.contains("fieldRateOutput() != refreshFieldRate"), "REFRESH.wired",
            "refresh matching uses the field rate while deinterlacing and re-checks when interlacing is detected");
        check(pa.contains("if (!lastError.isEmpty()) lastError = \"\"; } // 0.2.7.1") && dec.contains("public String pictureFormat()") && pa.contains("Decoded picture: "),
            "INFO", "a recovered error leaves the info panel; the software decoder reports bit depth, chroma, matrix and range");
        System.out.println("V271Tests: " + pass + " PASS, " + fail + " FAIL");
    }
}
