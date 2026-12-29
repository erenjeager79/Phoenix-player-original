// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.container.NalUnitUtil;
import androidx.media3.common.DataReader;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorInput;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.PositionHolder;
import androidx.media3.extractor.SeekMap;
import androidx.media3.extractor.SniffFailure;
import androidx.media3.extractor.TrackOutput;
import java.io.EOFException;
import java.io.IOException;
import java.util.List;

/**
 * 0.2.6: thin wrapper around every extractor (pure Media3 API, host-tested).
 *  - Video track formats pass through {@link DvCompat#adapt} (Dolby Vision profile 7 -> HDR10 base layer).
 *  - The first {@link #SCAN_SAMPLES} video samples are looked at (first 64 KB of each) for HDR10+ dynamic metadata
 *    (HEVC SEI / AV1 metadata OBU, ITU-T T.35 Samsung HDR10+) and Dolby Vision RPU / enhancement-layer NAL units.
 *    After that, data is passed straight through with no copy.
 *  - 0.2.6.1: colour info from the SPS VUI when the container has none ({@link #fillColor}); plain HEVC tracks hold their
 *    format until the first access unit is complete so an in-stream Dolby Vision RPU can pick the decoder
 *    ({@link DvCompat#fromRpu}). Sample bytes, sizes and times are never changed here.
 *  - 0.3.0: below the probe, {@link DvConvert} rewrites profile 7 samples to profile 8.1 when the format asks for it.
 * Everything else (audio, text, seeking) is forwarded unchanged.
 */
public final class VideoProbe {
    private VideoProbe() { }

    public static final int SCAN_SAMPLES = 96;
    private static final int SCAN_BYTES = 64 * 1024;

    /** What the probe found for the current file (reset by the activity when a file opens). */
    public static final class Result {
        public volatile boolean hdr10plus, dvRpu, dvEl, vp9Supplemental;
        public volatile int scanned;
        /** 0.2.6.1: Dolby Vision profile from the first RPU found in the stream, -1 = none / not parsable. */
        public volatile int rpuProfile = -1;
        /** 0.3.0: that first RPU is profile 7 and converts to 8.1 cleanly (valid CRC, every field parsed). */
        public volatile boolean rpu81;
        /** 0.2.6.1: frame rate estimated from the first sample times when the container gives none (0 = not yet / unknown). */
        public volatile float fpsEstimate;
        /** 0.4.7: where the frame rate came from ("container", "frame times", "frame times, checked over 2 s"), and a correction
         *  made by the 2-second re-check ("23.813 \u2192 23.976"), or "". */
        public volatile String fpsSource = "", fpsCorrection = "";
        public volatile boolean fpsChecked;
        /** Blu-ray .m2ts Dolby Vision descriptor summary (set by BdTs), or null. */
        public volatile String bdDovi;
    }

    public static volatile Result current = new Result();

    public static void reset() { reset(0); } // 0.4.7: + stage counters

    /**
     * 0.4.50 (register C1): session-aware reset. Passing 0 keeps the old unconditional behaviour (used by the tests);
     * passing a session id clears only when that session still owns the counters.
     */
    public static synchronized boolean reset(long session) {
        if (session != 0 && !Session.owns(session)) return false;
        current = new Result();
        DvConvert.stats = new DvConvert.Stats();
        VideoPath.reset(session != 0 ? session : Session.current());
        return true;
    }

    public static Extractor wrap(Extractor e) { return e == null || e instanceof Wrapped ? e : new Wrapped(e); }

