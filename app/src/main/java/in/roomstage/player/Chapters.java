// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 0.2.5 chapter reader (Media3 does not expose chapters). Android-free so host tests can run it on real files.
 *
 *  - Matroska / WebM: Segment -> Chapters (found directly or through the SeekHead, so files with the Chapters element
 *    after the clusters work too) -> the default (else first) EditionEntry -> top-level ChapterAtoms. Hidden or disabled
 *    atoms are skipped; the first ChapterDisplay string is the title.
 *  - MP4 / MOV / M4V: a QuickTime chapter text track ("tref/chap", written by ffmpeg, HandBrake, Apple) or a Nero
 *    "udta/chpl" box.
 *
 * Only small parts of the file are read (headers, the moov box up to 64 MB, chapter text samples); clusters / mdat are
 * skipped by their sizes. Anything malformed ends parsing quietly with whatever was found (never throws on bad data).
 */
public final class Chapters {
    private Chapters() { }

    /** Random-access byte source (a ParcelFileDescriptor on the device, a RandomAccessFile / array in tests). */
    public interface Source {
        long length() throws IOException;
        /** Reads up to len bytes at pos; returns the count (0 or -1 at the end). */
        int read(long pos, byte[] b, int off, int len) throws IOException;
    }

    public static final class Chapter {
        public final long startMs;
        public final String title;
        public Chapter(long startMs, String title) { this.startMs = startMs; this.title = title == null ? "" : title; }
        @Override public String toString() { return startMs + ":" + title; }
    }

    public static final int MAX_CHAPTERS = 500;

    /** @return chapters sorted by start, duplicates removed; empty if none / unknown format. */
    public static List<Chapter> read(Source s) {
        try {
            byte[] h = new byte[12];
            if (readFully(s, 0, h, 0, 12) < 12) return Collections.emptyList();
            List<Chapter> r;
            if ((h[0] & 0xFF) == 0x1A && (h[1] & 0xFF) == 0x45 && (h[2] & 0xFF) == 0xDF && (h[3] & 0xFF) == 0xA3) r = readMkv(s);
            else if (isMp4Box(h)) r = readMp4(s);
            else return Collections.emptyList();
            return clean(r);
        } catch (IOException | RuntimeException e) {
            return Collections.emptyList();
        }
    }

    static boolean isMp4Box(byte[] h) {
        String t = new String(h, 4, 4, StandardCharsets.ISO_8859_1);
        return t.equals("ftyp") || t.equals("moov") || t.equals("mdat") || t.equals("free") || t.equals("wide") || t.equals("skip");
    }

    static List<Chapter> clean(List<Chapter> in) {
        List<Chapter> r = new ArrayList<>(in);
        Collections.sort(r, (a, b) -> Long.compare(a.startMs, b.startMs));
        List<Chapter> out = new ArrayList<>();
        for (Chapter c : r) {
            if (c.startMs < 0) continue;
            if (!out.isEmpty() && c.startMs - out.get(out.size() - 1).startMs < 500) continue; // same point / sub-second duplicates
            out.add(c);
            if (out.size() >= MAX_CHAPTERS) break;
        }
        return out;
    }

    // ------------------------------------------------------------------ helpers for the UI
    /** Index of the chapter playing at posMs, or -1 (before the first chapter / no chapters). */
    public static int indexAt(List<Chapter> ch, long posMs) {
        int idx = -1;
        for (int i = 0; i < ch.size(); i++) { if (ch.get(i).startMs <= posMs + 250) idx = i; else break; }
        return idx;
    }

    /** Seek target for "previous chapter": restart the current chapter unless within 3 s of its start. */
    public static long previousStart(List<Chapter> ch, long posMs) {
        int i = indexAt(ch, posMs);
        if (i < 0) return 0;
        if (posMs - ch.get(i).startMs > 3000) return ch.get(i).startMs;
        return i > 0 ? ch.get(i - 1).startMs : 0;
    }

