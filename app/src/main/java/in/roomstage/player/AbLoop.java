// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

/** 0.2.5 A-B repeat: first press sets A, second sets B (must be at least MIN_LEN after A), third clears. Android-free. */
public final class AbLoop {
    public static final long MIN_LEN = 500;
    public long a = -1, b = -1;

    /** @return the new state: 0 off, 1 A set, 2 looping A-B. A second press before A + MIN_LEN moves A instead. */
    public int press(long posMs) {
        if (a < 0) { a = Math.max(0, posMs); b = -1; }
        else if (b < 0) { if (posMs >= a + MIN_LEN) b = posMs; else a = Math.max(0, posMs); }
        else { a = -1; b = -1; }
        return state();
    }

    public int state() { return a < 0 ? 0 : b < 0 ? 1 : 2; }

    public void clear() { a = -1; b = -1; }

    /** @return the position to jump to (A) when playback reached B, else -1. */
    public long jumpTarget(long posMs) {
        if (state() != 2) return -1;
        return posMs >= b ? a : -1;
    }
}