    public static final class Wrapped implements Extractor {
        private final Extractor d;
        Wrapped(Extractor d) { this.d = d; }
        public Extractor delegate() { return d; }
        @Override public boolean sniff(ExtractorInput input) throws IOException { return d.sniff(input); }
        @Override public List<SniffFailure> getSniffFailureDetails() { return d.getSniffFailureDetails(); }
        private Output out;
        @Override public void init(ExtractorOutput output) { out = new Output(output, current); d.init(out); }
        @Override public int read(ExtractorInput input, PositionHolder seekPosition) throws IOException {
            int r = d.read(input, seekPosition);
            if (r == RESULT_END_OF_INPUT && out != null) out.release(false); // a held format must never be lost
            return r;
        }
        @Override public void seek(long position, long timeUs) { if (out != null) out.release(true); d.seek(position, timeUs); }
        @Override public void release() { d.release(); }
        @Override public Extractor getUnderlyingImplementation() { return d.getUnderlyingImplementation(); }
    }

    static final class Output implements ExtractorOutput {
        private final ExtractorOutput d;
        private final Result result;
        private final java.util.List<Track> videos = new java.util.ArrayList<>();
        Output(ExtractorOutput d, Result result) { this.d = d; this.result = result; }
        @Override public TrackOutput track(int id, int type) {
            TrackOutput t = d.track(id, type);
            if (type != C.TRACK_TYPE_VIDEO) return t;
            for (Track v : videos) if (v.out == t) return v; // extractors may ask twice for the same id
            Track v = new Track(new DvConvert(t), result); // 0.3.0: profile 7 -> 8.1 below the probe (a no-op for other formats)
            v.out = t;
            videos.add(v);
            return v;
        }
        void release(boolean dropData) {
            for (Track v : videos) {
                v.releaseHeld(dropData);
                if (dropData) v.seekReset(); // 0.4.7
                if (dropData && v.d instanceof DvConvert) ((DvConvert) v.d).reset(); // seek: an unfinished sample is dropped
                else if (!dropData && v.d instanceof DvConvert) ((DvConvert) v.d).endOfInput(); // end: the kept-back last sample goes out
            }
        }
        @Override public void endTracks() { d.endTracks(); }
        @Override public void seekMap(SeekMap seekMap) { d.seekMap(seekMap); }
    }

    /** Video track output: adapts the format, scans the first samples. */
    public static final class Track implements TrackOutput {
        final TrackOutput d;
        /** The extractor-facing output this track was made for (identity check in {@link Output#track}). */
        TrackOutput out;
        private final Result result;
        private String mime;
        private int samples;
        private byte[] buf = new byte[0];
        private int bufLen;
        private final ParsableByteArray pba = new ParsableByteArray();
        // 0.2.6.1: plain HEVC tracks keep their format back until the first access unit is complete, so a Dolby Vision RPU
        // inside the stream (no container flag, e.g. .ts or MKV without dvcC) can still decide which decoder is used.
        public static final int HOLD_MAX = 8 << 20;
        private long[] times = new long[FPS_SAMPLES];
        private int nTimes;
        // 0.4.7: frame-rate re-check after ~2 s of frames; the format that went out last and the container's own rate
        private long tMin = Long.MAX_VALUE, tMax = Long.MIN_VALUE;
        private boolean fpsDone;
        private Format lastOut;
        private float containerFps = -1;
        private Format held;
        private byte[] hb = new byte[0];
        private int hbLen;
        private boolean decided;
        private int decidedProfile = -1;
        private boolean decided81;
        private float decidedFps;
        // 0.2.6.2: the first HOLD_FRAMES samples are held (bytes + metadata) so the frame rate is known before the format
        // goes out: it sets the Dolby Vision level (0.2.6.1 assumed 24 fps -> level 6 for a 4K120 stream) and the decoder's
        // operating rate. Replayed unchanged (same bytes, sizes, flags, times) when released.
        public static final int HOLD_FRAMES = 12;
        private final long[] hTime = new long[HOLD_FRAMES];
        private final int[] hFlags = new int[HOLD_FRAMES], hSize = new int[HOLD_FRAMES], hEnd = new int[HOLD_FRAMES];
        private final CryptoData[] hCrypto = new CryptoData[HOLD_FRAMES];
        private int hN;

