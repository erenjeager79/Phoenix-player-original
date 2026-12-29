// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

/**
 * 0.2.4 "Match screen refresh to the video" (battery option, default OFF). Pure choice logic (host-tested):
 * the LOWEST refresh rate of at least 45 Hz that is a whole multiple of the video frame rate (within 0.6 %), so every
 * frame is shown for the same number of refreshes (no 3:2 judder) and the panel runs as slowly as possible.
 * Example: 23.976 fps on a 60/90/120/144 Hz phone -> 120 Hz; with a 48 Hz mode -> 48 Hz; 25 fps without 50/100 Hz -> no change.
 */
public final class DisplayRefresh {
    private DisplayRefresh() { }

    public static final float MIN_HZ = 45f, TOLERANCE = .006f;

    /** @return index into rates of the chosen refresh rate, or -1 = leave it to the system. */
    public static int pick(float fps, float[] rates) {
        if (!(fps >= 10f && fps <= 240f) || rates == null) return -1;
        int best = -1;
        for (int i = 0; i < rates.length; i++) {
            float r = rates[i];
            if (!(r >= MIN_HZ) || !Float.isFinite(r)) continue;
            int k = Math.round(r / fps);
            if (k < 1 || Math.abs(r - k * fps) / r > TOLERANCE) continue;
            if (best < 0 || r < rates[best] - .01f) best = i;
        }
        return best;
    }

    /**
     * 0.4.47: is the rate the panel is running a whole multiple of the video's frame rate? (The same test pick() uses,
     * exposed so the retry can ask "did the request actually work?" without duplicating the tolerance.)
     */
    public static boolean isEven(float fps, float now) {
        if (!(fps >= 10f) || !(now >= MIN_HZ) || !Float.isFinite(now)) return false;
        return Math.abs(now - Math.round(now / fps) * fps) / now <= TOLERANCE;
    }

    /**
     * 0.4.47 (register B1, primary 2): the HIGHEST rate that is a whole multiple of the frame rate, or -1. This is the
     * second ask when a phone ignores the first one: 48 Hz is a mode vendors dismiss, while 120/144 Hz are the modes
     * their own settings screen offers, so they are the ones a forced-rate list is likely to let through.
     * 24.000 fps on 60/90/120/144 → 144; 23.976 fps → 144 too (6 × 23.976 = 143.86, inside the 0.6 % tolerance).
     */
    public static int pickHighest(float fps, float[] rates) {
        if (!(fps >= 10f && fps <= 240f) || rates == null) return -1;
        int best = -1;
        for (int i = 0; i < rates.length; i++) {
            float r = rates[i];
            if (!(r >= MIN_HZ) || !Float.isFinite(r)) continue;
            long k = Math.round(r / fps);
            if (k < 1 || Math.abs(r - k * fps) / r > TOLERANCE) continue;
            if (best < 0 || r > rates[best] + .01f) best = i;
        }
        return best;
    }

    /**
     * 0.2.6.4: what happened after a request (pure, host-tested). now = rate the display reports 2-3 s later.
     */
    public static String verdict(float fps, float wantHz, float now) { return verdict(fps, wantHz, now, null); }

    /**
     * 0.2.8: rates among the screen's own modes that are even for this video, lowest first (e.g. "60 Hz or 120 Hz").
     * The tip names these instead of a fixed 120 Hz: the Pad 6 lists 120 Hz as a mode but its settings offer 60/90/144.
     */
    public static String evenRates(float fps, float[] modes) {
        if (modes == null || !(fps >= 10f)) return "";
        java.util.TreeSet<Integer> even = new java.util.TreeSet<>();
        for (float r : modes) {
            if (!(r >= MIN_HZ) || !Float.isFinite(r)) continue;
            long k = Math.round(r / fps);
            if (k >= 1 && Math.abs(r - k * fps) / r <= TOLERANCE) even.add(Math.round(r));
        }
        StringBuilder s = new StringBuilder();
        for (int r : even) s.append(s.length() == 0 ? "" : " or ").append(r).append(" Hz");
        return s.toString();
    }

    public static String verdict(float fps, float wantHz, float now, float[] modes) {
        if (Math.abs(now - wantHz) < 0.5f) return String.format(java.util.Locale.US, "screen switched to %.0f Hz", now);
        boolean even = fps >= 10f && now >= MIN_HZ && Math.abs(now - Math.round(now / fps) * fps) / now <= TOLERANCE;
        if (!even) {
            String ev = evenRates(fps, modes);
            return String.format(java.util.Locale.US, "the system kept %.0f Hz (not a multiple: some judder; the phone ignores app requests%s)", now,
                ev.isEmpty() ? "" : "; even for this video: " + ev + ", if the phone's display settings offer it");
        }
        long k = Math.round(now / fps);
        double slip = Math.abs(now - k * fps); // refreshes per second that do not fit: one repeated refresh every 1/slip s
        return String.format(java.util.Locale.US, "the system kept %.0f Hz", now) + (slip < 0.01
            ? String.format(java.util.Locale.US, " (= %d × %.3f fps: even, only more battery)", k, fps)
            : String.format(java.util.Locale.US, " (≈ %d × %.3f fps: one repeated refresh every %.0f s%s; more battery)",
                k, fps, 1 / slip, wantSlipText(fps, wantHz)));
    }

    private static String wantSlipText(float fps, float wantHz) {
        double w = Math.abs(wantHz - Math.round(wantHz / fps) * fps);
        return w < 0.01 ? String.format(java.util.Locale.US, ", %.0f Hz would be exact", wantHz)
            : String.format(java.util.Locale.US, ", %.0f Hz would be every %.0f s", wantHz, 1 / w);
    }

    /**
     * 0.4.52 (prompt part 5): the rate a film needs. Twice its own frame rate — 23.976 and 24 to 48, 25 to 50, 29.97 and 30
     * to 60 — and never above 60, whatever the panel offers. A 24.000 fps film on a 48 Hz panel is the goal; asking for
     * 144 Hz instead (0.4.47's escalation) was a mistake that cost battery and changed nothing.
     */
    public static float target(float fps) {
        if (!(fps > 0)) return 0;
        float t = fps * 2f;
        if (t <= 48f) return 48f;
        if (t <= 50f) return 50f;
        return 60f;
    }

    /** The index of the mode whose rate is closest to the target, or -1. */
    public static int nearest(float[] rates, float target) {
        if (rates == null || rates.length == 0 || !(target > 0)) return -1;
        int best = -1;
        float bestD = Float.MAX_VALUE;
        for (int i = 0; i < rates.length; i++) {
            float d = Math.abs(rates[i] - target);
            if (d < bestD) { bestD = d; best = i; }
        }
        return best;
    }
}
