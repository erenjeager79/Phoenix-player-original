// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

/**
 * 0.4.7 water-orb play button: the rotating water surface (pure Java, host-tested and benchmarked).
 *
 * <p>The surface is a procedural texture in longitude / latitude: wide wavy bands running diagonally (upper-left to
 * lower-right at the front), pale ice blue at the top, mid blues, and the two darkest bands in the lower third separated by
 * thin pale highlight stripes, with small bright highlights along the band edges (palette measured from the reference).
 * It is mapped onto a sphere seen from the front: every pixel of the disc has a fixed longitude (atan2(x, z)) and latitude
 * (asin(y)), computed once per size. Turning the sphere around its vertical axis only shifts the longitude, so a frame is one
 * table lookup per pixel: bands move fastest in the middle and squeeze together at the left and right edges, exactly as a
 * globe does. Rim, glow, highlight and icon are drawn separately and never turn.
 */
public final class WaterOrb {
    /** Texture size: longitude (wraps; power of two) x latitude. */
    public static final int TEX_W = 512, TEX_H = 192;
    /** One full turn takes this long (s). Easing to a stop / back up takes {@link #EASE_S}. */
    public static final float TURN_S = 6f, EASE_S = 0.6f;

    /** Measured palette of the reference orb, top to bottom. */
    public static final int[] PALETTE = {0xFFBBD0E1, 0xFF9CB7D1, 0xFF8BA5C3, 0xFF7A9BC0, 0xFF6E88AD, 0xFF5E7AA5, 0xFF516691, 0xFF3A4A73};
    /** Band edges (latitude 0 = top, 1 = bottom): the lower third holds the two darkest bands. */
    static final float[] EDGES = {0f, 0.12f, 0.23f, 0.34f, 0.45f, 0.56f, 0.67f, 0.835f, 1f};
    static final int STRIPE = 0xFFD6E3EE, FOAM = 0xFFE8F0F6;

    private static int[] texture;
    /** 0.4.8 caustic veins: same size, greyscale brightness in the alpha channel, built once. */
    private static int[] caustic;
    /** 0.4.8: the last custom band palette rendered (single-slot cache). */
    private static int[] themedPal;
    private static int themedStripe;
    private static int[] themed;

    /** The surface texture (built once, ~100k pixels). */
    public static synchronized int[] texture() {
        if (texture != null) return texture;
        texture = build(PALETTE, STRIPE);
        return texture;
    }

    /** 0.4.8: the surface for a custom band palette + stripe (OrbTheme); the reference gives the default texture. */
    public static synchronized int[] texture(int[] pal, int stripe) {
        if (pal == null || (java.util.Arrays.equals(pal, PALETTE) && stripe == STRIPE)) return texture();
        if (themed != null && java.util.Arrays.equals(pal, themedPal) && stripe == themedStripe) return themed;
        themedPal = pal.clone();
        themedStripe = stripe;
        themed = build(pal, stripe);
        return themed;
    }

    private static int[] build(int[] pal, int stripe) {
        int[] t = new int[TEX_W * TEX_H];
        for (int iv = 0; iv < TEX_H; iv++) {
            float v = iv / (float) (TEX_H - 1);
            for (int iu = 0; iu < TEX_W; iu++) {
                double u = iu / (double) TEX_W, a = 2 * Math.PI * u;
                // tilt: bands fall to the right at the front (u = 0), integer frequencies so the texture wraps without a seam
                double tilt = 0.085 * Math.sin(a) + 0.022 * Math.sin(3 * a + 1.3) + 0.010 * Math.sin(7 * a + 0.4);
                double vv = v + tilt + 0.010 * Math.sin(2 * Math.PI * (5 * u + 3 * v));
                vv = Math.max(0, Math.min(0.9999, vv));
                int band = 0;
                while (band < pal.length - 1 && vv >= EDGES[band + 1]) band++;
                double f = (vv - EDGES[band]) / (EDGES[band + 1] - EDGES[band]);
                int c = pal[band];
                // liquid sheen inside a band: lighter at its upper edge, darker at the lower one
                c = f < 0.5 ? mix(lighten(c, 0.10f), c, (float) (f * 2)) : mix(c, darken(c, 0.08f), (float) ((f - 0.5) * 2));
                // small bright highlights along the upper band edges (ripples)
                if (f < 0.16 && band > 0) {
                    double ripple = Math.pow(Math.max(0, Math.sin(2 * Math.PI * (11 * u + 2.0 * v) + band)), 3);
                    c = mix(c, 0xFFFFFFFF, (float) ((1 - f / 0.16) * 0.55 * ripple));
                }
                // thin pale highlight stripes between the lower bands
                if (band >= 6 && f < 0.07) c = mix(stripe, c, (float) (f / 0.07));
                t[iv * TEX_W + iu] = c;
            }
        }
        return t;
    }