        public Track(TrackOutput d, Result result) { this.d = d; this.out = d; this.result = result; }

        private Format decide(Format a) {
            if (a.frameRate > 0) { float sn = snapStd(a.frameRate, 0.0005f); if (sn > 0 && sn != a.frameRate) a = a.buildUpon().setFrameRate(sn).build(); } // 0.4.7
            else if (decidedFps > 0) a = a.buildUpon().setFrameRate(decidedFps).build();
            return DvCompat.strip(decidedProfile >= 0 ? DvCompat.fromRpu(a, decidedProfile, DvCompat.rpuDetect, DvCompat.deviceDvProfiles, DvCompat.deviceDvMaxLevel,
                DvCompat.to81Possible() && decided81) : a); // 0.3.0: only when the stream's RPU really converts; 0.3.2: plain HDR10 option
        }

        /** Emits the held format, then (unless dropped) the held bytes and sample metadata, unchanged. */
        void releaseHeld(boolean dropData) {
            if (held == null) return;
            decided = true;
            if (hbLen > 0) {
                Result r = new Result();
                scanHevc(hb, hbLen, r);
                if (r.rpuProfile < 0) scanAnnexB(hb, firstStartCode(hb, hbLen), hbLen, r); // TS: held bytes may start mid-PES
                decidedProfile = r.rpuProfile;
                decided81 = r.rpu81;
                if (r.rpuProfile >= 0) result.rpuProfile = r.rpuProfile;
            }
            if (!(held.frameRate > 0) && hN >= 8) {
                long[] t = java.util.Arrays.copyOf(hTime, hN);
                decidedFps = estimateFps(t, hN);
                if (decidedFps > 0 && result.fpsEstimate <= 0) result.fpsEstimate = decidedFps;
            }
            Format f = decide(held);
            held = null;
            lastOut = f;
            d.format(f);
            if (!dropData) {
                if (hbLen > 0) { pba.reset(hb, hbLen); d.sampleData(pba, hbLen, SAMPLE_DATA_PART_MAIN); }
                for (int i = 0; i < hN; i++) { d.sampleMetadata(hTime[i], hFlags[i], hSize[i], hbLen - hEnd[i], hCrypto[i]); VideoPath.c.probeOut++; }
            }
            java.util.Arrays.fill(hCrypto, null);
            hN = 0;
            hb = new byte[0];
            hbLen = 0;
        }

        private void hold(byte[] b, int off, int len) {
            if (hbLen + len > HOLD_MAX) { releaseHeld(false); pba.reset(java.util.Arrays.copyOfRange(b, off, off + len), len); d.sampleData(pba, len, SAMPLE_DATA_PART_MAIN); return; }
            if (hb.length < hbLen + len) hb = java.util.Arrays.copyOf(hb, Math.max(hbLen + len, hb.length * 2 + 65536));
            System.arraycopy(b, off, hb, hbLen, len);
            hbLen += len;
        }

        private boolean scanning() { return samples < SCAN_SAMPLES && (MimeTypes.VIDEO_H265.equals(mime) || MimeTypes.VIDEO_DOLBY_VISION.equals(mime) || MimeTypes.VIDEO_AV1.equals(mime)); }

        @Override public void format(Format f) {
            Format a = DvCompat.adapt(fillColor(f), DvCompat.enabled, DvCompat.deviceCanP7, DvCompat.to81Possible(), DvCompat.deviceDvMaxLevel);
            mime = f.sampleMimeType;
            containerFps = f.frameRate; // 0.4.7: e.g. MKV DefaultDuration
            if (f.frameRate > 0) { result.fpsSource = "container"; if (result.fpsEstimate <= 0) result.fpsEstimate = snapOr(f.frameRate); }
            if (held != null || (!decided && shouldHold(a))) { held = a; return; }
            Format o = decide(a);
            lastOut = o;
            d.format(o);
        }

