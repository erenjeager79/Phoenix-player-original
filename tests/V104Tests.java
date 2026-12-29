// SPDX-License-Identifier: Apache-2.0
import in.roomstage.player.video.DecodeSpeed;
import in.roomstage.player.video.VideoDecodePolicy;

/**
 * 0.13.1 — AV1 decoder routing, without a phone.
 *
 * <p>The one case that must change: a 3840×2160 SDR AV1 film on a phone whose AV1 decoders declare 2048×2048. The
 * cases that must not: any film the phone can do, any HDR film, any size nobody could read.</p>
 */
public final class V104Tests {

    static int pass = 0, fail = 0;

    static void check(boolean ok, String key, String detail) {
        if (ok) { pass++; System.out.println("PASS " + key + "  " + detail); }
        else { fail++; System.out.println("FAIL " + key + "  " + detail); }
    }

    static final String AV1 = VideoDecodePolicy.AV1;

    public static void main(String[] args) {
        beyond();
        routing();
        reason();
        reviewer();
        viewerChoice();
        speed();
        System.out.println(fail == 0 ? "RESULT: PASSED" : "RESULT: FAILED");
    }

    // ---------------------------------------------------------------- the arithmetic

    static void beyond() {
        check(VideoDecodePolicy.beyond(3840, 2160, 2048, 2048), "policy.beyond.4k_vs_2048",
            "3840\u00d72160 over a 2048\u00d72048 declaration");
        check(!VideoDecodePolicy.beyond(1920, 1080, 2048, 2048), "policy.beyond.1080_fits", "1920\u00d71080 fits");
        check(!VideoDecodePolicy.beyond(2048, 2048, 2048, 2048), "policy.beyond.equal_fits",
            "a size equal to the declaration is not over it");
        check(VideoDecodePolicy.beyond(4096, 1080, 2048, 2048), "policy.beyond.width_only", "width alone is enough");
        check(VideoDecodePolicy.beyond(1920, 4000, 2048, 2048), "policy.beyond.height_only", "height alone is enough");
        check(!VideoDecodePolicy.beyond(0, 0, 2048, 2048), "policy.beyond.no_film_size",
            "a film whose size is not known is never over the limit");
        check(!VideoDecodePolicy.beyond(3840, 2160, 0, 0), "policy.beyond.no_declaration",
            "nothing declared is nothing to argue with");
        check(!VideoDecodePolicy.beyond(3840, 2160, 0, 2048), "policy.beyond.half_declaration",
            "a half declaration is not a limit");
    }

    // ---------------------------------------------------------------- the routing

    static void routing() {
        check(VideoDecodePolicy.appDav1dForAv1(AV1, false, true, false), "policy.route.sdr_beyond",
            "SDR AV1 the phone declares it cannot do \u2192 the app's dav1d");
        check(!VideoDecodePolicy.appDav1dForAv1(AV1, false, true, true), "policy.route.sdr_inside_unchanged",
            "SDR AV1 the phone can do \u2192 the phone's decoder, exactly as 0.4.1 had it");
        check(!VideoDecodePolicy.appDav1dForAv1(AV1, true, true, false), "policy.route.hdr_never",
            "HDR AV1 stays on the phone's path even over the limit (the app's dav1d would throw HDR away)");
        check(!VideoDecodePolicy.appDav1dForAv1(AV1, true, true, true), "policy.route.hdr_never2", "HDR that fits: phone");
        check(VideoDecodePolicy.appDav1dForAv1(AV1, false, false, false), "policy.route.no_phone_decoder",
            "a phone with no AV1 decoder of its own \u2192 the app's dav1d, as 0.3.0 had it");
        check(VideoDecodePolicy.appDav1dForAv1(AV1, false, false, true), "policy.route.no_phone_decoder2",
            "even when something claims support, no good decoder still means ours");
        check(!VideoDecodePolicy.appDav1dForAv1("video/hevc", false, true, false), "policy.route.other_codecs",
            "HEVC / H.264 / VC-1 are untouched");
        check(!VideoDecodePolicy.appDav1dForAv1("video/avc", true, false, false), "policy.route.avc", "H.264 untouched");
        check(!VideoDecodePolicy.appDav1dForAv1(null, false, false, false), "policy.route.null", "no MIME, no opinion");
    }

