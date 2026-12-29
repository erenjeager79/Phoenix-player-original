package in.roomstage.player;

/**
 * 0.4.49 (register C2): the failures the app used to throw away.
 *
 * <p>The audit counted 106 <code>catch (… ignored)</code> blocks, 42 of them in {@code PlayerActivity} — and the ones that
 * hurt are on exactly the path this project has spent four builds debugging: a refused {@code setColorMode}, a display
 * query that threw, a surface that would not take a frame-rate hint. Each of those is indistinguishable from success once
 * it is swallowed, which is why "the panel reports SDR" and "the panel was never asked" looked identical from a
 * screenshot.</p>
 *
 * <p>This class does not change a single behaviour: every call site keeps its fallback. What changes is that the failure
 * is <em>kept</em>, in a small ring buffer, and shown under <b>Details → This device → Recent problems</b>. Pure Java, no
 * Android dependency, so the host tests can fill it to the brim.</p>
 */
public final class Logx {

    /** How many entries are kept. Small on purpose: this is a diagnostic, not a log file. */
    public static final int MAX = 400;
    /** Longer messages are cut; a stack trace is never kept, only the exception's own words. */
    private static final int MAX_CHARS = 240;

    private static final String[] LINES = new String[MAX];
    private static final int[] REPEATS = new int[MAX];
    private static int size, next;

    private Logx() { }

    /** A swallowed exception, with the name of what was being attempted. */
    public static void quiet(String what, Throwable e) {
        add(what + ": " + describe(e));
    }

    /** A fact worth keeping that is not an exception (a refusal, a fallback, an unanswered query). */
    public static void note(String message) {
        if (message != null && !message.trim().isEmpty()) add(message.trim());
    }

    static String describe(Throwable e) {
        if (e == null) return "failed (no detail)";
        String m = e.getMessage();
        String name = e.getClass().getSimpleName();
        if (m == null || m.trim().isEmpty()) return name;
        return name + ": " + m.trim();
    }

    private static synchronized void add(String line) {
        String msg = line.length() > MAX_CHARS ? line.substring(0, MAX_CHARS) + "…" : line;
        // consecutive repeats become a count instead of pushing everything else out of the buffer
        int last = (next - 1 + MAX) % MAX;
        if (size > 0 && msg.equals(LINES[last])) {
            REPEATS[last]++;
            return;
        }
        LINES[next] = msg;
        REPEATS[next] = 1;
        next = (next + 1) % MAX;
        if (size < MAX) size++;
    }

    public static synchronized int count() { return size; }

    /** The kept entries, oldest first, with a repeat count when the same message arrived more than once. */
    public static synchronized String[] lines() {
        String[] out = new String[size];
        int start = (next - size + MAX) % MAX;
        for (int i = 0; i < size; i++) {
            int k = (start + i) % MAX;
            out[i] = REPEATS[k] > 1 ? LINES[k] + "  ×" + REPEATS[k] : LINES[k];
        }
        return out;
    }

    /** Newest last, one per line — what the Details screen shows. */
    public static synchronized String dump() {
        String[] l = lines();
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < l.length; i++) { if (i > 0) b.append('\n'); b.append(l[i]); }
        return b.toString();
    }

    /** The newest n entries, newest first — for a screen with limited room. */
    public static synchronized String[] tail(int n) {
        String[] all = lines();
        int k = Math.min(Math.max(0, n), all.length);
        String[] out = new String[k];
        for (int i = 0; i < k; i++) out[i] = all[all.length - 1 - i];
        return out;
    }

    public static synchronized void clear() {
        for (int i = 0; i < MAX; i++) { LINES[i] = null; REPEATS[i] = 0; }
        size = 0;
        next = 0;
    }
}
