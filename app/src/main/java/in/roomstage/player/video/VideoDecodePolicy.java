// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.video;

/**
 * 0.13.1 — which decoder should take an AV1 track. Plain arithmetic, no Android types, so it can be argued about on a
 * desktop.
 *
 * <p><b>The case this exists for.</b> Since 0.4.1 AV1 always goes to the phone's own decoder, because that path keeps
 * ten bits and HDR and releases frames against the screen's clock. That rule assumed the phone's decoder can do the
 * film. It cannot always: the reviewer's phone declares its AV1 decoders at <em>2048×2048</em>, and a 3840×2160 film was
 * handed to them anyway — 562 frames fed in 45 seconds, 13 delivered to the screen. The app has its own dav1d, which
 * announces nothing and decodes whatever it is given. So the rule gains one exception, and only one: when the phone's
 * own AV1 decoders <em>declare</em> that they cannot do this film's size, and the film is SDR (the one case where the
 * app's dav1d gives up nothing but the extra bit depth), the app's dav1d takes it.</p>
 *
 * <p>Everything else is unchanged: a phone whose decoder covers the film keeps the film, HDR stays on the phone's path
 * (the app's dav1d would throw the HDR away), and a film whose size cannot be read is never rerouted on a guess.</p>
 */
public final class VideoDecodePolicy {
    private VideoDecodePolicy() { }

    /** The AV1 MIME type, spelled once. */
    public static final String AV1 = "video/av01";

    /**
     * Does this film exceed a declared maximum? A zero on either side means unknown, and unknown is never a reason to
     * change anything: declaring "over the limit" on a guess is how a working film gets broken.
     */
    public static boolean beyond(int w, int h, int maxW, int maxH) {
        if (w <= 0 || h <= 0) return false;            // the film's size is not known yet
        if (maxW <= 0 || maxH <= 0) return false;      // nothing was declared to compare against
        return w > maxW || h > maxH;
    }

    /**
     * Should the app's own dav1d take this track?
     *
     * @param mime            the track's MIME type
     * @param hdr             the film carries PQ or HLG (the app's dav1d output is 8-bit SDR)
     * @param phoneAv1        the phone has an AV1 decoder worth using (hardware, or the system dav1d)
     * @param phoneSupportsIt some AV1 decoder on the phone declares it can do this film's size and rate
     */
    public static boolean appDav1dForAv1(String mime, boolean hdr, boolean phoneAv1, boolean phoneSupportsIt) {
        if (!AV1.equals(mime)) return false;
        if (hdr) return false;                          // 0.4.1 stands: HDR belongs on the phone's decoder
        if (!phoneAv1) return true;                     // 0.3.0 stands: no usable AV1 decoder of its own
        return !phoneSupportsIt;                        // 0.13.1: it declares it cannot do this film
    }

    /**
     * 0.13.2 — the viewer asked for the app's dav1d on this film: a thread count below Auto, or the AV1 switch being
     * switched on. An explicit instruction beats the routing rules, but never for HDR: the app's dav1d output is 8-bit
     * SDR, and an HDR film handed to it would silently lose the HDR.
     */
    public static boolean appDav1dByChoice(boolean hdr, boolean asked) { return asked && !hdr; }

    /**
     * 0.13.7 (GOAL I, DV10-1) — Dolby Vision profile 10 is a single-layer 10-bit AV1 picture
     * ({@code dav1.10.*}) with Dolby Vision metadata in ITU-T T.35 OBUs; its base layer is HDR10-compatible
     * (CCID 1). When the phone declares no DV10 decoder, the app's own dav1d — which ignores the DV OBUs —
     * can play that base layer at full speed, where the system dav1d would be capped at 2048x2048 and crawl.
     * True Dolby Vision is shown only where a phone decoder declares profile 10, and there this stays false.
     * The picture is then HDR10 base layer, 8-bit output, and Details says so; it is never sold as DV.
     */
    public static boolean appDav1dForDvAv1(String mime, int dvProfile, boolean deviceDeclares) {
        return "video/dolby-vision".equals(mime) && dvProfile == 10 && !deviceDeclares;
    }

    /** Why, in one sentence, with the numbers that decide it. */
    public static String reason(int w, int h, int maxW, int maxH, boolean hdr) {
        if (hdr) return "the phone's own AV1 decoder \u2014 the app's dav1d would throw the HDR away";
        if (w > 0 && h > 0 && beyond(w, h, maxW, maxH))
            return "the app's own dav1d \u2014 this film is " + w + "\u00d7" + h + " and the phone's AV1 decoders top out at "
                + maxW + "\u00d7" + maxH;
        if (w > 0 && h > 0 && maxW > 0 && maxH > 0)
            return "the phone's own AV1 decoder (it declares up to " + maxW + "\u00d7" + maxH + ", and this film fits)";
        return "the phone's own AV1 decoder (no size limit was declared to argue with)";
    }
}