    // ---------------------------------------------------------------- the sentence

    static void reason() {
        String r = VideoDecodePolicy.reason(3840, 2160, 2048, 2048, false);
        check(r.contains("3840\u00d72160") && r.contains("2048\u00d72048") && r.startsWith("the app's own dav1d"),
            "policy.reason.beyond_names_both_numbers", r);
        String f = VideoDecodePolicy.reason(1920, 1080, 2048, 2048, false);
        check(f.startsWith("the phone's own AV1 decoder") && f.contains("this film fits"), "policy.reason.fits", f);
        String h = VideoDecodePolicy.reason(3840, 2160, 2048, 2048, true);
        check(h.startsWith("the phone's own AV1 decoder") && h.contains("HDR"), "policy.reason.hdr", h);
        String n = VideoDecodePolicy.reason(0, 0, 0, 0, false);
        check(n.contains("no size limit was declared"), "policy.reason.nothing_declared", n);
    }

    // ---------------------------------------------------------------- can it keep up

    static void speed() {
        check(Math.abs(DecodeSpeed.realTime(1000f / 24f, 24f) - 1f) < 0.01f, "speed.exactly_real_time",
            "41.7 ms a frame is exactly one times real time at 24 fps");
        check(Math.abs(DecodeSpeed.realTime(100f, 24f) - 0.4167f) < 0.001f, "speed.quarter",
            "100 ms a frame is 0.42 times real time at 24 fps");
        check(DecodeSpeed.realTime(0f, 24f) == 0f && DecodeSpeed.realTime(40f, 0f) == 0f, "speed.nothing_to_divide",
            "no measurement is not a speed");
        check(DecodeSpeed.verdict(20f, 24f).startsWith("keeps up"), "speed.verdict.keeps_up", DecodeSpeed.verdict(20f, 24f));
        check(DecodeSpeed.verdict(42f, 24f).startsWith("on the edge"), "speed.verdict.edge", DecodeSpeed.verdict(42f, 24f));
        String slow = DecodeSpeed.verdict(120f, 24f);
        check(slow.startsWith("cannot keep up") && slow.contains("about 8 frames a second") && slow.contains("1080p"),
            "speed.verdict.slideshow", slow);
        check(DecodeSpeed.verdict(0f, 24f).startsWith("not measured"), "speed.verdict.unknown", DecodeSpeed.verdict(0f, 24f));
    }

    // ---------------------------------------------------------------- the reviewer's film, exactly

    static void reviewer() {
        int w = 3840, h = 2160, mw = 2048, mh = 2048;
        boolean ours = VideoDecodePolicy.beyond(w, h, mw, mh)
            && VideoDecodePolicy.appDav1dForAv1(AV1, false, true, false);
        check(ours, "policy.reviewer.4k_av1_sdr_goes_to_dav1d",
            "Aakasamlo Oka Tara 4K AV1 10-bit SDR on a phone declaring 2048\u00d72048");
        boolean untouched = !VideoDecodePolicy.appDav1dForAv1(AV1, false, true, true)
            && !VideoDecodePolicy.beyond(1920, 1080, mw, mh);
        check(untouched, "policy.reviewer.every_other_av1_film_unchanged",
            "1080p AV1 stays on the phone's decoder: the 0.4.1 decision is intact");
    }

    static void viewerChoice() {
        // 0.13.2: the viewer's explicit pick (a thread count below Auto, or the AV1 switch switched on) beats the
        // routing rules — SDR only — and picking Auto or switching the switch off hands the film back.
        boolean on = VideoDecodePolicy.appDav1dByChoice(false, true);
        boolean hdrKept = !VideoDecodePolicy.appDav1dByChoice(true, true);
        boolean autoReturns = !VideoDecodePolicy.appDav1dByChoice(false, false);
        check(on && hdrKept && autoReturns, "policy.viewer_choice",
            "a picked thread count or the AV1 switch takes this film (SDR only); HDR keeps the phone's decoder; Auto hands it back");
    }
}
