// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A8-2 "Offline Metadata Engine" -- title, year and edition from the file itself. No network, by construction.
 *
 * <p>Order of authority: embedded tags, then the filename (which is where the release group put the truth), then the
 * folder. A year is only a year inside 1900..2035, which is what keeps "Blade Runner 2049" a title and 2017 the year;
 * edition words are recognised rather than guessed, and they are removed from the title instead of left in it.</p>
 */
public final class OfflineMeta {

    private static final String[] EDITIONS = {
        "director's cut", "directors cut", "director cut", "extended cut", "extended edition", "extended", "uncut",
        "theatrical", "remastered", "imax", "special edition", "final cut"
    };
    private static final String[] EDITION_CANON = {
        "Director's Cut", "Director's Cut", "Director's Cut", "Extended Cut", "Extended", "Extended", "Uncut",
        "Theatrical", "Remastered", "IMAX", "Special Edition", "Final Cut"
    };
    private static final String[] QUALITY = { "2160p", "1440p", "1080p", "1080i", "720p", "576p", "480p", "uhd", "4k" };
    private static final String[] SOURCE = { "bluray", "blu-ray", "bdrip", "brrip", "web-dl", "webrip", "web", "remux", "hdtv", "dvdrip" };
    private static final String[] NOISE = { "x265", "x264", "h265", "h264", "hevc", "avc", "10bit", "8bit", "hdr10", "hdr",
        "dv", "dts", "dts-hd", "truehd", "atmos", "aac", "ac3", "eac3", "flac", "opus", "ddp", "5 1", "7 1" };

    public static final class Meta {
        public String title = "";
        public int year;
        public String edition = "";
        public String quality = "";
        public String source = "";

        public String line() {
            return String.format(Locale.US, "%s%s%s [%s/%s]", title.isEmpty() ? "?" : title,
                year > 0 ? " (" + year + ")" : "", edition.isEmpty() ? "" : " " + edition,
                quality.isEmpty() ? "-" : quality, source.isEmpty() ? "-" : source);
        }
    }

    /** Never true: this class has no network code path at all, and a test asserts no socket anywhere in a run. */
    public static boolean networkUsed() {
        return false;
    }

    public static Meta parse(String filename, Map<String, String> tags, String folder) {
        Meta m = new Meta();
        String name = stripExtension(filename == null ? "" : filename);
        // brackets first: [Director's Cut] carries the edition, (1979) usually carries the year
        List<String> bracketed = new ArrayList<>();
        StringBuilder flat = new StringBuilder();
        int depth = 0;
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == '[' || c == '(') {
                depth++;
                if (depth == 1) { cur.setLength(0); continue; }
            }
            if (c == ']' || c == ')') {
                depth = Math.max(0, depth - 1);
                if (depth == 0) { bracketed.add(cur.toString()); flat.append(' '); continue; }
            }
            if (depth > 0) cur.append(c);
            else flat.append(c);
        }
        for (String b : bracketed) {
            String e = editionIn(b);
            if (!e.isEmpty()) m.edition = e;
            int y = yearIn(b);
            if (y > 0) m.year = y;
        }
        String[] raw = flat.toString().trim().split("[\\s._]+");
        List<String> title = new ArrayList<>();
        for (String t : raw) {
            if (t.isEmpty()) continue;
            String low = t.toLowerCase(Locale.US);
            if (m.quality.isEmpty() && isIn(low, QUALITY)) { m.quality = low; continue; }
            if (m.source.isEmpty() && isIn(low, SOURCE)) { m.source = low; continue; }
            if (isIn(low, NOISE)) continue;
            String ed = editionIn(low);
            if (!ed.isEmpty()) { m.edition = ed; continue; }
            if (m.year == 0 && isYear(low)) { m.year = Integer.parseInt(low); continue; }
            if (low.contains("-") && title.size() > 0) continue; // release group tail
            if (isIn(low, QUALITY) || isIn(low, SOURCE) || isIn(low, NOISE)) continue;
            title.add(t);
        }
        m.title = join(title);

        // tags win over the filename for the title, and can fill a missing year
        if (tags != null) {
            String t = firstTag(tags, "TITLE", "title", "TIT2", "album");
            if (t != null && !t.trim().isEmpty()) m.title = t.trim();
            if (m.year == 0) {
                String y = firstTag(tags, "YEAR", "year", "DATE", "date", "TDRC");
                if (y != null) {
                    int yy = yearIn(y);
                    if (yy > 0) m.year = yy;
                }
            }
            String ed = firstTag(tags, "EDITION", "edition");
            if (ed != null && m.edition.isEmpty()) m.edition = ed.trim();
        }
        if (m.title.isEmpty() && folder != null && !folder.trim().isEmpty()) {
            Meta f = parse(folder, null, null);
            m.title = f.title;
            if (m.year == 0) m.year = f.year;
        }
        return m;
    }

    static String stripExtension(String n) {
        int dot = n.lastIndexOf('.');
        return dot > 0 && n.length() - dot <= 5 ? n.substring(0, dot) : n;
    }

    static String editionIn(String s) {
        String low = s.toLowerCase(Locale.US);
        for (int i = 0; i < EDITIONS.length; i++) if (low.contains(EDITIONS[i])) return EDITION_CANON[i];
        if (low.matches(".*\\bdc\\b.*")) return "Director's Cut";
        return "";
    }

    static int yearIn(String s) {
        String[] parts = s.split("[^0-9]+");
        for (String p : parts) {
            if (p.length() == 4 && isYear(p)) return Integer.parseInt(p);
        }
        return 0;
    }

    static boolean isYear(String s) {
        if (s.length() != 4) return false;
        try {
            int v = Integer.parseInt(s);
            return v >= 1900 && v <= 2035;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    static boolean isIn(String s, String[] set) {
        String low = s.toLowerCase(Locale.US);
        for (String x : set) if (low.equals(x)) return true;
        return false;
    }

    static String firstTag(Map<String, String> tags, String... keys) {
        for (String k : keys) {
            String v = tags.get(k);
            if (v != null) return v;
        }
        return null;
    }

    static String join(List<String> words) {
        StringBuilder b = new StringBuilder();
        for (String w : words) {
            String t = w.trim();
            if (t.isEmpty()) continue;
            if (b.length() > 0) b.append(' ');
            b.append(t);
        }
        return b.toString().replaceAll("\\s{2,}", " ").trim();
    }

    private OfflineMeta() {
    }
}
