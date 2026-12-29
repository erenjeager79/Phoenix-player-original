// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.video.breath;

/**
 * 0.13.0 step B: which part of the probe grid is actually picture.
 *
 * <p>The probe pass renders the frame into a 256×256 RGBA8 target with {@code max(r,g,b)} written to the red channel,
 * so this class sees one byte per cell and never touches a colour space or a transfer function — the value is "how
 * bright is this cell", in whatever encoding the shader sampled.</p>
 *
 * <p>The three answers matter more than the rectangle:</p>
 * <ul>
 *   <li>{@link #OK} — a confident active rectangle.</li>
 *   <li>{@link #BLACK} — nothing lit at all (a fade, a black frame). Hold; do not move the picture.</li>
 *   <li>{@link #AMBIGUOUS} — lit, but not enough of it to be a picture (a lamp in a dark room, credits on black).
 *   The caller must show the <b>full frame</b>: guessing here would crop real picture.</li>
 * </ul>
 */
public final class ActiveRectDetector {

    public static final int OK = 0, BLACK = 1, AMBIGUOUS = 2;
    /** Probe grid edge. */
    public static final int N = 256;
    /** A cell is lit at or above this value (0..255). */
    public static final int THR = 26;
    /** A row or column counts as content only when it has more than this many lit cells (speckle rejection). */
    public static final int SPECK = 2;
    /** A gap of up to this many rows/columns inside the content band is still one band (a dark line in a picture). */
    public static final int GAP_ROWS = 2;
    /** One cell of breathing room around the detected content, so a soft edge is never shaved. */
    public static final int PAD = 1;
    /** Content must span at least this share of the grid, or the sample is ambiguous. */
    public static final int MIN_EXTENT_Y_PCT = 55, MIN_EXTENT_X_PCT = 50;

    private final int[] rowCount = new int[N];
    private final int[] colCount = new int[N];
    private final byte[] rgba;

    public ActiveRectDetector() {
        this(new byte[N * N * 4]);
    }

    /** @param rgba scratch of {@code 256*256*4} bytes, so a caller can hand in its own probe buffer. */
    public ActiveRectDetector(byte[] rgba) {
        if (rgba == null || rgba.length < N * N * 4) throw new IllegalArgumentException("probe buffer");
        this.rgba = rgba;
    }

    public void setThreshold(int thr) { /* reserved: THR is a constant until the pref is wired in step B2 */ }

    /**
     * @param bottomUp true when the buffer's first row is the bottom of the picture (GL read order)
     * @param out receives {x0,y0,x1,y1} with x1,y1 exclusive; set to the full grid when the answer is not OK
     * @return {@link #OK}, {@link #BLACK} or {@link #AMBIGUOUS}
     */
    public int detect(boolean bottomUp, int[] out) {
        java.util.Arrays.fill(rowCount, 0);
        java.util.Arrays.fill(colCount, 0);
        int litTotal = 0;
        for (int y = 0; y < N; y++) {
            int row = y * N * 4;
            int count = 0;
            for (int x = 0; x < N; x++) {
                int v = rgba[row + x * 4] & 0xFF;              // red channel only: the shader wrote max(r,g,b) there
                if (v >= THR) {
                    count++;
                    colCount[x]++;
                    litTotal++;
                }
            }
            rowCount[bottomUp ? N - 1 - y : y] = count;
        }
        if (litTotal == 0) {
            full(out);
            return BLACK;
        }
        // The picture is the LONGEST CONTIGUOUS band of content rows, not the union of everything lit. That one choice
        // is what makes a caption burned into the letterbox a non-event: the caption is a strip of rows with black
        // between it and the picture, so it is not part of the band at all, and nothing moves when it appears or goes.
        int top = -1, bottom = -1, best = -1;
        for (int[] run : runs(rowCount)) {
            int len = run[1] - run[0];
            if (len > best) { best = len; top = run[0]; bottom = run[1]; }
        }
        if (top < 0) {
            full(out);
            return BLACK;                                  // lit, but no row is content: speckle, not picture
        }
        // columns are only counted inside the content band, so a lit column outside it cannot widen the picture
        for (int x = 0; x < N; x++) {
            int c = 0;
            for (int y = top; y <= bottom; y++) if ((rgba[(y * N + x) * 4] & 0xFF) >= THR) c++;
            colCount[x] = c;
        }
        int left = -1, right = -1, bestX = -1;
        for (int[] run : runs(colCount)) {
            int len = run[1] - run[0];
            if (len > bestX) { bestX = len; left = run[0]; right = run[1]; }
        }
        if (left < 0) {
            full(out);
            return AMBIGUOUS;
        }
        int x0 = Math.max(0, left - PAD), y0 = Math.max(0, top - PAD);
        int x1 = Math.min(N, right + 1 + PAD), y1 = Math.min(N, bottom + 1 + PAD);
        if ((y1 - y0) * 100 < MIN_EXTENT_Y_PCT * N || (x1 - x0) * 100 < MIN_EXTENT_X_PCT * N) {
            full(out);
            return AMBIGUOUS;
        }
        out[0] = x0; out[1] = y0; out[2] = x1; out[3] = y1;
        return OK;
    }

    /**
     * Runs of {@code count[i] > SPECK}, where a gap of at most {@code GAP_ROWS - 1} empty rows is bridged (a dark line
     * inside a picture is still one picture) and anything wider separates two runs. Each run is {@code {first,last}}.
     */
    private static java.util.List<int[]> runs(int[] count) {
        java.util.List<int[]> out = new java.util.ArrayList<>();
        int i = 0;
        while (i < N) {
            if (count[i] <= SPECK) { i++; continue; }
            int first = i, last = i, probe = i + 1;
            while (probe < N) {
                if (count[probe] > SPECK) { last = probe; probe++; continue; }
                int g = probe;
                while (g < N && g - probe < GAP_ROWS && count[g] <= SPECK) g++;
                if (g < N && g - probe < GAP_ROWS && count[g] > SPECK) { probe = g; continue; }
                break;
            }
            out.add(new int[]{first, last});
            i = Math.max(last + 1, probe);
        }
        return out;
    }

    /** Reads a cell of the probe buffer (for tests and the Details line). */
    public int value(int x, int y) { return rgba[(y * N + x) * 4] & 0xFF; }

    public static void full(int[] out) { out[0] = 0; out[1] = 0; out[2] = N; out[3] = N; }

    public static boolean isFull(int[] r) {
        return r != null && r.length == 4 && r[0] == 0 && r[1] == 0 && r[2] == N && r[3] == N;
    }
}
