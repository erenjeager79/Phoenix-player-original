// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import java.util.Locale;

/**
 * 0.2.4 battery drain readout for the Info overlay / codec report (pure, host-tested). Uses the fuel gauge's charge
 * counter (uAh, fine-grained) when the phone reports one, otherwise the whole-percent level. Charging restarts the
 * measurement. This only reads what Android reports; it does not change playback.
 */
public final class BatteryLog {
    public static final long MIN_MS = 3 * 60_000L;
    private long t0 = -1, tLast;
    private int pct0, pctLast;
    private long cc0, ccLast;

    public void reset() { t0 = -1; }

    /** @param chargeUah BATTERY_PROPERTY_CHARGE_COUNTER (<= 0 if unsupported) */
    public void sample(long nowMs, int pct, long chargeUah, boolean charging) {
        if (charging || pct <= 0) { t0 = -1; pctLast = pct; return; }
        if (t0 < 0 || (cc0 > 0) != (chargeUah > 0)) { t0 = nowMs; pct0 = pct; cc0 = chargeUah; }
        tLast = nowMs; pctLast = pct; ccLast = chargeUah;
    }

    /** Drain in % of a full battery per hour (positive = discharging), or NaN while still measuring. */
    public double pctPerHour() {
        if (t0 < 0) return Double.NaN;
        long dt = tLast - t0;
        if (dt < MIN_MS) return Double.NaN;
        double hours = dt / 3_600_000.0;
        if (cc0 > 0 && ccLast > 0 && pctLast > 0) {
            double full = ccLast * 100.0 / pctLast; // uAh for 100 %
            return (cc0 - ccLast) / full * 100.0 / hours;
        }
        if (pct0 == pctLast) return Double.NaN; // whole-percent gauge has not moved yet
        return (pct0 - pctLast) / hours;
    }

    public String label(boolean charging) {
        if (charging) return pctLast + " % · charging (drain not measured)";
        double r = pctPerHour();
        long min = t0 < 0 ? 0 : (tLast - t0) / 60_000;
        if (Double.isNaN(r)) return pctLast + " % · measuring drain (" + min + " min)";
        return String.format(Locale.US, "%d %% · %.1f %%/h over %d min (%s)", pctLast, r, min, cc0 > 0 ? "charge counter" : "whole-% gauge");
    }
}
