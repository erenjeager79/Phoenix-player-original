// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import androidx.media3.common.C;
import androidx.media3.common.DataReader;
import androidx.media3.common.Format;
import androidx.media3.common.ParserException;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorInput;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.PositionHolder;
import androidx.media3.extractor.SeekMap;
import androidx.media3.extractor.SeekPoint;
import androidx.media3.extractor.SniffFailure;
import androidx.media3.extractor.TrackOutput;

import java.io.EOFException;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 0.4.5: Media3's MatroskaExtractor, made tolerant of files that are still downloading (1DM and other download managers
 * reserve the whole file and fill it in pieces; what is not downloaded yet is zeros) and of damaged stretches.
 *
 * <ul>
 * <li><b>Index not readable.</b> MatroskaExtractor jumps to the index (Cues) near the end of the file before playing. If
 * that fails (zeros: "No valid varint length mask found", or the index lies past the end of a file that is still growing),
 * the file is read again from the start by a MatroskaExtractor that does not read the index (FLAG_DISABLE_SEEK_FOR_CUES).
 * <li><b>Seeking without an index</b> (the case above, or a file that has none): instead of Media3's "not seekable", a
 * seek estimates the byte position from the file size, finds the next cluster (verified: Cluster ID, size, Timestamp, a
 * block element) and refines with the clusters' real times (interpolation search, at most 12 steps) until a cluster
 * 0-3 s before the target (or up to 1 s after) is found.
 * <li><b>Damaged / not yet downloaded stretch while playing</b> (after the index): the parser is reset, the next valid
 * cluster is searched and playback continues there; video restarts at the next keyframe (the pictures before it are
 * dropped here, whole: video sample bytes are held until the sample is complete so a broken sample never goes on).
 * A notice reports the skipped stretch.
 * <li><b>End of what is there.</b> If the data ends while the file is incomplete (the Segment is longer than the file, or the
 * rest is zeros), a {@link #NOT_DOWNLOADED} ParserException is thrown instead of "end of file", so the player does not
 * treat the video as finished; tapping play later continues once more has been downloaded.
 * </ul>
 * A complete, undamaged file is read exactly as by MatroskaExtractor alone (same calls, same bytes; checked in V45Tests).
 *
 * <p>0.4.6: before skipping, a read error is first answered by <b>reading the current cluster once more</b> (the samples that
 * already went out are not sent twice: video by count, audio/subtitles by time). Only if the same cluster fails again is the
 * rest of it skipped. Every read error is written to {@link #readLog()} (time, byte position, the parser's message) for the
 * Details screen, so a skip on a file that looks complete can be traced.
 */
public final class MkvTolerant implements Extractor {
    /** Creates the MatroskaExtractor to wrap; {@code noCues}: with FLAG_DISABLE_SEEK_FOR_CUES. */
    public interface Factory { Extractor create(boolean noCues); }

    /** Marker in the exception message thrown when the data ends before the file does. */
    public static final String NOT_DOWNLOADED = "Phoenix: this part of the file is not downloaded yet";
    /** Notices for the user ("Skipped a damaged or not yet downloaded part …"), called on the loading thread. */
    public static volatile java.util.function.Consumer<String> noticeListener;
    /** Info overlay line about how the current file is read ("" = normally). */
    public static volatile String status = "";
    private static final java.util.ArrayList<String> LOG = new java.util.ArrayList<>();
    /** 0.4.6: read errors of the current file (newest last, at most 30). */
    public static String readLog() { synchronized (LOG) { return String.join("\n", LOG); } }
    public static int readLogSize() { synchronized (LOG) { return LOG.size(); } }
    public static void clearLog() { synchronized (LOG) { LOG.clear(); } recovered = skipped = 0; }
    /** 0.4.6 counters for the current file: errors answered by re-reading the cluster / stretches skipped. */
    public static volatile int recovered, skipped;
    static void log(String s) { synchronized (LOG) { if (LOG.size() >= 30) LOG.remove(0); LOG.add(s); } }

    /** The "not downloaded yet" text of a playback error (cause chain), or null for other errors. */
    public static String notDownloadedText(Throwable e) {
        for (int i = 0; e != null && i < 12; i++, e = e.getCause()) {
            String m = e.getMessage();
            if (m != null && m.contains(NOT_DOWNLOADED)) {
                java.util.regex.Matcher t = java.util.regex.Pattern.compile("\\(from ([^)]*)\\)").matcher(m); // Media3 adds "{contentIsMalformed=…}"
                String at = t.find() && !"?".equals(t.group(1)) ? " (from " + t.group(1) + ")" : "";
                return "This part of the file is not downloaded yet" + at + ".";
            }
        }
        return null;
    }

    static final int ID_EBML = 0x1A45DFA3, ID_SEGMENT = 0x18538067, ID_INFO = 0x1549A966, ID_TIMECODE_SCALE = 0x2AD7B1,
        ID_CLUSTER = 0x1F43B675;
    static final int CHUNK = 256 * 1024, OVERLAP = 64, SCAN_PER_READ = 8 << 20;
    static final long ACCEPT_BEFORE_US = 3_000_000, ACCEPT_AFTER_US = 1_000_000, AIM_BEFORE_US = 1_500_000;
    static final int MAX_REFINE = 12, MAX_BISECT = 24, MAX_RESYNCS = 2000, ZERO_HOLE = 1 << 20;

    private final Factory factory;
    private Extractor inner;
    private ExtractorOutput realOut;
    private final Out out = new Out();
    private ExtractorInput cur;

    private boolean noCues, tracksEnded, cuesSeek, seekMapSent, headerParsed, estimated;
    private long tcScaleNs = 1_000_000, segEnd = -1, firstCluster = -1, dataStart = -1, dataEnd = -1, durationUs = C.TIME_UNSET;

    // sync / seek state
    private boolean sync;
    private long targetUs = C.TIME_UNSET;
    private int refineSteps, bisects, resyncs;
    private long availEnd = -1; // seeking: no cluster start is reachable at or after this position (end of data / a hole of zeros)
    private long loPos = -1, loUs, hiPos = -1, hiUs, lastFound = -1, lastResyncAt = -1, scanStart = -1;
    private long gapFromUs = C.TIME_UNSET;
    private byte[] buf; // CHUNK bytes, allocated on first use (this wrapper is created for every file open)
    private long zeroRun;
    /** Test hooks: how many seeks were needed for the last seek, how many fallbacks/resyncs happened. */
    public int lastSeekSteps, fallbacks, damageResyncs, clusterRetries;
    // 0.4.6 re-read of the current cluster after a read error
    private long clusterStart = -1, retriedCluster = -1, retryUntil = -1;
    private final byte[] id4 = new byte[4];

    public MkvTolerant(Factory factory) {
        this.factory = factory;
        this.inner = factory.create(false);
    }

    @Override public boolean sniff(ExtractorInput input) throws IOException { return inner.sniff(input); }
    @Override public List<SniffFailure> getSniffFailureDetails() { return inner.getSniffFailureDetails(); }
    @Override public Extractor getUnderlyingImplementation() { return inner.getUnderlyingImplementation(); }
    @Override public void release() { inner.release(); }

    @Override public void init(ExtractorOutput output) {
        realOut = output;
        inner.init(out);
    }

    @Override public void seek(long position, long timeUs) {
        inner.seek(position, timeUs);
        out.dropPartial(false);
        sync = false;
        targetUs = C.TIME_UNSET;
        scanStart = -1;
        zeroRun = 0;
        clusterStart = retriedCluster = retryUntil = -1; // 0.4.6
        out.endSkip();
        if (estimated && position > 0 && position >= dataStart) {
            sync = true;
            targetUs = timeUs;
            refineSteps = bisects = 0;
            loPos = hiPos = lastFound = availEnd = -1;
            seekHitHole = false;
        }
    }

    @Override public int read(ExtractorInput input, PositionHolder ph) throws IOException {
        cur = input;
        if (buf == null) buf = new byte[CHUNK];
        if (!headerParsed && input.getPosition() == 0) { headerParsed = true; parseHeader(input); }
        if (sync) {
            int r = doSync(input, ph);
            if (r != SYNC_DONE) return r;
        }
        int r;
        if (seekMapSent) noteClusterStart(input);
        out.mark();
        try {
            r = inner.read(input, ph);
        } catch (ParserException | RuntimeException | EOFException e) {
            if (!seekMapSent) {
                if (!noCues && (tracksEnded || cuesSeek)) return fallback(ph, "the index could not be read");
                throw e;
            }
            if (retryCluster(input, ph, e)) return RESULT_SEEK;
            return resync(input, e);
        }
        if (retryUntil >= 0 && input.getPosition() > retryUntil) { // read past the failing spot without an error: recovered
            retryUntil = -1;
            out.endSkip();
            recovered++;
            log(fmt(out.lastUs) + " \u00b7 recovered by reading the cluster again (nothing skipped)");
        }
        if (!seekMapSent && !noCues) { // before the seek map, MatroskaExtractor only seeks to the index and back
            long len = input.getLength();
            if (r == RESULT_SEEK) {
                if (len != C.LENGTH_UNSET && ph.position >= len) return fallback(ph, "the index lies past the end of the file");
                cuesSeek = true;
            }
            if (r == RESULT_END_OF_INPUT) return fallback(ph, "the file ends before its index");
        }
        if (r == RESULT_END_OF_INPUT && seekMapSent && incompleteAt(input.getPosition(), false)) { out.dropPartial(false); throw notDownloaded(); }
        // the video samples of the previous call are good: the parser read on past them without an error
        out.release(r == RESULT_END_OF_INPUT);
        return r;
    }

    // ------------------------------------------------------------------ fallback without the index
    private int fallback(PositionHolder ph, String why) {
        inner.release();
        inner = factory.create(true);
        noCues = true;
        fallbacks++;
        tracksEnded = cuesSeek = false;
        out.dropPartial(false);
        inner.init(out);
        status = "Index (Cues) not readable: " + why + " (still downloading or incomplete?). Reading the file without it; seeking is estimated.";
        ph.position = 0;
        return RESULT_SEEK;
    }

    // ------------------------------------------------------------------ 0.4.6: read the current cluster once more
    /** At the start of each read (playing): remember where the current cluster starts. */
    private void noteClusterStart(ExtractorInput input) throws IOException {
        if (sync) return;
        long p = input.getPosition();
        if (p == clusterStart) return;
        boolean ok = input.peekFully(id4, 0, 4, true);
        input.resetPeekPosition();
        if (ok && id4[0] == 0x1F && id4[1] == 0x43 && id4[2] == (byte) 0xB6 && id4[3] == 0x75) {
            clusterStart = p;
            out.clusterStarted();
        }
    }

    private boolean retryCluster(ExtractorInput input, PositionHolder ph, Exception e) {
        long at = input.getPosition();
        String why = describe(e);
        if (clusterStart < 0 || clusterStart >= at || retriedCluster == clusterStart) {
            log(fmt(out.lastUs) + " \u00b7 byte " + at + " \u00b7 " + why + (retriedCluster == clusterStart ? " (again after re-reading)" : ""));
            return false;
        }
        log(fmt(out.lastUs) + " \u00b7 byte " + at + " \u00b7 " + why + " \u00b7 reading the cluster again");
        retriedCluster = clusterStart;
        retryUntil = at;
        clusterRetries++;
        inner.seek(0, 0); // parser state only
        out.releaseEarlierClusters(); // 0.4.7: the re-read starts at this cluster; frames of the one before are not read again
        out.beginSkip(); // samples of this cluster that already went out are not sent twice
        out.dropPartial(false);
        ph.position = clusterStart;
        return true;
    }

    static String describe(Throwable e) {
        String m = e.getMessage();
        if (m != null) { int i = m.indexOf("{contentIsMalformed"); if (i > 0) m = m.substring(0, i).trim(); }
        StackTraceElement[] st = e.getStackTrace();
        String where = st != null && st.length > 0 ? " @" + st[0].getClassName().replaceAll(".*\\.", "") + "." + st[0].getMethodName() : "";
        return e.getClass().getSimpleName() + (m == null || m.isEmpty() ? "" : ": " + (m.length() > 120 ? m.substring(0, 120) + "\u2026" : m)) + where;
    }

    // ------------------------------------------------------------------ damaged stretch while playing
    private int resync(ExtractorInput input, Exception e) throws IOException {
        if (++resyncs > MAX_RESYNCS) {
            if (e instanceof IOException) throw (IOException) e;
            throw (RuntimeException) e;
        }
        damageResyncs++;
        long at = input.getPosition();
        retryUntil = -1;
        out.endSkip();
        inner.seek(0, 0); // parser state only (MatroskaExtractor ignores the arguments)
        out.dropPartial(true);
        if (gapFromUs == C.TIME_UNSET) gapFromUs = out.lastUs;
        if (at <= lastResyncAt && !input.skipFully(1, true)) {
            if (incompleteAt(at, true)) throw notDownloaded();
            return RESULT_END_OF_INPUT;
        }
        lastResyncAt = at;
        sync = true;
        targetUs = C.TIME_UNSET;
        scanStart = -1;
        zeroRun = 0;
        return RESULT_CONTINUE;
    }

    private static final int SYNC_DONE = -100;

    /** Positions the input at the start of a valid cluster (then SYNC_DONE), or asks for a seek / more calls. */
    private int doSync(ExtractorInput input, PositionHolder ph) throws IOException {
        if (scanStart < 0) scanStart = input.getPosition();
        long scanned = 0;
        while (scanned < SCAN_PER_READ) {
            input.resetPeekPosition();
            int n = 0;
            while (n < CHUNK) {
                int r = input.peek(buf, n, CHUNK - n);
                if (r == C.RESULT_END_OF_INPUT) break;
                n += r;
            }
            boolean eof = n < CHUNK;
            long[] hit = findCluster(buf, n, eof);
            input.resetPeekPosition();
            if (hit != null && targetUs == C.TIME_UNSET && zeroRun + leadingZeros(buf, (int) hit[0]) >= ZERO_HOLE) {
                long holeAt = input.getPosition() - zeroRun; // playing on into a stretch not downloaded yet: stop there
                zeroRun = 0;
                return atEnd(holeAt, true, ph);
            }
            if (hit != null) {
                input.skipFully((int) hit[0]);
                long p = input.getPosition();
                long tc = hit[1] * tcScaleNs / 1000;
                scanStart = -1;
                return found(p, tc, ph);
            }
            // consecutive zero bytes up to the end of what was scanned (not downloaded yet = zeros)
            int tz = trailingZeros(buf, n);
            zeroRun = tz == n ? zeroRun + (eof ? n : n - OVERLAP) : tz;
            if (zeroRun >= ZERO_HOLE && !eof) { // a long run of zeros: not downloaded yet (download managers fill files in pieces)
                long holeAt = input.getPosition() + n - zeroRun;
                zeroRun = 0;
                return atEnd(holeAt, true, ph);
            }
            if (eof) {
                long end = input.getPosition() + n;
                boolean tailZero = zeroRun >= 4096;
                zeroRun = 0;
                return atEnd(end, tailZero, ph);
            }
            input.skipFully(n - OVERLAP);
            scanned += n - OVERLAP;
        }
        return RESULT_CONTINUE;
    }

    /** A valid cluster at p (time tc): take it, or refine the seek. */
    private int found(long p, long tc, PositionHolder ph) {
        if (targetUs == C.TIME_UNSET) { // damage resync, or "go to this cluster"
            sync = false;
            noteGapEnd(tc);
            return SYNC_DONE;
        }
        long t = targetUs;
        refineSteps++;
        boolean repeated = p == lastFound;
        lastFound = p;
        if (tc <= t && t - tc <= ACCEPT_BEFORE_US) return accept(tc);
        if (tc > t && tc - t <= ACCEPT_AFTER_US) return accept(tc);
        if (tc <= t) { if (loPos < 0 || tc > loUs) { loPos = p; loUs = tc; } }
        else if (hiPos < 0 || tc < hiUs) { hiPos = p; hiUs = tc; }
        if (tc <= t && hiPos < 0 && availEnd >= 0) { // the target lies past what is there: the last cluster before the end of the data
            if (bisects < MAX_BISECT && !repeated) {
                bisects++;
                // bisection while the stretch is large, then cluster by cluster (the scan from p + 1 finds the next one)
                ph.position = availEnd - p > 2L * CHUNK ? p + 1 + (availEnd - p - 1) / 2 : p + 1;
                return RESULT_SEEK;
            }
            lastResort(tc, t);
            return accept(tc);
        }
        if (repeated || refineSteps >= MAX_REFINE) {
            if (tc > t && loPos >= 0 && t - loUs <= 10_000_000 && loPos != p) return goTo(loPos, ph);
            return accept(tc);
        }
        long lp = loPos >= 0 ? loPos : dataStart, lt = loPos >= 0 ? loUs : 0;
        long hp = hiPos >= 0 ? hiPos : dataEnd, ht = hiPos >= 0 ? hiUs : durationUs;
        if (ht <= lt || hp <= lp) return accept(tc);
        double bpu = (hp - lp) / (double) (ht - lt);
        long np = lp + (long) (Math.max(0, t - AIM_BEFORE_US - lt) * bpu);
        np = Math.max(lp + 1, Math.min(np, hp - 1));
        ph.position = np;
        return RESULT_SEEK;
    }

    private int accept(long tc) {
        lastSeekSteps = refineSteps;
        long t = targetUs;
        sync = false;
        targetUs = C.TIME_UNSET;
        if (t != C.TIME_UNSET && tc - t > 5_000_000)
            notice("That part is not downloaded yet (or damaged): playing from " + fmt(tc) + " instead of " + fmt(t) + ".");
        return SYNC_DONE;
    }

    /** Seek to a known cluster start and take it. */
    private int goTo(long pos, PositionHolder ph) {
        lastSeekSteps = refineSteps;
        targetUs = C.TIME_UNSET;
        sync = true;
        ph.position = pos;
        return RESULT_SEEK;
    }

    private boolean seekHitHole;

    /** Seeking to t, the last cluster that is there starts at tc. */
    private void lastResort(long tc, long t) {
        if (seekHitHole && t - tc > ACCEPT_BEFORE_US)
            notice("That part is not downloaded yet: playing from " + fmt(tc) + ", the last part that is there before " + fmt(t) + ".");
    }

    /** The data ended while searching for a cluster. */
    private int atEnd(long end, boolean tailZero, PositionHolder ph) throws IOException {
        long start = scanStart;
        scanStart = -1;
        if (targetUs != C.TIME_UNSET) { // seeking past the last cluster that is there
            if (start >= 0 && (availEnd < 0 || start < availEnd)) availEnd = start;
            long lo = loPos >= 0 ? loPos + 1 : dataStart;
            if (availEnd - lo > 2L * CHUNK && bisects < MAX_BISECT) { // the last cluster before it: bisection
                bisects++;
                ph.position = lo + (availEnd - lo) / 2;
                return RESULT_SEEK;
            }
            if (tailZero || incompleteAt(end, true)) seekHitHole = true;
            if (loPos >= 0) {
                lastResort(loUs, targetUs);
                return goTo(loPos, ph);
            }
        }
        sync = false;
        targetUs = C.TIME_UNSET;
        if (tailZero || incompleteAt(end, true)) throw notDownloaded();
        return RESULT_END_OF_INPUT;
    }

    /** The file ends at {@code pos} although its Segment is longer (still growing / cut off). */
    private boolean incompleteAt(long pos, boolean unusedEof) {
        return segEnd > 0 && pos < segEnd - 4096;
    }

    private ParserException notDownloaded() {
        long t = gapFromUs != C.TIME_UNSET ? gapFromUs : out.lastUs;
        status = "The file ends early at " + fmt(t) + ": not downloaded yet (or cut off).";
        return ParserException.createForMalformedContainer(NOT_DOWNLOADED + " (from " + fmt(t) + ")", null);
    }

    private void noteGapEnd(long clusterUs) {
        if (gapFromUs == C.TIME_UNSET) return;
        out.reportGapAt = gapFromUs;
    }

    void gapReported(long fromUs, long toUs) {
        gapFromUs = C.TIME_UNSET;
        skipped++;
        log(fmt(fromUs) + " \u2192 " + fmt(toUs) + " \u00b7 skipped (unreadable)");
        String s = "Skipped unreadable data " + fmt(fromUs) + " \u2192 " + fmt(toUs);
        status = s + (skipped > 1 ? " (" + skipped + " times; Details \u203a Reading)" : " (Details \u203a Reading)");
        notice(s);
    }

    private static void notice(String s) {
        java.util.function.Consumer<String> l = noticeListener;
        if (l != null) try { l.accept(s); } catch (Throwable ignored) { }
    }

    public static String fmt(long us) {
        if (us == C.TIME_UNSET || us < 0) return "?";
        long s = us / 1_000_000;
        return s >= 3600 ? String.format(java.util.Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
            : String.format(java.util.Locale.US, "%d:%02d", s / 60, s % 60);
    }

    // ------------------------------------------------------------------ the inner extractor's seek map
    private void onSeekMap(SeekMap m) {
        seekMapSent = true;
        if (!m.isSeekable() && m.getDurationUs() != C.TIME_UNSET && m.getDurationUs() > 0 && cur != null) {
            long start = firstCluster >= 0 ? firstCluster : Math.max(0, cur.getPosition() - 16);
            long len = cur.getLength();
            long end = segEnd > 0 ? segEnd : len != C.LENGTH_UNSET ? len : -1;
            if (end > start + 4096) {
                estimated = true;
                dataStart = start;
                dataEnd = end;
                durationUs = m.getDurationUs();
                realOut.seekMap(new EstimatedSeekMap(durationUs, start, end));
                return;
            }
        }
        realOut.seekMap(m);
    }

    /** Byte position by playing time over the cluster data; the exact cluster is found by {@link #doSync}. */
    public static final class EstimatedSeekMap implements SeekMap {
        final long durationUs, start, end;
        EstimatedSeekMap(long durationUs, long start, long end) { this.durationUs = durationUs; this.start = start; this.end = end; }
        @Override public boolean isSeekable() { return true; }
        @Override public long getDurationUs() { return durationUs; }
        @Override public SeekPoints getSeekPoints(long timeUs) {
            long t = Math.max(0, Math.min(timeUs, durationUs));
            long pos = start + (long) ((double) t / durationUs * (end - start));
            pos = Math.max(start, Math.min(pos, end - 1));
            return new SeekPoints(new SeekPoint(timeUs, pos));
        }
    }

    // ------------------------------------------------------------------ EBML helpers
    /** Header walk by peeking (nothing consumed): Segment end, TimecodeScale, first cluster (when within the first 256 KB). */
    private void parseHeader(ExtractorInput in) {
        try {
            in.resetPeekPosition();
            int n = 0;
            while (n < buf.length) { // the first 256 KB: Info is normally within the first few KB
                int r = in.peek(buf, n, buf.length - n);
                if (r == C.RESULT_END_OF_INPUT || r == 0) break;
                n += r;
            }
            in.resetPeekPosition();
            long[] h = walkHeader(buf, n);
            if (h != null) { segEnd = h[0]; if (h[1] > 0) tcScaleNs = h[1]; firstCluster = h[2]; }
        } catch (Exception ignored) {
            in.resetPeekPosition();
        }
    }

    /** {segmentEnd or -1, timecodeScale or 0, firstCluster or -1} from the first bytes of a file, or null. */
    static long[] walkHeader(byte[] b, int n) {
        int p = 0;
        long[] e = element(b, p, n);
        if (e == null || e[0] != ID_EBML || e[2] < 0) return null;
        p = (int) (e[1] + e[2]);
        e = element(b, p, n);
        if (e == null || e[0] != ID_SEGMENT) return null;
        long segData = e[1];
        long segEnd = e[2] < 0 ? -1 : segData + e[2];
        long scale = 0, first = -1;
        long q = segData;
        while (q < n) {
            long[] c = element(b, (int) q, n);
            if (c == null) break;
            if (c[0] == ID_CLUSTER) { first = q; break; }
            if (c[2] < 0) break;
            if (c[0] == ID_INFO && c[1] + c[2] <= n) {
                long r = c[1], end = c[1] + c[2];
                while (r < end) {
                    long[] k = element(b, (int) r, (int) end);
                    if (k == null || k[2] < 0) break;
                    if (k[0] == ID_TIMECODE_SCALE && k[2] >= 1 && k[2] <= 8) scale = uint(b, (int) k[1], (int) k[2]);
                    r = k[1] + k[2];
                }
            }
            q = c[1] + c[2];
        }
        return new long[] {segEnd, scale, first};
    }

    /** {id (with marker bits), data offset, size (-1 = unknown)} of the element at p, or null. */
    static long[] element(byte[] b, int p, int n) {
        if (p < 0 || p >= n) return null;
        int f = b[p] & 0xFF, il = f >= 0x80 ? 1 : f >= 0x40 ? 2 : f >= 0x20 ? 3 : f >= 0x10 ? 4 : 0;
        if (il == 0 || p + il >= n) return null;
        long id = 0;
        for (int i = 0; i < il; i++) id = id << 8 | (b[p + i] & 0xFF);
        int s = b[p + il] & 0xFF, sl = 1;
        while (sl <= 8 && (s & (0x100 >> sl)) == 0) sl++;
        if (sl > 8 || p + il + sl > n) return null;
        long size = s & (0xFF >> sl);
        boolean allOnes = size == (0xFF >> sl);
        for (int i = 1; i < sl; i++) { int v = b[p + il + i] & 0xFF; size = size << 8 | v; if (v != 0xFF) allOnes = false; }
        return new long[] {id, p + il + sl, allOnes ? -1 : size};
    }

    static long uint(byte[] b, int p, int len) {
        long v = 0;
        for (int i = 0; i < len; i++) v = v << 8 | (b[p + i] & 0xFF);
        return v;
    }

    static int leadingZeros(byte[] b, int n) {
        int i = 0;
        while (i < n && b[i] == 0) i++;
        return i;
    }

    static int trailingZeros(byte[] b, int n) {
        int i = n;
        while (i > 0 && b[i - 1] == 0) i--;
        return n - i;
    }

    /**
     * First verified cluster start in b[0..n): Cluster ID 1F 43 B6 75, a valid size, an optional CRC-32, the Timestamp
     * element (E7, 1-8 bytes) and then a cluster child (SimpleBlock A3, BlockGroup A0, Position A7, PrevSize AB, SilentTracks
     * 58 54, EncryptedBlock AF) or the next cluster. Returns {offset, raw cluster timestamp} or null. Without eof, matches in the
     * last OVERLAP bytes are left for the next chunk.
     */
    static long[] findCluster(byte[] b, int n, boolean eof) {
        int limit = eof ? n - 4 : n - OVERLAP;
        for (int i = 0; i < limit; i++) {
            if (b[i] != 0x1F || b[i + 1] != 0x43 || b[i + 2] != (byte) 0xB6 || b[i + 3] != 0x75) continue;
            int j = i + 4;
            if (j >= n) continue;
            int s = b[j] & 0xFF, sl = 1;
            while (sl <= 8 && (s & (0x100 >> sl)) == 0) sl++;
            if (sl > 8 || j + sl > n) continue;
            long size = s & (0xFF >> sl);
            boolean unknown = size == (0xFF >> sl);
            for (int k = 1; k < sl; k++) { int v = b[j + k] & 0xFF; size = size << 8 | v; if (v != 0xFF) unknown = false; }
            if (!unknown && size < 3) continue;
            j += sl;
            if (j + 1 < n && b[j] == (byte) 0xBF && b[j + 1] == (byte) 0x84) j += 6; // CRC-32
            if (j + 1 >= n || b[j] != (byte) 0xE7) continue;
            int tl = b[j + 1] & 0xFF;
            if (tl < 0x81 || tl > 0x88) continue;
            tl &= 0x7F;
            j += 2;
            if (j + tl > n) continue;
            long tc = uint(b, j, tl);
            j += tl;
            if (j < n) {
                int c = b[j] & 0xFF;
                boolean ok = c == 0xA3 || c == 0xA0 || c == 0xA7 || c == 0xAB || c == 0xAF
                    || (c == 0x58 && j + 1 < n && (b[j + 1] & 0xFF) == 0x54) || (c == 0x1F && j + 1 < n && b[j + 1] == 0x43);
                if (!ok) continue;
                if (!unknown && size < j - (i + 4 + sl)) continue; // the Timestamp must fit into the cluster
            } else if (!eof) continue;
            return new long[] {i, tc};
        }
        return null;
    }

    // ------------------------------------------------------------------ outputs
    private final class Out implements ExtractorOutput {
        final Map<Integer, Trk> tracks = new HashMap<>();
        boolean endSent;
        long lastUs = C.TIME_UNSET;
        long reportGapAt = C.TIME_UNSET;

        /** 0.4.6: a new cluster starts: per-track sample counts restart. */
        void clusterStarted() { for (Trk t : tracks.values()) t.inCluster = 0; }

        /** 0.4.6: re-reading the current cluster: skip what already went out (video by count, others by time). */
        void beginSkip() {
            VideoPath.c.mkvRereads++; // 0.4.7
            for (Trk t : tracks.values()) {
                t.skipCount = t.video ? Math.max(0, t.inCluster - t.held.size()) : 0;
                t.skipUpToUs = t.video ? C.TIME_UNSET : t.lastOutUs;
                t.inCluster = 0;
            }
        }

        /**
         * 0.4.7: held video samples from before the current cluster go out. The parser read on past them into a valid cluster
         * header, so they are complete; dropping them (0.4.6) lost the previous cluster's last frame when a read error hit
         * the first block of the next cluster.
         */
        void releaseEarlierClusters() {
            for (Trk t : tracks.values()) {
                if (!t.video) continue;
                int current = Math.min(t.inCluster, t.held.size());
                t.release(t.held.size() - current);
            }
        }

        void endSkip() { for (Trk t : tracks.values()) { t.skipCount = 0; t.skipUpToUs = C.TIME_UNSET; } }

        @Override public TrackOutput track(int id, int type) {
            Trk t = tracks.get(id);
            if (t == null) { t = new Trk(realOut.track(id, type), type == C.TRACK_TYPE_VIDEO); tracks.put(id, t); }
            return t;
        }

        @Override public void endTracks() {
            tracksEnded = true;
            if (!endSent) { endSent = true; realOut.endTracks(); }
        }

        @Override public void seekMap(SeekMap seekMap) { onSeekMap(seekMap); }

        /** Unfinished and not yet released samples are dropped; after damage, video waits for the next keyframe. */
        void dropPartial(boolean gateVideo) {
            for (Trk t : tracks.values()) { if (t.video) VideoPath.c.mkvDropped += t.held.size(); t.n = 0; t.parts = 0; t.held.clear(); t.mark = 0; if (gateVideo && t.video) t.gate = true; }
        }

        /** Before a read: the video samples held so far are released if this read goes well. */
        void mark() { for (Trk t : tracks.values()) t.mark = t.held.size(); }

        void release(boolean all) { for (Trk t : tracks.values()) t.release(all ? t.held.size() : t.mark); }

        boolean anyVideo() {
            for (Trk t : tracks.values()) if (t.video) return true;
            return false;
        }

        void sampleOut(boolean video, long timeUs) {
            if (video || !anyVideo()) {
                if (reportGapAt != C.TIME_UNSET) { long f = reportGapAt; reportGapAt = C.TIME_UNSET; gapReported(f, timeUs); }
                lastUs = timeUs;
            }
        }
    }

    private static final class Held {
        byte[] data;
        int[] partStart, partType;
        int parts, flags, size, offset;
        long timeUs;
        TrackOutput.CryptoData crypto;
    }

    /** Video: sample bytes are held until the sample is complete (whole samples only go on). Audio / text: passed through. */
    private final class Trk implements TrackOutput {
        final TrackOutput d;
        final boolean video;
        boolean gate;
        byte[] b = new byte[64 * 1024];
        int n;
        int[] partStart = new int[8], partType = new int[8];
        int parts;
        final ParsableByteArray wrap = new ParsableByteArray();
        int inCluster, skipCount; // 0.4.6
        long skipUpToUs = C.TIME_UNSET, lastOutUs = C.TIME_UNSET;

        Trk(TrackOutput d, boolean video) { this.d = d; this.video = video; }

        @Override public void format(Format format) { d.format(format); }
        @Override public void durationUs(long durationUs) { d.durationUs(durationUs); }

        private void ensure(int more) {
            if (n + more > b.length) b = java.util.Arrays.copyOf(b, Math.max(b.length * 2, n + more));
        }

        private void part(int type, int at) {
            if (parts > 0 && partType[parts - 1] == type) return;
            if (parts == partStart.length) { partStart = java.util.Arrays.copyOf(partStart, parts * 2); partType = java.util.Arrays.copyOf(partType, parts * 2); }
            partStart[parts] = at;
            partType[parts] = type;
            parts++;
        }

        @Override public int sampleData(DataReader input, int length, boolean allowEndOfInput, int sampleDataPart) throws IOException {
            if (!video) return d.sampleData(input, length, allowEndOfInput, sampleDataPart);
            ensure(length);
            int r = input.read(b, n, length);
            if (r == C.RESULT_END_OF_INPUT) {
                if (allowEndOfInput) return r;
                throw new EOFException();
            }
            part(sampleDataPart, n);
            n += r;
            return r;
        }

        @Override public void sampleData(ParsableByteArray data, int length, int sampleDataPart) {
            if (!video) { d.sampleData(data, length, sampleDataPart); return; }
            ensure(length);
            data.readBytes(b, n, length);
            part(sampleDataPart, n);
            n += length;
        }

        @Override public void sampleMetadata(long timeUs, int flags, int size, int offset, CryptoData cryptoData) {
            if (!video) {
                if (skipUpToUs != C.TIME_UNSET) { // 0.4.6 re-read: this one already went out
                    if (timeUs <= skipUpToUs) return;
                    skipUpToUs = C.TIME_UNSET;
                }
                d.sampleMetadata(timeUs, flags, size, offset, cryptoData);
                lastOutUs = timeUs;
                out.sampleOut(false, timeUs);
                return;
            }
            inCluster++;
            VideoPath.Counters vc = VideoPath.c; // 0.4.7
            vc.mkv = true;
            vc.mkvIn++;
            if (skipCount > 0) { skipCount--; keepTail(offset); return; } // 0.4.6 re-read: already went out
            if (gate && (flags & C.BUFFER_FLAG_KEY_FRAME) == 0) { vc.mkvDropped++; keepTail(offset); return; } // after damage: wait for a keyframe
            gate = false;
            // held until the parser has read on past it without an error: a block of a stretch that is not downloaded yet
            // (zeros) is read like any other; only the element after it fails
            int from = Math.max(0, n - offset - size);
            Held h = new Held();
            h.data = java.util.Arrays.copyOfRange(b, from, n);
            int k = 0;
            h.partStart = new int[parts];
            h.partType = new int[parts];
            for (int i = 0; i < parts; i++) {
                int s = Math.max(partStart[i], from), e = i + 1 < parts ? partStart[i + 1] : n;
                if (e <= s) continue;
                h.partStart[k] = s - from;
                h.partType[k++] = partType[i];
            }
            h.parts = k;
            h.timeUs = timeUs; h.flags = flags; h.size = size; h.offset = offset; h.crypto = cryptoData;
            held.add(h);
            n = 0;
            parts = 0;
        }

        final java.util.ArrayList<Held> held = new java.util.ArrayList<>();
        int mark;

        void release(int count) {
            count = Math.min(count, held.size());
            for (int j = 0; j < count; j++) {
                Held h = held.get(j);
                wrap.reset(h.data, h.data.length);
                for (int i = 0; i < h.parts; i++) {
                    int s = h.partStart[i], e = i + 1 < h.parts ? h.partStart[i + 1] : h.data.length;
                    wrap.setPosition(s);
                    d.sampleData(wrap, e - s, h.partType[i]);
                }
                d.sampleMetadata(h.timeUs, h.flags, h.size, h.offset, h.crypto);
                VideoPath.c.mkvOut++; // 0.4.7
                out.sampleOut(true, h.timeUs);
            }
            if (count > 0) held.subList(0, count).clear();
            mark = 0;
        }

        /** Drops a held sample, keeping the bytes that already belong to the next one. */
        private void keepTail(int offset) {
            if (offset > 0 && offset <= n) {
                System.arraycopy(b, n - offset, b, 0, offset);
                n = offset;
                parts = 0;
                part(SAMPLE_DATA_PART_MAIN, 0);
            } else { n = 0; parts = 0; }
        }
    }
}
