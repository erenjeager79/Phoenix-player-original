import in.roomstage.player.ExternalSubtitles;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;

/** Host tests for external subtitle files (0.2.1): encoding detection, delay rewrite, sidecar matching.
 *  Media3's own SRT/VTT/SSA parsers need Android text classes and are NOT exercised here (device-only). */
public class SubtitleTests {
    static int pass = 0, fail = 0;
    static void check(String n, boolean ok, String d) { System.out.println((ok ? "PASS " : "FAIL ") + n + "  " + d); if (ok) pass++; else fail++; }

    static final String SRT = "1\r\n00:00:01,500 --> 00:00:03,250\r\nHello there.\r\n\r\n2\r\n00:01:02,000 --> 00:01:04,999\r\nLine with 12:34:56,789 inside text\r\nsecond line\r\n\r\n3\r\n01:59:59,950 --> 02:00:01,000\r\n<i>Last</i>\r\n";
    static final String VTT = "WEBVTT\n\nNOTE comment 00:00:09.000\n\n00:01.000 --> 00:02.500 line:90% align:center\nShort form\n\nid-2\n01:00:00.000 --> 01:00:02.000\nLong form\n";
    static final String ASS = "[Script Info]\nTitle: x\n\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\nDialogue: 0,0:00:01.50,0:00:03.20,Default,,0,0,0,,Hello, world, 0:00:09.00 stays\nComment: 0,0:00:05.00,0:00:06.00,Default,,0,0,0,,not shifted\nDialogue: 0,0:00:00.10,0:00:00.40,Default,,0,0,0,,{\\i1}Early{\\i0}\n";

    public static void main(String[] a) {
        shiftTests();
        encodingTests();
        matchTests();
        System.out.println("SUMMARY pass=" + pass + " fail=" + fail);
    }

    static List<long[]> srtTimes(String s) {
        List<long[]> r = new ArrayList<>();
        Matcher m = Pattern.compile("(?m)^(\\d\\d):(\\d\\d):(\\d\\d),(\\d\\d\\d) --> (\\d\\d):(\\d\\d):(\\d\\d),(\\d\\d\\d)$").matcher(s.replace("\r", ""));
        while (m.find()) {
            long[] t = new long[2];
            for (int k = 0; k < 2; k++) t[k] = Long.parseLong(m.group(1 + 4 * k)) * 3600000 + Long.parseLong(m.group(2 + 4 * k)) * 60000 + Long.parseLong(m.group(3 + 4 * k)) * 1000 + Long.parseLong(m.group(4 + 4 * k));
            r.add(t);
        }
        return r;
    }

    static void shiftTests() {
        check("SUB.zero: delay 0 returns the file text unchanged (byte-identical, CRLF kept)", ExternalSubtitles.shift(SRT, "srt", 0).equals(SRT), "");

        List<long[]> base = srtTimes(SRT);
        boolean ok = base.size() == 3;
        String why = "";
        for (long d : new long[]{100, -100, 2500, -1400, 123400}) {
            List<long[]> t = srtTimes(ExternalSubtitles.shift(SRT, "srt", d));
            if (t.size() != 3) { ok = false; why += " count " + t.size() + " at " + d; continue; }
            for (int i = 0; i < 3; i++) for (int k = 0; k < 2; k++) if (t.get(i)[k] != Math.max(0, base.get(i)[k] + d)) { ok = false; why += String.format(" cue%d[%d] %d at %d;", i, k, t.get(i)[k], d); }
        }
        String sh = ExternalSubtitles.shift(SRT, "srt", 700);
        ok &= sh.contains("Line with 12:34:56,789 inside text") && sh.contains("<i>Last</i>") && sh.contains("Hello there.");
        check("SUB.srt: SRT cue times move by exactly the delay (+0.1, -0.1, +2.5, -1.4, +123.4 s), clamp at 0; text lines (even with time-like text) untouched", ok, why);

        String back = ExternalSubtitles.shift(ExternalSubtitles.shift(SRT, "srt", 4200), "srt", -4200);
        check("SUB.srt-roundtrip: +4.2 s then -4.2 s restores the original cues and text (line endings normalised)", back.equals(SRT.replace("\r\n", "\n")), "");

        String clamp = ExternalSubtitles.shift(SRT, "srt", -2000);
        check("SUB.srt-clamp: -2.0 s on a cue at 1.5-3.25 s gives 00:00:00,000 --> 00:00:01,250", clamp.contains("00:00:00,000 --> 00:00:01,250"), "");

        String loose = ExternalSubtitles.shift("1\n0:0:1,5 --> 0:0:2,25\nx\n", "srt", 100);
        check("SUB.srt-loose: non-padded times '0:0:1,5 --> 0:0:2,25' (seen in the wild) read as 1.5 s/2.25 s", loose.contains("00:00:01,600 --> 00:00:02,350"), loose.replace("\n", "|"));

        String v = ExternalSubtitles.shift(VTT, "vtt", 1500);
        boolean vok = v.contains("00:00:02.500 --> 00:00:04.000 line:90% align:center") && v.contains("01:00:01.500 --> 01:00:03.500")
            && v.contains("NOTE comment 00:00:09.000") && v.startsWith("WEBVTT");
        check("SUB.vtt: WebVTT short (mm:ss.ttt) and long times shift by +1.5 s; cue settings, NOTE text and header untouched", vok, v.replace("\n", "|"));

        String s = ExternalSubtitles.shift(ASS, "ass", -250);
        boolean aok = s.contains("Dialogue: 0,0:00:01.25,0:00:02.95,Default,,0,0,0,,Hello, world, 0:00:09.00 stays")
            && s.contains("Comment: 0,0:00:05.00,0:00:06.00") && s.contains("Dialogue: 0,0:00:00.00,0:00:00.15,Default,,0,0,0,,{\\i1}Early{\\i0}")
            && s.contains("Format: Layer, Start, End");
        check("SUB.ass: ASS/SSA Dialogue Start/End shift by -0.25 s with clamp; text commas, Format/Comment lines untouched", aok, s.replace("\n", "|"));

        check("SUB.label: delay label +0.1 / -1.5 / 0", ExternalSubtitles.delayLabel(100).equals("+0.1 s") && ExternalSubtitles.delayLabel(-1500).equals("-1.5 s") && ExternalSubtitles.delayLabel(0).equals("0.0 s"), "");
    }

