// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.video;

import android.media.MediaCodecInfo;
import android.media.MediaCodecList;

/**
 * 0.13.1 — what this phone's own AV1 decoders <em>declare</em> they can do, asked once and remembered.
 *
 * <p>The numbers here are the ones the phone publishes through {@code MediaCodecList}: not what it can really decode,
 * what it says it can. That distinction is the whole point. A decoder that declares 2048×2048 and is handed
 * 3840×2160 will be configured — Android does not refuse — and will then crawl, with every frame past the first few
 * seconds thrown away at the renderer. The declaration is the only evidence available before the film starts, so it is
 * what the routing decision is allowed to use.</p>
 *
 * <p>Uses the platform's own {@link MediaCodecInfo.VideoCapabilities} answers rather than Media3's model, because Media3
 * does not expose declared sizes and this class is only about declared sizes.</p>
 */
public final class Av1Caps {
    private Av1Caps() { }

    private static volatile boolean loaded;
    private static MediaCodecInfo.VideoCapabilities[] caps = new MediaCodecInfo.VideoCapabilities[0];
    private static int maxW, maxH;

    private static synchronized void load() {
        if (loaded) return;
        loaded = true;
        java.util.ArrayList<MediaCodecInfo.VideoCapabilities> found = new java.util.ArrayList<>();
        int w = 0, h = 0;
        try {
            for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
                if (info.isEncoder()) continue;
                boolean av1 = false;
                try {
                    for (String t : info.getSupportedTypes()) if (VideoDecodePolicy.AV1.equalsIgnoreCase(t)) av1 = true;
                } catch (Throwable ignored) { continue; }
                if (!av1) continue;
                try {
                    MediaCodecInfo.VideoCapabilities v = info.getCapabilitiesForType(VideoDecodePolicy.AV1).getVideoCapabilities();
                    if (v == null) continue;
                    found.add(v);
                    w = Math.max(w, v.getSupportedWidths().getUpper());
                    h = Math.max(h, v.getSupportedHeights().getUpper());
                } catch (Throwable ignored) { }
            }
        } catch (Throwable ignored) { }
        caps = found.toArray(new MediaCodecInfo.VideoCapabilities[0]);
        maxW = w;
        maxH = h;
    }

    /** The largest width any AV1 decoder here declares, or 0 when none declared one. */
    public static int maxWidth() { load(); return maxW; }

    /** The largest height any AV1 decoder here declares, or 0 when none declared one. */
    public static int maxHeight() { load(); return maxH; }

    /**
     * Does some AV1 decoder on this phone declare this size — and rate, when the rate is known?
     * An unreadable size answers {@code true}: never reroute a film on a guess.
     */
    public static boolean phoneSupports(int w, int h, float fps) {
        if (w <= 0 || h <= 0) return true;
        load();
        for (MediaCodecInfo.VideoCapabilities v : caps) {
            try {
                if (fps > 0 ? v.areSizeAndRateSupported(w, h, fps) : v.isSizeSupported(w, h)) return true;
            } catch (Throwable ignored) { }
        }
        return false;
    }

    /** "2048×2048", the widest declaration on this phone, or null when nothing was declared. */
    public static String limit() {
        load();
        return maxW > 0 && maxH > 0 ? maxW + "\u00d7" + maxH : null;
    }
}
