// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import java.util.Locale;

/**
 * {@code net.silent} -- the counter that proves no socket is opened during a playback run.
 *
 * <p>The app's contract is that it is provably silent. The counter is incremented by anything that would open a
 * connection; the suite runs a full playback through every 0.8.0 stage and asserts the count is zero. It is paired with
 * a source scan for network APIs, because a counter only proves what was called, not what was compiled.</p>
 */
public final class NetAudit {

    private static int connects;
    private static String lastWhy = "";

    public static void attempted(String why) {
        connects++;
        lastWhy = why == null ? "" : why;
    }

    public static int count() {
        return connects;
    }

    public static String lastWhy() {
        return lastWhy;
    }

    public static void reset() {
        connects = 0;
        lastWhy = "";
    }

    public static String line() {
        return connects == 0 ? "no socket opened (0 connections)"
            : String.format(Locale.US, "%d connection attempts, last: %s", connects, lastWhy);
    }

    private NetAudit() {
    }
}
