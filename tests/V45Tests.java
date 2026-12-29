// SPDX-License-Identifier: Apache-2.0
import androidx.media3.common.C;
import androidx.media3.common.DataReader;
import androidx.media3.common.Format;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.extractor.DefaultExtractorInput;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorInput;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.PositionHolder;
import androidx.media3.extractor.SeekMap;
import androidx.media3.extractor.TrackOutput;
import androidx.media3.extractor.mkv.MatroskaExtractor;
import androidx.media3.extractor.text.SubtitleParser;
import in.roomstage.player.MkvTolerant;
import in.roomstage.player.RsExtractorsFactory;
import in.roomstage.player.VideoProbe;
import in.roomstage.player.video.FrameSkip;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.zip.CRC32;

/**
 * 0.4.5 host tests (JVM, real Media3 1.9.0 MatroskaExtractor; NOT device results):
 * MkvTolerant (MKV files still downloading / damaged / without index) and FrameSkip (pictures nothing depends on).
 * The MKV files are written here (EBML) with a video track (25 fps, keyframe every 18 frames, clusters every second so most
 * clusters start mid-GOP, a 20 s "busy" stretch with 3x the bitrate) and a PCM audio track, Cues at the end.
 */
public class V45Tests {
    static int pass, fail;
    static void check(boolean ok, String name, String detail) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + name + ": " + detail);
    }

    // ------------------------------------------------------------------ MKV writer
    static final int FPS = 25, GOP = 18, SECONDS = 120, FRAMES = FPS * SECONDS;
    static final long FRAME_US = 1_000_000 / FPS;

    static final class Mkv {
        byte[] data;
        int segData;                       // offset of the Segment's data
        List<Integer> clusterPos = new ArrayList<>();
        List<Long> clusterMs = new ArrayList<>();
        Map<Long, Integer> crcToFrame = new HashMap<>();
        long[] frameCrc = new long[FRAMES];
        boolean[] key = new boolean[FRAMES];
        int cuesPos = -1;
    }

    static void id(ByteArrayOutputStream o, long id) {
        int n = id > 0xFFFFFF ? 4 : id > 0xFFFF ? 3 : id > 0xFF ? 2 : 1;
        for (int i = n - 1; i >= 0; i--) o.write((int) (id >> (8 * i)));
    }
    static void size8(ByteArrayOutputStream o, long s) { o.write(0x01); for (int i = 6; i >= 0; i--) o.write((int) (s >> (8 * i))); }
    static void el(ByteArrayOutputStream o, long id, byte[] content) { id(o, id); size8(o, content.length); o.write(content, 0, content.length); }
    static byte[] u(long v, int bytes) { byte[] b = new byte[bytes]; for (int i = 0; i < bytes; i++) b[i] = (byte) (v >> (8 * (bytes - 1 - i))); return b; }
    static byte[] uMin(long v) { int n = 1; while (n < 8 && (v >>> (8 * n)) != 0) n++; return u(v, n); }
    static byte[] f8(double v) { return u(Double.doubleToLongBits(v), 8); }
    static byte[] str(String s) { return s.getBytes(StandardCharsets.US_ASCII); }
    static byte[] cat(byte[]... parts) { ByteArrayOutputStream o = new ByteArrayOutputStream(); for (byte[] p : parts) o.write(p, 0, p.length); return o.toByteArray(); }
    static byte[] e(long id, byte[] c) { ByteArrayOutputStream o = new ByteArrayOutputStream(); el(o, id, c); return o.toByteArray(); }

    static long crc(byte[] b, int off, int len) { CRC32 c = new CRC32(); c.update(b, off, len); return c.getValue(); }

    static Mkv makeMkv(boolean cues, long seed) {
        Mkv m = new Mkv();
        Random r = new Random(seed);
        // clusters (positions relative to the start of the cluster area, fixed up below)
        ByteArrayOutputStream clusters = new ByteArrayOutputStream();
        List<Integer> rel = new ArrayList<>();
        for (int c = 0; c < SECONDS; c++) {
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            long cms = c * 1000L;
            body.write(0xE7); byte[] tc = uMin(cms); body.write(0x80 | tc.length); body.write(tc, 0, tc.length);
            for (int k = 0; k < FPS; k++) {
                int f = c * FPS + k;
                boolean key = f % GOP == 0;
                boolean busy = f >= 40 * FPS && f < 60 * FPS;
                int size = key ? 6000 : 700 + (f % 7) * 150;
                if (busy) size *= 3;
                byte[] p = new byte[size];
                r.nextBytes(p);
                p[0] = (byte) (f >> 24); p[1] = (byte) (f >> 16); p[2] = (byte) (f >> 8); p[3] = (byte) f;
                m.frameCrc[f] = crc(p, 0, p.length);
                m.crcToFrame.put(m.frameCrc[f], f);
                m.key[f] = key;
                int relTc = k * 40;
                byte[] block = cat(new byte[] {(byte) 0x81, (byte) (relTc >> 8), (byte) relTc, (byte) (key ? 0x80 : 0x00)}, p);
                el(body, 0xA3, block);
                byte[] a = new byte[640]; // 40 ms of 8 kHz mono 16-bit PCM
                r.nextBytes(a);
                el(body, 0xA3, cat(new byte[] {(byte) 0x82, (byte) (relTc >> 8), (byte) relTc, (byte) 0x80}, a));
            }
            rel.add(clusters.size());
            m.clusterMs.add(cms);
            el(clusters, 0x1F43B675, body.toByteArray());
        }
        byte[] ebml = e(0x1A45DFA3, cat(e(0x4286, uMin(1)), e(0x42F7, uMin(1)), e(0x42F2, uMin(4)), e(0x42F3, uMin(8)),
            e(0x4282, str("matroska")), e(0x4287, uMin(4)), e(0x4285, uMin(2))));
        byte[] info = e(0x1549A966, cat(e(0x2AD7B1, uMin(1_000_000)), e(0x4489, f8(SECONDS * 1000.0)), e(0x4D80, str("V45")), e(0x5741, str("V45"))));
        byte[] tracks = e(0x1654AE6B, cat(
            e(0xAE, cat(e(0xD7, uMin(1)), e(0x73C5, uMin(1)), e(0x83, uMin(1)), e(0x86, str("V_MPEG2")), e(0x23E383, uMin(40_000_000)),
                e(0xE0, cat(e(0xB0, uMin(320)), e(0xBA, uMin(240)))))),
            e(0xAE, cat(e(0xD7, uMin(2)), e(0x73C5, uMin(2)), e(0x83, uMin(2)), e(0x86, str("A_PCM/INT/LIT")),
                e(0xE1, cat(e(0xB5, f8(8000)), e(0x9F, uMin(1)), e(0x6264, uMin(16))))))));
        // SeekHead with a fixed-size Cues position (8 bytes), so its size does not depend on the value
        int seekHeadLen = cues ? e(0x114D9B74, e(0x4DBB, cat(e(0x53AB, u(0x1C53BB6BL, 4)), e(0x53AC, u(0, 8))))).length : 0;
        int clustersRel = seekHeadLen + info.length + tracks.length; // relative to the Segment data
        int cuesRel = clustersRel + clusters.size();
        byte[] seekHead = cues ? e(0x114D9B74, e(0x4DBB, cat(e(0x53AB, u(0x1C53BB6BL, 4)), e(0x53AC, u(cuesRel, 8))))) : new byte[0];
        byte[] cuesEl = new byte[0];
        if (cues) {
            ByteArrayOutputStream cp = new ByteArrayOutputStream();
            for (int c = 0; c < SECONDS; c++)
                el(cp, 0xBB, cat(e(0xB3, uMin(m.clusterMs.get(c))), e(0xB7, cat(e(0xF7, uMin(1)), e(0xF1, uMin(clustersRel + rel.get(c)))))));
            cuesEl = e(0x1C53BB6B, cp.toByteArray());
        }
        byte[] segBody = cat(seekHead, info, tracks, clusters.toByteArray(), cuesEl);
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        all.write(ebml, 0, ebml.length);
        id(all, 0x18538067); size8(all, segBody.length);
        m.segData = all.size();
        all.write(segBody, 0, segBody.length);
        m.data = all.toByteArray();
        for (int c = 0; c < SECONDS; c++) m.clusterPos.add(m.segData + clustersRel + rel.get(c));
        if (cues) m.cuesPos = m.segData + cuesRel;
        return m;
    }

    // ------------------------------------------------------------------ harness
    static final class Sample { long t; int flags, size; long crc; Sample(long t, int f, int s, long c) { this.t = t; flags = f; size = s; crc = c; } }

    static final class Cap implements ExtractorOutput {
        final Map<Integer, Trk> tracks = new HashMap<>();
        SeekMap seekMap;
        int endTracks;
        @Override public TrackOutput track(int id, int type) { return tracks.computeIfAbsent(id, k -> new Trk(type)); }
        @Override public void endTracks() { endTracks++; }
        @Override public void seekMap(SeekMap s) { seekMap = s; }
        Trk video() { for (Trk t : tracks.values()) if (t.type == C.TRACK_TYPE_VIDEO) return t; return null; }
        Trk audio() { for (Trk t : tracks.values()) if (t.type == C.TRACK_TYPE_AUDIO) return t; return null; }
    }

    /** Like SampleQueue: a sample is the last size+offset bytes written; earlier unclaimed bytes are dropped. */
    /** 0.4.7: sees every video sample's bytes (null = off). */
    static java.util.function.Consumer<byte[]> videoHook;

    static final class Trk implements TrackOutput {
        final int type;
        Format format;
        byte[] b = new byte[1 << 16];
        int n;
        final List<Sample> s = new ArrayList<>();
        Trk(int type) { this.type = type; }
        void ensure(int k) { if (n + k > b.length) b = java.util.Arrays.copyOf(b, Math.max(b.length * 2, n + k)); }
        @Override public void format(Format f) { format = f; }
        @Override public int sampleData(DataReader in, int len, boolean eoi, int part) throws java.io.IOException {
            ensure(len);
            int r = in.read(b, n, len);
            if (r == C.RESULT_END_OF_INPUT) { if (eoi) return r; throw new EOFException(); }
            n += r;
            return r;
        }
        @Override public void sampleData(ParsableByteArray d, int len, int part) { ensure(len); d.readBytes(b, n, len); n += len; }
        @Override public void sampleMetadata(long t, int flags, int size, int offset, CryptoData cd) {
            int start = n - offset - size;
            s.add(new Sample(t, flags, size, start >= 0 ? crc(b, start, size) : -1));
            if (videoHook != null && type == C.TRACK_TYPE_VIDEO && start >= 0) videoHook.accept(java.util.Arrays.copyOfRange(b, start, start + size)); // 0.4.7 (V47)
            System.arraycopy(b, n - offset, b, 0, offset);
            n = offset;
        }
    }

    /** Like SampleQueue after a seek: video output starts at the first keyframe from video sample index i. */
    static int firstKey(List<Sample> v, int i) {
        if (i < 0) return -1;
        while (i < v.size() && (v.get(i).flags & C.BUFFER_FLAG_KEY_FRAME) == 0) i++;
        return i < v.size() ? i : -1;
    }

    static final class Run {
        Cap cap = new Cap();
        Throwable error;
        boolean ended;
        int seeks, iterations;
        int videoBeforeSeek = -1; // index in the video sample list where the seek happened
    }

    static ExtractorInput input(byte[] f, long pos) {
        final int[] p = {(int) pos};
        DataReader dr = (buf, off, len) -> {
            if (len == 0) return 0;
            if (p[0] >= f.length) return C.RESULT_END_OF_INPUT;
            int k = Math.min(len, f.length - p[0]);
            System.arraycopy(f, p[0], buf, off, k);
            p[0] += k;
            return k;
        };
        return new DefaultExtractorInput(dr, pos, f.length);
    }

    /** Reads the whole file like ProgressiveMediaPeriod; optionally seeks to seekUs after afterVideo video samples. */
    static Run run(Extractor ex, byte[] file, int afterVideo, long seekUs) {
        Run run = new Run();
        ex.init(run.cap);
        PositionHolder ph = new PositionHolder();
        ExtractorInput in = input(file, 0);
        try {
            if (!ex.sniff(in)) { run.error = new IllegalStateException("sniff failed"); return run; }
        } catch (Throwable t) { run.error = t; return run; }
        in = input(file, 0);
        boolean seekDone = afterVideo < 0;
        while (run.iterations++ < 2_000_000) {
            if (!seekDone && run.cap.seekMap != null && run.cap.video() != null && run.cap.video().s.size() >= afterVideo) {
                seekDone = true;
                long pos = run.cap.seekMap.getSeekPoints(seekUs).first.position;
                ex.seek(pos, seekUs);
                run.videoBeforeSeek = run.cap.video().s.size();
                in = input(file, pos);
            }
            int r;
            try { r = ex.read(in, ph); } catch (Throwable t) { run.error = t; break; }
            if (r == Extractor.RESULT_SEEK) { run.seeks++; in = input(file, ph.position); }
            else if (r == Extractor.RESULT_END_OF_INPUT) { run.ended = true; break; }
        }
        return run;
    }

    static Extractor raw(boolean noCues) {
        return new MatroskaExtractor(SubtitleParser.Factory.UNSUPPORTED, noCues ? MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES : 0);
    }
    static MkvTolerant tolerant() { return new MkvTolerant(RsExtractorsFactory.mkvFactory(SubtitleParser.Factory.UNSUPPORTED, true)); }

    /** Frame index of each video sample (by its bytes), -1 = not an original frame. */
    static int[] frames(Mkv m, List<Sample> v) {
        int[] f = new int[v.size()];
        for (int i = 0; i < v.size(); i++) { Integer k = m.crcToFrame.get(v.get(i).crc); f[i] = k == null ? -1 : k; }
        return f;
    }

    static boolean allOriginal(Mkv m, List<Sample> v) {
        int[] f = frames(m, v);
        for (int i = 0; i < f.length; i++) if (f[i] < 0 || v.get(i).t != f[i] * 40_000L) return false;
        return true;
    }

    /** Frames from..to (exclusive) appear consecutively in f starting at index i. */
    static boolean contiguous(int[] f, int i, int from, int to) {
        for (int k = from; k < to; k++, i++) if (i >= f.length || f[i] != k) return false;
        return true;
    }

    static boolean sameSamples(List<Sample> a, List<Sample> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            Sample x = a.get(i), y = b.get(i);
            if (x.t != y.t || x.flags != y.flags || x.size != y.size || x.crc != y.crc) return false;
        }
        return true;
    }

    static String msg(Throwable t) { return t == null ? "none" : t.getClass().getSimpleName() + ": " + t.getMessage(); }

    static int firstClusterAt(Mkv m, long bytePos) { for (int c = 0; c < SECONDS; c++) if (m.clusterPos.get(c) >= bytePos) return c; return SECONDS; }

    // ------------------------------------------------------------------ tests
    public static void main(String[] a) throws Exception {
        File root = new File(a.length > 0 ? a[0] : ".");
        List<String> notices = new ArrayList<>();
        MkvTolerant.noticeListener = notices::add;

        Mkv m = makeMkv(true, 45);
        Mkv nc = makeMkv(false, 46);
        int clusterArea = m.clusterPos.get(0), clusterEnd = m.cuesPos;

        // 1) complete file with index: exactly MatroskaExtractor's output (pass-through), also when seeking via the index
        Run r0 = run(raw(false), m.data, -1, 0), t0 = run(tolerant(), m.data, -1, 0);
        check(r0.error == null && t0.error == null && r0.ended && t0.ended && sameSamples(r0.cap.video().s, t0.cap.video().s)
            && sameSamples(r0.cap.audio().s, t0.cap.audio().s) && t0.cap.video().s.size() == FRAMES && allOriginal(m, t0.cap.video().s)
            && t0.cap.seekMap != null && t0.cap.seekMap.isSeekable() && !(t0.cap.seekMap instanceof MkvTolerant.EstimatedSeekMap),
            "MKV.complete-same", "complete file with index: " + t0.cap.video().s.size() + " video + " + t0.cap.audio().s.size()
            + " audio samples, identical to MatroskaExtractor alone (times, flags, sizes, bytes); its own index used for seeking");
        Run r0s = run(raw(false), m.data, 100, 60_000_000), t0s = run(tolerant(), m.data, 100, 60_000_000);
        check(r0s.error == null && t0s.error == null && sameSamples(r0s.cap.video().s.subList(r0s.videoBeforeSeek, r0s.cap.video().s.size()),
            t0s.cap.video().s.subList(t0s.videoBeforeSeek, t0s.cap.video().s.size())) && t0s.videoBeforeSeek >= 99,
            "MKV.complete-seek-same", "seek to 1:00 through the index: the video after the seek identical to MatroskaExtractor alone (" + (t0s.cap.video().s.size() - t0s.videoBeforeSeek) + " frames)");

        // 2) download in progress (whole file reserved, last 30 % of the clusters still zeros, index gone)
        int z = clusterArea + (int) ((clusterEnd - clusterArea) * 0.70);
        byte[] part = m.data.clone();
        java.util.Arrays.fill(part, z, part.length, (byte) 0);
        int lastFull = firstClusterAt(m, z) - 1; // clusters < lastFull+1 complete... the one starting before z may be cut
        Run r2 = run(raw(false), part, -1, 0);
        notices.clear();
        MkvTolerant t2x = tolerant();
        Run t2 = run(t2x, part, -1, 0);
        int[] f2 = frames(m, t2.cap.video().s);
        int completeFrames = lastFull * FPS; // clusters 0 .. lastFull-1 are complete for sure
        check(r2.error != null && String.valueOf(r2.error.getMessage()).contains("No valid varint length mask found") && r2.cap.video().s.isEmpty(),
            "MKV.partial-raw-fails", "MatroskaExtractor alone on the same partial file: " + msg(r2.error) + " (the error in your screenshot), 0 frames");
        check(t2.error != null && MkvTolerant.notDownloadedText(t2.error) != null && !t2.ended && t2x.fallbacks == 1
            && t2.cap.seekMap instanceof MkvTolerant.EstimatedSeekMap && t2.cap.seekMap.getDurationUs() == SECONDS * 1_000_000L
            && allOriginal(m, t2.cap.video().s) && contiguous(f2, 0, 0, completeFrames) && t2.cap.endTracks == 1,
            "MKV.partial-plays", "same file through MkvTolerant: index skipped (1 fallback), " + t2.cap.video().s.size() + " frames played in order (all "
            + completeFrames + " of the complete clusters, exact bytes), seekable (estimated), then \"" + MkvTolerant.notDownloadedText(t2.error)
            + "\" instead of end of file");

        // 3) seeking in that file (estimated map + cluster search with the clusters' real times), incl. the 3x-bitrate stretch
        for (long target : new long[] {30_000_000L, 50_000_000L, 70_000_000L, 5_000_000L}) {
            MkvTolerant tx = tolerant();
            Run ts = run(tx, part, 50, target);
            List<Sample> v = ts.cap.video().s;
            int k0 = firstKey(v, ts.videoBeforeSeek);
            Sample first = k0 >= 0 ? v.get(k0) : null;
            int[] fs = frames(m, v);
            int fi = first == null ? -1 : fs[k0];
            boolean ok = first != null && fi >= 0 && m.key[fi] && first.t >= target - 3_040_000 && first.t <= target + 1_000_000 + GOP * FRAME_US
                && tx.lastSeekSteps <= 12 && allOriginal(m, v) && contiguous(fs, k0, fi, Math.min(fi + 100, completeFrames));
            check(ok, "MKV.partial-seek-" + target / 1_000_000 + "s", "seek to " + target / 1_000_000 + " s: playback starts at keyframe " + (first == null ? "none" : String.format("%.2f s", first.t / 1e6)) + " after " + tx.lastSeekSteps
                + " search steps (" + ts.seeks + " repositionings), then frames in order with exact bytes");
        }

        // 4) seeking into the part that is not downloaded yet: plays the last part that is there (with a notice), never "end of file"
        long availUs = (long) completeFrames * FRAME_US;
        for (long target : new long[] {100_000_000L, availUs + 3_000_000L}) {
            notices.clear();
            MkvTolerant tx = tolerant();
            Run ts = run(tx, part, 50, target);
            List<Sample> v = ts.cap.video().s;
            int k0 = firstKey(v, ts.videoBeforeSeek);
            Sample first = k0 >= 0 ? v.get(k0) : null;
            boolean ok = !ts.ended && ts.error != null && MkvTolerant.notDownloadedText(ts.error) != null && allOriginal(m, v) && first != null
                && first.t < target && first.t >= availUs - 12_000_000L && notices.size() == 1 && notices.get(0).startsWith("That part is not downloaded yet");
            check(ok, "MKV.seek-not-downloaded-" + target / 1_000_000 + "s", "seek to " + MkvTolerant.fmt(target) + " (downloaded up to about "
                + MkvTolerant.fmt(availUs) + "): plays from " + (first == null ? "-" : MkvTolerant.fmt(first.t)) + " with the notice \""
                + (notices.isEmpty() ? "none" : notices.get(0)) + "\", then \"" + MkvTolerant.notDownloadedText(ts.error) + "\" (video not treated as finished)");
        }

        // 5) a big hole of zeros in the middle (download in pieces), index intact at the end: "not downloaded yet" there
        {
            int h0 = clusterArea + (int) ((clusterEnd - clusterArea) * 0.40), h1 = clusterArea + (int) ((clusterEnd - clusterArea) * 0.55);
            byte[] holed = m.data.clone();
            java.util.Arrays.fill(holed, h0, h1, (byte) 0);
            notices.clear();
            MkvTolerant tx = tolerant();
            Run th = run(tx, holed, -1, 0);
            int[] fh = frames(m, th.cap.video().s);
            int before = (firstClusterAt(m, h0) - 1) * FPS;
            check(!th.ended && MkvTolerant.notDownloadedText(th.error) != null && tx.fallbacks == 0 && allOriginal(m, th.cap.video().s)
                && contiguous(fh, 0, 0, before) && fh.length <= before + FPS,
                "MKV.big-hole", (h1 - h0) / 1024 + " KB of zeros in the middle (a piece not downloaded yet): plays " + fh.length + " frames in order up to it, then \""
                + MkvTolerant.notDownloadedText(th.error) + "\" (does not jump over it; tap play later)");
            // seeking past the hole into the downloaded part after it works
            MkvTolerant ty = tolerant();
            Run ts = run(ty, holed, 30, 90_000_000L);
            List<Sample> v = ts.cap.video().s;
            int k0 = firstKey(v, ts.videoBeforeSeek);
            check(ts.ended && ts.error == null && k0 >= 0 && v.get(k0).t >= 87_000_000L && v.get(k0).t <= 91_000_000L + GOP * FRAME_US && allOriginal(m, v),
                "MKV.big-hole-seek-after", "same file, seek to 1:30 (after the hole): plays from " + (k0 < 0 ? "-" : MkvTolerant.fmt(v.get(k0).t)) + " to the end");
        }

        // 5b) a smaller hole (zeros, < 1 MB) in the middle: skipped
        {
            int h0 = clusterArea + (int) ((clusterEnd - clusterArea) * 0.40), h1 = h0 + 600 * 1024;
            byte[] holed = m.data.clone();
            java.util.Arrays.fill(holed, h0, h1, (byte) 0);
            Run rr = run(raw(false), holed, -1, 0);
            notices.clear();
            MkvTolerant tx = tolerant();
            Run th = run(tx, holed, -1, 0);
            List<Sample> v = th.cap.video().s;
            int[] fh = frames(m, v);
            int before = (firstClusterAt(m, h0) - 1) * FPS, afterCluster = firstClusterAt(m, h1);
            int gapAt = -1;
            for (int i = 1; i < fh.length; i++) if (fh[i] != fh[i - 1] + 1) { gapAt = i; break; }
            boolean ok = th.error == null && th.ended && tx.fallbacks == 0 && tx.damageResyncs >= 1 && allOriginal(m, v) && contiguous(fh, 0, 0, before)
                && gapAt > 0 && m.key[fh[gapAt]] && fh[gapAt] <= afterCluster * FPS + GOP && fh[fh.length - 1] == FRAMES - 1
                && contiguous(fh, gapAt, fh[gapAt], FRAMES) && notices.size() == 1 && notices.get(0).startsWith("Skipped unreadable");
            check(rr.error != null, "MKV.small-hole-raw-fails", "MatroskaExtractor alone stops at the hole: " + msg(rr.error));
            check(ok, "MKV.small-hole-skipped", "hole of " + (h1 - h0) / 1024 + " KB in the middle: frames 0-" + (gapAt > 0 ? fh[gapAt - 1] : -1) + " in order, then continues at keyframe "
                + (gapAt > 0 ? fh[gapAt] : -1) + " (" + (gapAt > 0 ? String.format("%.2f s", v.get(gapAt).t / 1e6) : "-") + ") to the last frame; notice: \""
                + (notices.isEmpty() ? "none" : notices.get(0)) + "\"");
        }

        // 6) damaged stretch (random bytes) in the middle
        {
            int d0 = clusterArea + (int) ((clusterEnd - clusterArea) * 0.45) + 1234;
            byte[] dam = m.data.clone();
            byte[] junk = new byte[64 * 1024];
            new Random(7).nextBytes(junk);
            System.arraycopy(junk, 0, dam, d0, junk.length);
            notices.clear();
            MkvTolerant tx = tolerant();
            Run td = run(tx, dam, -1, 0);
            List<Sample> v = td.cap.video().s;
            int[] fd = frames(m, v);
            int bad = 0;
            for (int x : fd) if (x < 0) bad++;
            boolean keyAfterGap = true;
            for (int i = 1; i < fd.length; i++) if (fd[i] >= 0 && fd[i - 1] >= 0 && fd[i] != fd[i - 1] + 1 && !m.key[fd[i]]) keyAfterGap = false;
            check(td.error == null && td.ended && bad == 0 && keyAfterGap && fd.length > 0 && fd[fd.length - 1] == FRAMES - 1 && fd.length > FRAMES - 3 * FPS && notices.size() >= 1,
                "MKV.damage-skipped", "64 KB of random bytes in the middle: " + fd.length + " of " + FRAMES + " frames, no broken frame passed on, "
                + "restart at a keyframe, plays to the end; notice: \"" + (notices.isEmpty() ? "none" : notices.get(0)) + "\"");
        }

        // 7) growing file (no space reserved: the file is simply shorter, index not there yet)
        {
            int cut = clusterArea + (int) ((clusterEnd - clusterArea) * 0.60);
            byte[] grow = java.util.Arrays.copyOf(m.data, cut);
            Run rg = run(raw(false), grow, -1, 0);
            MkvTolerant tx = tolerant();
            Run tg = run(tx, grow, -1, 0);
            int[] fg = frames(m, tg.cap.video().s);
            int full = (firstClusterAt(m, cut) - 1) * FPS;
            check(!tg.ended && tg.error != null && MkvTolerant.notDownloadedText(tg.error) != null && tx.fallbacks == 1 && allOriginal(m, tg.cap.video().s)
                && contiguous(fg, 0, 0, full), "MKV.growing", "file still growing (cut at 60 %, index not written yet; MatroskaExtractor alone: "
                + (rg.error != null ? msg(rg.error) : rg.ended ? "ends with " + rg.cap.video().s.size() + " frames, no seek map" : "?") + "): " + fg.length
                + " frames in order, then \"not downloaded yet\" instead of end of file");
        }

        // 8) complete file without any index: seekable now, plays to the end
        {
            Run rn = run(raw(false), nc.data, -1, 0);
            MkvTolerant tx = tolerant();
            Run tn = run(tx, nc.data, -1, 0);
            check(rn.cap.seekMap != null && !rn.cap.seekMap.isSeekable() && tn.error == null && tn.ended && tn.cap.seekMap instanceof MkvTolerant.EstimatedSeekMap
                && tx.fallbacks == 0 && sameSamples(rn.cap.video().s, tn.cap.video().s),
                "MKV.no-index", "file without index: MatroskaExtractor alone says not seekable; through MkvTolerant seekable (estimated), same " + tn.cap.video().s.size() + " frames");
            for (long target : new long[] {60_000_000L, 119_500_000L, 45_000_000L}) {
                MkvTolerant ty = tolerant();
                Run ts = run(ty, nc.data, 30, target);
                List<Sample> v = ts.cap.video().s;
                int k0 = firstKey(v, ts.videoBeforeSeek);
                Sample first = k0 >= 0 ? v.get(k0) : null;
                int[] fs = frames(nc, v);
                int fi = first == null ? -1 : fs[k0];
                boolean ok = ts.error == null && ts.ended && first != null && fi >= 0 && nc.key[fi] && first.t >= target - 3_040_000
                    && first.t <= Math.min(target + 1_000_000 + GOP * FRAME_US, (FRAMES - 1) * 40_000L) && fs[fs.length - 1] == FRAMES - 1 && allOriginal(nc, v);
                check(ok, "MKV.no-index-seek-" + target / 100_000 / 10.0 + "s", "seek to " + target / 1e6 + " s: starts at keyframe "
                    + (first == null ? "none" : String.format("%.2f s", first.t / 1e6)) + " (" + ty.lastSeekSteps + " search steps), plays to the end, no error");
            }
        }

        // 9) cluster search: no false matches in 16 MB of random bytes; finds every real cluster and nothing else
        {
            byte[] rnd = new byte[16 << 20];
            new Random(9).nextBytes(rnd);
            int falseHits = 0;
            for (int off = 0; off + 4096 < rnd.length; ) {
                byte[] chunk = java.util.Arrays.copyOfRange(rnd, off, Math.min(rnd.length, off + (256 << 10)));
                long[] h = findCluster(chunk, chunk.length, false);
                if (h != null) { falseHits++; off += (int) h[0] + 1; } else off += chunk.length - 64;
            }
            int hits = 0, wrong = 0;
            for (int off = 0; off < m.data.length; ) {
                int end = Math.min(m.data.length, off + (256 << 10));
                byte[] chunk = java.util.Arrays.copyOfRange(m.data, off, end);
                long[] h = findCluster(chunk, chunk.length, end == m.data.length);
                if (h == null) { if (end == m.data.length) break; off += chunk.length - 64; continue; }
                int at = off + (int) h[0];
                int c = m.clusterPos.indexOf(at);
                if (c < 0 || h[1] != m.clusterMs.get(c)) wrong++; else hits++;
                off = at + 1;
            }
            check(falseHits == 0 && hits == SECONDS && wrong == 0, "MKV.cluster-search", "16 MB random bytes: " + falseHits
                + " false matches; test file: " + hits + "/" + SECONDS + " clusters found with the right times, " + wrong + " wrong");
        }

        // 10) messages
        check(MkvTolerant.notDownloadedText(new RuntimeException("other")) == null
            && "This part of the file is not downloaded yet (from 5:45).".equals(MkvTolerant.notDownloadedText(new RuntimeException("x",
                androidx.media3.common.ParserException.createForMalformedContainer(MkvTolerant.NOT_DOWNLOADED + " (from 5:45)", null)))),
            "MKV.message", "\"" + MkvTolerant.notDownloadedText(androidx.media3.common.ParserException.createForMalformedContainer(MkvTolerant.NOT_DOWNLOADED + " (from 5:45)", null))
            + "\" (Media3's ParserException suffix removed); other errors unchanged");

        // 11) wiring: every MKV goes through MkvTolerant (inside VideoProbe), Media3's own MatroskaExtractor settings kept
        {
            Extractor[] ex = new RsExtractorsFactory().createExtractors();
            int tol = 0;
            for (Extractor x : ex) {
                Extractor d = x instanceof VideoProbe.Wrapped ? ((VideoProbe.Wrapped) x).delegate() : x;
                if (d instanceof MkvTolerant && x.getUnderlyingImplementation() instanceof MatroskaExtractor) tol++;
                if (d instanceof MatroskaExtractor) tol = -100;
            }
            check(tol == 1, "MKV.wiring", "RsExtractorsFactory: the MKV extractor is MkvTolerant around MatroskaExtractor (" + tol + "), inside VideoProbe");
        }

        frameSkip(root);

        System.out.println("V45Tests: " + pass + " PASS, " + fail + " FAIL");
    }

    static long[] findCluster(byte[] b, int n, boolean eof) {
        try {
            java.lang.reflect.Method mm = MkvTolerant.class.getDeclaredMethod("findCluster", byte[].class, int.class, boolean.class);
            mm.setAccessible(true);
            return (long[]) mm.invoke(null, b, n, eof);
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    // ------------------------------------------------------------------ FrameSkip
    static byte[] hevcNal(int type, int tid, int payloadLen) {
        byte[] b = new byte[4 + 2 + payloadLen];
        b[3] = 1;
        b[4] = (byte) (type << 1);
        b[5] = (byte) (tid + 1);
        for (int i = 6; i < b.length; i++) b[i] = (byte) (0x40 + i % 50);
        return b;
    }
    static byte[] avcNal(int refIdc, int type, int payloadLen) {
        byte[] b = new byte[3 + 1 + payloadLen];
        b[2] = 1;
        b[3] = (byte) (refIdc << 5 | type);
        for (int i = 4; i < b.length; i++) b[i] = (byte) (0x40 + i % 50);
        return b;
    }
    static ByteBuffer unflipped(byte[] b) { ByteBuffer d = ByteBuffer.allocate(b.length + 100); d.put(b); return d; } // as Media3 has it there

    static boolean nr(int codec, byte[] au, int maxTid) { ByteBuffer d = unflipped(au); return FrameSkip.nonReference(codec, d, 0, d.position(), maxTid); }

    static void frameSkip(File root) throws Exception {
        int H = FrameSkip.HEVC, A = FrameSkip.AVC;
        boolean hevc = nr(H, hevcNal(0, 0, 500), 0) && !nr(H, hevcNal(1, 0, 500), 0) && !nr(H, hevcNal(19, 0, 500), 0) && !nr(H, hevcNal(21, 0, 500), 0)
            && nr(H, hevcNal(2, 2, 300), 2) && !nr(H, hevcNal(0, 1, 300), 2) && !nr(H, hevcNal(0, 0, 300), -1)
            && nr(H, cat(hevcNal(35, 0, 1), hevcNal(39, 0, 40), hevcNal(0, 0, 500), hevcNal(62, 0, 80)), 0)
            && !nr(H, cat(hevcNal(35, 0, 1), hevcNal(39, 0, 40), hevcNal(1, 0, 500), hevcNal(0, 0, 500)), 0)
            && !nr(H, cat(hevcNal(32, 0, 10), hevcNal(33, 0, 10), hevcNal(34, 0, 5), hevcNal(0, 0, 500)), 0);
        check(hevc, "SKIP.hevc", "HEVC: TRAIL_N / TSA_N in the top temporal layer = not used by others; TRAIL_R, IDR, CRA, lower-layer _N, unknown SPS = kept; "
            + "AUD/SEI before the slice and a Dolby Vision RPU after it are passed over; the first slice decides; with VPS/SPS/PPS: kept");
        byte[] sps = hevcNal(33, 0, 20);
        sps[6] = (byte) (0 << 4 | 2 << 1 | 1); // vps id 0, max_sub_layers_minus1 2, temporal_id_nesting 1
        int t1 = FrameSkip.hevcSpsMaxTid(java.util.Collections.singletonList(cat(hevcNal(32, 0, 20), sps, hevcNal(34, 0, 5))));
        check(t1 == 2 && FrameSkip.hevcSpsMaxTid(java.util.Collections.singletonList(hevcNal(32, 0, 20))) == -1, "SKIP.hevc-sps",
            "sps_max_sub_layers_minus1 from the codec initialization data (VPS/SPS/PPS): " + t1 + "; no SPS: unknown");
        boolean avc = nr(A, avcNal(0, 1, 400), -1) && !nr(A, avcNal(2, 1, 400), -1) && !nr(A, avcNal(3, 5, 400), -1)
            && nr(A, cat(avcNal(0, 9, 1), avcNal(0, 6, 20), avcNal(0, 1, 400)), -1) && !nr(A, cat(avcNal(0, 9, 1), avcNal(1, 1, 400)), -1)
            && !nr(A, cat(avcNal(3, 7, 10), avcNal(3, 8, 4), avcNal(0, 1, 400)), -1);
        check(avc, "SKIP.avc", "H.264: non-IDR slice with nal_ref_idc 0 = not used by others; referenced slices and IDR kept; AUD/SEI passed over; with SPS/PPS: kept");

        FrameSkip s = new FrameSkip();
        s.configure(H, 3840, 2160, 120f, 0);
        s.decoderCapability(false);
        boolean pre = s.active() && FrameSkip.status.contains("3840\u00d72160 at 120 fps");
        FrameSkip s2 = new FrameSkip();
        s2.configure(H, 3840, 2160, 60f, 0);
        s2.decoderCapability(true);
        boolean ok60 = !s2.active();
        s2.onCounters(0, 0, 0); s2.onCounters(500, 25, 10); boolean shortWin = !s2.active();
        s2.onCounters(1000, 45, 5); boolean low = !s2.active();      // 5 of 50 dropped = 10 %
        s2.onCounters(2000, 85, 20); boolean high = s2.active();     // 15 of 55 dropped = 27 %
        FrameSkip s3 = new FrameSkip();
        s3.configure(H, 1920, 1080, 23.976f, 0);
        s3.decoderCapability(false);
        s3.onCounters(0, 0, 0); s3.onCounters(1000, 12, 12);
        boolean film = !s3.active();
        check(pre && ok60 && shortWin && low && high && film, "SKIP.when", "4K120 the decoder is not rated for: on from the start; 4K60 it can do: off, "
            + "10 % dropped: off, 27 % dropped in a second: on; 24 fps film: never (would show); status \"" + FrameSkip.status + "\"");

        // counting + keyframes never left out + in-band SPS when the initialization data had none
        FrameSkip s4 = new FrameSkip();
        s4.configure(H, 3840, 2160, 120f, -1);
        s4.decoderCapability(false);
        sps[6] = (byte) (0 << 4 | 0 << 1 | 1);
        byte[] key0 = cat(hevcNal(32, 0, 10), sps, hevcNal(34, 0, 5), hevcNal(19, 0, 600));
        ByteBuffer kb = unflipped(key0);
        boolean k1 = !s4.shouldSkip(kb, 0, kb.position(), true);
        int left = 0;
        for (int i = 0; i < 100; i++) {
            byte[] au = (i % 2 == 0) ? hevcNal(1, 0, 300) : hevcNal(0, 0, 300); // P (referenced) / B (not referenced)
            ByteBuffer d = unflipped(au);
            if (s4.shouldSkip(d, 0, d.position(), false)) left++;
        }
        check(k1 && left == 50 && s4.skipped() == 50 && FrameSkip.status.contains(" left out"), "SKIP.count", "keyframe kept (its SPS gives the "
            + "temporal layers), 50 of 100 pictures left out (the unreferenced half: 120 -> 60 fps), counted in the info line");

        String prf = new String(Files.readAllBytes(new File(root, "app/src/main/java/in/roomstage/player/audio/PlayerRenderersFactory.java").toPath()), StandardCharsets.UTF_8);
        String pa = new String(Files.readAllBytes(new File(root, "app/src/main/java/in/roomstage/player/PlayerActivity.java").toPath()), StandardCharsets.UTF_8);
        check(prf.contains("protected boolean shouldDiscardDecoderInputBuffer(androidx.media3.decoder.DecoderInputBuffer b)")
            && prf.contains("if (super.shouldDiscardDecoderInputBuffer(b)) return true;")
            && prf.contains("skip.shouldSkip(b.data, 0, b.data.position(), b.isKeyFrame())") && prf.contains("decoderCounters.skippedInputBufferCount++")
            && prf.contains("ci.isVideoSizeAndRateSupportedV21(f.width, f.height, f.frameRate)")
            && pa.contains("String nd = MkvTolerant.notDownloadedText(e);") && pa.contains("MkvTolerant.noticeListener = msg ->")
            && pa.contains("\"  Frame skip: \"") && pa.contains("\"File: \""),
            "SKIP.wiring", "video renderer leaves pictures out before the decoder (Media3's own discard first, keyframes / encrypted / HDR10+ "
            + "side data never), asks the decoder about size and rate; player: \"not downloaded yet\" message, notices, info lines");
    }
}
