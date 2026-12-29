// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

/**
 * Play-button style numbering, and the <em>one-shot</em> migration from the pre-0.4.19 numbering.
 *
 * <p>0.4.19 removed Abyssal Globe (12) and Droplet Swarm (13) and renumbered everything after them. The
 * migration must run exactly once: 0.4.19 shipped a bug where it ran on <em>every read</em>, so a freshly
 * chosen style of 12 or more got shifted down again (pick Fireworks, get Butterfly Bloom), and the last two
 * styles (Plasma 22, the Iridescent orb 23) could never be reached at all.
 *
 * <p>0.4.22 appends two more self-rendering styles (Plasma Vortex 24, Orbital Vortex 25) at the end, so the
 * count grows to 26 and <em>no</em> stored value has to move — the migration table below is still exactly the
 * pre-0.4.19 → 0.4.19 one.
 *
 * <p>Pure Java on purpose — no Android types — so the host test suite can compile it and assert both the
 * mapping and the once-only semantics.
 */
public final class StyleIndex {
    /** Water orb, Classic glass, Phoenix (front), the twenty effects, Plasma Shockwave, Iridescent orb, Plasma
     *  Vortex, Orbital Vortex (0.4.22), My animation 1…8 (0.4.26/0.4.30 — the user's imported clips). */
    public static final int COUNT = 34;

    /**
     * 0.4.34: Tiger Roar (13) and Angel Wings (15) were removed at the user's request. Their <em>numbers</em> stay
     * reserved — every style after them keeps its index, so a stored play-button style, a clip slot and a screenshot of
     * the old list all still mean what they meant. A retired number simply resolves to Phoenix (front).
     */
    public static final int STYLE_RETIRED_TIGER = 13, STYLE_RETIRED_ANGEL = 15;
    public static final int[] RETIRED = {STYLE_RETIRED_TIGER, STYLE_RETIRED_ANGEL};

    public static boolean isRetired(int s) {
        for (int r : RETIRED) if (r == s) return true;
        return false;
    }

    /** Styles offered in the picker: everything except the retired numbers. */
    public static int[] visible() {
        int n = 0;
        for (int i = 0; i < COUNT; i++) if (!isRetired(i)) n++;
        int[] out = new int[n];
        int k = 0;
        for (int i = 0; i < COUNT; i++) if (!isRetired(i)) out[k++] = i;
        return out;
    }

    /**
     * 0.4.34: turn a stored arrangement (possibly from an older version, possibly damaged) into the list the picker
     * shows. Out-of-range and retired numbers are dropped, duplicates are dropped, and every visible style that is
     * still missing is appended in shipped order — so the list always has exactly {@code visible().length} rows, and
     * a style can never be lost by rearranging.
     */
    public static int[] sanitizeOrder(int[] stored) {
        int[] vis = visible();
        int[] out = new int[vis.length];
        int n = 0;
        if (stored != null) {
            for (int v : stored) {
                if (v < 0 || v >= COUNT || isRetired(v)) continue;
                boolean dup = false;
                for (int i = 0; i < n; i++) if (out[i] == v) { dup = true; break; }
                if (!dup && n < out.length) out[n++] = v;
            }
        }
        for (int v : vis) {
            boolean have = false;
            for (int i = 0; i < n; i++) if (out[i] == v) { have = true; break; }
            if (!have && n < out.length) out[n++] = v;
        }
        if (n == out.length) return out;
        int[] trim = new int[n];
        System.arraycopy(out, 0, trim, 0, n);
        return trim;
    }

    private StyleIndex() { }

    /** Old (≤0.4.18) index → current index. Unchanged below 12; the two deleted styles fall back to Phoenix. */
    public static int migrate(int old) {
        if (old < 0) return 0;
        if (old <= 11) return old;
        if (old <= 13) return 2;          // Abyssal Globe, Droplet Swarm — gone
        if (old == 14) return 22;         // Plasma Shockwave
        if (old <= 24) return old - 3;    // the ten 0.4.15 effects shift down past the two removals
        if (old == 25) return 23;         // Iridescent orb
        return 0;
    }

    /** Clamp a (already migrated) stored value into range; a removed style falls back to Phoenix (front). */
    public static int resolve(int stored, boolean legacy) {
        int s = legacy ? migrate(stored) : stored;
        if (s < 0 || s >= COUNT) return 0;
        return isRetired(s) ? 2 : s;
    }
}
