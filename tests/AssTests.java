import androidx.media3.common.C;
import androidx.media3.common.DataReader;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.extractor.DefaultExtractorInput;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorInput;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.PositionHolder;
import androidx.media3.extractor.SeekMap;
import androidx.media3.extractor.TrackOutput;

import in.roomstage.player.Chapters;
import in.roomstage.player.MkvFonts;
import in.roomstage.player.RsExtractorsFactory;
import in.roomstage.player.subs.Ass;
import in.roomstage.player.subs.AssFeedProbe;
import in.roomstage.player.subs.AssParserFactory;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

/**
 * 0.2.8 host tests of full ASS/SSA: the REAL libroomstageAss (libass 0.17.3 + FreeType + FriBidi + HarfBuzz + rs_ass.c +
 * the Android font provider) built for x86_64, the real Media3 1.9.0 Matroska extractor with AssParserFactory, the sample
 * hand-over (AssRenderer -> AssFeed), MKV attached fonts, and a pixel comparison with ffmpeg's own libass 0.17.3.
 * Args: <dir made by tests/ass/make-samples.sh>
 */
public class AssTests {
    static int pass, fail;
    static void check(boolean ok, String name, String detail) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + name + " — " + detail);
    }

    static final int W = 1920, H = 1080;

    public static void main(String[] a) throws Exception {
        File dir = new File(a[0]);
        String sys = new File(dir, "fonts") + ";sans=DejaVu Sans;serif=DejaVu Serif;mono=DejaVu Sans Mono";
        check(Ass.available() && Ass.version().contains("libass 0.17.3"), "ASS.library", Ass.version());

        // ---------------------------------------------------------------- sample parsing
        long[] dur = new long[1];
        byte[] mk = "Dialogue: 0:00:00:00,0:00:02:50,5,0,Default,,0,0,0,,Hi\n".getBytes(StandardCharsets.UTF_8);
        int off = AssFeedProbe.dialogueBody(mk, dur);
        check(off > 0 && dur[0] == 2500 && new String(mk, off, mk.length - off, StandardCharsets.UTF_8).startsWith("5,0,Default,,")
                && AssFeedProbe.time("1:02:03.45") == 3723450 && AssFeedProbe.time("0:00:01.500") == 1500 && AssFeedProbe.time("x") == -1
                && AssFeedProbe.dialogueBody("Comment: 0,0:00:01.00,".getBytes(StandardCharsets.UTF_8), dur) == -1,
            "ASS.sample-parse", "Media3 Matroska form 'Dialogue: 0:00:00:00,H:MM:SS:CC,' -> duration 2500 ms + MKV block; SRT/ASS time forms");

        // ---------------------------------------------------------------- real Media3 extraction
        byte[] mkv = Files.readAllBytes(new File(dir, "sample.mkv").toPath());
        Out full = extract(mkv, true);
        androidx.media3.common.util.Log.setLogLevel(androidx.media3.common.util.Log.LOG_LEVEL_OFF); // host stubs cannot build spans
        Out simple = extract(mkv, false);
        androidx.media3.common.util.Log.setLogLevel(androidx.media3.common.util.Log.LOG_LEVEL_ALL);
        Trk t = full.text(), ts = simple.text();
        boolean rawOk = t != null && MimeTypes.TEXT_SSA.equals(t.format.sampleMimeType) && t.format.initializationData.size() == 2 && t.samples.size() == 4;
        String times = t == null ? "-" : t.times.toString();
        for (int i = 0; rawOk && i < 4; i++) rawOk = new String(t.samples.get(i), StandardCharsets.UTF_8).startsWith("Dialogue: 0:00:00:00,0:00:02:00,");
        check(rawOk && t.times.equals(Arrays.asList(1000000L, 4000000L, 7000000L, 10000000L)), "ASS.extract-full",
            "Full ASS styling: MKV ASS track stays raw text/x-ssa (header + 4 blocks at " + times + ")");
        check(ts != null && MimeTypes.APPLICATION_MEDIA3_CUES.equals(ts.format.sampleMimeType), "ASS.extract-simple",
            "Simple text: Media3 still turns ASS into plain cues (0.2.7 behaviour): " + (ts == null ? "-" : ts.format.sampleMimeType));
        String header = t == null ? "" : new String(t.format.initializationData.get(1), StandardCharsets.UTF_8);
        check(header.contains("[V4+ Styles]") && header.contains("Style: Sign,DejaVu Serif"), "ASS.header", "CodecPrivate carries the styles (" + header.length() + " chars)");

        // ---------------------------------------------------------------- MKV attached fonts
        List<MkvFonts.Font> fonts = MkvFonts.read(file(new File(dir, "sample.mkv")), 64L << 20);
        byte[] serifBold = Files.readAllBytes(new File(dir, "serif/DejaVuSerif-Bold.ttf").toPath());
        check(fonts.size() == 2 && fonts.get(0).name.equals("DejaVuSerif-Bold.ttf") && Arrays.equals(fonts.get(0).data, serifBold)
                && fonts.get(1).name.equals("DejaVuSans.ttf") && MkvFonts.read(file(new File(dir, "ref.ass")), 1 << 20).isEmpty()
                && MkvFonts.read(file(new File(dir, "sample.mkv")), 100000).isEmpty(),
            "ASS.mkv-fonts", "attachments read through the SeekHead: " + fonts + "; size cap honoured; non-MKV -> none");

        // ---------------------------------------------------------------- rendering (feed exactly like AssView)
        Ass ass = new Ass(sys, null, "DejaVu Sans");
        int[] fs = Ass.fontStats();
        check(ass.ok() && fs[0] >= 3, "ASS.provider-scan", "Android provider registered " + fs[0] + " faces from the fonts folder (Noto CJK collection included), opened " + fs[1] + " so far");
        AssFeedProbe feed = new AssFeedProbe();
        feed.reset(t.format.initializationData.get(1));
        for (int i = 0; i < 4; i++) feed.sample(t.samples.get(i), t.times.get(i) / 1000);
        feed.applyTo(ass);
        ass.setSize(W, H, 320, 180, 1f);
        ByteBuffer buf = ByteBuffer.allocateDirect(W * H * 4);
        check(ass.events() == 4, "ASS.events", "4 events in the libass track");
        int r0 = ass.render(500, false, buf), r1 = ass.render(1500, false, buf);
        int[] b1 = ass.box().clone();
        Px p1 = px(buf, b1);
        int r2 = ass.render(1600, false, buf), r3 = ass.render(3500, false, buf);
        check((r0 == 0 || r0 == 2) && r1 == 1 && r2 == 0 && r3 == 2, "ASS.timing", "before / during / unchanged / after: " + r0 + " " + r1 + " " + r2 + " " + r3);
        check(b1[1] + b1[3] > 960 && b1[1] + b1[3] <= 1080 - 30 && Math.abs(b1[0] + b1[2] / 2 - 960) < 40 && b1[2] > 700,
            "ASS.dialogue-position", "bottom-centre dialogue, box " + Arrays.toString(b1));
        check(p1.premulOk && p1.white > 1000 && p1.maxA == 255, "ASS.premultiplied", "every channel <= alpha; " + p1.white + " white text pixels, outline/shadow present");

        int r4 = ass.render(5000, false, buf); int[] b4 = ass.box().clone(); Px p4 = px(buf, b4);
        check(r4 == 1 && b4[0] > 150 && b4[0] < 260 && b4[1] < 200 && p4.yellow > 500,
            "ASS.typeset-pos", "\\pos(200,150) + \\frz sign drawn top-left in yellow: box " + Arrays.toString(b4) + ", yellow px " + p4.yellow);

        int r5 = ass.render(7100, false, buf); Px k1 = px(buf, ass.box().clone());
        int r6 = ass.render(7800, false, buf); Px k2 = px(buf, ass.box().clone());
        check(r5 == 1 && r6 == 1 && k1.orange > k2.orange && k2.white > k1.white, "ASS.karaoke",
            "\\k syllables change from secondary (orange) to primary (white): orange " + k1.orange + " -> " + k2.orange + ", white " + k1.white + " -> " + k2.white);

        int r7 = ass.render(11000, false, buf); int[] b7 = ass.box().clone(); Px c1 = px(buf, b7); byte[] cjk = copy(buf, b7);
        int[] st = Ass.fontStats();
        Ass noCjk = new Ass(new File(dir, "serif") + ";sans=DejaVu Sans", null, "DejaVu Sans");
        AssFeedProbe f2 = new AssFeedProbe(); f2.reset(t.format.initializationData.get(1)); f2.sample(t.samples.get(3), 10000); f2.applyTo(noCjk);
        noCjk.setSize(W, H, 0, 0, 1f);
        noCjk.render(11000, false, buf); Px c2 = px(buf, noCjk.box().clone()); byte[] tofu = copy(buf, noCjk.box());
        check(r7 == 1 && st[1] >= 1 && !Arrays.equals(cjk, tofu) && c1.lit > c2.lit && b7[2] > 450, "ASS.fallback-cjk",
            "Japanese through get_fallback: the provider opened " + st[1] + " face(s) (Noto Sans CJK); " + c1.lit + " lit px vs " + c2.lit + " tofu boxes without a CJK font");

        // embedded font: the "Sign" style asks for DejaVu Serif Bold, which only the MKV carries
        Ass emb = new Ass(sys, null, "DejaVu Sans");
        AssFeedProbe f3 = new AssFeedProbe(); f3.reset(t.format.initializationData.get(1)); f3.sample(t.samples.get(1), 4000); f3.applyTo(emb);
        emb.setSize(W, H, 0, 0, 1f);
        emb.render(5000, false, buf); byte[] before = copy(buf, emb.box());
        for (MkvFonts.Font f : fonts) emb.addFont(f.name, f.data);
        int re = emb.render(5000, true, buf); byte[] after = copy(buf, emb.box());
        check(re == 1 && !Arrays.equals(before, after), "ASS.embedded-font", "MKV font picked up on the next frame (added after the first render): picture changed");
        emb.release(); noCjk.release();

        // side-loaded file (one sample = the whole file) and ffmpeg's libass as the pixel reference
        Ass ref = new Ass(new File(dir, "serif") + ";sans=DejaVu Sans", null, null);
        byte[] refAss = Files.readAllBytes(new File(dir, "ref.ass").toPath());
        AssFeedProbe f4 = new AssFeedProbe(); f4.sample(refAss, 0); f4.applyTo(ref);
        ref.setSize(W, H, W, H, 1f);
        check(ref.events() == 3, "ASS.side-loaded", "whole .ass file as one sample -> " + ref.events() + " events");
        for (String tt : new String[]{"2.0", "5.0", "7.7"}) {
            long ms = Math.round(Double.parseDouble(tt) * 1000);
            int rr = ref.render(ms, true, buf);
            byte[] want = Files.readAllBytes(new File(dir, "ref-" + tt + ".rgb").toPath());
            double[] d = diff(buf, rr == 1 ? ref.box() : null, want);
            check(rr == 1 && d[3] > 1000 && d[0] < 0.05 && d[1] <= 4 && d[2] < 0.001, "ASS.pixels-vs-ffmpeg-" + tt,
                String.format(Locale.US, "vs ffmpeg ass filter (libass 0.17.3): mean |d| %.4f, max %d, >4 levels %.4f %% of px, %d lit px", d[0], (int) d[1], d[2] * 100, (int) d[3]));
        }
        // speed of a typical frame (host, one core)
        long t0 = System.nanoTime(); int frames = 0;
        for (long ms = 1000; ms < 3000; ms += 40, frames++) ass.render(ms, true, buf);
        double perFrame = (System.nanoTime() - t0) / 1e6 / frames;
        check(perFrame < 20, "ASS.speed", String.format(Locale.US, "dialogue frame re-rendered + composited: %.2f ms (host)", perFrame));
        ass.release(); ref.release();
        System.out.println("AssTests: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }

    // ---------------------------------------------------------------- pixels
    static final class Px { int white, yellow, orange, lit, maxA; boolean premulOk = true; }

    static Px px(ByteBuffer b, int[] box) {
        Px p = new Px();
        int n = box[2] * box[3];
        for (int i = 0; i < n; i++) {
            int r = b.get(i * 4) & 255, g = b.get(i * 4 + 1) & 255, bl = b.get(i * 4 + 2) & 255, al = b.get(i * 4 + 3) & 255;
            if (r > al || g > al || bl > al) p.premulOk = false;
            p.maxA = Math.max(p.maxA, al);
            if (al == 255 && r > 240 && g > 240 && bl > 240) p.white++;
            if (al == 255 && r > 230 && g > 230 && bl < 40) p.yellow++;
            if (al == 255 && r < 40 && g > 100 && g < 160 && bl > 230) p.orange++;
            if (al > 128 && r + g + bl > 300) p.lit++;
        }
        return p;
    }

    static byte[] copy(ByteBuffer b, int[] box) { byte[] o = new byte[box[2] * box[3] * 4]; for (int i = 0; i < o.length; i++) o[i] = b.get(i); return o; }

    /** ours (premultiplied box over black == RGB) vs reference rgb24: {mean |d|, max |d|, fraction of px > 4, lit px in ours} */
    static double[] diff(ByteBuffer b, int[] box, byte[] want) {
        long sum = 0; int max = 0, big = 0, lit = 0;
        for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) {
            int r = 0, g = 0, bl = 0;
            if (box != null && x >= box[0] && x < box[0] + box[2] && y >= box[1] && y < box[1] + box[3]) {
                int i = ((y - box[1]) * box[2] + (x - box[0])) * 4;
                r = b.get(i) & 255; g = b.get(i + 1) & 255; bl = b.get(i + 2) & 255;
            }
            int j = (y * W + x) * 3;
            int d = Math.max(Math.abs(r - (want[j] & 255)), Math.max(Math.abs(g - (want[j + 1] & 255)), Math.abs(bl - (want[j + 2] & 255))));
            sum += Math.abs(r - (want[j] & 255)) + Math.abs(g - (want[j + 1] & 255)) + Math.abs(bl - (want[j + 2] & 255));
            max = Math.max(max, d);
            if (d > 4) big++;
            if (r + g + bl > 300) lit++;
        }
        return new double[]{sum / (3.0 * W * H), max, big / (double) (W * H), lit};
    }

    static Chapters.Source file(File f) throws IOException {
        RandomAccessFile raf = new RandomAccessFile(f, "r");
        return new Chapters.Source() {
            public long length() throws IOException { return raf.length(); }
            public int read(long pos, byte[] b, int o, int n) throws IOException { raf.seek(pos); return raf.read(b, o, n); }
        };
    }

    // ---------------------------------------------------------------- Media3 extraction
    static final class Trk implements TrackOutput {
        Format format; final ByteArrayOutputStream pending = new ByteArrayOutputStream();
        final List<byte[]> samples = new ArrayList<>(); final List<Long> times = new ArrayList<>();
        public void format(Format f) { format = f; }
        public int sampleData(DataReader in, int len, boolean all, int part) throws IOException {
            byte[] b = new byte[len]; int r = in.read(b, 0, len); if (r > 0) pending.write(b, 0, r); return r; }
        public void sampleData(ParsableByteArray d, int len, int part) { byte[] b = new byte[len]; d.readBytes(b, 0, len); pending.write(b, 0, len); }
        public void sampleMetadata(long t, int flags, int size, int off, CryptoData c) {
            byte[] all = pending.toByteArray(); int end = all.length - off;
            if (format != null && MimeTypes.isText(format.sampleMimeType) || format != null && MimeTypes.APPLICATION_MEDIA3_CUES.equals(format.sampleMimeType)) {
                samples.add(Arrays.copyOfRange(all, end - size, end)); times.add(t);
            }
            pending.reset(); pending.write(all, end, all.length - end);
        }
    }

    static final class Out implements ExtractorOutput {
        final LinkedHashMap<Integer, Trk> tracks = new LinkedHashMap<>();
        public TrackOutput track(int id, int type) { return tracks.computeIfAbsent(id, k -> new Trk()); }
        public void endTracks() { }
        public void seekMap(SeekMap s) { }
        Trk text() { for (Trk t : tracks.values()) if (t.format != null && (MimeTypes.isText(t.format.sampleMimeType) || MimeTypes.APPLICATION_MEDIA3_CUES.equals(t.format.sampleMimeType))) return t; return null; }
    }

    static final class Bytes implements DataReader {
        final byte[] b; int pos; Bytes(byte[] b, int pos) { this.b = b; this.pos = pos; }
        public int read(byte[] d, int o, int n) { if (pos >= b.length) return C.RESULT_END_OF_INPUT; int k = Math.min(n, b.length - pos); System.arraycopy(b, pos, d, o, k); pos += k; return k; }
    }

    /** MatroskaExtractor from the app's RsExtractorsFactory, with the subtitle parser factory the player sets. */
    static Out extract(byte[] mkv, boolean fullAss) throws IOException {
        RsExtractorsFactory f = new RsExtractorsFactory();
        f.setSubtitleParserFactory(new AssParserFactory(fullAss));
        Extractor ex = null;
        for (Extractor e : f.createExtractors()) { // like Media3: the first extractor whose sniff() accepts the file
            if (ex == null && e.sniff(new DefaultExtractorInput(new Bytes(mkv, 0), 0, mkv.length))) ex = e;
        }
        Out out = new Out();
        ex.init(out);
        PositionHolder ph = new PositionHolder();
        ExtractorInput in = new DefaultExtractorInput(new Bytes(mkv, 0), 0, mkv.length);
        for (int guard = 0, r = 0; r != Extractor.RESULT_END_OF_INPUT && guard < 1000000; guard++) {
            r = ex.read(in, ph);
            if (r == Extractor.RESULT_SEEK) in = new DefaultExtractorInput(new Bytes(mkv, (int) ph.position), ph.position, mkv.length);
        }
        return out;
    }
}
