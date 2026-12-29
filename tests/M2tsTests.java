// SPDX-License-Identifier: Apache-2.0
import androidx.media3.common.C;
import androidx.media3.common.DataReader;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.common.util.TimestampAdjuster;
import androidx.media3.extractor.*;
import androidx.media3.extractor.text.DefaultSubtitleParserFactory;
import androidx.media3.extractor.text.SubtitleParser;
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory;
import androidx.media3.extractor.ts.PesReader;
import androidx.media3.extractor.ts.TsExtractor;
import androidx.media3.extractor.ts.TsPayloadReader;
import in.roomstage.player.BdTs;
import in.roomstage.player.M2tsStrip;
import in.roomstage.player.RsExtractorsFactory;
import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

/**
 * 0.2.3 host checks: Blu-ray/AVCHD .m2ts support. Runs Media3 1.9.0's REAL TsExtractor (stock and with the BD payload
 * readers) on a 0.7 s audio-only excerpt of a real Blu-ray clip (TrueHD+Atmos 7.1 with AC-3 core, E-AC-3+Atmos 7.1).
 * Expected results are computed independently from the raw transport stream in this file (own PES parser).
 * Host JVM only — not a device result. android.util.Sparse* are small host stand-ins (tests/stubs).
 *
 * Usage: M2tsTests FIXTURE.m2ts            run the checks
 *        M2tsTests --dump FILE.m2ts OUTDIR  extract TrueHD / E-AC-3 elementary streams with the BD readers (for ffmpeg decode comparison)
 */
