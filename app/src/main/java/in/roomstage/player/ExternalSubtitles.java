// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * External subtitle files (0.2.1). Pure Java (no Android classes) so the logic is host-tested.
 * The app reads the chosen file, detects/applies the text encoding, applies the user's delay by rewriting the
 * timestamps, and hands Media3 a clean UTF-8 version held in memory (0.2.2: never written to app storage). Media3's own SRT / WebVTT / SSA-ASS parsers then
 * do the parsing and timing, exactly as for embedded text tracks.
 *
 * Supported: .srt, .vtt, .ass, .ssa (text formats). NOT supported as external files: .sup (PGS), .idx/.sub (VobSub),
 * .ttml — Media3 1.9 has no stand-alone extractor for those; embedded PGS in MKV keeps working as before.
 */
public final class ExternalSubtitles {
    private ExternalSubtitles() { }

    public static final int MAX_BYTES = 8 * 1024 * 1024;
    public static final String AUTO = "Auto";
    /** Manual encoding choices offered in the UI (Java charset names). */
    public static final String[] ENCODINGS = {AUTO, "UTF-8", "UTF-16", "windows-1252", "windows-1250", "windows-1251",
        "windows-1253", "windows-1254", "windows-1255", "windows-1256", "windows-1257", "windows-1258", "ISO-8859-1",
        "ISO-8859-15", "KOI8-R", "TIS-620", "GBK", "Big5", "Shift_JIS", "EUC-KR"};
    public static final String[] ENCODING_LABELS = {"Auto-detect", "UTF-8 (Unicode)", "UTF-16 (Unicode)",
        "Windows-1252 (Western European)", "Windows-1250 (Central European)", "Windows-1251 (Cyrillic)",
        "Windows-1253 (Greek)", "Windows-1254 (Turkish)", "Windows-1255 (Hebrew)", "Windows-1256 (Arabic)",
        "Windows-1257 (Baltic)", "Windows-1258 (Vietnamese)", "ISO-8859-1 (Latin-1)", "ISO-8859-15 (Latin-9)",
        "KOI8-R (Russian)", "TIS-620 (Thai)", "GBK (Simplified Chinese)", "Big5 (Traditional Chinese)",
        "Shift_JIS (Japanese)", "EUC-KR (Korean)"};
    public static final String[] EXTENSIONS = {"srt", "vtt", "ass", "ssa"};

    /** Media3 MIME type for a file name, or null if the format is not supported as an external file. */
    public static String mimeFor(String name) {
        String e = extension(name);
        switch (e) {
            case "srt": return "application/x-subrip";
            case "vtt": return "text/vtt";
            case "ass": case "ssa": return "text/x-ssa";
            default: return null;
        }
    }