        private static boolean shouldHold(Format a) {
            return MimeTypes.VIDEO_H265.equals(a.sampleMimeType) && a.customData == null && DvCompat.parse(a.codecs) == null;
        }

        @Override public void durationUs(long durationUs) { d.durationUs(durationUs); }

        @Override
        public int sampleData(DataReader input, int length, boolean allowEndOfInput, int part) throws IOException {
            if (held != null && part != SAMPLE_DATA_PART_MAIN) releaseHeld(false);
            if (!scanning() || part != SAMPLE_DATA_PART_MAIN) return d.sampleData(input, length, allowEndOfInput, part);
            byte[] tmp = new byte[length];
            int n = input.read(tmp, 0, length);
            if (n == C.RESULT_END_OF_INPUT) {
                if (allowEndOfInput) return C.RESULT_END_OF_INPUT;
                throw new EOFException();
            }
            keep(tmp, 0, n);
            if (held != null) { hold(tmp, 0, n); return n; }
            pba.reset(tmp, n);
            d.sampleData(pba, n, part);
            return n;
        }

        @Override
        public void sampleData(ParsableByteArray data, int length, int part) {
            if (scanning() && part == SAMPLE_DATA_PART_MAIN) keep(data.getData(), data.getPosition(), length);
            if (held != null && part == SAMPLE_DATA_PART_MAIN) { hold(data.getData(), data.getPosition(), length); data.skipBytes(length); return; }
            if (held != null) releaseHeld(false);
            d.sampleData(data, length, part);
        }

        private void keep(byte[] b, int off, int len) {
            int k = Math.min(len, SCAN_BYTES - bufLen);
            if (k <= 0) return;
            if (buf.length < bufLen + k) buf = java.util.Arrays.copyOf(buf, Math.max(bufLen + k, Math.min(SCAN_BYTES, buf.length * 2 + 4096)));
            System.arraycopy(b, off, buf, bufLen, k);
            bufLen += k;
        }

        @Override
        public void sampleMetadata(long timeUs, int flags, int size, int offset, CryptoData cryptoData) {
            VideoPath.c.probeIn++; // 0.4.7
            if (!fpsDone && timeUs >= 0) fpsSample(timeUs);
            if (held != null) {
                hTime[hN] = timeUs; hFlags[hN] = flags; hSize[hN] = size; hEnd[hN] = hbLen - offset; hCrypto[hN] = cryptoData;
                hN++;
                scanSample(flags);
                if (hN >= HOLD_FRAMES) releaseHeld(false);
                return;
            }
            scanSample(flags);
            d.sampleMetadata(timeUs, flags, size, offset, cryptoData);
            VideoPath.c.probeOut++;
        }

        /**
         * 0.4.7: first estimate after {@link #FPS_SAMPLES} frames (as 0.2.6.1), then the re-check once the frames span about
         * 2 s ({@link #FPS_CHECK_US}): with millisecond container times 12 frames cannot tell 23.976 from 24 (0.1 % apart), 2 s
         * can. A different standard rate corrects the estimate and, when the container gave no rate, the format (decoder
         * operating rate, refresh-rate matching; the codec is reused, only the rate changes).
         */
        private void fpsSample(long timeUs) {
            if (nTimes == times.length) {
                if (times.length >= FPS_MAX) { fpsFinal(); return; }
                times = java.util.Arrays.copyOf(times, Math.min(FPS_MAX, times.length * 2));
            }
            times[nTimes++] = timeUs;
            if (timeUs < tMin) tMin = timeUs;
            if (timeUs > tMax) tMax = timeUs;
            if (nTimes == FPS_SAMPLES) {
                float e = estimateFps(times, nTimes);
                if (e > 0 || result.fpsEstimate <= 0) { if (!(containerFps > 0)) { result.fpsEstimate = e; if (e > 0) result.fpsSource = "frame times"; } }
            }
            if (nTimes >= FPS_SAMPLES && (tMax - tMin >= FPS_CHECK_US || nTimes >= FPS_MAX)) fpsFinal();
        }

