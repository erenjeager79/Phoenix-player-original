// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import java.util.Locale;

/** Pure geometry for the video rectangle (Android-free so host tests can check it). */
public final class VideoGeometry {
    private VideoGeometry() { }

    public static final float MIN_SCALE = .25f, MAX_SCALE = 3f, MAX_PAN = .5f;

    /** One complete geometry setting (aspect mode + custom ratio + independent scale + pan). 0.2.4: global or per video. */
    public static final class Spec {
        public int aspect = Prefs.ASPECT_FIT;
        public float customW = 2.35f, customH = 1f, sx = 1f, sy = 1f, px = 0f, py = 0f;

        public Spec copy() {
            Spec s = new Spec();
            s.aspect = aspect; s.customW = customW; s.customH = customH; s.sx = sx; s.sy = sy; s.px = px; s.py = py;
            return s;
        }

        public float customAr(float fallback) { return customH > 0 ? customW / customH : fallback; }

        public String encode() {
            return String.format(Locale.US, "1;%d;%s;%s;%s;%s;%s;%s", aspect, customW, customH, sx, sy, px, py);
        }

        /** @return null for missing / malformed / unknown-version text (callers fall back to the global default). */
        public static Spec decode(String t) {
            if (t == null) return null;
            String[] f = t.split(";");
            if (f.length != 8 || !"1".equals(f[0])) return null;
            try {
                Spec s = new Spec();
                s.aspect = Integer.parseInt(f[1]);
                s.customW = Float.parseFloat(f[2]); s.customH = Float.parseFloat(f[3]);
                s.sx = Float.parseFloat(f[4]); s.sy = Float.parseFloat(f[5]);
                s.px = Float.parseFloat(f[6]); s.py = Float.parseFloat(f[7]);
                if (s.aspect < 0 || s.aspect >= Prefs.ASPECT_NAMES.length) return null;
                if (!(Float.isFinite(s.sx) && Float.isFinite(s.sy) && Float.isFinite(s.px) && Float.isFinite(s.py))) return null;
                return s;
            } catch (NumberFormatException e) {
                return null;
            }
        }
    }

    /**
     * 0.4.0: the Aspect dialog offers Fit, Original size, Stretch and Custom ratio only. A stored preset ratio (16:9, 4:3, 1.85,
     * 2.35, 2.39, 2.40, 21:9) becomes the same Custom ratio, so the picture looks as before; Fill (crop) becomes Fit.
     * Zoom and position are kept. Returns the same object.
     */
    public static Spec migrate(Spec s) {
        if (s == null || Prefs.aspectOffered(s.aspect)) return s;
        float w = 0, h = 1;
        switch (s.aspect) {
            case Prefs.ASPECT_16_9: w = 16; h = 9; break;
            case Prefs.ASPECT_4_3: w = 4; h = 3; break;
            case Prefs.ASPECT_185: w = 1.85f; break;
            case Prefs.ASPECT_235: w = 2.35f; break;
            case Prefs.ASPECT_239: w = 2.39f; break;
            case Prefs.ASPECT_240: w = 2.40f; break;
            case Prefs.ASPECT_21_9: w = 21; h = 9; break;
            default: break;
        }
        if (w > 0) { s.aspect = Prefs.ASPECT_CUSTOM; s.customW = w; s.customH = h; }
        else s.aspect = Prefs.ASPECT_FIT;
        return s;
    }

    /** Pinch zoom: multiplies width and height scale by the same factor, limited so both stay in [MIN_SCALE, MAX_SCALE]. */
    public static void zoom(Spec g, float factor) {
        if (!(factor > 0) || !Float.isFinite(factor)) return;
        float lo = Math.max(MIN_SCALE / g.sx, MIN_SCALE / g.sy), hi = Math.min(MAX_SCALE / g.sx, MAX_SCALE / g.sy);
        float f = lo > hi ? 1f : Math.max(lo, Math.min(hi, factor));
        g.sx *= f;
        g.sy *= f;
    }

    /** Two-finger drag: shifts the picture centre by a fraction of the view size, limited to +-MAX_PAN. */
    public static void pan(Spec g, float dx, float dy) {
        if (Float.isFinite(dx)) g.px = Math.max(-MAX_PAN, Math.min(MAX_PAN, g.px + dx));
        if (Float.isFinite(dy)) g.py = Math.max(-MAX_PAN, Math.min(MAX_PAN, g.py + dy));
    }

    public static int[] rect(int w, int h, float videoAr, Spec g, int videoPxW, int videoPxH) {
        return rect(w, h, videoAr, g.aspect, g.customAr(videoAr), g.sx, g.sy, g.px, g.py, videoPxW, videoPxH);
    }

    /** 0.2.0 signature (no pixel size: ORIGINAL falls back to Fit). */
    public static int[] rect(int w, int h, float videoAr, int mode, float customAr, float scaleX, float scaleY, float panX, float panY) {
        return rect(w, h, videoAr, mode, customAr, scaleX, scaleY, panX, panY, 0, 0);
    }

    /**
     * @param w,h view size in px; videoAr source display aspect (width * PAR / height)
     * @param mode Prefs.ASPECT_*; customAr used for ASPECT_CUSTOM
     * @param scaleX,scaleY independent width/height scale (1 = none); panX,panY centre shift as a fraction of the view size
     * @param videoPxW,videoPxH source size in display pixels (width already PAR-corrected), for ASPECT_ORIGINAL; 0 = unknown
     * @return {left, top, right, bottom}; may extend off-screen
     */
    public static int[] rect(int w, int h, float videoAr, int mode, float customAr, float scaleX, float scaleY, float panX, float panY,
                             int videoPxW, int videoPxH) {
        float ar = videoAr > 0 ? videoAr : 16f / 9f;
        float target = targetRatio(mode, ar, customAr);
        if (!(target > 0.1f && target < 10f)) target = ar;
        float vw, vh;
        if (mode == Prefs.ASPECT_STRETCH) { vw = w; vh = h; }
        else if (mode == Prefs.ASPECT_ORIGINAL && videoPxW > 0 && videoPxH > 0) { vw = videoPxW; vh = videoPxH; }
        else {
            boolean fitWidth = (w / (float) h) < target;
            if (mode == Prefs.ASPECT_FILL) fitWidth = !fitWidth;
            if (fitWidth) { vw = w; vh = w / target; } else { vh = h; vw = h * target; }
        }
        vw *= sane(scaleX);
        vh *= sane(scaleY);
        float cx = w / 2f + (Float.isFinite(panX) ? panX : 0) * w, cy = h / 2f + (Float.isFinite(panY) ? panY : 0) * h;
        int l = Math.round(cx - vw / 2), t = Math.round(cy - vh / 2);
        return new int[]{l, t, l + Math.max(2, Math.round(vw)), t + Math.max(2, Math.round(vh))};
    }

    static float targetRatio(int mode, float ar, float customAr) {
        switch (mode) {
            case Prefs.ASPECT_16_9: return 16f / 9;
            case Prefs.ASPECT_4_3: return 4f / 3;
            case Prefs.ASPECT_185: return 1.85f;
            case Prefs.ASPECT_235: return 2.35f;
            case Prefs.ASPECT_239: return 2.39f;
            case Prefs.ASPECT_240: return 2.40f;
            case Prefs.ASPECT_21_9: return 21f / 9;
            case Prefs.ASPECT_CUSTOM: return customAr;
            default: return ar;
        }
    }

    private static float sane(float s) { return Float.isFinite(s) ? Math.max(.1f, Math.min(5f, s)) : 1f; }
}
