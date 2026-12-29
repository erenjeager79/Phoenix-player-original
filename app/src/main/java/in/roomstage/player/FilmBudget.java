// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import java.util.Locale;

/**
 * A7-1 "Film Budget" -- how long you can actually watch, and shedding a stage before the phone decides for you.
 *
 * <p>A single average drain figure is a lie the moment the drain is accelerating (4K, Dolby Vision, contours and
 * binaural all ramp the SoC). So the forecast fits the trend over the measured history and integrates that trend until
 * the battery is gone; on a constant-drain mode it degenerates to the simple division, which is the correct behaviour
 * for a flat curve.</p>
 *
 * <p>Shedding happens <em>before</em> the thermal throttle, not after it: the expensive stage goes while the picture is
 * still smooth, and the app says which stage it shed and at what minute.</p>
 */
public final class FilmBudget {

    /** Distance before a predicted throttle at which the expensive stage is shed, in minutes. */
    public static final int SHED_LEAD_MIN = 2;

    private FilmBudget() {
    }

    /** Simple forecast for a flat drain. */
    public static float forecastMinutes(float batteryMah, float drainMahPerMin) {
        if (drainMahPerMin <= 0f) return Float.MAX_VALUE;
        return batteryMah / drainMahPerMin;
    }

    /**
     * Forecast from the measured per-minute drain history: least-squares slope, then the time at which the integral of
     * the trend exhausts the battery. Falls back to the flat answer when there is no usable trend.
     */
    public static float forecastMinutes(float batteryMah, float[] drainHistory) {
        if (drainHistory == null || drainHistory.length < 2) {
            return forecastMinutes(batteryMah, drainHistory == null || drainHistory.length == 0 ? 0f : drainHistory[0]);
        }
        int n = drainHistory.length;
        float mx = (n - 1) / 2f, my = 0f;
        for (float v : drainHistory) my += v;
        my /= n;
        float num = 0f, den = 0f;
        for (int i = 0; i < n; i++) {
            float dx = i - mx;
            num += dx * (drainHistory[i] - my);
            den += dx * dx;
        }
        float slope = den == 0f ? 0f : num / den;
        float intercept = my - slope * mx; // drain at the start of the history
        float start = drainHistory[n - 1]; // current drain
        if (slope <= 0f) return forecastMinutes(batteryMah, Math.max(0.001f, start));
        // integral of (start + slope*k) for k = 1..T equals battery: slope*T^2/2 + start*T - battery = 0
        double a = slope / 2.0, b = start, c = -batteryMah;
        double disc = b * b - 4 * a * c;
        if (disc <= 0) return forecastMinutes(batteryMah, start);
        double t = (-b + Math.sqrt(disc)) / (2 * a);
        return (float) Math.max(0.5, t);
    }

    /** True when the heavy stage must be shed now: the predicted throttle is inside the lead time. */
    public static boolean shedNow(float minutesToThrottle) {
        return minutesToThrottle <= SHED_LEAD_MIN;
    }

    public static String shedLine(String stage, float atMinute) {
        return String.format(Locale.US, "Shed %s at %s min -- before the phone throttled, not after", stage,
            String.format(Locale.US, "%.0f", atMinute));
    }

    public static String forecastLine(float minutes) {
        if (minutes >= Float.MAX_VALUE / 2) return "Film budget: draining too slowly to matter";
        return String.format(Locale.US, "Film budget: about %d min of watching left in this mode", Math.round(minutes));
    }
}