    /** Seek target for "next chapter", or -1 if there is none before the end. */
    public static long nextStart(List<Chapter> ch, long posMs, long durationMs) {
        for (Chapter c : ch) if (c.startMs > posMs + 250 && (durationMs <= 0 || c.startMs < durationMs - 1000)) return c.startMs;
        return -1;
    }

    /** Segment boundaries for the seek bar, as fractions of the duration: {0, b1, ..., 1}. Chapters past the end ignored. */
    public static float[] segments(List<Chapter> ch, long durationMs) {
        List<Float> b = new ArrayList<>();
        b.add(0f);
        if (durationMs > 0) for (Chapter c : ch) {
            float f = c.startMs / (float) durationMs;
            if (f > b.get(b.size() - 1) + 0.002f && f < 0.998f) b.add(f);
        }
        b.add(1f);
        float[] r = new float[b.size()];
        for (int i = 0; i < r.length; i++) r[i] = b.get(i);
        return r;
    }

    public static String label(List<Chapter> ch, int i) {
        if (i < 0 || i >= ch.size()) return "";
        String t = ch.get(i).title.trim();
        String n = String.format(Locale.US, "Ch %d", i + 1);
        if (t.isEmpty() || t.matches("(?i)(chapter|chap\\.?|ch\\.?)\\s*0*" + (i + 1))) return n;
        return n + " · " + t;
    }

    // ------------------------------------------------------------------ Matroska
    static final int ID_SEGMENT = 0x18538067, ID_SEEKHEAD = 0x114D9B74, ID_SEEK = 0x4DBB, ID_SEEKID = 0x53AB, ID_SEEKPOS = 0x53AC,
        ID_CHAPTERS = 0x1043A770, ID_EDITION = 0x45B9, ID_ED_DEFAULT = 0x45DB, ID_ED_HIDDEN = 0x45BD, ID_ATOM = 0xB6,
        ID_TSTART = 0x91, ID_HIDDEN = 0x98, ID_ENABLED = 0x4598, ID_DISPLAY = 0x80, ID_STRING = 0x85, ID_CLUSTER = 0x1F43B675;
    static final long UNKNOWN = -1;

    /** Cursor over the source with EBML element reading. */
    static final class Ebml {
        final Source s; final byte[] buf = new byte[8];
        Ebml(Source s) { this.s = s; }
        long pos;
        /** @return element id, or -1 at the end / garbage. */
        int id() throws IOException {
            if (readFully(s, pos, buf, 0, 1) < 1) return -1;
            int b0 = buf[0] & 0xFF, len = Integer.numberOfLeadingZeros(b0) - 23;
            if (b0 == 0 || len > 4) return -1;
            if (len > 1 && readFully(s, pos + 1, buf, 1, len - 1) < len - 1) return -1;
            int v = 0;
            for (int i = 0; i < len; i++) v = (v << 8) | (buf[i] & 0xFF);
            pos += len;
            return v;
        }
        /** @return data size, UNKNOWN for the reserved all-ones value, or -2 on garbage. */
        long size() throws IOException {
            if (readFully(s, pos, buf, 0, 1) < 1) return -2;
            int b0 = buf[0] & 0xFF, len = Integer.numberOfLeadingZeros(b0) - 23;
            if (b0 == 0 || len > 8) return -2;
            if (len > 1 && readFully(s, pos + 1, buf, 1, len - 1) < len - 1) return -2;
            long v = b0 & (0xFF >> len);
            boolean ones = v == (0xFF >> len);
            for (int i = 1; i < len; i++) { v = (v << 8) | (buf[i] & 0xFF); ones &= (buf[i] & 0xFF) == 0xFF; }
            pos += len;
            return ones ? UNKNOWN : v;
        }
    }

