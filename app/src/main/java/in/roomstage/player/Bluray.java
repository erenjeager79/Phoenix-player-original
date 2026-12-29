// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 0.2.6: Blu-ray folder structure (pure, host-tested). Reads BDMV/PLAYLIST/*.mpls (play items, in/out times,
 * playlist marks = chapters) and BDMV/CLIPINF/*.clpi (presentation start/end of each clip). All times are 45 kHz
 * ticks as on the disc. Layout as in libbluray's mpls_parse.c / clpi_parse.c.
 */
public final class Bluray {
    private Bluray() { }

    public static final long TICKS_PER_MS = 45;

    public static final class PlayItem {
        public final String clip;      // "00800"
        public final long in, out;     // 45 kHz
        public final boolean multiAngle;
        public final int connection;
        PlayItem(String clip, long in, long out, boolean multiAngle, int connection) {
            this.clip = clip; this.in = in; this.out = out; this.multiAngle = multiAngle; this.connection = connection;
        }
        public long durationMs() { return Math.max(0, out - in) / TICKS_PER_MS; }
        @Override public String toString() { return clip + "[" + in + ".." + out + "]"; }
    }

    public static final class Mark {
        public final int type, item;
        public final long time;
        Mark(int type, int item, long time) { this.type = type; this.item = item; this.time = time; }
    }

    public static final class Playlist {
        public final String name;
        public final List<PlayItem> items;
        public final List<Mark> marks;
        Playlist(String name, List<PlayItem> items, List<Mark> marks) { this.name = name; this.items = items; this.marks = marks; }

        public long durationMs() { long d = 0; for (PlayItem p : items) d += p.durationMs(); return d; }

        /** Start of a play item on the playlist timeline, ms. */
        public long itemStartMs(int index) { long d = 0; for (int i = 0; i < index && i < items.size(); i++) d += items.get(i).durationMs(); return d; }

        /** Entry marks as chapters on the playlist timeline (duplicates < 1 s apart and marks in the last second dropped). */
        public List<Chapters.Chapter> chapters() {
            List<Long> t = new ArrayList<>();
            long total = durationMs();
            for (Mark m : marks) {
                if (m.type != 1 || m.item < 0 || m.item >= items.size()) continue;
                PlayItem p = items.get(m.item);
                long ms = itemStartMs(m.item) + Math.max(0, m.time - p.in) / TICKS_PER_MS;
                if (ms < 0 || ms > total - 1000) continue;
                t.add(ms);
            }
            Collections.sort(t);
            List<Chapters.Chapter> r = new ArrayList<>();
            long last = -1;
            for (long ms : t) {
                if (last >= 0 && ms - last < 1000) continue;
                r.add(new Chapters.Chapter(ms, ""));
                last = ms;
            }
            if (!r.isEmpty() && r.get(0).startMs > 0 && r.get(0).startMs < 1000) r.set(0, new Chapters.Chapter(0, ""));
            return r;
        }

        /** Clip names in order without repeats ("00800, 00801"). */
        public String clipList() {
            Set<String> s = new LinkedHashSet<>();
            for (PlayItem p : items) s.add(p.clip);
            return String.join(", ", s);
        }

        public String signature() {
            StringBuilder b = new StringBuilder();
            for (PlayItem p : items) b.append(p.clip).append(':').append(p.in).append('-').append(p.out).append(';');
            return b.toString();
        }

        @Override public String toString() { return name + " " + items; }
    }

    private static int u8(byte[] b, int i) { return b[i] & 0xFF; }
    private static int u16(byte[] b, int i) { return ((b[i] & 0xFF) << 8) | (b[i + 1] & 0xFF); }
    private static long u32(byte[] b, int i) { return ((long) (b[i] & 0xFF) << 24) | ((b[i + 1] & 0xFF) << 16) | ((b[i + 2] & 0xFF) << 8) | (b[i + 3] & 0xFF); }