    /**
     * 0.4.8 caustic veins (light through water): thin bright curves where two sine fields cross, tileable in longitude
     * (integer frequencies) so the scroll never seams. Stored as white with the brightness in alpha; one build, ~100k pixels.
     */
    public static synchronized int[] caustics() {
        if (caustic != null) return caustic;
        int[] c = new int[TEX_W * TEX_H];
        for (int iv = 0; iv < TEX_H; iv++) {
            float v = iv / (float) (TEX_H - 1);
            for (int iu = 0; iu < TEX_W; iu++) {
                double u = iu / (double) TEX_W;
                double a = Math.sin(2 * Math.PI * (4 * u + 3 * v) + 0.7) * Math.sin(2 * Math.PI * (3 * u - 4 * v) + 2.1);
                double b = Math.sin(2 * Math.PI * (7 * u + 5 * v) + 4.3) * 0.6;
                double vein = Math.pow(Math.max(0, a + b * 0.5), 3); // thin crossing veins, mostly dark
                int k = (int) Math.min(255, Math.round(vein * 340));
                c[iv * TEX_W + iu] = (k << 24) | 0xE8F0F6;
            }
        }
        caustic = c;
        return c;
    }

    /**
     * 0.4.8 themed render: the surface for the theme's bands, the caustic veins scrolling at their own speed with a slow
     * brightness pulse (ripple intensity scales them), and the theme's water opacity. {@code render(phase)} is unchanged —
     * this is one extra (usually skipped) lookup per pixel, still inside the 1 ms budget.
     */
    public void render(double phase, float t, OrbTheme th) {
        int[] tex = th == null ? texture() : texture(th.bands, th.stripe), px = pixels, rw = row, ln = lon;
        int s = shift(phase), mask = TEX_W - 1;
        boolean ca = th != null && th.caustics && th.ripple > 0;
        int[] cv = ca ? caustics() : null;
        int s2 = ca ? shift(phase * 1.7 + t * 0.05) : 0;
        float k = ca ? (th.ripple / 100f) * (0.75f + 0.25f * (float) Math.sin(t * 1.7)) : 0;
        int op = th == null ? 255 : OrbTheme.clamp(th.waterOpacity, 40, 100) * 255 / 100;
        for (int i = 0, len = px.length; i < len; i++) {
            int l = ln[i];
            if (l < 0) { px[i] = 0; continue; }
            int c = tex[rw[i] + ((l + s) & mask)];
            if (ca) {
                int vein = cv[rw[i] + ((l + s2) & mask)] >>> 24;
                if (vein != 0) c = mixCaustic(c, vein, k);
            }
            if (op < 255) c = (c & 0x00FFFFFF) | (((((c >>> 24) * op) + 127) / 255) << 24);
            px[i] = c;
        }
    }

    /** Blends the caustic colour (#E8F0F6) over the water by vein brightness × intensity. */
    static int mixCaustic(int c, int vein, float k) {
        float f = (vein / 255f) * k;
        if (f <= 0f) return c;
        if (f > 1f) f = 1f;
        int r = Math.round(((c >> 16) & 0xFF) * (1 - f) + 0xE8 * f),
            g = Math.round(((c >> 8) & 0xFF) * (1 - f) + 0xF0 * f),
            b = Math.round((c & 0xFF) * (1 - f) + 0xF6 * f);
        return (c & 0xFF000000) | (r << 16) | (g << 8) | b;
    }