    static void encodingTests() {
        String ru = "1\n00:00:01,000 --> 00:00:02,000\nПривет, как дела? Это проверка русских субтитров.\nЖёлтый чемодан стоит у двери.\n";
        String fr = "1\n00:00:01,000 --> 00:00:02,000\nÇa va très bien, merci. Où est la gare? Déjà vu à l'hôtel.\nGrüße aus München, señor.\n";
        String ar = "1\n00:00:01,000 --> 00:00:02,000\nمرحبا كيف حالك؟ هذه ترجمة عربية للاختبار.\nالقطار يصل في الساعة الخامسة.\n";
        String hi = "1\n00:00:01,000 --> 00:00:02,000\nनमस्ते, आप कैसे हैं? यह हिंदी उपशीर्षक है।\nಕನ್ನಡ ಉಪಶೀರ್ಷಿಕೆ ಪರೀಕ್ಷೆ.\n";
        String ascii = "1\n00:00:01,000 --> 00:00:02,000\nPlain English only.\n";
        Object[][] cases = {
            {"UTF-8 with BOM (Hindi/Kannada)", concat(new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF}, hi.getBytes(StandardCharsets.UTF_8)), "UTF-8", hi},
            {"UTF-8 no BOM (Hindi/Kannada)", hi.getBytes(StandardCharsets.UTF_8), "UTF-8", hi},
            {"UTF-8 no BOM (Russian)", ru.getBytes(StandardCharsets.UTF_8), "UTF-8", ru},
            {"UTF-16LE with BOM", concat(new byte[]{(byte) 0xFF, (byte) 0xFE}, fr.getBytes(StandardCharsets.UTF_16LE)), "UTF-16LE", fr},
            {"UTF-16BE with BOM", concat(new byte[]{(byte) 0xFE, (byte) 0xFF}, ru.getBytes(StandardCharsets.UTF_16BE)), "UTF-16BE", ru},
            {"UTF-16LE no BOM", ascii.getBytes(StandardCharsets.UTF_16LE), "UTF-16LE", ascii},
            {"ASCII", ascii.getBytes(StandardCharsets.US_ASCII), "UTF-8", ascii},
            {"Windows-1252 (French/German/Spanish)", fr.getBytes(Charset.forName("windows-1252")), "windows-1252", fr},
            {"Windows-1251 (Russian)", ru.getBytes(Charset.forName("windows-1251")), "windows-1251", ru},
            {"Windows-1256 (Arabic)", ar.getBytes(Charset.forName("windows-1256")), "windows-1256", ar},
        };
        StringBuilder sb = new StringBuilder();
        boolean ok = true;
        for (Object[] c : cases) {
            ExternalSubtitles.Decoded d = ExternalSubtitles.decode((byte[]) c[1], ExternalSubtitles.AUTO);
            boolean good = d.charset.equalsIgnoreCase((String) c[2]) && d.text.equals(c[3]);
            ok &= good;
            if (!good) sb.append(" ").append(c[0]).append(" -> ").append(d.charset).append(d.text.equals(c[3]) ? "" : " (text differs)").append(';');
        }
        check("SUB.encoding-auto: BOM, strict UTF-8 (Indic scripts), UTF-16 with/without BOM, Windows-1252/1251/1256 detected and decoded exactly, BOM removed", ok, sb.length() == 0 ? cases.length + " cases" : sb.toString());

