package in.roomstage.player;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 0.2.8: fonts attached to a Matroska file (anime and fansub releases carry the fonts their ASS subtitles use). Reads
 * Segment -> Attachments (found directly before the first Cluster, or through the SeekHead, also a second SeekHead at the
 * end) with the same EBML reader as Chapters, and returns the attachments that are fonts (by MIME type or file extension).
 */
public final class MkvFonts {
    private MkvFonts() { }

    public static final class Font {
        public final String name, mime;
        public final byte[] data;
        Font(String name, String mime, byte[] data) { this.name = name; this.mime = mime; this.data = data; }
        @Override public String toString() { return name + " (" + data.length + " B)"; }
    }

    static final int ID_ATTACHMENTS = 0x1941A469, ID_ATTACHED_FILE = 0x61A7, ID_FILE_NAME = 0x466E, ID_FILE_MIME = 0x4660,
        ID_FILE_DATA = 0x465C;
    public static final int MAX_FONTS = 200;
    public static final long MAX_ONE = 32L << 20;

    /** Fonts attached to the file, at most maxTotal bytes in all (the rest are skipped). Empty for non-MKV / no fonts. */
    public static List<Font> read(Chapters.Source s, long maxTotal) throws IOException {
        long at = findAttachments(s);
        List<Font> out = new ArrayList<>();
        if (at < 0) return out;
        Chapters.Ebml e = new Chapters.Ebml(s);
        e.pos = at;
        if (e.id() != ID_ATTACHMENTS) return out;
        long sz = e.size();
        if (sz < 0) return out;
        long end = Math.min(s.length(), e.pos + sz), total = 0;
        while (e.pos < end && out.size() < MAX_FONTS) {
            int id = e.id(); long fsz = e.size();
            if (id < 0 || fsz < 0) break;
            long fend = e.pos + fsz;
            if (id == ID_ATTACHED_FILE) {
                String name = "", mime = "";
                long dataPos = -1, dataLen = 0;
                while (e.pos < fend) {
                    int cid = e.id(); long csz = e.size();
                    if (cid < 0 || csz < 0) break;
                    if (cid == ID_FILE_NAME && csz < 4096) name = str(s, e.pos, (int) csz);
                    else if (cid == ID_FILE_MIME && csz < 256) mime = str(s, e.pos, (int) csz);
                    else if (cid == ID_FILE_DATA) { dataPos = e.pos; dataLen = csz; }
                    e.pos += csz;
                }
                if (dataPos >= 0 && isFont(name, mime) && dataLen > 12 && dataLen <= MAX_ONE && total + dataLen <= maxTotal) {
                    byte[] d = new byte[(int) dataLen];
                    if (Chapters.readFully(s, dataPos, d, 0, d.length) == d.length && looksLikeFont(d)) { out.add(new Font(name, mime, d)); total += dataLen; }
                }
            }
            e.pos = fend;
        }
        return out;
    }

    static boolean isFont(String name, String mime) {
        String m = mime.toLowerCase(Locale.ROOT), n = name.toLowerCase(Locale.ROOT);
        return m.contains("font") || m.contains("opentype") || m.contains("truetype") || m.equals("application/x-font")
            || n.endsWith(".ttf") || n.endsWith(".otf") || n.endsWith(".ttc") || n.endsWith(".otc");
    }

    /** sfnt / OpenType / TrueType collection signature (skips misnamed non-font attachments). */
    static boolean looksLikeFont(byte[] d) {
        int t = ((d[0] & 0xFF) << 24) | ((d[1] & 0xFF) << 16) | ((d[2] & 0xFF) << 8) | (d[3] & 0xFF);
        return t == 0x00010000 || t == 0x4F54544F /* OTTO */ || t == 0x74746366 /* ttcf */ || t == 0x74727565 /* true */;
    }

    private static String str(Chapters.Source s, long pos, int len) throws IOException {
        byte[] b = new byte[len];
        int n = Chapters.readFully(s, pos, b, 0, len);
        int e = Math.max(0, n);
        while (e > 0 && b[e - 1] == 0) e--;
        return new String(b, 0, e, java.nio.charset.StandardCharsets.UTF_8);
    }

    /** Absolute position of the Attachments element, or -1. */
    static long findAttachments(Chapters.Source s) throws IOException {
        long len = s.length();
        Chapters.Ebml e = new Chapters.Ebml(s);
        if (e.id() != 0x1A45DFA3) return -1;
        long hs = e.size();
        if (hs < 0) return -1;
        e.pos += hs;
        long segStart = -1, segEnd = len;
        while (e.pos < len) {
            int id = e.id(); long sz = e.size();
            if (id < 0 || sz == -2) return -1;
            if (id == Chapters.ID_SEGMENT) { segStart = e.pos; if (sz != Chapters.UNKNOWN) segEnd = Math.min(len, e.pos + sz); break; }
            if (sz == Chapters.UNKNOWN) return -1;
            e.pos += sz;
        }
        if (segStart < 0) return -1;
        long found = -1;
        List<Long> heads = new ArrayList<>();
        e.pos = segStart;
        for (int guard = 0; e.pos < segEnd && guard < 10000; guard++) {
            long elStart = e.pos;
            int id = e.id(); long sz = e.size();
            if (id < 0 || sz == -2) break;
            if (id == ID_ATTACHMENTS) return elStart;
            if (id == Chapters.ID_SEEKHEAD && sz != Chapters.UNKNOWN && sz < (1 << 20)) {
                long[] r = seekHead(s, e.pos, e.pos + sz, segStart);
                if (r[0] >= 0) found = r[0];
                if (r[1] >= 0 && r[1] != elStart) heads.add(r[1]);
            }
            if (id == Chapters.ID_CLUSTER || sz == Chapters.UNKNOWN) break;
            e.pos += sz;
        }
        for (int i = 0; found < 0 && i < heads.size() && i < 4; i++) {
            Chapters.Ebml f = new Chapters.Ebml(s); f.pos = heads.get(i);
            int id = f.id(); long sz = f.size();
            if (id == Chapters.ID_SEEKHEAD && sz > 0 && sz < (1 << 20)) found = seekHead(s, f.pos, f.pos + sz, segStart)[0];
        }
        return found >= 0 && found < len ? found : -1;
    }

    /** @return {absolute Attachments position or -1, absolute position of another SeekHead or -1}. */
    static long[] seekHead(Chapters.Source s, long from, long to, long segStart) throws IOException {
        long[] r = {-1, -1};
        byte[] b = new byte[(int) (to - from)];
        if (Chapters.readFully(s, from, b, 0, b.length) < b.length) return r;
        Chapters.Ebml e = new Chapters.Ebml(Chapters.arraySource(b));
        while (e.pos < b.length) {
            int id = e.id(); long sz = e.size();
            if (id < 0 || sz < 0) break;
            if (id == Chapters.ID_SEEK) {
                long end = e.pos + sz; int target = -1; long p = -1;
                while (e.pos < end) {
                    int cid = e.id(); long csz = e.size();
                    if (cid < 0 || csz < 0) return r;
                    if (cid == Chapters.ID_SEEKID) target = (int) Chapters.uint(b, (int) e.pos, (int) csz);
                    else if (cid == Chapters.ID_SEEKPOS) p = Chapters.uint(b, (int) e.pos, (int) csz);
                    e.pos += csz;
                }
                if (p >= 0 && target == ID_ATTACHMENTS) r[0] = segStart + p;
                if (p >= 0 && target == Chapters.ID_SEEKHEAD) r[1] = segStart + p;
                e.pos = end;
            } else e.pos += sz;
        }
        return r;
    }
}