        private void fpsFinal() {
            fpsDone = true;
            float e = estimateFps(times, nTimes);
            times = new long[0]; nTimes = 0;
            if (!(e > 0) || containerFps > 0) { result.fpsChecked = containerFps > 0; return; } // the container's rate stays
            float before = lastOut != null && lastOut.frameRate > 0 ? lastOut.frameRate : result.fpsEstimate;
            result.fpsEstimate = e;
            result.fpsChecked = true;
            result.fpsSource = "frame times, checked over 2 s";
            if (before > 0 && Math.abs(before - e) > e * 0.0003f) result.fpsCorrection = String.format(java.util.Locale.US, "%.3f \u2192 %.3f", before, e);
            if (lastOut != null && held == null && (!(lastOut.frameRate > 0) || Math.abs(lastOut.frameRate - e) > e * 0.0003f)) {
                lastOut = lastOut.buildUpon().setFrameRate(e).build();
                d.format(lastOut);
            }
        }

        /** 0.4.7: after a seek the frame times start again (a gap would spoil the estimate). */
        void seekReset() {
            if (fpsDone) return;
            nTimes = 0; tMin = Long.MAX_VALUE; tMax = Long.MIN_VALUE;
        }

        private void scanSample(int flags) {
            if (samples < SCAN_SAMPLES) {
                if (MimeTypes.VIDEO_VP9.equals(mime) && (flags & C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA) != 0) result.vp9Supplemental = true;
                if (scanning() && bufLen > 0) {
                    if (MimeTypes.VIDEO_AV1.equals(mime)) scanAv1(buf, bufLen, result);
                    else scanHevc(buf, bufLen, result);
                }
                samples++;
                result.scanned = samples;
                bufLen = 0;
                if (samples >= SCAN_SAMPLES) buf = new byte[0];
            }
        }
    }

    /**
     * 0.2.6.1: HEVC / Dolby Vision formats without colour info get primaries, range and transfer from the SPS VUI in the
     * codec configuration (what the decoder will see anyway). Values the container gave are kept; nothing is invented.
     */
    public static Format fillColor(Format f) {
        if (f == null || !(MimeTypes.VIDEO_H265.equals(f.sampleMimeType) || MimeTypes.VIDEO_DOLBY_VISION.equals(f.sampleMimeType))) return f;
        ColorInfo ci = f.colorInfo;
        if (ci != null && ci.colorSpace != Format.NO_VALUE && ci.colorTransfer != Format.NO_VALUE && ci.colorRange != Format.NO_VALUE) return f;
        if (f.initializationData == null || f.initializationData.isEmpty()) return f;
        int[] c = spsColour(f.initializationData.get(0));
        if (c == null) return f;
        int cs = ci != null && ci.colorSpace != Format.NO_VALUE ? ci.colorSpace : c[0];
        int cr = ci != null && ci.colorRange != Format.NO_VALUE ? ci.colorRange : c[1];
        int ct = ci != null && ci.colorTransfer != Format.NO_VALUE ? ci.colorTransfer : c[2];
        if (ci != null && cs == ci.colorSpace && cr == ci.colorRange && ct == ci.colorTransfer) return f;
        if (cs == Format.NO_VALUE && cr == Format.NO_VALUE && ct == Format.NO_VALUE) return f;
        ColorInfo.Builder b = ci != null ? ci.buildUpon() : new ColorInfo.Builder().setLumaBitdepth(c[3]).setChromaBitdepth(c[4]);
        return f.buildUpon().setColorInfo(b.setColorSpace(cs).setColorRange(cr).setColorTransfer(ct).build()).build();
    }

