import androidx.media3.common.C;
import androidx.media3.common.MimeTypes;
import androidx.media3.extractor.ts.TsExtractor;
import androidx.media3.extractor.ts.TsPayloadReader;
import androidx.media3.extractor.text.DefaultSubtitleParserFactory;
import in.roomstage.player.BdTs;
import in.roomstage.player.M2tsStrip;
import in.roomstage.player.RsExtractorsFactory;
import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * 0.2.5: SMPTE VC-1 video in Blu-ray .m2ts (stream type 0xEA), with the real Media3 1.9.0 TsExtractor.
 * Usage: Vc1Tests EXCERPT.m2ts [FFMPEG]  (with ffmpeg: the extracted elementary stream must decode to exactly the same
 * pictures as ffmpeg's own demuxer gives for the file).
 */
public class Vc1Tests {
    static int pass, fail;

    static void check(boolean ok, String name, String detail) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + name + ": " + detail);
    }

    static boolean has(byte[] b, int code) {
        for (int i = 0; i + 3 < b.length; i++) if (b[i] == 0 && b[i + 1] == 0 && b[i + 2] == 1 && (b[i + 3] & 0xFF) == code) return true;
        return false;
    }

    static class Capture extends M2tsTests.Out {
        final List<byte[]> samples = new ArrayList<>(); final List<Integer> flags = new ArrayList<>();
    }

    public static void main(String[] a) throws Exception {
        String path = a[0];
        RandomAccessFile f = new RandomAccessFile(path, "r");
        long logical = M2tsStrip.logicalOf(f.length());
        // streamtype routing
        BdTs.PayloadReaderFactory pf = new BdTs.PayloadReaderFactory();
        TsPayloadReader.EsInfo es = new TsPayloadReader.EsInfo(BdTs.ST_BD_VC1, null, 0, null, new byte[0]);
        check(pf.createPayloadReader(BdTs.ST_BD_VC1, es) instanceof BdTs.Guarded, "VC1.streamtype", "BD stream type 0xEA gets the (guarded) VC-1 reader; Media3 alone has none");

        // full extraction
        TsExtractor ex = RsExtractorsFactory.createBdTsExtractor(new DefaultSubtitleParserFactory(), true);
        File es1 = File.createTempFile("vc1", ".vc1");
        FileOutputStream esOut = new FileOutputStream(es1);
        M2tsTests.Out o = new M2tsTests.Out() {
            @Override public androidx.media3.extractor.TrackOutput track(int id, int type) {
                return tracks.computeIfAbsent(id, k -> { M2tsTests.Track t = new M2tsTests.Track(k); if (type == C.TRACK_TYPE_VIDEO) t.sink = esOut; return t; });
            }
        };
        String r = M2tsTests.run(ex, p -> new M2tsTests.StrippedFile(f, p), logical, o, 120000);
        esOut.close();
        M2tsTests.Track v = o.byMime(MimeTypes.VIDEO_VC1);
        boolean fmt = v != null && v.last.width == 1920 && v.last.height == 1080 && Math.abs(v.last.pixelWidthHeightRatio - 1f) < 1e-6
            && v.last.initializationData.size() == 1 && has(v.last.initializationData.get(0), 0x0F) && has(v.last.initializationData.get(0), 0x0E) && v.formats == 1;
        check("ok".equals(r) && fmt, "VC1.format", r + "; " + (v == null ? "no VC-1 track" : "video/wvc1 " + v.last.width + "x" + v.last.height + " PAR " + v.last.pixelWidthHeightRatio
            + ", csd = sequence header + entry point (" + v.last.initializationData.get(0).length + " B), format changes " + v.formats));
        M2tsTests.Track au = null;
        for (M2tsTests.Track t : o.tracks.values()) if (t.isAudio()) au = t;
        check(v != null && v.sizes.size() > 20 && au != null && au.sizes.size() > 50 && BdTs.Guarded.failures == 0, "VC1.samples",
            (v == null ? 0 : v.sizes.size()) + " video access units, " + (au == null ? 0 : au.sizes.size()) + " DTS audio samples alongside; no reader failures");

        // start in the middle (as after a seek): output must restart at a sequence header + keyframe
        long mid = (logical / 2) / 188 * 188;
        TsExtractor ex2 = RsExtractorsFactory.createBdTsExtractor(new DefaultSubtitleParserFactory(), true);
        final List<byte[]> first = new ArrayList<>(); final List<Integer> firstFlags = new ArrayList<>();
        M2tsTests.Out o2 = new M2tsTests.Out() {
            @Override public androidx.media3.extractor.TrackOutput track(int id, int type) {
                return tracks.computeIfAbsent(id, k -> type != C.TRACK_TYPE_VIDEO ? new M2tsTests.Track(k) : new M2tsTests.Track(k) {
                    final java.io.ByteArrayOutputStream cur = new java.io.ByteArrayOutputStream();
                    @Override void write(byte[] b, int off, int n) { cur.write(b, off, n); }
                    @Override public void sampleMetadata(long t, int fl, int size, int off, androidx.media3.extractor.TrackOutput.CryptoData c) {
                        super.sampleMetadata(t, fl, size, off, c);
                        if (first.size() < 3) { first.add(cur.toByteArray()); firstFlags.add(fl); }
                        cur.reset();
                    }
                });
            }
        };
        String r2 = M2tsTests.run(ex2, p -> new M2tsTests.StrippedFile(f, mid + p), logical - mid, o2, 60000);
        boolean resync = "ok".equals(r2) && !first.isEmpty() && has(first.get(0), 0x0F) && (firstFlags.get(0) & C.BUFFER_FLAG_KEY_FRAME) != 0;
        check(resync, "VC1.resync", "starting mid-file: first video unit carries the sequence header and is a keyframe (" + r2 + ")");

        // bit-exact against ffmpeg
        if (a.length > 1 && new File(a[1]).canExecute()) {
            List<String> mine = framemd5(a[1], "-f", "vc1", "-i", es1.getPath());
            List<String> ref = framemd5(a[1], "-i", path, "-map", "0:v");
            int n = Math.min(mine.size(), ref.size()) - 1, same = 0;
            for (int i = 0; i < n; i++) if (mine.get(i).equals(ref.get(i))) same++;
            check(n > 20 && same == n, "VC1.ffmpeg", "decoded pictures of the extracted stream vs ffmpeg's demuxer: " + same + "/" + n + " identical (ffmpeg " + ref.size() + ", ours " + mine.size() + ")");
        } else System.out.println("SKIP VC1.ffmpeg: no ffmpeg given");
        es1.delete();
        System.out.println("Vc1Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }

    static List<String> framemd5(String ff, String... in) throws Exception {
        List<String> cmd = new ArrayList<>(List.of(ff, "-v", "error"));
        cmd.addAll(List.of(in));
        cmd.addAll(List.of("-f", "framemd5", "-"));
        Process p = new ProcessBuilder(cmd).redirectErrorStream(false).start();
        List<String> out = new ArrayList<>();
        try (java.io.BufferedReader br = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()))) {
            for (String l; (l = br.readLine()) != null; ) if (!l.startsWith("#")) out.add(l.substring(l.lastIndexOf(',') + 1).trim());
        }
        p.waitFor();
        return out;
    }
}