public class M2tsTests {
    static int pass, fail;
    static void check(boolean ok, String name, String detail) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + name + ": " + detail);
    }

    // ------------------------------------------------------------------ capture
    static class Track implements TrackOutput {
        final int id; int formats; Format last; final ByteArrayOutputStream data = new ByteArrayOutputStream();
        final List<Long> times = new ArrayList<>(); final List<Integer> sizes = new ArrayList<>(); final List<Integer> offsets = new ArrayList<>();
        final Set<String> formatKinds = new LinkedHashSet<>(); OutputStream sink;
        Track(int id) { this.id = id; }
        public void format(Format f) { formats++; last = f; formatKinds.add(f.sampleMimeType + "/" + f.channelCount + "ch/" + f.sampleRate); }
        public int sampleData(DataReader in, int len, boolean all, int part) throws IOException {
            byte[] b = new byte[len]; int r = in.read(b, 0, len); if (r > 0) write(b, 0, r); return r; }
        public void sampleData(ParsableByteArray d, int len, int part) { byte[] b = new byte[len]; d.readBytes(b, 0, len); write(b, 0, len); }
        void write(byte[] b, int o, int n) { if (sink != null) { try { sink.write(b, o, n); } catch (IOException e) { throw new UncheckedIOException(e); } } else data.write(b, o, n); }
        long total; 
        public void sampleMetadata(long t, int flags, int size, int off, CryptoData c) { times.add(t); sizes.add(size); total += size; }
        boolean isAudio() { return last != null && MimeTypes.isAudio(last.sampleMimeType); }
    }
    static class Out implements ExtractorOutput {
        final LinkedHashMap<Integer, Track> tracks = new LinkedHashMap<>(); SeekMap seekMap;
        public TrackOutput track(int id, int type) { return tracks.computeIfAbsent(id, Track::new); }
        public void endTracks() {} public void seekMap(SeekMap s) { seekMap = s; }
        Track byMime(String m) { for (Track t : tracks.values()) if (t.last != null && m.equals(t.last.sampleMimeType)) return t; return null; }
    }
    static class BytesReader implements DataReader {
        final byte[] b; int pos; BytesReader(byte[] b, int pos) { this.b = b; this.pos = pos; }
        public int read(byte[] dst, int o, int n) { if (pos >= b.length) return C.RESULT_END_OF_INPUT; int k = Math.min(n, b.length - pos); System.arraycopy(b, pos, dst, o, k); pos += k; return k; }
    }
    /** Streams a physical .m2ts file as the 188-byte stream (same mapping as AppDataSource). */
    static class StrippedFile implements DataReader {
        final RandomAccessFile f; final M2tsStrip.Stripper s = new M2tsStrip.Stripper(); final byte[] raw = new byte[65536];
        StrippedFile(RandomAccessFile f, long logical) throws IOException { long p = M2tsStrip.physicalOf(logical); f.seek(p); s.reset((int) (p % 192)); this.f = f; }
        public int read(byte[] dst, int o, int n) throws IOException {
            while (true) { int r = f.read(raw, 0, Math.min(n, raw.length)); if (r < 0) return C.RESULT_END_OF_INPUT; int w = s.strip(raw, 0, r, dst, o); if (w > 0) return w; }
        }
    }

    interface Opener { DataReader open(long position) throws IOException; }

    /** Drives an extractor like ProgressiveMediaPeriod (honours RESULT_SEEK), on a worker thread so a hang inside a
     *  single read() (as stock Ac3Reader can do) is reported instead of hanging the suite. */
    static String run(Extractor ex, Opener opener, long length, Out o, long budgetMs) {
        final String[] res = {"STUCK: no return from Extractor.read() within " + budgetMs + " ms"};
        Thread th = new Thread(() -> {
            try {
                ExtractorInput in = new DefaultExtractorInput(opener.open(0), 0, length);
                ex.init(o); PositionHolder ph = new PositionHolder(); int r = 0, seeks = 0;
                while (r != Extractor.RESULT_END_OF_INPUT) {
                    r = ex.read(in, ph);
                    if (r == Extractor.RESULT_SEEK) { if (++seeks > 1000) { res[0] = "too many seeks"; return; } in = new DefaultExtractorInput(opener.open(ph.position), ph.position, length); }
                }
                res[0] = "ok";
            } catch (Throwable e) { res[0] = "EXCEPTION " + e; }
        });
        th.setDaemon(true); th.start();
        try { th.join(budgetMs); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        return res[0];
    }
    static Opener bytes(byte[] b) { return p -> new BytesReader(b, (int) p); }

    // ------------------------------------------------------------------ independent reference parser (188-byte TS)
    static Map<Integer, List<byte[]>> pesPayloads(byte[] ts, int... pids) {
        Map<Integer, ByteArrayOutputStream> cur = new HashMap<>(); Map<Integer, List<byte[]>> res = new HashMap<>();
        Set<Integer> want = new HashSet<>(); for (int p : pids) { want.add(p); res.put(p, new ArrayList<>()); }
        for (int i = 0; i + 188 <= ts.length; i += 188) {
            if (ts[i] != 0x47) throw new IllegalStateException("lost sync at " + i);
            int pid = ((ts[i + 1] & 0x1F) << 8) | (ts[i + 2] & 0xFF); if (!want.contains(pid)) continue;
            boolean pusi = (ts[i + 1] & 0x40) != 0; int af = (ts[i + 3] >> 4) & 3, j = i + 4;
            if (af == 2) continue; if (af == 3) j += 1 + (ts[i + 4] & 0xFF);
            if (pusi) { finish(cur, res, pid); cur.put(pid, new ByteArrayOutputStream()); }
            ByteArrayOutputStream b = cur.get(pid); if (b != null && j < i + 188) b.write(ts, j, i + 188 - j);
        }
        for (int p : pids) finish(cur, res, p);  // trailing PES (may be incomplete)
        return res;
    }
    static void finish(Map<Integer, ByteArrayOutputStream> cur, Map<Integer, List<byte[]>> res, int pid) {
        ByteArrayOutputStream b = cur.remove(pid); if (b == null) return; byte[] p = b.toByteArray(); if (p.length < 9) return;
        int len = ((p[4] & 0xFF) << 8) | (p[5] & 0xFF), hl = p[8] & 0xFF;
        if (len != 0 && p.length < 6 + len) return; // incomplete PES: Media3 does not deliver it either
        res.get(pid).add(Arrays.copyOfRange(p, 9 + hl, len != 0 ? 6 + len : p.length));
    }
    /** TrueHD AUs from the first major sync on (AC-3 core PES skipped). */
    static byte[] refTrueHd(List<byte[]> pes) {
        ByteArrayOutputStream o = new ByteArrayOutputStream(); boolean synced = false;
        for (byte[] p : pes) {
            if ((p[0] & 0xFF) == 0x0B && (p[1] & 0xFF) == 0x77) continue;
            for (int k = 0; k + 4 <= p.length; ) {
                int len = (((p[k] & 0x0F) << 8) | (p[k + 1] & 0xFF)) * 2;
                if (!synced && (p[k + 4] & 0xFF) == 0xF8 && (p[k + 5] & 0xFF) == 0x72 && (p[k + 6] & 0xFF) == 0x6F && (p[k + 7] & 0xFF) == 0xBA) synced = true;
                if (synced) o.write(p, k, len); k += len;
            }
        }
        return o.toByteArray();
    }
    /** AC-3 core + E-AC-3 dependent frames, concatenated (each PES = one frame on BD). */
    static byte[] refDolby(List<byte[]> pes, int[] independentCount) {
        ByteArrayOutputStream o = new ByteArrayOutputStream(); int ind = 0;
        for (byte[] p : pes) { o.write(p, 0, p.length); if (((p[5] & 0xFF) >> 3) <= 10) ind++; }
        independentCount[0] = ind; return o.toByteArray();
    }
    static boolean isPrefix(byte[] a, byte[] b) { if (a.length > b.length) return false; for (int i = 0; i < a.length; i++) if (a[i] != b[i]) return false; return true; }
    static String sha(byte[] b) throws Exception { byte[] d = MessageDigest.getInstance("SHA-256").digest(b); StringBuilder s = new StringBuilder(); for (int i = 0; i < 6; i++) s.append(String.format("%02x", d[i])); return s.toString(); }

    static byte[] readAll(androidx.media3.datasource.DataSource ds) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] b = new byte[1 + new Random().nextInt(9000)];
        while (true) { int r = ds.read(b, 0, b.length); if (r == C.RESULT_END_OF_INPUT) break; if (r == 0) throw new IOException("read returned 0"); o.write(b, 0, r); }
        return o.toByteArray();
    }
    static byte[] stripAll(byte[] m2) { byte[] o = new byte[(int) M2tsStrip.logicalOf(m2.length)]; M2tsStrip.Stripper s = new M2tsStrip.Stripper(); s.reset(0); int w = s.strip(m2, 0, m2.length, o, 0); return Arrays.copyOf(o, w); }

    public static void main(String[] a) throws Exception {
        if (a.length == 3 && a[0].equals("--dump")) { dump(a[1], a[2]); return; }
        byte[] m2 = Files.readAllBytes(Paths.get(a[0]));

        // ---- 1. detection
        byte[] ref = new byte[m2.length / 192 * 188];
        for (int k = 0; k < m2.length / 192; k++) System.arraycopy(m2, k * 192 + 4, ref, k * 188, 188); // reference strip
        Random rnd = new Random(7); byte[] noise = new byte[4096]; rnd.nextBytes(noise);
        boolean det = M2tsStrip.looksM2ts(m2, m2.length) && !M2tsStrip.looksM2ts(ref, ref.length) && !M2tsStrip.looksM2ts(noise, noise.length)
            && !M2tsStrip.looksM2ts(m2, 500);
        check(det, "M2TS.detect", "192-byte BD stream detected; plain 188 TS, noise and short input rejected");

        // ---- 2. exact position mapping and stripping (random positions / chunk sizes, as seeking would do)
        byte[] all = stripAll(m2); boolean mapOk = Arrays.equals(all, ref) && M2tsStrip.logicalOf(m2.length) == ref.length;
        int trials = 0;
        for (int t = 0; t < 400 && mapOk; t++) {
            long L = rnd.nextInt(ref.length); long P = M2tsStrip.physicalOf(L);
            mapOk &= M2tsStrip.logicalOf(P) == L && m2[(int) P] == ref[(int) L];
            long E = L + 1 + rnd.nextInt((int) Math.min(5000, ref.length - L)); long PE = M2tsStrip.physicalEnd(E);
            mapOk &= M2tsStrip.logicalOf(PE) - M2tsStrip.logicalOf(P) == E - L && PE <= m2.length;
            M2tsStrip.Stripper s = new M2tsStrip.Stripper(); s.reset((int) (P % 192));
            byte[] got = new byte[(int) (E - L)]; int w = 0; int p = (int) P;
            while (p < PE) { int n = Math.min((int) PE - p, 1 + rnd.nextInt(700)); w += s.strip(m2, p, n, got, w); p += n; }
            mapOk &= w == E - L && Arrays.equals(got, Arrays.copyOfRange(ref, (int) L, (int) E)); trials++;
        }
        check(mapOk, "M2TS.map", trials + " random seeks/chunk sizes: logical<->physical mapping and stripped bytes exact");

        // ---- 2b. the real AppDataSource (as used on the device), over an in-memory upstream
        {
            java.lang.reflect.Constructor<in.roomstage.player.AppDataSource> k =
                in.roomstage.player.AppDataSource.class.getDeclaredConstructor(androidx.media3.datasource.DataSource.class);
            k.setAccessible(true);
            android.net.Uri u = android.net.Uri.parse("content://test/bd/clip-" + System.nanoTime());
            in.roomstage.player.AppDataSource ds = k.newInstance(new androidx.media3.datasource.ByteArrayDataSource(m2));
            long len0 = ds.open(new androidx.media3.datasource.DataSpec(u));
            byte[] got0 = readAll(ds); ds.close();
            boolean ok = len0 == ref.length && Arrays.equals(got0, ref) && in.roomstage.player.AppDataSource.isM2ts(u);
            int seeks = 0;
            for (int t = 0; t < 200 && ok; t++) {
                long L = rnd.nextInt(ref.length); long n = rnd.nextBoolean() ? C.LENGTH_UNSET : 1 + rnd.nextInt((int) Math.min(20000, ref.length - L));
                ds = k.newInstance(new androidx.media3.datasource.ByteArrayDataSource(m2));
                long rl = ds.open(new androidx.media3.datasource.DataSpec.Builder().setUri(u).setPosition(L).setLength(n).build());
                byte[] g = readAll(ds); ds.close();
                long expect = n == C.LENGTH_UNSET ? ref.length - L : n;
                ok &= rl == expect && g.length == expect && Arrays.equals(g, Arrays.copyOfRange(ref, (int) L, (int) (L + expect))); seeks++;
            }
            android.net.Uri u2 = android.net.Uri.parse("content://test/plain-" + System.nanoTime());
            ds = k.newInstance(new androidx.media3.datasource.ByteArrayDataSource(ref));
            long l2 = ds.open(new androidx.media3.datasource.DataSpec(u2)); byte[] g2 = readAll(ds); ds.close();
            byte[] small = "1\n00:00:01,000 --> 00:00:02,000\nhi\n".getBytes("UTF-8");
            android.net.Uri u3 = android.net.Uri.parse("content://test/sub-" + System.nanoTime());
            ds = k.newInstance(new androidx.media3.datasource.ByteArrayDataSource(small));
            long l3 = ds.open(new androidx.media3.datasource.DataSpec(u3)); byte[] g3 = readAll(ds); ds.close();
            ok &= l2 == ref.length && Arrays.equals(g2, ref) && !in.roomstage.player.AppDataSource.isM2ts(u2) && l3 == small.length && Arrays.equals(g3, small);
            check(ok, "M2TS.datasource", "AppDataSource: BD file detected on first open and served as 188-byte TS (" + seeks + " seeks, bounded and open-ended, exact); plain TS and a small subtitle file pass through unchanged");
        }

        // ---- 3. stock Media3 cannot open the file (documents the original failure)
        TsExtractor stock = new TsExtractor(TsExtractor.MODE_SINGLE_PMT, 0, new DefaultSubtitleParserFactory(), new TimestampAdjuster(0), new DefaultTsPayloadReaderFactory(0), TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES);
        boolean sRaw = stock.sniff(new DefaultExtractorInput(new BytesReader(m2, 0), 0, m2.length));
        TsExtractor stock2 = new TsExtractor(TsExtractor.MODE_SINGLE_PMT, 0, new DefaultSubtitleParserFactory(), new TimestampAdjuster(0), new DefaultTsPayloadReaderFactory(0), TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES);
        boolean sStrip = stock2.sniff(new DefaultExtractorInput(new BytesReader(all, 0), 0, all.length));
        check(!sRaw && sStrip, "M2TS.sniff", "stock TsExtractor.sniff(raw .m2ts)=" + sRaw + " (cannot open), after stripping=" + sStrip);

        // ---- 4. stock readers on the stripped stream: BD audio stream types are ignored (no sound) ...
        Out so = new Out();
        String sr = run(new TsExtractor(TsExtractor.MODE_SINGLE_PMT, 0, new DefaultSubtitleParserFactory(), new TimestampAdjuster(0), new DefaultTsPayloadReaderFactory(0), TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES), bytes(all), all.length, so, 10000);
        int stockAudio = 0; for (Track t : so.tracks.values()) if (t.isAudio()) stockAudio++;
        check(stockAudio == 0 && sr.equals("ok"), "STOCK.no-audio", "stock readers after stripping: " + stockAudio + " audio tracks (0x83 TrueHD / 0x84 E-AC-3 ignored -> video without sound)");
        // ... and the obvious fix (route them to Media3's Ac3Reader) churns formats on the E-AC-3 PID
        DefaultTsPayloadReaderFactory dflt = new DefaultTsPayloadReaderFactory(0);
        TsPayloadReader.Factory naive = new TsPayloadReader.Factory() {
            public android.util.SparseArray<TsPayloadReader> createInitialPayloadReaders() { return dflt.createInitialPayloadReaders(); }
            public TsPayloadReader createPayloadReader(int st, TsPayloadReader.EsInfo es) { return dflt.createPayloadReader(st == 0x83 || st == 0x84 ? TsExtractor.TS_STREAM_TYPE_AC3 : st, es); }
        };
        Out no = new Out();
        String nr = run(new TsExtractor(TsExtractor.MODE_SINGLE_PMT, 0, new DefaultSubtitleParserFactory(), new TimestampAdjuster(0), naive, TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES), bytes(all), all.length, no, 10000);
        int maxChurn = 0; String kinds = ""; for (Track t : no.tracks.values()) if (t.isAudio() && t.formats > maxChurn) { maxChurn = t.formats; kinds = t.formatKinds.toString(); }
        check(maxChurn > 10, "STOCK.ac3reader", "routing them to Media3's Ac3Reader instead: " + maxChurn + " format changes in 0.7 s on one track " + kinds + " (run: " + nr + ")");

        // ---- 5. BD readers: clean extraction
        Map<Integer, List<byte[]>> pes = pesPayloads(all, 0x1100, 0x1101);
        byte[] refThd = refTrueHd(pes.get(0x1100)); int[] ind = new int[1]; byte[] refDd = refDolby(pes.get(0x1101), ind);
        BdTs.Guarded.failures = 0;
        Out bo = new Out();
        String br = run(RsExtractorsFactory.createBdTsExtractor(new DefaultSubtitleParserFactory(), true), bytes(all), all.length, bo, 10000);
        Track thd = bo.byMime(MimeTypes.AUDIO_TRUEHD), dd = bo.byMime(MimeTypes.AUDIO_E_AC3);
        check(br.equals("ok") && BdTs.Guarded.failures == 0, "BD.extract", "BD readers: run " + br + ", guarded failures " + BdTs.Guarded.failures + ", tracks " + bo.tracks.size());
        check(thd != null && thd.formats == 1 && thd.last.channelCount == 8 && thd.last.sampleRate == 48000,
            "BD.truehd-format", thd == null ? "no TrueHD track" : "one format for the whole run: " + thd.formatKinds + " (changes " + thd.formats + ")");
        check(dd != null && dd.formats == 1 && dd.last.channelCount == 8 && dd.last.sampleRate == 48000,
            "BD.eac3-format", dd == null ? "no E-AC-3 track" : "one format for the whole run: " + dd.formatKinds + " (Ac3Reader: " + maxChurn + " changes)");
        if (thd != null) {
            byte[] got = thd.data.toByteArray();
            boolean ok = isPrefix(got, refThd) && got.length >= refThd.length - 16 * 1700; // last partial chunk only flushed at end of input
            boolean chunks = true; for (int i = 0; i + 1 < thd.sizes.size(); i++) chunks &= thd.times.get(i + 1) - thd.times.get(i) == 13333 || thd.times.get(i + 1) - thd.times.get(i) == 13334;
            check(ok, "BD.truehd-bytes", "TrueHD bytes identical to the access units in the stream from the first major sync (" + got.length + " of " + refThd.length + " B, sha " + sha(got) + "); AC-3 core ignored");
            check(chunks && thd.sizes.size() > 10 && (got[4] & 0xFF) == 0xF8, "BD.truehd-chunks", thd.sizes.size() + " samples of 16 access units, spacing 13.333 ms, first starts at a major sync");
        }
        if (dd != null) {
            byte[] got = dd.data.toByteArray();
            boolean ok = isPrefix(got, refDd) && dd.sizes.size() >= ind[0] - 1;
            boolean ts = true; for (int i = 0; i + 1 < dd.times.size(); i++) ts &= dd.times.get(i + 1) - dd.times.get(i) == 32000;
            boolean merged = true; for (int s : dd.sizes) merged &= s == 5120;
            check(ok && merged, "BD.eac3-merge", dd.sizes.size() + " access units (of " + ind[0] + " core frames), each = AC-3 core + E-AC-3 dependent (5120 B), bytes identical to the stream");
            check(ts, "BD.eac3-time", "access units exactly 32 ms apart, monotonic");
        }

        // ---- 6. seek: after a seek the TrueHD track restarts at a major sync, E-AC-3 at a core frame
        {
            TsExtractor ex = RsExtractorsFactory.createBdTsExtractor(new DefaultSubtitleParserFactory(), true);
            Out o = new Out(); ex.init(o); PositionHolder ph = new PositionHolder();
            ExtractorInput in = new DefaultExtractorInput(new BytesReader(all, 0), 0, all.length);
            for (int i = 0; i < 200; i++) { if (ex.read(in, ph) == Extractor.RESULT_SEEK) in = new DefaultExtractorInput(new BytesReader(all, (int) ph.position), ph.position, all.length); }
            long pos = (all.length / 2) / 188 * 188; ex.seek(pos, 0);
            for (Track t : o.tracks.values()) { t.data.reset(); t.sizes.clear(); t.times.clear(); }
            in = new DefaultExtractorInput(new BytesReader(all, (int) pos), pos, all.length);
            String why = "ok"; try { int r = 0; int guard = 0; while (r != Extractor.RESULT_END_OF_INPUT && guard++ < 1000000) { r = ex.read(in, ph); if (r == Extractor.RESULT_SEEK) in = new DefaultExtractorInput(new BytesReader(all, (int) ph.position), ph.position, all.length); } } catch (Throwable e) { why = e.toString(); }
            Track t1 = o.byMime(MimeTypes.AUDIO_TRUEHD), t2 = o.byMime(MimeTypes.AUDIO_E_AC3);
            byte[] g1 = t1 == null ? new byte[0] : t1.data.toByteArray(), g2 = t2 == null ? new byte[0] : t2.data.toByteArray();
            boolean ok = why.equals("ok") && g1.length > 8 && (g1[4] & 0xFF) == 0xF8 && (g1[7] & 0xFF) == 0xBA && g2.length > 6 && ((g2[5] & 0xFF) >> 3) <= 10;
            check(ok, "BD.seek", "after seek to the middle: TrueHD resumes at a major sync, E-AC-3 at an AC-3 core frame (" + why + ")");
        }

        // ---- 7. robustness: garbage never throws or hangs; formats stay sane
        {
            long t0 = System.currentTimeMillis(); int samples = 0; boolean ok = true; String bad = "";
            for (int it = 0; it < 3000 && ok; it++) {
                BdTs.DolbyReader r = new BdTs.DolbyReader("und", 0);
                Out o = new Out(); r.createTracks(o, new TsPayloadReader.TrackIdGenerator(0, 1)); r.seek();
                for (int k = 0; k < 40; k++) {
                    byte[] b = new byte[1 + rnd.nextInt(3000)]; rnd.nextBytes(b);
                    int mode = rnd.nextInt(4);
                    if (mode == 0) { b[0] = 0x0B; if (b.length > 1) b[1] = 0x77; }
                    else if (mode == 1 && b.length > 8) { int len = Math.min(b.length, 4 + 2 * rnd.nextInt(800)) & ~1; b[0] = (byte) ((len / 2) >> 8 & 0x0F); b[1] = (byte) (len / 2); b[4] = (byte) 0xF8; b[5] = 0x72; b[6] = 0x6F; b[7] = (byte) 0xBA; }
                    else if (mode == 2) { int f = rnd.nextInt(Math.max(1, pes.get(0x1101).size())); byte[] real = pes.get(0x1101).get(f); b = Arrays.copyOf(real, real.length); for (int c = 0; c < 6; c++) b[rnd.nextInt(b.length)] ^= (byte) (1 << rnd.nextInt(8)); }
                    try {
                        r.packetStarted(rnd.nextBoolean() ? k * 32000L : C.TIME_UNSET, 0);
                        ParsableByteArray pb = new ParsableByteArray(b); while (pb.bytesLeft() > 0) { ParsableByteArray part = new ParsableByteArray(Arrays.copyOfRange(b, pb.getPosition(), Math.min(b.length, pb.getPosition() + 184))); pb.skipBytes(part.limit()); r.consume(part); }
                        r.packetFinished(k == 39);
                    } catch (Throwable e) { ok = false; bad = e.toString(); break; }
                }
                for (Track t : o.tracks.values()) { samples += t.sizes.size(); if (t.last != null && (t.last.channelCount < 1 || t.last.channelCount > 8 || t.last.sampleRate < 8000)) { ok = false; bad = "format " + t.formatKinds; } }
            }
            long ms = System.currentTimeMillis() - t0;
            check(ok && ms < 60000, "BD.fuzz", "3000 x 40 random / corrupted PES (sync words, fake TrueHD headers, bit-flipped real frames): no exception, no hang (" + ms + " ms), formats sane, " + samples + " samples accepted" + (bad.isEmpty() ? "" : " — " + bad));
        }
        {
            TsPayloadReader thrower = new TsPayloadReader() {
                public void init(TimestampAdjuster t, ExtractorOutput o, TrackIdGenerator g) {}
                public void seek() {}
                public void consume(ParsableByteArray d, int f) { throw new ArrayIndexOutOfBoundsException(26); }
            };
            BdTs.Guarded g = new BdTs.Guarded(thrower); int before = BdTs.Guarded.failures; boolean ok = true;
            try { ParsableByteArray d = new ParsableByteArray(new byte[184]); g.consume(d, 0); ok = d.bytesLeft() == 0; g.consume(new ParsableByteArray(new byte[184]), 0); } catch (Throwable e) { ok = false; }
            check(ok && g.failed() && BdTs.Guarded.failures == before + 1, "BD.guard", "a reader that throws (like stock Ac3Reader at 3.25 s) only drops its own stream");
        }
        // ---- 8. BD stream types that Media3 mis-handles
        {
            BdTs.PayloadReaderFactory f = new BdTs.PayloadReaderFactory();
            TsPayloadReader.EsInfo es = new TsPayloadReader.EsInfo(0, "und", 0, null, new byte[0]);
            boolean ok = f.createPayloadReader(BdTs.ST_BD_LPCM, es) == null
                && f.createPayloadReader(BdTs.ST_BD_TRUEHD, es) instanceof BdTs.Guarded
                && f.createPayloadReader(BdTs.ST_BD_EAC3, es) instanceof BdTs.Guarded
                && f.createPayloadReader(BdTs.ST_BD_DTSHD_MA, es) instanceof BdTs.Guarded
                && f.createPayloadReader(TsExtractor.TS_STREAM_TYPE_HDMV_DTS, es) instanceof BdTs.Guarded
                && f.createPayloadReader(TsExtractor.TS_STREAM_TYPE_H264, es) instanceof PesReader;
            check(ok, "BD.streamtypes", "0x80 LPCM ignored (not parsed as MPEG-2 video); TrueHD/E-AC-3/DTS-HD/HDMV-DTS guarded; video unchanged");
        }
        System.out.println("M2tsTests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }

    /** Full-file extraction with the BD readers, writing elementary streams for an external decoder comparison. */
    static void dump(String file, String dir) throws Exception {
        RandomAccessFile f = new RandomAccessFile(file, "r"); long logical = M2tsStrip.logicalOf(f.length());
        TsExtractor ex = RsExtractorsFactory.createBdTsExtractor(new DefaultSubtitleParserFactory(), true);
        Out o = new Out() {
            @Override public TrackOutput track(int id, int type) { return tracks.computeIfAbsent(id, k -> { Track t = new Track(k); try { t.sink = type == C.TRACK_TYPE_AUDIO || type == C.TRACK_TYPE_VIDEO ? new BufferedOutputStream(new FileOutputStream(dir + "/track" + k + ".bin")) : OutputStream.nullOutputStream(); } catch (IOException e) { throw new UncheckedIOException(e); } return t; }); }
        };
        long t0 = System.currentTimeMillis();
        String r = run(ex, p -> new StrippedFile(f, p), logical, o, 600000);
        System.out.println("dump " + file + ": " + r + " in " + (System.currentTimeMillis() - t0) + " ms, guarded failures " + BdTs.Guarded.failures);
        for (Track t : o.tracks.values()) {
            t.sink.close();
            System.out.println("  track " + t.id + " " + t.formatKinds + " formatChanges=" + t.formats + " samples=" + t.sizes.size() + " bytes=" + t.total
                + (t.times.isEmpty() ? "" : String.format(" span=%.3fs", (t.times.get(t.times.size() - 1) - t.times.get(0)) / 1e6)));
        }
    }
}