        ExternalSubtitles.Decoded m = ExternalSubtitles.decode(ru.getBytes(Charset.forName("KOI8-R")), "KOI8-R");
        ExternalSubtitles.Decoded g = ExternalSubtitles.decode(ru.getBytes(Charset.forName("KOI8-R")), ExternalSubtitles.AUTO);
        check("SUB.encoding-manual: a KOI8-R file (not auto-detectable) decodes exactly when KOI8-R is chosen by hand; auto marks its guess as 'guessed'",
            m.text.equals(ru) && !m.guessed && g.guessed, "auto guessed " + g.charset);

        boolean all = true; String bad = "";
        for (String e : ExternalSubtitles.ENCODINGS) if (!e.equals(ExternalSubtitles.AUTO)) try { Charset.forName(e); } catch (Exception ex) { all = false; bad += e + " "; }
        check("SUB.encoding-list: every manual encoding in the menu exists in Java (" + (ExternalSubtitles.ENCODINGS.length - 1) + " encodings on the host JVM; on a device a missing one shows an error, never a crash)", all && ExternalSubtitles.ENCODINGS.length == ExternalSubtitles.ENCODING_LABELS.length, bad);

        byte[] out = ExternalSubtitles.utf8(ExternalSubtitles.decode(ru.getBytes(Charset.forName("windows-1251")), ExternalSubtitles.AUTO).text);
        check("SUB.utf8-out: the copy handed to Media3 is UTF-8 without BOM", new String(out, StandardCharsets.UTF_8).equals(ru) && (out[0] & 255) != 0xEF, "");
    }

    static void matchTests() {
        boolean ok = ExternalSubtitles.matchScore("Pirates.2003.mkv", "Pirates.2003.srt") == 3
            && ExternalSubtitles.matchScore("Pirates.2003.mkv", "pirates.2003.ASS") == 3
            && ExternalSubtitles.matchScore("Pirates.2003.mkv", "Pirates.2003.en.srt") == 2
            && ExternalSubtitles.matchScore("Pirates.2003.mkv", "Pirates.2003.English.forced.vtt") == 2
            && ExternalSubtitles.matchScore("Pirates.2003.mkv", "Pirates.2003.sup") == 0
            && ExternalSubtitles.matchScore("Pirates.2003.mkv", "Pirates.2.srt") == 0
            && ExternalSubtitles.matchScore("Pirates.2003.mkv", "Pirates.srt") == 0
            && ExternalSubtitles.matchScore("Movie.mp4", "Movie.mkv") == 0
            && "en".equals(ExternalSubtitles.tagOf("Pirates.2003.mkv", "Pirates.2003.en.srt"));
        check("SUB.match: sidecar names (same name, name.lang, case-insensitive) match; other films, .sup and non-subtitle files don't", ok, "");

        boolean r = ExternalSubtitles.unsupportedReason("x.srt") == null && ExternalSubtitles.unsupportedReason("x.VTT") == null && ExternalSubtitles.unsupportedReason("x.ssa") == null
            && ExternalSubtitles.unsupportedReason("x.sup").contains("PGS") && ExternalSubtitles.unsupportedReason("x.idx").contains("VobSub")
            && ExternalSubtitles.unsupportedReason("x.txt") != null
            && "application/x-subrip".equals(ExternalSubtitles.mimeFor("a.srt")) && "text/vtt".equals(ExternalSubtitles.mimeFor("a.vtt")) && "text/x-ssa".equals(ExternalSubtitles.mimeFor("a.ass"));
        check("SUB.types: .srt/.vtt/.ass/.ssa accepted with Media3 MIME types; .sup/.idx/.txt refused with a clear reason", r, "");
    }

    static byte[] concat(byte[] a, byte[] b) { byte[] r = Arrays.copyOf(a, a.length + b.length); System.arraycopy(b, 0, r, a.length, b.length); return r; }
}