    // ------------------------------------------------------------------ per-size mapping
    /** Body diameter in pixels (square bitmap n x n). */
    public final int n;
    /** For each pixel: texture row offset (lat * TEX_W) and longitude index, or -1 outside the disc. */
    final int[] row, lon;
    public final int[] pixels;

    public WaterOrb(int n) {
        this.n = Math.max(8, n);
        row = new int[this.n * this.n];
        lon = new int[this.n * this.n];
        pixels = new int[this.n * this.n];
        float r = this.n / 2f;
        for (int py = 0; py < this.n; py++) {
            for (int px = 0; px < this.n; px++) {
                int i = py * this.n + px;
                double x = (px + 0.5 - r) / r, y = (py + 0.5 - r) / r, q = x * x + y * y;
                if (q >= 1.0) { lon[i] = -1; continue; }
                double z = Math.sqrt(1 - q);
                lon[i] = longitudeIndex(x, z);
                row[i] = latitudeIndex(y) * TEX_W;
            }
        }
    }

    /** Spherical mapping, longitude: atan2(x, z) in [-pi/2, pi/2] at the front -> texture column. */
    public static int longitudeIndex(double x, double z) {
        double lam = Math.atan2(x, z);
        return (int) Math.floor((lam / (2 * Math.PI)) * TEX_W + TEX_W) & (TEX_W - 1);
    }

    /** Spherical mapping, latitude: asin(y) (y down) -> texture row. */
    public static int latitudeIndex(double y) {
        double phi = Math.asin(Math.max(-1, Math.min(1, y)));
        int k = (int) Math.round((phi / Math.PI + 0.5) * (TEX_H - 1));
        return Math.max(0, Math.min(TEX_H - 1, k));
    }

    /** Texture column shift for a rotation phase (turns, any real number): the surface moves to the right as it grows. */
    public static int shift(double phase) {
        double f = phase - Math.floor(phase);
        return (TEX_W - (int) Math.round(f * TEX_W)) & (TEX_W - 1);
    }

    /** Renders the surface for a rotation phase into {@link #pixels} (transparent outside the disc). */
    public void render(double phase) {
        int[] t = texture(), px = pixels, rw = row, ln = lon;
        int s = shift(phase), mask = TEX_W - 1;
        for (int i = 0, len = px.length; i < len; i++) {
            int l = ln[i];
            px[i] = l < 0 ? 0 : t[rw[i] + ((l + s) & mask)];
        }
    }

    // ------------------------------------------------------------------ spin state (eases to a stop over EASE_S)
    /** Rotation state: phase in turns, speed 0..1 (1 = one turn per TURN_S). */
    public static final class Spin {
        public double phase;
        public float speed;
        public boolean playing;

        /** Advances by dt seconds; speed ramps linearly towards 1 (playing) or 0 over EASE_S. Returns true while moving. */
        public boolean step(float dt) {
            if (dt < 0) dt = 0;
            if (dt > 0.1f) dt = 0.1f; // after a pause in drawing: no jump
            float target = playing ? 1f : 0f, d = dt / EASE_S;
            float before = speed;
            speed = speed < target ? Math.min(target, speed + d) : Math.max(target, speed - d);
            phase += (before + speed) / 2f * dt / TURN_S;
            if (phase > 1e6) phase -= Math.floor(phase);
            return speed > 0f || target > 0f;
        }

        public boolean moving() { return speed > 0f || playing; }
    }

    // ------------------------------------------------------------------ colour helpers
    static int mix(int a, int b, float f) {
        f = Math.max(0, Math.min(1, f));
        int r = Math.round(((a >> 16) & 0xFF) * (1 - f) + ((b >> 16) & 0xFF) * f), g = Math.round(((a >> 8) & 0xFF) * (1 - f) + ((b >> 8) & 0xFF) * f),
            bl = Math.round((a & 0xFF) * (1 - f) + (b & 0xFF) * f);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }

    static int lighten(int c, float f) { return mix(c, 0xFFFFFFFF, f); }
    static int darken(int c, float f) { return mix(c, 0xFF000000, f); }
}