    /** {colorSpace, colorRange, colorTransfer, lumaBits, chromaBits} from the first SPS in an Annex B codec config, or null. */
    public static int[] spsColour(byte[] csd) {
        if (csd == null || csd.length < 8) return null;
        boolean[] prefix = new boolean[3];
        int pos = NalUnitUtil.findNalUnit(csd, 0, csd.length, prefix);
        while (pos < csd.length) {
            int next = NalUnitUtil.findNalUnit(csd, pos + 3, csd.length, new boolean[3]);
            if (pos + 4 < csd.length && NalUnitUtil.getH265NalUnitType(csd, pos) == NalUnitUtil.H265_NAL_UNIT_TYPE_SPS) {
                try {
                    NalUnitUtil.H265SpsData sps = NalUnitUtil.parseH265SpsNalUnit(csd, pos + 3, next, null);
                    return new int[]{sps.colorSpace, sps.colorRange, sps.colorTransfer, sps.bitDepthLumaMinus8 + 8, sps.bitDepthChromaMinus8 + 8};
                } catch (RuntimeException e) { return null; }
            }
            pos = next;
        }
        return null;
    }

    public static final int FPS_SAMPLES = 49;
    /** 0.4.7: the re-check looks at frames spanning this long (up to {@link #FPS_MAX} frames). */
    public static final long FPS_CHECK_US = 2_000_000L;
    public static final int FPS_MAX = 720;
    private static final float[] STD_FPS = {23.976f, 24f, 25f, 29.97f, 30f, 47.952f, 48f, 50f, 59.94f, 60f, 100f, 119.88f, 120f};
    /** Exact frame durations in µs of {@link #STD_FPS} (the NTSC rates are N x 1000/1001). */
    private static final double[] STD_PERIOD_US = {1001e6 / 24000, 1e6 / 24, 1e6 / 25, 1001e6 / 30000, 1e6 / 30, 1001e6 / 48000, 1e6 / 48, 1e6 / 50,
        1001e6 / 60000, 1e6 / 60, 1e6 / 100, 1001e6 / 120000, 1e6 / 120};
    /** 0.4.7: container times rounded (or truncated) to whole milliseconds are off by less than 1 ms each. */
    public static final long FPS_ROUNDING_US = 1050;

    /** Nearest standard rate within {@code tol} (relative), or 0. */
    public static float snapStd(float fps, float tol) {
        float best = 0, bestErr = tol;
        for (float std : STD_FPS) { float err = Math.abs(fps - std) / std; if (err < bestErr) { bestErr = err; best = std; } }
        return best;
    }

    private static float snapOr(float fps) { float s = snapStd(fps, 0.0005f); return s > 0 ? s : fps; }

    /**
     * 0.2.6.1: frame rate from sample presentation times (any order: B-frames arrive in decode order). 0 if unclear.
     * 0.4.7: first a lattice fit: a standard rate fits when every time lies on its frame grid (one frame per slot, gaps
     * allowed) within the millisecond rounding of the container ({@link #FPS_ROUNDING_US}); the lowest fitting rate wins
     * (24 fps material also fits 48), and between a rate and its 1000/1001 sibling the smaller deviation wins (the 2-second
     * re-check makes that unambiguous). Without a fit (variable rate, damaged times) the 0.2.7.1 slot estimate as before.
     */
    public static float estimateFps(long[] t, int n) {
        if (n < 8) return 0;
        long[] s = java.util.Arrays.copyOf(t, n);
        java.util.Arrays.sort(s);
        int u = 1;
        for (int i = 1; i < n; i++) if (s[i] != s[u - 1]) s[u++] = s[i];
        if (u < 8) return 0;
        float fit = fitStd(s, u);
        if (fit > 0) return fit;
        long[] d = new long[u - 1];
        for (int i = 1; i < u; i++) d[i - 1] = s[i] - s[i - 1];
        long[] sd = d.clone();
        java.util.Arrays.sort(sd);
        long med = sd[sd.length / 2];
        if (med <= 0) return 0;
        int regular = 0;
        for (long x : d) { // 0.2.6.3: a gap of whole frames (frame not yet seen in decode order) is regular too
            long k = Math.round((double) x / med);
            if (k >= 1 && k <= 4 && Math.abs(x - k * med) <= Math.max(1500, k * med / 20)) regular++;
        }
        if (regular < d.length * 0.8) return 0; // variable frame rate or gaps: leave it to the system
        long span = s[u - 1] - s[0];
        long slots = 0;
        for (long x : d) slots += Math.max(1, Math.round((double) x / med));
        float fps = (float) (slots * 1e6 / span);
        float best = snapStd(fps, 0.002f);
        if (best > 0) return best;
        return fps > 5 && fps < 241 ? fps : 0;
    }