    static List<Chapter> readMkv(Source s) throws IOException {
        long len = s.length();
        Ebml e = new Ebml(s);
        // EBML header
        if (e.id() != 0x1A45DFA3) return Collections.emptyList();
        long hs = e.size();
        if (hs < 0) return Collections.emptyList();
        e.pos += hs;
        // Segment
        long segStart = -1, segEnd = len;
        while (e.pos < len) {
            int id = e.id(); long sz = e.size();
            if (id < 0 || sz == -2) return Collections.emptyList();
            if (id == ID_SEGMENT) { segStart = e.pos; if (sz != UNKNOWN) segEnd = Math.min(len, e.pos + sz); break; }
            if (sz == UNKNOWN) return Collections.emptyList();
            e.pos += sz;
        }
        if (segStart < 0) return Collections.emptyList();
        long chaptersAt = -1;
        List<Long> seekHeads = new ArrayList<>();
        e.pos = segStart;
        int guard = 0;
        while (e.pos < segEnd && guard++ < 10000) {
            long elStart = e.pos;
            int id = e.id(); long sz = e.size();
            if (id < 0 || sz == -2) break;
            if (id == ID_CHAPTERS && sz != UNKNOWN) return parseChapters(s, e.pos, e.pos + sz);
            if (id == ID_SEEKHEAD && sz != UNKNOWN && sz < (1 << 20)) {
                long[] r = parseSeekHead(s, e.pos, e.pos + sz, segStart);
                if (r[0] >= 0) chaptersAt = r[0];
                if (r[1] >= 0 && r[1] != elStart) seekHeads.add(r[1]);
            }
            if (id == ID_CLUSTER || sz == UNKNOWN) break; // media data from here on: rely on the SeekHead
            e.pos += sz;
        }
        for (int i = 0; chaptersAt < 0 && i < seekHeads.size() && i < 4; i++) { // a second SeekHead (often at the end)
            Ebml f = new Ebml(s); f.pos = seekHeads.get(i);
            int id = f.id(); long sz = f.size();
            if (id == ID_SEEKHEAD && sz > 0 && sz < (1 << 20)) chaptersAt = parseSeekHead(s, f.pos, f.pos + sz, segStart)[0];
        }
        if (chaptersAt >= 0 && chaptersAt < len) {
            Ebml f = new Ebml(s); f.pos = chaptersAt;
            int id = f.id(); long sz = f.size();
            if (id == ID_CHAPTERS && sz > 0 && sz != UNKNOWN) return parseChapters(s, f.pos, Math.min(len, f.pos + sz));
        }
        return Collections.emptyList();
    }

    /** @return {absolute Chapters position or -1, absolute position of another SeekHead or -1}. */
    static long[] parseSeekHead(Source s, long from, long to, long segStart) throws IOException {
        long[] r = {-1, -1};
        byte[] b = new byte[(int) (to - from)];
        if (readFully(s, from, b, 0, b.length) < b.length) return r;
        Ebml e = new Ebml(arraySource(b));
        while (e.pos < b.length) {
            int id = e.id(); long sz = e.size();
            if (id < 0 || sz < 0) break;
            if (id == ID_SEEK) {
                long end = e.pos + sz; int target = -1; long p = -1;
                while (e.pos < end) {
                    int cid = e.id(); long csz = e.size();
                    if (cid < 0 || csz < 0) return r;
                    if (cid == ID_SEEKID) target = (int) uint(b, (int) e.pos, (int) csz);
                    else if (cid == ID_SEEKPOS) p = uint(b, (int) e.pos, (int) csz);
                    e.pos += csz;
                }
                if (p >= 0 && target == ID_CHAPTERS) r[0] = segStart + p;
                if (p >= 0 && target == ID_SEEKHEAD) r[1] = segStart + p;
                e.pos = end;
            } else e.pos += sz;
        }
        return r;
    }