    /** Parses one .mpls file; throws IllegalArgumentException if it is not a valid playlist. */
    public static Playlist parseMpls(String name, byte[] b) {
        if (b == null || b.length < 40) throw new IllegalArgumentException("too short");
        String magic = new String(b, 0, 4, StandardCharsets.US_ASCII);
        if (!magic.equals("MPLS")) throw new IllegalArgumentException("not MPLS");
        int listPos = (int) u32(b, 8), markPos = (int) u32(b, 12);
        if (listPos <= 0 || listPos + 10 > b.length) throw new IllegalArgumentException("bad PlayList address");
        int count = u16(b, listPos + 6);
        int p = listPos + 10;
        List<PlayItem> items = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            if (p + 2 > b.length) throw new IllegalArgumentException("truncated PlayItem");
            int len = u16(b, p);
            int s = p + 2;
            if (s + len > b.length || len < 30) throw new IllegalArgumentException("bad PlayItem length");
            String clip = new String(b, s, 5, StandardCharsets.US_ASCII);
            int flags = u16(b, s + 9);
            boolean multi = ((flags >> 4) & 1) != 0;
            int cc = flags & 0xF;
            long in = u32(b, s + 12), out = u32(b, s + 16);
            items.add(new PlayItem(clip, in, out, multi, cc));
            p = s + len;
        }
        List<Mark> marks = new ArrayList<>();
        if (markPos > 0 && markPos + 6 <= b.length) {
            int n = u16(b, markPos + 4);
            int m = markPos + 6;
            for (int i = 0; i < n && m + 14 <= b.length; i++, m += 14) marks.add(new Mark(u8(b, m + 1), u16(b, m + 2), u32(b, m + 4)));
        }
        return new Playlist(name, items, marks);
    }

    /** {presentation_start, presentation_end} of the first STC sequence of a .clpi (45 kHz), or null. */
    public static long[] clipTimes(byte[] b) {
        try {
            if (b == null || b.length < 40 || !new String(b, 0, 4, StandardCharsets.US_ASCII).equals("HDMV")) return null;
            int seq = (int) u32(b, 8);
            if (seq <= 0 || seq + 6 > b.length) return null;
            int atc = u8(b, seq + 5);
            if (atc < 1) return null;
            int p = seq + 6;
            int stc = u8(b, p + 4);
            if (stc < 1) return null;
            int q = p + 6;
            return new long[]{u32(b, q + 6), u32(b, q + 10)};
        } catch (RuntimeException e) { return null; }
    }

    /**
     * Playlists worth offering: at least minMs long, duplicates (same items) removed, longest first.
     * The first entry is the main title.
     */
    public static List<Playlist> titles(List<Playlist> all, long minMs) {
        List<Playlist> r = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        List<Playlist> sorted = new ArrayList<>(all);
        sorted.sort((a, c) -> {
            int d = Long.compare(c.durationMs(), a.durationMs());
            return d != 0 ? d : a.name.compareTo(c.name);
        });
        for (Playlist p : sorted) {
            if (p.items.isEmpty() || p.durationMs() < minMs) continue;
            if (!seen.add(p.signature())) continue;
            r.add(p);
        }
        return r;
    }

    /** The longest playlist that consists of only this clip (for chapters of a single .m2ts opened directly), or null. */
    public static Playlist forSingleClip(List<Playlist> all, String clip) {
        Playlist best = null;
        for (Playlist p : all) {
            if (p.items.isEmpty()) continue;
            boolean only = true;
            for (PlayItem i : p.items) if (!i.clip.equalsIgnoreCase(clip)) { only = false; break; }
            if (only && p.items.size() == 1 && (best == null || p.durationMs() > best.durationMs())) best = p;
        }
        return best;
    }

    /** Clip id of a stream file name ("00800.m2ts" -> "00800"), or null. */
    public static String clipId(String fileName) {
        if (fileName == null) return null;
        String f = fileName.toLowerCase(Locale.ROOT);
        if (!(f.endsWith(".m2ts") || f.endsWith(".mts")) ) return null;
        String id = fileName.substring(0, fileName.lastIndexOf('.'));
        return id.matches("\\d{5}") ? id : null;
    }

    /**
     * Clipping inside one clip file: {startMs, endMs} relative to the file's first timestamp, or null when the play
     * item covers the whole clip (within 1 s), so no clipping is needed. endMs = -1 means "to the end".
     */
    public static long[] clipping(PlayItem item, long[] clipTimes) {
        if (clipTimes == null) return null;
        long startOff = item.in - clipTimes[0], endOff = clipTimes[1] - item.out;
        if (startOff < 0) startOff = 0;
        boolean cutStart = startOff > 45_000, cutEnd = endOff > 45_000;
        if (!cutStart && !cutEnd) return null;
        long s = cutStart ? startOff / TICKS_PER_MS : 0;
        long e = cutEnd ? (item.out - clipTimes[0]) / TICKS_PER_MS : -1;
        return new long[]{s, e};
    }

    public static String fmt(long ms) {
        long s = ms / 1000;
        return String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60);
    }
}