    public static String extension(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    /** Why a file is refused (null = fine). */
    public static String unsupportedReason(String name) {
        String e = extension(name);
        if (mimeFor(name) != null) return null;
        if (e.equals("sup")) return "PGS .sup files can't be loaded as external files (Media3 has no stand-alone PGS reader). PGS inside MKV still works.";
        if (e.equals("idx") || e.equals("sub")) return "VobSub .idx/.sub files are not supported as external files.";
        return "Unsupported subtitle type '." + e + "'. Supported: .srt, .vtt, .ass, .ssa.";
    }

    // ------------------------------------------------------------------ encoding

    /** Result of decoding: text without BOM plus the charset that was used. */
    public static final class Decoded {
        public final String text, charset; public final boolean guessed;
        Decoded(String t, String c, boolean g) { text = t; charset = c; guessed = g; }
    }

    /** Decodes with the given encoding, or auto-detects when {@code encoding} is AUTO/null. */
    public static Decoded decode(byte[] b, String encoding) {
        if (encoding != null && !encoding.equals(AUTO)) {
            Charset cs = Charset.forName(encoding);
            int skip = bomLength(b, cs.name());
            String t = new String(b, skip, b.length - skip, cs);
            if (!t.isEmpty() && t.charAt(0) == '\uFEFF') t = t.substring(1);
            return new Decoded(t, cs.name(), false);
        }
        String cs = detect(b);
        int skip = bomLength(b, cs);
        String t = new String(b, skip, b.length - skip, Charset.forName(cs));
        return new Decoded(t, cs, !(skip > 0 || cs.equals("UTF-8")));
    }

    /**
     * Auto-detection: byte-order mark, then strict UTF-8 validation, then UTF-16 without BOM (many zero bytes),
     * then a single-byte guess: Windows-1251 if most high bytes decode to Cyrillic letters, else Windows-1256 if they
     * form Arabic letters, else Windows-1252. The UI always shows the result and lets the user override it.
     */
    public static String detect(byte[] b) {
        if (b.length >= 3 && (b[0] & 255) == 0xEF && (b[1] & 255) == 0xBB && (b[2] & 255) == 0xBF) return "UTF-8";
        if (b.length >= 2 && (b[0] & 255) == 0xFF && (b[1] & 255) == 0xFE) return "UTF-16LE";
        if (b.length >= 2 && (b[0] & 255) == 0xFE && (b[1] & 255) == 0xFF) return "UTF-16BE";
        int n = Math.min(b.length, 4096), zEven = 0, zOdd = 0;
        for (int i = 0; i < n; i++) if (b[i] == 0) { if ((i & 1) == 0) zEven++; else zOdd++; }
        if (n >= 16 && zOdd > n / 5 && zEven < n / 50) return "UTF-16LE";
        if (n >= 16 && zEven > n / 5 && zOdd < n / 50) return "UTF-16BE";
        if (validUtf8(b)) return "UTF-8";
        // single-byte code pages: look at what the high bytes become
        int high = 0, cyr = 0, arab = 0;
        String s1251 = new String(b, Charset.forName("windows-1251"));
        String s1256 = new String(b, Charset.forName("windows-1256"));
        for (int i = 0; i < b.length; i++) {
            if ((b[i] & 255) < 0xC0) continue;
            high++;
            char c = s1251.charAt(i);
            if (c >= '\u0410' && c <= '\u044F') cyr++;
            char a = s1256.charAt(i);
            if (a >= '\u0621' && a <= '\u064A') arab++;
        }
        if (high >= 20) {
            // Cyrillic text: high bytes are letters AND lower-case letters (0xE0-0xFF) dominate, unlike accented Latin.
            int lower = 0; for (byte x : b) if ((x & 255) >= 0xE0) lower++;
            if (cyr == high && lower > high * 0.55 && highFraction(b) > 0.30) return "windows-1251";
            if (arab > high * 0.9 && highFraction(b) > 0.30) return "windows-1256";
        }
        return "windows-1252";
    }

    private static double highFraction(byte[] b) {
        int letters = 0, high = 0;
        for (byte x : b) { int v = x & 255; if (v >= 0xC0) { high++; letters++; } else if ((v | 32) >= 'a' && (v | 32) <= 'z') letters++; }
        return letters == 0 ? 0 : high / (double) letters;
    }

    public static boolean validUtf8(byte[] b) {
        CharsetDecoder d = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
        try { d.decode(ByteBuffer.wrap(b)); return true; } catch (CharacterCodingException e) { return false; }
    }

    private static int bomLength(byte[] b, String cs) {
        String c = cs.toUpperCase(Locale.ROOT);
        if (c.equals("UTF-8") && b.length >= 3 && (b[0] & 255) == 0xEF && (b[1] & 255) == 0xBB && (b[2] & 255) == 0xBF) return 3;
        if (c.startsWith("UTF-16") && b.length >= 2 && (((b[0] & 255) == 0xFF && (b[1] & 255) == 0xFE) || ((b[0] & 255) == 0xFE && (b[1] & 255) == 0xFF))) return c.equals("UTF-16") ? 0 : 2;
        return 0;
    }

    // ------------------------------------------------------------------ delay (timestamp rewrite)

    private static final Pattern SRT_TIME = Pattern.compile("(\\d+):(\\d{1,2}):(\\d{1,2})[,.](\\d{1,3})");
    private static final Pattern VTT_TIME = Pattern.compile("(?:(\\d+):)?(\\d{2}):(\\d{2})\\.(\\d{3})");

    /**
     * Returns the subtitle text with every cue moved by {@code delayMs} (positive = subtitles appear later).
     * Times are clamped at 0. Line endings are normalised to \n. delay 0 returns the text unchanged.
     */
    public static String shift(String text, String ext, long delayMs) {
        if (delayMs == 0) return text;
        String[] lines = text.split("\r\n|\r|\n", -1);
        StringBuilder out = new StringBuilder(text.length() + 64);
        boolean ass = ext.equals("ass") || ext.equals("ssa");
        boolean vtt = ext.equals("vtt");
        for (int li = 0; li < lines.length; li++) {
            String l = lines[li];
            if (ass) l = shiftAss(l, delayMs);
            else if (l.contains("-->")) l = shiftArrow(l, vtt ? VTT_TIME : SRT_TIME, vtt, delayMs);
            out.append(l);
            if (li < lines.length - 1) out.append('\n');
        }
        return out.toString();
    }

    private static String shiftArrow(String l, Pattern p, boolean vtt, long d) {
        int arrow = l.indexOf("-->");
        StringBuilder sb = new StringBuilder();
        Matcher m = p.matcher(l);
        int last = 0, count = 0;
        while (m.find() && count < 2) {
            // only the two timestamps around the arrow, never text such as cue settings
            if (count == 0 && m.start() > arrow) break;
            long ms = vtt
                ? (m.group(1) == null ? 0 : Long.parseLong(m.group(1))) * 3600000L + Long.parseLong(m.group(2)) * 60000L + Long.parseLong(m.group(3)) * 1000L + Long.parseLong(m.group(4))
                : Long.parseLong(m.group(1)) * 3600000L + Long.parseLong(m.group(2)) * 60000L + Long.parseLong(m.group(3)) * 1000L + fracMs(m.group(4));
            ms = Math.max(0, ms + d);
            sb.append(l, last, m.start()).append(vtt ? fmtVtt(ms) : fmtSrt(ms));
            last = m.end();
            count++;
        }
        sb.append(l.substring(last));
        return sb.toString();
    }

    private static long fracMs(String f) {
        // "5" = 500 ms, "50" = 500 ms, "500" = 500 ms (SRT allows short fractions in the wild)
        long v = Long.parseLong(f);
        return f.length() == 1 ? v * 100 : f.length() == 2 ? v * 10 : v;
    }

    private static String fmtSrt(long ms) {
        return String.format(Locale.ROOT, "%02d:%02d:%02d,%03d", ms / 3600000, ms / 60000 % 60, ms / 1000 % 60, ms % 1000);
    }

    private static String fmtVtt(long ms) {
        return String.format(Locale.ROOT, "%02d:%02d:%02d.%03d", ms / 3600000, ms / 60000 % 60, ms / 1000 % 60, ms % 1000);
    }

    /** "Dialogue: 0,0:00:01.50,0:00:03.20,Default,..." — fields 2 and 3 are Start/End in H:MM:SS.cc. */
    private static String shiftAss(String l, long d) {
        String t = l.trim();
        if (!t.regionMatches(true, 0, "Dialogue:", 0, 9)) return l;
        int c1 = l.indexOf(','), c2 = c1 < 0 ? -1 : l.indexOf(',', c1 + 1), c3 = c2 < 0 ? -1 : l.indexOf(',', c2 + 1);
        if (c3 < 0) return l;
        long s = assTime(l.substring(c1 + 1, c2).trim()), e = assTime(l.substring(c2 + 1, c3).trim());
        if (s < 0 || e < 0) return l;
        return l.substring(0, c1 + 1) + fmtAss(Math.max(0, s + d)) + "," + fmtAss(Math.max(0, e + d)) + l.substring(c3);
    }

    private static long assTime(String s) {
        Matcher m = Pattern.compile("(\\d+):(\\d{1,2}):(\\d{1,2})[.:](\\d{1,3})").matcher(s);
        if (!m.matches()) return -1;
        return Long.parseLong(m.group(1)) * 3600000L + Long.parseLong(m.group(2)) * 60000L + Long.parseLong(m.group(3)) * 1000L + fracMs(m.group(4));
    }

    private static String fmtAss(long ms) {
        long cs = (ms + 5) / 10;
        return String.format(Locale.ROOT, "%d:%02d:%02d.%02d", cs / 360000, cs / 6000 % 60, cs / 100 % 60, cs % 100);
    }

    // ------------------------------------------------------------------ auto-find by file name

    /** Strips the last extension. */
    public static String baseName(String name) {
        int dot = name.lastIndexOf('.');
        return dot <= 0 ? name : name.substring(0, dot);
    }

    /**
     * Match score of a subtitle file name for a video file name: 3 = same base name ("Movie.srt" for "Movie.mkv"),
     * 2 = base name plus a tag ("Movie.en.srt", "Movie.English.forced.srt"), 0 = no match / unsupported type.
     */
    public static int matchScore(String videoName, String subName) {
        if (mimeFor(subName) == null || videoName == null) return 0;
        String v = baseName(videoName).toLowerCase(Locale.ROOT), s = baseName(subName).toLowerCase(Locale.ROOT);
        if (s.equals(v)) return 3;
        if (s.startsWith(v + ".") || s.startsWith(v + "_") || s.startsWith(v + " - ") || s.startsWith(v + "-")) return 2;
        return 0;
    }

    /** Short display name for a language tag found in a sidecar name ("Movie.en.srt" -> "en"), or null. */
    public static String tagOf(String videoName, String subName) {
        String v = baseName(videoName), s = baseName(subName);
        if (s.length() <= v.length() + 1) return null;
        return s.substring(v.length() + 1).replace('.', ' ').trim();
    }

    public static String delayLabel(long ms) {
        return ms == 0 ? "0.0 s" : String.format(Locale.ROOT, "%+.1f s", ms / 1000.0);
    }

    /** Converts text to the UTF-8 bytes handed to Media3 (no BOM). */
    public static byte[] utf8(String s) {
        ByteBuffer bb = StandardCharsets.UTF_8.encode(CharBuffer.wrap(s));
        byte[] out = new byte[bb.remaining()];
        bb.get(out);
        return out;
    }
}