    static List<Chapter> parseChapters(Source s, long from, long to) throws IOException {
        if (to - from > (8 << 20)) return Collections.emptyList();
        byte[] b = new byte[(int) (to - from)];
        int n = readFully(s, from, b, 0, b.length);
        if (n < b.length) b = java.util.Arrays.copyOf(b, Math.max(0, n));
        Ebml e = new Ebml(arraySource(b));
        List<List<Chapter>> editions = new ArrayList<>();
        int defaultEdition = -1;
        while (e.pos < b.length) {
            int id = e.id(); long sz = e.size();
            if (id < 0 || sz < 0) break;
            long end = Math.min(b.length, e.pos + sz);
            if (id == ID_EDITION) {
                List<Chapter> list = new ArrayList<>();
                boolean def = false, hidden = false;
                while (e.pos < end) {
                    int cid = e.id(); long csz = e.size();
                    if (cid < 0 || csz < 0) break;
                    long cend = Math.min(end, e.pos + csz);
                    if (cid == ID_ED_DEFAULT) def = uint(b, (int) e.pos, (int) csz) != 0;
                    else if (cid == ID_ED_HIDDEN) hidden = uint(b, (int) e.pos, (int) csz) != 0;
                    else if (cid == ID_ATOM) { Chapter c = parseAtom(b, e, cend); if (c != null) list.add(c); }
                    e.pos = cend;
                }
                if (!hidden || editions.isEmpty()) {
                    if (def && defaultEdition < 0) defaultEdition = editions.size();
                    editions.add(list);
                }
            }
            e.pos = end;
        }
        if (editions.isEmpty()) return Collections.emptyList();
        return editions.get(defaultEdition >= 0 ? defaultEdition : 0);
    }

    static Chapter parseAtom(byte[] b, Ebml e, long end) throws IOException {
        long startNs = -1; boolean hidden = false, enabled = true; String title = null;
        while (e.pos < end) {
            int id = e.id(); long sz = e.size();
            if (id < 0 || sz < 0) break;
            long cend = Math.min(end, e.pos + sz);
            if (id == ID_TSTART) startNs = uint(b, (int) e.pos, (int) sz);
            else if (id == ID_HIDDEN) hidden = uint(b, (int) e.pos, (int) sz) != 0;
            else if (id == ID_ENABLED) enabled = uint(b, (int) e.pos, (int) sz) != 0;
            else if (id == ID_DISPLAY && title == null) {
                while (e.pos < cend) {
                    int did = e.id(); long dsz = e.size();
                    if (did < 0 || dsz < 0) break;
                    if (did == ID_STRING && title == null) title = new String(b, (int) e.pos, (int) Math.min(dsz, cend - e.pos), StandardCharsets.UTF_8).replace("\u0000", "").trim();
                    e.pos = Math.min(cend, e.pos + dsz);
                }
            }
            e.pos = cend; // nested ChapterAtoms (sub-chapters) are skipped
        }
        if (startNs < 0 || hidden || !enabled) return null;
        return new Chapter(startNs / 1_000_000L, title);
    }

    static long uint(byte[] b, int off, int len) {
        long v = 0;
        for (int i = 0; i < len && i < 8 && off + i < b.length; i++) v = (v << 8) | (b[off + i] & 0xFF);
        return v;
    }

    // ------------------------------------------------------------------ MP4 / MOV
    static List<Chapter> readMp4(Source s) throws IOException {
        long len = s.length(), pos = 0;
        byte[] h = new byte[16];
        int guard = 0;
        while (pos + 8 <= len && guard++ < 100000) {
            if (readFully(s, pos, h, 0, 16) < 8) break;
            long size = be32(h, 0); String type = new String(h, 4, 4, StandardCharsets.ISO_8859_1); int hdr = 8;
            if (size == 1) { size = be64(h, 8); hdr = 16; } else if (size == 0) size = len - pos;
            if (size < hdr) break;
            if (type.equals("moov")) {
                if (size > (64L << 20) || pos + size > len) return Collections.emptyList();
                byte[] moov = new byte[(int) (size - hdr)];
                if (readFully(s, pos + hdr, moov, 0, moov.length) < moov.length) return Collections.emptyList();
                return parseMoov(s, moov);
            }
            pos += size;
        }
        return Collections.emptyList();
    }