    /** 0.4.7: the lattice fit of {@link #estimateFps} over sorted, distinct times s[0, u); 0 when no standard rate fits. */
    static float fitStd(long[] s, int u) {
        int lowest = -1;
        double[] range = new double[STD_FPS.length];
        for (int j = 0; j < STD_FPS.length; j++) {
            double p = STD_PERIOD_US[j], mn = Double.MAX_VALUE, mx = -Double.MAX_VALUE;
            long prevK = -1, maxK = 0;
            boolean ok = true;
            for (int i = 0; i < u && ok; i++) {
                double x = s[i] - s[0];
                long k = Math.round(x / p);
                if (k == prevK) ok = false; // two frames in one slot: slower than the material
                prevK = k; maxK = k;
                double r = x - k * p;
                if (r < mn) mn = r;
                if (r > mx) mx = r;
                if (mx - mn > FPS_ROUNDING_US) ok = false;
            }
            if (ok && maxK + 1 > 3L * u) ok = false; // fewer than a third of the slots used: not this grid
            range[j] = ok ? mx - mn : -1;
            if (ok && lowest < 0) lowest = j;
        }
        if (lowest < 0) return 0;
        int best = lowest;
        for (int j = lowest + 1; j < STD_FPS.length; j++) // the 1000/1001 sibling (23.976 / 24 ...), never 2x
            if (range[j] >= 0 && STD_FPS[j] < STD_FPS[lowest] * 1.01f && range[j] < range[best]) best = j;
        return STD_FPS[best];
    }

    // ------------------------------------------------------------------ bitstream scanning (pure)

    /** HEVC access unit in Annex B (TS) or 4-byte length-prefixed (MKV/MP4) form. */
    public static void scanHevc(byte[] b, int len, Result r) {
        len = Math.min(len, b.length);
        boolean annexB = len >= 4 && b[0] == 0 && b[1] == 0 && (b[2] == 1 || (b[2] == 0 && b[3] == 1));
        if (annexB) scanAnnexB(b, 0, len, r);
        else {
            int p = 0;
            while (p + 4 <= len) {
                int n = ((b[p] & 0xFF) << 24) | ((b[p + 1] & 0xFF) << 16) | ((b[p + 2] & 0xFF) << 8) | (b[p + 3] & 0xFF);
                if (n <= 0 || n > len - p - 4) { if (n > 0) hevcNal(b, p + 4, len, r); break; }
                hevcNal(b, p + 4, p + 4 + n, r);
                p += 4 + n;
            }
        }
    }

    /** Index of the first 00 00 01 start code, or len. */
    static int firstStartCode(byte[] b, int len) {
        for (int i = 0; i + 2 < Math.min(len, b.length); i++) if (b[i] == 0 && b[i + 1] == 0 && b[i + 2] == 1) return i;
        return len;
    }

    static void scanAnnexB(byte[] b, int from, int len, Result r) {
        len = Math.min(len, b.length);
        {
            int i = from;
            while (i + 3 < len) {
                if (b[i] == 0 && b[i + 1] == 0 && b[i + 2] == 1) {
                    int s = i + 3, e = s;
                    while (e + 2 < len && !(b[e] == 0 && b[e + 1] == 0 && (b[e + 2] == 1 || b[e + 2] == 0))) e++;
                    if (e + 2 >= len) e = len;
                    hevcNal(b, s, e, r);
                    i = e;
                } else i++;
            }
        }
    }

