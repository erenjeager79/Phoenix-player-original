import in.roomstage.player.AbLoop;
import in.roomstage.player.BarCrop;
import in.roomstage.player.Chapters;
import in.roomstage.player.GlassIcons;
import in.roomstage.player.Prefs;
import in.roomstage.player.VideoGeometry;
import java.io.ByteArrayOutputStream;
import java.io.RandomAccessFile;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/** Host tests for 0.2.5: chapter reader (real ffmpeg-made MKV / MP4 / MOV + synthetic edge cases + fuzzing), black-bar
 *  crop, A-B repeat, glass icon path data. Usage: V25Tests CHAPTER_FIXTURE_DIR */
public class V25Tests {
    static int pass, fail;

    static void check(boolean ok, String name, String detail) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + name + ": " + detail);
    }

    static Chapters.Source file(String path) throws Exception {
        RandomAccessFile f = new RandomAccessFile(path, "r");
        return new Chapters.Source() {
            public long length() throws java.io.IOException { return f.length(); }
            public int read(long pos, byte[] b, int off, int len) throws java.io.IOException { f.seek(pos); return f.read(b, off, len); }
        };
    }

    static final long[] EXP_T = {0, 12500, 31000, 47250};
    static final String[] EXP_TITLE = {"Opening", "第 2 章 Ünïcode", "Chapter 3", "Credits"};

    static boolean expected(List<Chapters.Chapter> c) {
        if (c.size() != 4) return false;
        for (int i = 0; i < 4; i++) if (c.get(i).startMs != EXP_T[i] || !c.get(i).title.equals(EXP_TITLE[i])) return false;
        return true;
    }

    // ---- tiny EBML writer for synthetic Matroska files
    static byte[] el(int id, byte[]... kids) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] k : kids) o.write(k, 0, k.length);
        return el(id, o.toByteArray(), false);
    }
    static byte[] el(int id, byte[] data, boolean unknownSize) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        int idLen = id > 0xFFFFFF ? 4 : id > 0xFFFF ? 3 : id > 0xFF ? 2 : 1;
        for (int i = idLen - 1; i >= 0; i--) o.write((id >> (8 * i)) & 0xFF);
        if (unknownSize) { o.write(0x01); for (int i = 0; i < 7; i++) o.write(0xFF); }
        else { long n = data.length; o.write(0x01); for (int i = 6; i >= 0; i--) o.write((int) (n >> (8 * i)) & 0xFF); } // 8-byte size
        o.write(data, 0, data.length);
        return o.toByteArray();
    }
    static byte[] uintEl(int id, long v) { byte[] b = new byte[8]; for (int i = 0; i < 8; i++) b[i] = (byte) (v >> (8 * (7 - i))); return el(id, b, false); }
    static byte[] strEl(int id, String s) { return el(id, s.getBytes(java.nio.charset.StandardCharsets.UTF_8), false); }
    static byte[] cat(byte[]... a) { ByteArrayOutputStream o = new ByteArrayOutputStream(); for (byte[] b : a) o.write(b, 0, b.length); return o.toByteArray(); }
    static byte[] atom(long ms, String title, boolean hidden) {
        return el(0xB6, uintEl(0x73C4, ms + 1), uintEl(0x91, ms * 1_000_000L), uintEl(0x98, hidden ? 1 : 0), el(0x80, strEl(0x85, title), strEl(0x437C, "eng")));
    }

    static byte[] be32(long v) { return new byte[]{(byte) (v >> 24), (byte) (v >> 16), (byte) (v >> 8), (byte) v}; }
    static byte[] box(String type, byte[]... kids) { byte[] d = cat(kids); return cat(be32(d.length + 8), type.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1), d); }

    public static void main(String[] a) throws Exception {
        String dir = a[0];
        // ---------------------------------------------------------------- chapters on real files (made by ffmpeg)
        List<Chapters.Chapter> mkv = Chapters.read(file(dir + "/ch.mkv"));
        check(expected(mkv), "CH.mkv", "Matroska chapters (4, incl. CJK/accented title, exact ms): " + mkv);
        List<Chapters.Chapter> mp4 = Chapters.read(file(dir + "/ch.mp4"));
        check(expected(mp4), "CH.mp4", "MP4 with QuickTime chapter track + Nero chpl: " + mp4);
        List<Chapters.Chapter> qt = Chapters.read(file(dir + "/ch-qt.mp4"));
        check(expected(qt), "CH.mp4-qt-only", "MP4 with only the QuickTime chapter text track (no chpl): " + qt);
        List<Chapters.Chapter> mov = Chapters.read(file(dir + "/ch.mov"));
        check(expected(mov), "CH.mov", "QuickTime .mov: " + mov);
        check(Chapters.read(file(dir + "/nochap.mkv")).isEmpty() && Chapters.read(file(dir + "/nochap.mp4")).isEmpty()
            && Chapters.read(Chapters.arraySource(new byte[0])).isEmpty() && Chapters.read(Chapters.arraySource("not a video file at all".getBytes())).isEmpty(),
            "CH.none", "files without chapters, empty and non-video input -> no chapters");

        // ---------------------------------------------------------------- synthetic Matroska edge cases
        {
            byte[] ebml = el(0x1A45DFA3, strEl(0x4282, "matroska"));
            byte[] chaptersEl = el(0x1043A770,
                el(0x45B9, uintEl(0x45DB, 0), atom(9000, "Wrong edition", false)),
                el(0x45B9, uintEl(0x45DB, 1), atom(5000, "Five", false), atom(3000, "Hidden", true), atom(1000, "One", false)));
            byte[] info = el(0x1549A966, uintEl(0x2AD7B1, 1000000));
            byte[] cluster = el(0x1F43B675, new byte[300], true); // unknown-size cluster: linear scan must stop here
            // SeekHead first; Chapters after the cluster. SeekPosition is relative to the segment data start.
            byte[] seekHeadProbe = el(0x114D9B74, el(0x4DBB, el(0x53AB, new byte[]{0x10, 0x43, (byte) 0xA7, 0x70}, false), uintEl(0x53AC, 0)));
            long chapPos = seekHeadProbe.length + info.length + cluster.length;
            byte[] seekHead = el(0x114D9B74, el(0x4DBB, el(0x53AB, new byte[]{0x10, 0x43, (byte) 0xA7, 0x70}, false), uintEl(0x53AC, chapPos)));
            byte[] seg = el(0x18538067, cat(seekHead, info, cluster, chaptersEl), true);
            List<Chapters.Chapter> r = Chapters.read(Chapters.arraySource(cat(ebml, seg)));
            check(r.size() == 2 && r.get(0).startMs == 1000 && r.get(0).title.equals("One") && r.get(1).startMs == 5000 && r.get(1).title.equals("Five"),
                "CH.mkv-after-clusters", "Chapters located through the SeekHead past an unknown-size cluster; default edition chosen, hidden atom skipped, sorted: " + r);
            // Chapters directly in the header area, no SeekHead, sub-second duplicate dropped
            byte[] seg2 = el(0x18538067, cat(info, el(0x1043A770, el(0x45B9, atom(0, "", false), atom(200, "dup", false), atom(60000, "Chapter 2", false)))), false);
            List<Chapters.Chapter> r2 = Chapters.read(Chapters.arraySource(cat(ebml, seg2)));
            check(r2.size() == 2 && r2.get(1).startMs == 60000 && Chapters.label(r2, 0).equals("Ch 1") && Chapters.label(r2, 1).equals("Ch 2"),
                "CH.mkv-plain", "Chapters element before clusters; duplicate at 0.2 s dropped; generic titles shown as 'Ch N': " + r2);
        }
        // ---------------------------------------------------------------- synthetic MP4 with only a Nero chpl box
        {
            ByteArrayOutputStream c = new ByteArrayOutputStream();
            c.write(new byte[]{1, 0, 0, 0, 0, 0, 0, 0, 2}, 0, 9);
            for (Object[] e : new Object[][]{{0L, "Intro"}, {754_321L, "Main"}}) {
                long t = (Long) e[0] * 10_000L; byte[] s = ((String) e[1]).getBytes();
                for (int i = 7; i >= 0; i--) c.write((int) (t >> (8 * i)) & 0xFF);
                c.write(s.length); c.write(s, 0, s.length);
            }
            byte[] f = cat(box("ftyp", "isom".getBytes(), be32(0)), box("mdat", new byte[1000]), box("moov", box("udta", box("chpl", c.toByteArray()))));
            List<Chapters.Chapter> r = Chapters.read(Chapters.arraySource(f));
            check(r.size() == 2 && r.get(1).startMs == 754_321 && r.get(1).title.equals("Main"), "CH.chpl", "Nero chpl only (moov after mdat): " + r);
        }
        // ---------------------------------------------------------------- robustness: truncated / corrupted files
        {
            Random rnd = new Random(25);
            int runs = 0, maxMs = 0; boolean ok = true;
            for (String n : new String[]{"ch.mkv", "ch.mp4", "ch.mov", "ch-qt.mp4"}) {
                byte[] orig = Files.readAllBytes(Paths.get(dir, n));
                for (int t = 0; t < 150; t++) {
                    byte[] b = Arrays.copyOf(orig, t % 3 == 0 ? rnd.nextInt(orig.length) : orig.length);
                    int flips = 1 + rnd.nextInt(20);
                    for (int k = 0; k < flips && b.length > 0; k++) {
                        int p = rnd.nextBoolean() ? rnd.nextInt(Math.min(b.length, 4096)) : (b.length - 1 - rnd.nextInt(Math.min(b.length, 4096)));
                        b[p] = (byte) rnd.nextInt(256);
                    }
                    final byte[] fb = b; final Object[] res = {null};
                    Thread th = new Thread(() -> { try { res[0] = Chapters.read(Chapters.arraySource(fb)); } catch (Throwable e) { res[0] = e; } });
                    long t0 = System.nanoTime(); th.setDaemon(true); th.start(); th.join(3000);
                    maxMs = Math.max(maxMs, (int) ((System.nanoTime() - t0) / 1_000_000));
                    if (!(res[0] instanceof List) || ((List<?>) res[0]).size() > Chapters.MAX_CHAPTERS) { ok = false; System.out.println("   bad result on " + n + " run " + t + ": " + res[0]); }
                    runs++;
                }
            }
            check(ok, "CH.fuzz", runs + " truncated/corrupted MKV/MP4/MOV files: never throws or hangs (slowest " + maxMs + " ms)");
        }
        // ---------------------------------------------------------------- chapter helpers (seek bar segments, prev/next)
        {
            List<Chapters.Chapter> c = mkv;
            boolean idx = Chapters.indexAt(c, 0) == 0 && Chapters.indexAt(c, 12000) == 0 && Chapters.indexAt(c, 12500) == 1 && Chapters.indexAt(c, 59000) == 3
                && Chapters.indexAt(java.util.Collections.emptyList(), 5000) == -1;
            boolean nav = Chapters.previousStart(c, 20000) == 12500 && Chapters.previousStart(c, 13000) == 0 && Chapters.nextStart(c, 13000, 60000) == 31000
                && Chapters.nextStart(c, 50000, 60000) == -1 && Chapters.nextStart(c, 0, 60000) == 12500;
            float[] s = Chapters.segments(c, 60000), s2 = Chapters.segments(c, 40000), s0 = Chapters.segments(java.util.Collections.emptyList(), 60000);
            boolean seg = s.length == 5 && Math.abs(s[1] - 12500 / 60000f) < 1e-6 && Math.abs(s[3] - 47250 / 60000f) < 1e-6 && s[4] == 1f
                && s2.length == 4 && s0.length == 2;
            boolean lab = Chapters.label(c, 1).equals("Ch 2 · 第 2 章 Ünïcode") && Chapters.label(c, 2).equals("Ch 3") && Chapters.label(c, 9).isEmpty();
            check(idx && nav && seg && lab, "CH.helpers", "current chapter, previous (restart if >3 s in) / next, seek-bar segments (chapters past the end ignored), labels");
        }

        // ---------------------------------------------------------------- black-bar crop
        {
            Random rnd = new Random(3);
            int fw = 240, fh = 135;
            int contentH = Math.round(fw / 2.39f), top = (fh - contentH) / 2;
            int[] f = frame(fw, fh, 0, top, fw, top + contentH, rnd, 0);
            int[] c = BarCrop.detect(f, fw, fh);
            check(c != null && c[0] == 0 && c[2] == fw && Math.abs(c[1] - top) <= 1 && Math.abs(c[3] - (top + contentH)) <= 1, "CROP.detect-letterbox",
                "2.39:1 film in a 16:9 frame (bars at video black 16 with noise): " + Arrays.toString(c) + " expected top " + top + " bottom " + (top + contentH));
            // apply on a 20:9 phone (2400x1080) with Fit: zoom 1.25, picture fills the width, nothing of the picture cut
            int W = 2400, H = 1080;
            VideoGeometry.Spec g = new VideoGeometry.Spec();
            int[] rect = VideoGeometry.rect(W, H, 16f / 9f, g, 0, 0);
            float[] zp = BarCrop.zoomPan(W, H, rect, c, fw, fh);
            float sx0 = g.sx; VideoGeometry.zoom(g, zp[0]); float za = g.sx / sx0; g.px = -zp[1] * za; g.py = -zp[2] * za;
            int[] nr = VideoGeometry.rect(W, H, 16f / 9f, g, 0, 0);
            float picTop = nr[1] + (nr[3] - nr[1]) * c[1] / (float) fh, picBot = nr[1] + (nr[3] - nr[1]) * c[3] / (float) fh;
            check(Math.abs(zp[0] - 1.25f) < 0.01f && nr[0] <= 1 && nr[2] >= W - 1 && picTop >= -1 && picBot <= H + 1 && Math.abs((picTop + picBot) / 2 - H / 2f) < 2,
                "CROP.apply-20:9", String.format("zoom %.3f; video %s; picture rows %.0f..%.0f of %d (fills width, nothing cut, centred)", zp[0], Arrays.toString(nr), picTop, picBot, H));
            // the same film on a 16:10 tablet already fills the width -> nothing to crop (never cuts into the picture)
            int[] r1610 = VideoGeometry.rect(2880, 1800, 16f / 9f, new VideoGeometry.Spec(), 0, 0);
            check(BarCrop.zoomPan(2880, 1800, r1610, c, fw, fh) == null, "CROP.no-gain", "letterboxed film on a 16:10 screen: no zoom (would cut the sides)");
            // window-boxed 4:3 with asymmetric bars: zoom and pan centre the picture
            int[] wb = frame(fw, fh, 40, 10, 200, 105, rnd, 0);
            int[] cw = BarCrop.detect(wb, fw, fh);
            VideoGeometry.Spec g2 = new VideoGeometry.Spec();
            int[] r2 = VideoGeometry.rect(W, H, 16f / 9f, g2, 0, 0);
            float[] z2 = BarCrop.zoomPan(W, H, r2, cw, fw, fh);
            float s20 = g2.sx; VideoGeometry.zoom(g2, z2[0]); float za2 = g2.sx / s20; g2.px = -z2[1] * za2; g2.py = -z2[2] * za2;
            int[] n2 = VideoGeometry.rect(W, H, 16f / 9f, g2, 0, 0);
            float pl = n2[0] + (n2[2] - n2[0]) * cw[0] / (float) fw, pr = n2[0] + (n2[2] - n2[0]) * cw[2] / (float) fw;
            float pt = n2[1] + (n2[3] - n2[1]) * cw[1] / (float) fh, pb = n2[1] + (n2[3] - n2[1]) * cw[3] / (float) fh;
            check(cw != null && cw[0] == 40 && cw[1] == 10 && cw[2] == 200 && cw[3] == 105 && Math.abs((pt + pb) / 2 - H / 2f) < 2 && Math.abs((pl + pr) / 2 - W / 2f) < 2
                && (Math.abs(pb - pt - H) < 2 || Math.abs(pr - pl - W) < 2) && pt >= -1 && pb <= H + 1 && pl >= -1 && pr <= W + 1,
                "CROP.windowbox", String.format("bars on all sides, uneven top/bottom: picture %.0f,%.0f..%.0f,%.0f on %dx%d (centred, fits)", pl, pt, pr, pb, W, H));
            // dark scene / almost-black frame -> refuse; a few bright specks (1%) in the bars still count as bars
            int[] dark = frame(fw, fh, 0, 60, fw, 75, rnd, 0);
            int[] specks = frame(fw, fh, 0, top, fw, top + contentH, rnd, 0.01f);
            int[] cs = BarCrop.detect(specks, fw, fh);
            check(BarCrop.detect(dark, fw, fh) == null && cs != null && Math.abs(cs[1] - top) <= 1 && BarCrop.detect(frame(fw, fh, 0, 0, fw, fh, rnd, 0), fw, fh)[1] == 0,
                "CROP.guards", "dark/near-black frame refused; 1% bright specks in the bars tolerated; full-frame picture -> no bars");
        }

        // ---------------------------------------------------------------- A-B repeat
        {
            AbLoop l = new AbLoop();
            boolean ok = l.state() == 0 && l.jumpTarget(5000) == -1;
            ok &= l.press(10_000) == 1 && l.jumpTarget(99_000) == -1;
            ok &= l.press(10_200) == 1 && l.a == 10_200;          // too close: moves A
            ok &= l.press(20_000) == 2 && l.a == 10_200 && l.b == 20_000;
            ok &= l.jumpTarget(19_900) == -1 && l.jumpTarget(20_000) == 10_200 && l.jumpTarget(25_000) == 10_200;
            ok &= l.press(30_000) == 0 && l.jumpTarget(25_000) == -1;
            check(ok, "AB.loop", "press A, (too-close press moves A), press B -> loops B->A; third press clears");
        }

        // ---------------------------------------------------------------- glass icons
        {
            int n = 0; boolean ok = true; StringBuilder bad = new StringBuilder();
            for (Field f : GlassIcons.class.getFields()) {
                if (!Modifier.isStatic(f.getModifiers()) || f.getType() != String.class) continue;
                String d = (String) f.get(null);
                try {
                    Object[] nodes = androidx.core.graphics.PathParser.createNodesFromPathData(d);
                    if (nodes == null || nodes.length < 2 || !d.startsWith("M")) { ok = false; bad.append(f.getName()).append(' '); }
                } catch (RuntimeException e) { ok = false; bad.append(f.getName()).append("(").append(e.getMessage()).append(") "); }
                n++;
            }
            check(ok && n >= 30, "UI.icons", n + " Material icon paths parse with androidx PathParser (the parser used on the device)" + (bad.length() > 0 ? "; bad: " + bad : ""));
        }
        System.out.println("V25Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }

    /** Luma frame: picture (random texture 40..220) inside [x0,x1)x[y0,y1), video-black 16 +-3 elsewhere, optional bright specks. */
    static int[] frame(int w, int h, int x0, int y0, int x1, int y1, Random rnd, float specks) {
        int[] f = new int[w * h];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            boolean in = x >= x0 && x < x1 && y >= y0 && y < y1;
            f[y * w + x] = in ? 40 + rnd.nextInt(181) : (rnd.nextFloat() < specks ? 230 : 13 + rnd.nextInt(7));
        }
        return f;
    }
}