    /** Box inside an in-memory buffer. */
    static final class Box { String type; int start, end; } // start = payload start, end = box end

    static List<Box> children(byte[] b, int from, int to) {
        List<Box> r = new ArrayList<>();
        int p = from;
        while (p + 8 <= to) {
            long size = be32(b, p); int hdr = 8;
            if (size == 1) { if (p + 16 > to) break; size = be64(b, p + 8); hdr = 16; } else if (size == 0) size = to - p;
            if (size < hdr || p + size > to) break;
            Box x = new Box(); x.type = new String(b, p + 4, 4, StandardCharsets.ISO_8859_1); x.start = p + hdr; x.end = (int) (p + size);
            r.add(x);
            p = x.end;
        }
        return r;
    }

    static Box child(byte[] b, Box parent, String type) {
        if (parent == null) return null;
        for (Box x : children(b, parent.start, parent.end)) if (x.type.equals(type)) return x;
        return null;
    }

    static List<Chapter> parseMoov(Source s, byte[] m) throws IOException {
        List<Box> top = children(m, 0, m.length);
        // 1. QuickTime chapter track: a trak whose tref/chap points at a text track
        List<Long> chapIds = new ArrayList<>();
        for (Box t : top) if (t.type.equals("trak")) {
            Box tref = child(m, t, "tref");
            Box chap = child(m, tref, "chap");
            if (chap != null) for (int p = chap.start; p + 4 <= chap.end; p += 4) chapIds.add(be32(m, p));
        }
        if (!chapIds.isEmpty()) for (Box t : top) if (t.type.equals("trak")) {
            Box tkhd = child(m, t, "tkhd");
            if (tkhd == null) continue;
            long id = be32(m, tkhd.start + ((m[tkhd.start] & 0xFF) == 1 ? 20 : 12));
            if (!chapIds.contains(id)) continue;
            List<Chapter> r = textTrack(s, m, t);
            if (!r.isEmpty()) return r;
        }
        // 2. Nero chpl (moov/udta/chpl)
        for (Box u : top) if (u.type.equals("udta")) {
            Box chpl = child(m, u, "chpl");
            if (chpl != null) return parseChpl(m, chpl);
        }
        return Collections.emptyList();
    }

    static List<Chapter> parseChpl(byte[] m, Box c) {
        List<Chapter> r = new ArrayList<>();
        int p = c.start;
        int version = m[p] & 0xFF;
        p += 4;
        if (version == 1) p += 4;
        if (p >= c.end) return r;
        int n = m[p++] & 0xFF;
        for (int i = 0; i < n && p + 9 <= c.end; i++) {
            long t100ns = be64(m, p); p += 8;
            int sl = m[p++] & 0xFF;
            if (p + sl > c.end) break;
            r.add(new Chapter(t100ns / 10_000L, new String(m, p, sl, StandardCharsets.UTF_8)));
            p += sl;
        }
        return r;
    }

