// SPDX-License-Identifier: Apache-2.0
import in.roomstage.player.video.FfVideo;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * 0.13.6 GOAL H G3 (Phase 3): the AV1 native knobs — apply_grain / max_frame_delay for the app's dav1d
 * (FFmpeg's libdav1d wrapper in libroomstageVideo.so, native/rs_video.c).
 *
 * <p>Written BEFORE the wiring code (gates-first, standing protocol). The knobs are:
 * <ul>
 * <li>grain: −1 = the library default (grain applied, exactly today's behaviour), 0 = do not synthesize
 *     grain (faster on weak devices; libdav1d still exports the grain metadata as side data), 1 = force on.</li>
 * <li>max_frame_delay: 0 = the library default (auto), 1..16 = cap the decoder's output delay.</li>
 * </ul>
 * Both are default-off by construction: the defaults reproduce today's opens bit for bit.</p>
 *
 * <p>Evidence for the native side (fetched 2026-12-27, raw.githubusercontent.com FFmpeg n7.1.1
 * libavcodec/libdav1d.c — the version the video build pins, see native/build-ffmpeg.sh): the option
 * table is { tilethreads (deprecated), framethreads (deprecated), max_frame_delay (default 0),
 * filmgrain (AV_OPT_TYPE_BOOL default −1, DEPRECATED alias of the apply_grain FIELD), oppoint, alllayers }.
 * The option STRING for grain on this bundle is "filmgrain" — "apply_grain" is not in the table and would
 * be silently ignored by av_opt_set_dict. libdav1d_init applies: apply_grain ≥ 0 → s.apply_grain (else
 * !export_film_grain), and s.max_frame_delay = (LOW_DELAY ? 1 : option value). The bundled dav1d is 1.5.1
 * (native/build-dav1d.sh). These two strings are asserted here so the C diff cannot drift from the bundle.</p>
 *
 * <p>No NDK in this workspace (deps/sdk has platforms + build-tools only), so the arm64 .so cannot be rebuilt
 * here: the Java side is complete and gated, and the exact native diff is a registered device-ship item in
 * tests/AUDIT-H-0136.md. The native file itself lives in the workspace, so its diff is still checked textually.</p>
 */
public final class V276Tests {

    static int pass, fail;

    static void check(boolean ok, String key, String detail) {
        if (ok) { pass++; System.out.println("PASS " + key + "  " + detail); }
        else { fail++; System.out.println("FAIL " + key + "  " + detail); }
    }

    static String f(float v) { return String.format(Locale.US, "%.2f", v); }

    public static void main(String[] args) throws Exception {
        defaults();
        validation();
        callsite();
        System.out.println("V276Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }

    // ------------------------------------------------------------------ the contract

    static void defaults() {
        check(FfVideo.av1ApplyGrain == -1, "knob.grainDefault",
            "av1ApplyGrain defaults to -1 (library default: grain synthesized, exactly today's decode)");
        check(FfVideo.av1MaxFrameDelay == 0, "knob.delayDefault",
            "av1MaxFrameDelay defaults to 0 (library default: auto frame delay, exactly today's decode)");
    }

    static void validation() {
        // the pure normalizer the decoder feeds to nOpen — host-testable without any native library
        int[] d = FfVideo.dav1dOpenOptions(-1, 0);
        check(d[0] == -1 && d[1] == 0, "knob.identity",
            "the defaults pass through unchanged: (-1, 0) -> (" + d[0] + ", " + d[1] + ")");
        int[] off = FfVideo.dav1dOpenOptions(0, 1);
        check(off[0] == 0 && off[1] == 1, "knob.off",
            "grain off + delay 1 passes through: (0, 1) -> (" + off[0] + ", " + off[1] + ")");
        int[] on = FfVideo.dav1dOpenOptions(1, 4);
        check(on[0] == 1 && on[1] == 4, "knob.on",
            "grain forced on + delay 4 passes through: (1, 4) -> (" + on[0] + ", " + on[1] + ")");
        int[] neg = FfVideo.dav1dOpenOptions(-7, -3);
        check(neg[0] == -1 && neg[1] == 0, "knob.negative",
            "anything below the domain collapses to the default: (-7, -3) -> (" + neg[0] + ", " + neg[1] + ")");
        int[] big = FfVideo.dav1dOpenOptions(5, 99);
        check(big[0] == -1 && big[1] == 16, "knob.clamp",
            "grain outside {-1,0,1} falls back to auto and the delay clamps to 16: (5, 99) -> (" + big[0] + ", " + big[1] + ")");
        int[] edge = FfVideo.dav1dOpenOptions(0, 16);
        check(edge[0] == 0 && edge[1] == 16, "knob.edge",
            "the clamp keeps its own bound: (0, 16) -> (" + edge[0] + ", " + edge[1] + ")");
    }

    // ------------------------------------------------------------------ the wiring, checked in the sources

    static void callsite() throws Exception {
        String dec = Files.readString(Path.of("app/src/main/java/in/roomstage/player/video/FfVideoDecoder.java"));
        String ffv = Files.readString(Path.of("app/src/main/java/in/roomstage/player/video/FfVideo.java"));
        String c = Files.readString(Path.of("native/rs_video.c"));

        check(dec.contains("FfVideo.dav1dOpenOptions(") && dec.contains("FfVideo.nOpen(codec, extra"),
            "knob.callsite",
            "FfVideoDecoder computes the options through the gated normalizer and hands them to nOpen (a real call site, V92 rule)");
        check(dec.contains("\"libdav1d\".equals(codec)") && dec.contains("new int[]{-1, 0}"),
            "knob.av1Only",
            "non-AV1 codecs pass the unchanged default pair — the knobs can only touch the dav1d decoder");
        check(ffv.contains("static native long nOpen(String codec, byte[] extradata, int w, int h, int threads, int deint, int applyGrain, int maxFrameDelay)"),
            "knob.jniSignature",
            "the JNI declaration carries the two extra ints — Java and C signatures must move together");
        check(c.contains("jint applyGrain, jint maxFrameDelay"),
            "knob.cSignature",
            "rs_video.c nOpen takes the same two ints");
        check(c.contains("\"filmgrain\"") && c.contains("\"max_frame_delay\""),
            "knob.optionNames",
            "the C diff sets exactly the strings the pinned FFmpeg 7.1.1 libdav1d table answers to (filmgrain, max_frame_delay)");
        check(c.contains("find_decoder_by_name(\"libdav1d\")") && c.contains("av_dict_free"),
            "knob.guarded",
            "the options dictionary is only built on the libdav1d path and is always freed (no leak, no effect on other codecs)");
        check(!c.contains("av_dict_set(&opts, \"apply_grain\""),
            "knob.noGhostName",
            "no av_dict_set ever uses \"apply_grain\" — on this bundle that option does not exist and would be silently ignored");
    }
}
