// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.dsp;

import java.util.Locale;

/**
 * A1-7 "Satellite Surrounds" (prototype) -- spare phones as the real rear channels over the LAN.
 *
 * <p>The hard part is not audio, it is agreement about time. Each satellite estimates its offset from the master using
 * the only robust trick available without a shared clock: the <em>minimum</em> observed (arrival - master timestamp) over
 * a sliding window is the packet that suffered least transit delay, so it is the best available proxy for the true
 * offset. Then every packet is played at its master time plus a 60 ms playout buffer.</p>
 *
 * <p>What matters for the feature's honesty: a packet that arrives after its moment is <b>dropped and counted</b>. It is
 * never stretched, re-timed or smoothed into place, because a smoothed late packet is a real audio defect that no
 * counter would ever show.</p>
 *
 * <p>Off by default. Nothing here opens a socket; the transport is injected by the caller, which is why this class can
 * be measured on the host at all.</p>
 */
public final class SatelliteSync {

    /** The playout buffer, in milliseconds. */
    public static final int PLAYOUT_MS = 60;

    /** Offset filter window, in packets. 32 packets at 20 ms is 640 ms of memory. */
    public static final int FILTER_PACKETS = 32;

    /** Expected packet spacing, in milliseconds. */
    public static final int STEP_MS = 20;

    private final long[] window = new long[FILTER_PACKETS];
    private int head, filled;
    private long estimate = Long.MIN_VALUE;
    private int delivered, dropped;
    private long worstErrorMs;

    /** One received packet: the master's timestamp on it, and this device's local arrival time. */
    public void onPacket(long masterTsMs, long localArrivalMs) {
        long sample = localArrivalMs - masterTsMs;
        window[head] = sample;
        head = (head + 1) % FILTER_PACKETS;
        if (filled < FILTER_PACKETS) filled++;
        long min = Long.MAX_VALUE;
        for (int i = 0; i < filled; i++) min = Math.min(min, window[i]);
        estimate = min;
        long dueLocal = masterTsMs + estimate + PLAYOUT_MS;
        if (localArrivalMs > dueLocal) dropped++;
        else delivered++;
    }

    public long offsetMs() { return estimate == Long.MIN_VALUE ? 0 : estimate; }

    /** Local playout time for a packet, which is also the value a jitter buffer schedules against. */
    public long playoutLocalMs(long masterTsMs) { return masterTsMs + offsetMs() + PLAYOUT_MS; }

    public int delivered() { return delivered; }
    public int dropped() { return dropped; }
    public long worstErrorMs() { return worstErrorMs; }

    public void noteError(long errMs) { worstErrorMs = Math.max(worstErrorMs, Math.abs(errMs)); }

    public String line() {
        return String.format(Locale.US, "satellite: offset %d ms, %d packets played, %d dropped (counted, never smoothed),"
            + " worst offset error %d ms", offsetMs(), delivered, dropped, worstErrorMs);
    }
}