    static List<Chapter> textTrack(Source s, byte[] m, Box trak) throws IOException {
        List<Chapter> r = new ArrayList<>();
        Box mdia = child(m, trak, "mdia"), mdhd = child(m, mdia, "mdhd"), minf = child(m, mdia, "minf"), stbl = child(m, minf, "stbl");
        if (mdhd == null || stbl == null) return r;
        boolean v1 = (m[mdhd.start] & 0xFF) == 1;
        long timescale = be32(m, mdhd.start + (v1 ? 20 : 12));
        if (timescale <= 0) return r;
        Box stts = child(m, stbl, "stts"), stsz = child(m, stbl, "stsz"), stsc = child(m, stbl, "stsc"), stco = child(m, stbl, "stco"), co64 = child(m, stbl, "co64");
        if (stts == null || stsz == null || stsc == null || (stco == null && co64 == null)) return r;
        // sample times
        List<Long> times = new ArrayList<>();
        long t = 0;
        int ne = (int) be32(m, stts.start + 4);
        for (int i = 0, p = stts.start + 8; i < ne && p + 8 <= stts.end; i++, p += 8) {
            long cnt = be32(m, p), d = be32(m, p + 4);
            for (long k = 0; k < cnt && times.size() <= MAX_CHAPTERS; k++) { times.add(t); t += d; }
        }
        int n = Math.min(times.size(), MAX_CHAPTERS);
        // sample sizes
        long fixed = be32(m, stsz.start + 4);
        int count = (int) Math.min(be32(m, stsz.start + 8), n);
        long[] sizes = new long[count];
        for (int i = 0; i < count; i++) sizes[i] = fixed != 0 ? fixed : (stsz.start + 12 + i * 4 + 4 <= stsz.end ? be32(m, stsz.start + 12 + i * 4) : 0);
        // chunk offsets
        List<Long> chunks = new ArrayList<>();
        if (stco != null) { int c = (int) be32(m, stco.start + 4); for (int i = 0; i < c && stco.start + 8 + i * 4 + 4 <= stco.end; i++) chunks.add(be32(m, stco.start + 8 + i * 4)); }
        else { int c = (int) be32(m, co64.start + 4); for (int i = 0; i < c && co64.start + 8 + i * 8 + 8 <= co64.end; i++) chunks.add(be64(m, co64.start + 8 + i * 8)); }
        // sample -> chunk
        int sc = (int) be32(m, stsc.start + 4);
        long[][] runs = new long[sc][];
        for (int i = 0; i < sc && stsc.start + 8 + i * 12 + 12 <= stsc.end; i++) runs[i] = new long[]{be32(m, stsc.start + 8 + i * 12), be32(m, stsc.start + 12 + i * 12)};
        int sample = 0;
        for (int ci = 0; ci < chunks.size() && sample < count; ci++) {
            long per = 1;
            for (long[] run : runs) if (run != null && run[0] <= ci + 1) per = run[1];
            long off = chunks.get(ci);
            for (long k = 0; k < per && sample < count; k++, sample++) {
                long sz = sizes[sample];
                String title = "";
                if (sz >= 2 && sz < 4096) {
                    byte[] b = new byte[(int) sz];
                    if (readFully(s, off, b, 0, b.length) == b.length) {
                        int tl = ((b[0] & 0xFF) << 8) | (b[1] & 0xFF);
                        tl = Math.min(tl, b.length - 2);
                        if (tl >= 2 && (b[2] & 0xFF) == 0xFE && (b[3] & 0xFF) == 0xFF) title = new String(b, 2, tl, StandardCharsets.UTF_16);
                        else title = new String(b, 2, tl, StandardCharsets.UTF_8);
                    }
                }
                r.add(new Chapter(times.get(sample) * 1000 / timescale, title.trim()));
                off += sz;
            }
        }
        return r;
    }

    static long be32(byte[] b, int p) { return ((b[p] & 0xFFL) << 24) | ((b[p + 1] & 0xFF) << 16) | ((b[p + 2] & 0xFF) << 8) | (b[p + 3] & 0xFF); }
    static long be64(byte[] b, int p) { return (be32(b, p) << 32) | be32(b, p + 4); }

    static int readFully(Source s, long pos, byte[] b, int off, int len) throws IOException {
        int n = 0;
        while (n < len) {
            int r = s.read(pos + n, b, off + n, len - n);
            if (r <= 0) break;
            n += r;
        }
        return n;
    }

    public static Source arraySource(byte[] a) {
        return new Source() {
            public long length() { return a.length; }
            public int read(long pos, byte[] b, int off, int len) {
                if (pos >= a.length) return -1;
                int k = (int) Math.min(len, a.length - pos);
                System.arraycopy(a, (int) pos, b, off, k);
                return k;
            }
        };
    }
}