    private static void hevcNal(byte[] b, int s, int e, Result r) {
        if (e - s < 2) return;
        int type = (b[s] >> 1) & 0x3F;
        if (type == 62) {
            r.dvRpu = true;
            if (r.rpuProfile < 0) {
                r.rpuProfile = DvCompat.rpuProfile(b, s, e);
                if (r.rpuProfile == 7) r.rpu81 = DvRpu.convertNal(b, s, e, null) != null; // 0.3.0
            }
        }
        else if (type == 63) r.dvEl = true;
        else if (type == 39 && !r.hdr10plus) { // prefix SEI
            byte[] p = unescape(b, s + 2, Math.min(e, s + 2 + 512));
            int i = 0;
            while (i < p.length && (p[i] & 0xFF) != 0x80) {
                int pt = 0, ps = 0;
                while (i < p.length && (p[i] & 0xFF) == 0xFF) { pt += 255; i++; }
                if (i >= p.length) return;
                pt += p[i++] & 0xFF;
                while (i < p.length && (p[i] & 0xFF) == 0xFF) { ps += 255; i++; }
                if (i >= p.length) return;
                ps += p[i++] & 0xFF;
                if (pt == 4 && isHdr10PlusT35(p, i, Math.min(p.length, i + ps))) { r.hdr10plus = true; return; }
                i += ps;
            }
        }
    }

    /** ITU-T T.35: country 0xB5, provider 0x003C (Samsung), oriented code 0x0001, application id 4 = HDR10+. */
    public static boolean isHdr10PlusT35(byte[] p, int i, int end) {
        if (end - i < 6) return false;
        return (p[i] & 0xFF) == 0xB5 && (p[i + 1] & 0xFF) == 0x00 && (p[i + 2] & 0xFF) == 0x3C
            && (p[i + 3] & 0xFF) == 0x00 && (p[i + 4] & 0xFF) == 0x01 && (p[i + 5] & 0xFF) == 0x04;
    }

    /** Removes emulation prevention bytes (00 00 03). */
    static byte[] unescape(byte[] b, int s, int e) {
        byte[] o = new byte[Math.max(0, e - s)];
        int n = 0, zeros = 0;
        for (int i = s; i < e; i++) {
            int v = b[i] & 0xFF;
            if (zeros >= 2 && v == 3) { zeros = 0; continue; }
            o[n++] = (byte) v;
            zeros = v == 0 ? zeros + 1 : 0;
        }
        return java.util.Arrays.copyOf(o, n);
    }

    /** AV1 temporal unit (low-overhead OBU format): metadata OBU type 4 (ITU-T T.35) with the HDR10+ header. */
    public static void scanAv1(byte[] b, int len, Result r) {
        len = Math.min(len, b.length);
        int p = 0;
        while (p < len && !r.hdr10plus) {
            int h = b[p] & 0xFF;
            int type = (h >> 3) & 0xF;
            boolean ext = (h & 4) != 0, hasSize = (h & 2) != 0;
            int q = p + 1 + (ext ? 1 : 0);
            long size;
            if (hasSize) {
                long v = 0; int shift = 0;
                while (q < len) { int c = b[q++] & 0xFF; v |= (long) (c & 0x7F) << shift; shift += 7; if ((c & 0x80) == 0 || shift > 56) break; }
                size = v;
            } else size = len - q;
            if (size < 0 || q + size > len) return;
            if (type == 5) { // OBU_METADATA
                int m = q; long mt = 0; int shift = 0;
                while (m < q + size) { int c = b[m++] & 0xFF; mt |= (long) (c & 0x7F) << shift; shift += 7; if ((c & 0x80) == 0) break; }
                if (mt == 4 && isHdr10PlusT35(b, m, (int) (q + size))) r.hdr10plus = true;
            }
            p = (int) (q + size);
        }
    }
}
