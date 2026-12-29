// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.video.breath;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * 0.13.0 step B: what this film looked like last time you watched it.
 *
 * <p>The whole point of learning rather than only sensing: on a replay the player knows the cut is coming and can start
 * the ease before it, instead of chasing it. Segments are {@code [startMs, endMs)} → rectangle on the 256 grid, sorted,
 * with gaps allowed and <b>never bridged</b> — a gap is honest ("we did not see this part"), and {@code rectAt} returns
 * null there so the caller falls back to the live detector.</p>
 *
 * <p>Serialised as {@code 'A','S','P','1', int duration, int count, count × (int start, int end, short x0,y0,x1,y1)},
 * big-endian, so a table is {@code 12 + 16n} bytes — a feature-length film at one segment per shot is a few tens of
 * kilobytes, and the store refuses anything larger than {@link #MAX_SEGMENTS}.</p>
 */
public final class AspectTable {

    public static final int MAX_SEGMENTS = 4000;
    private static final byte[] MAGIC = {'A', 'S', 'P', '1'};

    private int durationMs;
    private int n;
    private int[] start = new int[16], end = new int[16];
    private short[] x0 = new short[16], y0 = new short[16], x1 = new short[16], y1 = new short[16];
    private boolean dirty;

    public AspectTable() { }

    public int size() { return n; }

    public int durationMs() { return durationMs; }

    public boolean dirty() { return dirty; }

    public void clearDirty() { dirty = false; }

    public void clear() {
        n = 0;
        dirty = true;
    }

    public void setDuration(int ms) {
        if (ms != durationMs) { durationMs = ms; dirty = true; }
    }

    /** Opens a new segment. Anything already covering that time is closed at {@code startMs}. */
    public boolean begin(int startMs, int[] rect) {
        if (rect == null || !valid(rect)) return false;
        if (n > 0 && end[n - 1] > startMs) end[n - 1] = startMs;
        if (n == MAX_SEGMENTS) return false;
        for (int i = n - 1; i >= 0; i--) if (start[i] > startMs) n = i;      // truncate anything after a seek backwards
        grow(n + 1);
        start[n] = startMs;
        end[n] = startMs;
        x0[n] = (short) rect[0]; y0[n] = (short) rect[1];
        x1[n] = (short) rect[2]; y1[n] = (short) rect[3];
        n++;
        dirty = true;
        return true;
    }

    /** Moves the last segment's end forward; never backwards, and never past a later segment's start. */
    public void extend(int endMs) {
        if (n == 0) return;
        int e = Math.max(end[n - 1], endMs);
        if (n > 1) e = Math.min(e, start[n - 1] + Integer.MAX_VALUE / 4);
        if (e != end[n - 1]) { end[n - 1] = e; dirty = true; }
    }

    /** The rectangle for a time, or null when this table has nothing to say about it. */
    public int[] rectAt(int tMs) {
        int i = indexAt(tMs);
        if (i < 0) return null;
        return new int[]{x0[i], y0[i], x1[i], y1[i]};
    }

    /** Widens the segment covering {@code tMs} so it includes {@code rect}. Used when live evidence disagrees. */
    public boolean expandAt(int tMs, int[] rect) {
        if (rect == null || !valid(rect)) return false;
        int i = indexAt(tMs);
        if (i < 0) return false;
        int nx0 = Math.min(x0[i], rect[0]), ny0 = Math.min(y0[i], rect[1]);
        int nx1 = Math.max(x1[i], rect[2]), ny1 = Math.max(y1[i], rect[3]);
        if (nx0 == x0[i] && ny0 == y0[i] && nx1 == x1[i] && ny1 == y1[i]) return false;
        x0[i] = (short) nx0; y0[i] = (short) ny0; x1[i] = (short) nx1; y1[i] = (short) ny1;
        dirty = true;
        return true;
    }

    /** The next segment boundary strictly after {@code tMs}, or Integer.MAX_VALUE. */
    public int nextStartAfter(int tMs) {
        for (int i = 0; i < n; i++) if (start[i] > tMs) return start[i];
        return Integer.MAX_VALUE;
    }

    /** Drops segments with no duration and merges neighbours that agree, so a table stays compact. */
    public void compact() {
        int w = 0;
        for (int r = 0; r < n; r++) {
            if (end[r] <= start[r]) continue;
            if (w > 0 && start[r] == end[w - 1] && sameRect(w - 1, r)) { end[w - 1] = end[r]; continue; }
            start[w] = start[r]; end[w] = end[r];
            x0[w] = x0[r]; y0[w] = y0[r]; x1[w] = x1[r]; y1[w] = y1[r];
            w++;
        }
        if (w != n) { n = w; dirty = true; }
    }

    public byte[] toBytes() {
        ByteBuffer b = ByteBuffer.allocate(12 + 16 * n).order(ByteOrder.BIG_ENDIAN);
        b.put(MAGIC).putInt(durationMs).putInt(n);
        for (int i = 0; i < n; i++) {
            b.putInt(start[i]).putInt(end[i]).putShort(x0[i]).putShort(y0[i]).putShort(x1[i]).putShort(y1[i]);
        }
        return b.array();
    }

    /** @return null for anything this version did not write, or for a table belonging to a different edit. */
    public static AspectTable fromBytes(byte[] bytes, int expectedDurationMs) {
        if (bytes == null || bytes.length < 12) return null;
        ByteBuffer b = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN);
        for (byte m : MAGIC) if (b.get() != m) return null;
        int dur = b.getInt();
        int count = b.getInt();
        if (count < 0 || count > MAX_SEGMENTS) return null;
        if (bytes.length != 12 + 16 * count) return null;
        if (expectedDurationMs > 0 && Math.abs(dur - expectedDurationMs) > 1000) return null;
        AspectTable t = new AspectTable();
        t.durationMs = dur;
        t.grow(count);
        for (int i = 0; i < count; i++) {
            int s = b.getInt(), e = b.getInt();
            int a = b.getShort(), c = b.getShort(), d = b.getShort(), f = b.getShort();
            int[] r = {a, c, d, f};
            if (e <= s || !valid(r)) continue;                      // drop garbage rather than trusting it
            t.start[t.n] = s; t.end[t.n] = e;
            t.x0[t.n] = (short) a; t.y0[t.n] = (short) c; t.x1[t.n] = (short) d; t.y1[t.n] = (short) f;
            t.n++;
        }
        t.dirty = false;
        return t;
    }

    /** A one-line description for the Details report. */
    public String describe() {
        return "segs=" + n + " dur=" + (durationMs / 1000) + "s" + (dirty ? " (unsaved)" : "");
    }

    // ---------------------------------------------------------------- internals

    private int indexAt(int tMs) {
        for (int i = 0; i < n; i++) if (tMs >= start[i] && tMs < end[i]) return i;
        return -1;
    }

    private boolean sameRect(int a, int b) {
        return x0[a] == x0[b] && y0[a] == y0[b] && x1[a] == x1[b] && y1[a] == y1[b];
    }

    private static boolean valid(int[] r) {
        return r != null && r.length == 4 && r[0] >= 0 && r[1] >= 0 && r[2] <= ActiveRectDetector.N
                && r[3] <= ActiveRectDetector.N && r[0] < r[2] && r[1] < r[3];
    }

    private void grow(int need) {
        if (need <= start.length) return;
        int cap = Math.min(MAX_SEGMENTS, Math.max(need, start.length * 2));
        start = java.util.Arrays.copyOf(start, cap);
        end = java.util.Arrays.copyOf(end, cap);
        x0 = java.util.Arrays.copyOf(x0, cap);
        y0 = java.util.Arrays.copyOf(y0, cap);
        x1 = java.util.Arrays.copyOf(x1, cap);
        y1 = java.util.Arrays.copyOf(y1, cap);
    }

    /** Only for tests and the store. */
    public String dump() {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (int i = 0; i < n; i++) {
            o.write(String.format(java.util.Locale.US, "%d-%d[%d,%d,%d,%d] ", start[i], end[i], x0[i], y0[i], x1[i], y1[i])
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8), 0, (String.format(java.util.Locale.US,
                    "%d-%d[%d,%d,%d,%d] ", start[i], end[i], x0[i], y0[i], x1[i], y1[i])).length());
        }
        return o.toString();
    }
}
