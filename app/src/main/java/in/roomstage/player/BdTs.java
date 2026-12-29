// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import android.util.SparseArray;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.ParserException;
import androidx.media3.common.util.ParsableBitArray;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.common.util.TimestampAdjuster;
import androidx.media3.extractor.Ac3Util;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.TrackOutput;
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory;
import androidx.media3.extractor.ts.ElementaryStreamReader;
import androidx.media3.extractor.ts.PesReader;
import androidx.media3.extractor.ts.TsExtractor;
import androidx.media3.extractor.ts.TsPayloadReader;
import java.util.ArrayList;

/**
 * Blu-ray / AVCHD (.m2ts) audio support for Media3 1.9.0's TsExtractor (0.2.3). Used ONLY for files that AppDataSource
 * detected as 192-byte-packet streams; every other file keeps Media3's stock readers.
 *
 * Measured on a real BD clip (TrueHD+Atmos 7.1 with AC-3 core, E-AC-3+Atmos 7.1) with Media3's own classes:
 *  1. Media3 passes the PMT stream types 0x83 (TrueHD) and 0x84 (BD E-AC-3) to the payload reader factory; the
 *     default factory does not know them and returns null, so both audio streams are ignored (video without sound,
 *     once the 192-byte packets are handled by AppDataSource).
 *  2. The obvious fix — routing them to Media3's Ac3Reader (their registration descriptor says "AC-3") — fails:
 *     on the TrueHD PID Ac3Reader scans TrueHD bytes for AC-3 sync words (~9 bogus frames with random formats in 3 s,
 *     then an ArrayIndexOutOfBoundsException in Ac3Util at 3.25 s and, past that, an endless loop in consume());
 *     on the E-AC-3 PID (BD DD+ 7.1 = AC-3 5.1 core frame + E-AC-3 dependent frame) it emits the two frames as
 *     separate samples and switches the track format on every frame (3626 format changes in 58 s).
 *  3. Stream type 0x80 (BD LPCM) is the same number as Media3's DC2_H262 (MPEG-2 video) and would be parsed as video.
 *
 * DolbyReader below replaces Ac3Reader for these streams: it outputs TrueHD (grouped 16 access units per sample exactly
 * like Media3's TrueHdSampleRechunker does for MKV/MP4) and ignores the embedded AC-3 core; for AC-3/E-AC-3 it merges
 * each independent frame with its dependent frames into one access unit (as MKV/MP4 store them), so the decoder sees one
 * stable 7.1 format. Every frame is validated; garbage is dropped and counted, never thrown. All readers built here are
 * additionally wrapped in {@link Guarded}: if a reader still throws, only that stream stops — the file keeps playing.
 *
 * Extractor (loading) thread only. Nothing here runs on the audio thread.
 */
public final class BdTs {
    private BdTs() {}

    // Blu-ray stream types (not all known to Media3)
    public static final int ST_BD_LPCM = 0x80, ST_BD_TRUEHD = 0x83, ST_BD_EAC3 = 0x84,
        ST_BD_DTSHD_HR = 0x85, ST_BD_DTSHD_MA = 0x86, ST_BD_EAC3_SEC = 0xA1, ST_BD_DTSHD_SEC = 0xA2,
        /** 0.2.5: SMPTE VC-1 video (older Blu-rays). Media3 has no TS reader for it; this one supplies the track (decoding needs a VC-1 decoder, see 0.2.7). */
        ST_BD_VC1 = 0xEA;

    /** Payload reader factory for 192-byte-packet (BD/AVCHD) files. */
    public static final class PayloadReaderFactory implements TsPayloadReader.Factory {
        private final DefaultTsPayloadReaderFactory d =
            new DefaultTsPayloadReaderFactory(DefaultTsPayloadReaderFactory.FLAG_ENABLE_HDMV_DTS_AUDIO_STREAMS);

        @Override public SparseArray<TsPayloadReader> createInitialPayloadReaders() { return d.createInitialPayloadReaders(); }

        @Override
        public TsPayloadReader createPayloadReader(int streamType, TsPayloadReader.EsInfo es) {
            switch (streamType) {
                case TsExtractor.TS_STREAM_TYPE_AC3:     // TrueHD and E-AC-3 PIDs arrive here (registration "AC-3")
                case TsExtractor.TS_STREAM_TYPE_E_AC3:
                case ST_BD_TRUEHD:
                case ST_BD_EAC3:
                case ST_BD_EAC3_SEC:
                    return new Guarded(new PesReader(new DolbyReader(es.language, es.getRoleFlags())));
                case ST_BD_DTSHD_HR:
                case ST_BD_DTSHD_MA:
                case ST_BD_DTSHD_SEC:
                    return guard(d.createPayloadReader(TsExtractor.TS_STREAM_TYPE_DTS_HD, es));
                case TsExtractor.TS_STREAM_TYPE_HDMV_DTS:
                case TsExtractor.TS_STREAM_TYPE_DTS:
                case TsExtractor.TS_STREAM_TYPE_DTS_HD:
                case TsExtractor.TS_STREAM_TYPE_MPA:
                case TsExtractor.TS_STREAM_TYPE_MPA_LSF:
                case TsExtractor.TS_STREAM_TYPE_AAC_ADTS:
                case TsExtractor.TS_STREAM_TYPE_AAC_LATM:
                    return guard(d.createPayloadReader(streamType, es));
                case ST_BD_VC1:
                    return new Guarded(new PesReader(new Vc1Reader()));
                case ST_BD_LPCM: // == DC2_H262 in Media3; on Blu-ray this is LPCM audio (not supported) -> ignore, never parse as video
                    return null;
                case TsExtractor.TS_STREAM_TYPE_H265:
                case 0x06: { // 0.2.6: UHD Blu-ray Dolby Vision. The enhancement layer is its own PID (normally 0x1015) with a
                    // DOVI video stream descriptor whose bl_present_flag is 0 -> skip it; the base layer stays plain HDR10 HEVC.
                    int[] dv = dovi(es.descriptorBytes);
                    if (dv != null) {
                        String s = "Dolby Vision profile " + dv[0] + " level " + dv[1] + (dv[4] == 1 ? " base layer" : " enhancement layer");
                        VideoProbe.Result r = VideoProbe.current;
                        if (dv[4] == 0) s += " (skipped, HDR10 base layer plays)";
                        if (r.bdDovi == null || !r.bdDovi.contains(s)) r.bdDovi = (r.bdDovi == null ? "" : r.bdDovi + "; ") + s;
                        if (dv[4] == 0) return null;
                    }
                    return d.createPayloadReader(streamType, es);
                }
                default:
                    return d.createPayloadReader(streamType, es);
            }
        }

        private static TsPayloadReader guard(TsPayloadReader r) { return r == null ? null : new Guarded(r); }
    }

    /**
     * 0.2.6: DOVI video stream descriptor (tag 0xB0) in the PMT ES info:
     * dv_version_major(8) dv_version_minor(8) dv_profile(7) dv_level(6) rpu_present(1) el_present(1) bl_present(1) ...
     * @return {profile, level, rpu, el, bl} or null if absent.
     */
    public static int[] dovi(byte[] d) {
        if (d == null) return null;
        int i = 0;
        while (i + 2 <= d.length) {
            int tag = d[i] & 0xFF, len = d[i + 1] & 0xFF;
            if (i + 2 + len > d.length) return null;
            if (tag == 0xB0 && len >= 4) {
                int b0 = d[i + 4] & 0xFF, b1 = d[i + 5] & 0xFF;
                return new int[]{b0 >> 1, ((b0 & 1) << 5) | (b1 >> 3), (b1 >> 2) & 1, (b1 >> 1) & 1, b1 & 1};
            }
            i += 2 + len;
        }
        return null;
    }

    /** Wraps a payload reader; if it throws, that stream is dropped (counted) instead of failing the whole file. */
    public static final class Guarded implements TsPayloadReader {
        public static volatile int failures;
        private final TsPayloadReader r;
        private boolean failed;

        public Guarded(TsPayloadReader r) { this.r = r; }

        @Override public void init(TimestampAdjuster t, ExtractorOutput o, TrackIdGenerator g) { r.init(t, o, g); }

        @Override public void seek() {
            if (failed) return;
            try { r.seek(); } catch (RuntimeException e) { fail(); }
        }

        @Override public void consume(ParsableByteArray data, int flags) {
            if (!failed) {
                try { r.consume(data, flags); return; } catch (RuntimeException | ParserException e) { fail(); }
            }
            data.setPosition(data.limit());
        }

        public boolean failed() { return failed; }

        private void fail() { failed = true; failures++; }
    }

    /**
     * 0.2.5 SMPTE VC-1 (advanced profile) reader for BD stream type 0xEA. Each PES payload (with its PTS) is one access unit
     * in decode order, kept byte-for-byte with its start codes (sequence header 0x0F, entry point 0x0E, frame 0x0D, field,
     * slice), which both FFmpeg's vc1 decoder and Android VC-1 decoders accept. A PES without a PTS is appended to the
     * previous unit. Output starts at the first unit carrying a sequence header (also after a seek); units with an entry
     * point are keyframes. Format: video/wvc1, size and pixel aspect from the sequence header, initialization data = the
     * sequence header + entry point bytes (csd-0 / FFmpeg extradata).
     */
    public static final class Vc1Reader implements ElementaryStreamReader {
        private TrackOutput out;
        private String formatId;
        private Format format;
        private byte[] pes = new byte[1 << 16], pending = new byte[1 << 16];
        private int pesLen, pendingLen;
        private long pesTimeUs = C.TIME_UNSET, pendingTimeUs = C.TIME_UNSET;
        private boolean synced;
        public int samplesOut, formatsOut, dropped;
        private final ParsableByteArray wrap = new ParsableByteArray();
        private static final int[][] PAR = {{1, 1}, {1, 1}, {12, 11}, {10, 11}, {16, 11}, {40, 33}, {24, 11}, {20, 11}, {32, 11}, {80, 33},
            {18, 11}, {15, 11}, {64, 33}, {160, 99}};

        @Override public void seek() { pesLen = pendingLen = 0; pesTimeUs = pendingTimeUs = C.TIME_UNSET; synced = false; }

        @Override public void createTracks(ExtractorOutput o, TsPayloadReader.TrackIdGenerator g) {
            g.generateNewId();
            formatId = g.getFormatId();
            out = o.track(g.getTrackId(), C.TRACK_TYPE_VIDEO);
        }

        @Override public void packetStarted(long timeUs, int flags) { pesLen = 0; pesTimeUs = timeUs; }

        @Override public void consume(ParsableByteArray data) {
            int n = data.bytesLeft();
            if (pesLen + n > pes.length) pes = java.util.Arrays.copyOf(pes, Math.max(pes.length * 2, pesLen + n));
            data.readBytes(pes, pesLen, n);
            pesLen += n;
        }

        @Override public void packetFinished(boolean isEndOfInput) {
            if (pesLen > 0) {
                if (pesTimeUs == C.TIME_UNSET && pendingLen > 0) append(pes, pesLen);
                else { emit(); pendingLen = 0; append(pes, pesLen); pendingTimeUs = pesTimeUs; }
            }
            pesLen = 0;
            pesTimeUs = C.TIME_UNSET;
            if (isEndOfInput) { emit(); pendingLen = 0; }
        }

        private void append(byte[] b, int n) {
            if (pendingLen + n > pending.length) pending = java.util.Arrays.copyOf(pending, Math.max(pending.length * 2, pendingLen + n));
            System.arraycopy(b, 0, pending, pendingLen, n);
            pendingLen += n;
        }

        private void emit() {
            if (pendingLen == 0) return;
            if (pendingTimeUs == C.TIME_UNSET) { dropped++; return; }
            int seq = find(pending, pendingLen, 0x0F), entry = find(pending, pendingLen, 0x0E);
            if (seq >= 0) {
                int end = firstFrameCode(pending, pendingLen, seq + 4);
                Format f = parseSequenceHeader(pending, seq, end);
                // entry points repeat with changing flags/HRD bytes -> only a new size or pixel aspect is a new format
                if (f != null && (format == null || f.width != format.width || f.height != format.height || f.pixelWidthHeightRatio != format.pixelWidthHeightRatio)) {
                    format = f;
                    out.format(f);
                    formatsOut++;
                }
                if (f != null) synced = true;
            }
            if (!synced || format == null) { dropped++; return; }
            wrap.reset(pending, pendingLen);
            out.sampleData(wrap, pendingLen);
            out.sampleMetadata(pendingTimeUs, entry >= 0 || seq >= 0 ? C.BUFFER_FLAG_KEY_FRAME : 0, pendingLen, 0, null);
            samplesOut++;
        }

        /** Offset of start code 00 00 01 [code], or -1. */
        static int find(byte[] b, int n, int code) {
            for (int i = 0; i + 3 < n; i++) if (b[i] == 0 && b[i + 1] == 0 && b[i + 2] == 1 && (b[i + 3] & 0xFF) == code) return i;
            return -1;
        }

        /** First start code at/after from that is not a sequence header / entry point / user data (= start of picture data). */
        static int firstFrameCode(byte[] b, int n, int from) {
            for (int i = from; i + 3 < n; i++) {
                if (b[i] == 0 && b[i + 1] == 0 && b[i + 2] == 1) {
                    int c = b[i + 3] & 0xFF;
                    if (c != 0x0E && c != 0x0F && c != 0x1E && c != 0x1F) return i;
                }
            }
            return n;
        }

        Format parseSequenceHeader(byte[] b, int seq, int end) {
            if (end - seq < 10) return null;
            ParsableBitArray bits = new ParsableBitArray(java.util.Arrays.copyOfRange(b, seq + 4, end));
            try {
                if (bits.readBits(2) != 3) return null; // advanced profile only (BD)
                bits.skipBits(3 + 2 + 3 + 5 + 1);       // level, colordiff, frmrtq, bitrtq, postproc
                int w = (bits.readBits(12) + 1) * 2, h = (bits.readBits(12) + 1) * 2;
                bits.skipBits(1 + 1 + 1 + 1 + 1 + 1);   // pulldown, interlace, tfcntr, finterp, reserved, psf
                float par = 1f;
                if (bits.readBit()) {                    // display extension
                    bits.skipBits(14 + 14);
                    if (bits.readBit()) {
                        int ar = bits.readBits(4);
                        if (ar == 15) { int ah = bits.readBits(8), av = bits.readBits(8); if (ah > 0 && av > 0) par = ah / (float) av; }
                        else if (ar > 0 && ar < PAR.length) par = PAR[ar][0] / (float) PAR[ar][1];
                    }
                }
                if (w < 16 || h < 16 || w > 4096 || h > 4096) return null;
                byte[] csd = java.util.Arrays.copyOfRange(b, seq, end);
                return new Format.Builder().setId(formatId).setContainerMimeType(MimeTypes.VIDEO_MP2T).setSampleMimeType(MimeTypes.VIDEO_VC1)
                    .setWidth(w).setHeight(h).setPixelWidthHeightRatio(par).setInitializationData(java.util.Collections.singletonList(csd)).build();
            } catch (RuntimeException e) {
                return null;
            }
        }
    }

    /**
     * AC-3 / E-AC-3 / TrueHD reader for BD PIDs. Content-adaptive: a PID whose PES payloads are TrueHD access units is
     * TrueHD (the interleaved AC-3 core is ignored); otherwise frames are parsed as AC-3/E-AC-3.
     */
    public static final class DolbyReader implements ElementaryStreamReader {
        static final int MODE_PROBE = 0, MODE_DOLBY = 1, MODE_TRUEHD = 2;
        /** PES packets held back while deciding (the BD TrueHD PID interleaves one AC-3 core frame per ~38 TrueHD access
         *  units, measured: TrueHD shows in the 2nd PES). A wrong "Dolby" decision on a TrueHD PID still plays (AC-3 core). */
        static final int PROBE_MAX_PES = 8;
        private static final int[] THD_CH = {2, 1, 1, 2, 2, 2, 2, 1, 1, 2, 2, 1, 1};

        // Channel positions (for counting merged AC-3 + dependent E-AC-3 channels)
        private static final int L = 1, C_ = 1 << 1, R = 1 << 2, LS = 1 << 3, RS = 1 << 4, LC = 1 << 5, RC = 1 << 6,
            LRS = 1 << 7, RRS = 1 << 8, CS = 1 << 9, TS = 1 << 10, LSD = 1 << 11, RSD = 1 << 12, LW = 1 << 13,
            RW = 1 << 14, VHL = 1 << 15, VHR = 1 << 16, VHC = 1 << 17, LTS = 1 << 18, RTS = 1 << 19, LFE2 = 1 << 20,
            LFE = 1 << 21;
        private static final int[] ACMOD = {L | R, C_, L | R, L | C_ | R, L | R | CS, L | C_ | R | CS, L | R | LS | RS, L | C_ | R | LS | RS};
        private static final int[] CHANMAP = {L, C_, R, LS, RS, LC | RC, LRS | RRS, CS, TS, LSD | RSD, LW | RW, VHL | VHR, VHC, LTS | RTS, LFE2, LFE};

        private final String language;
        private final int roleFlags;
        private TrackOutput out;
        private String formatId;
        private Format format;
        int mode = MODE_PROBE;

        private byte[] pes = new byte[8192];
        private int pesLen;
        private long pesTimeUs = C.TIME_UNSET;
        private final ArrayList<byte[]> queue = new ArrayList<>();
        private final ArrayList<Long> queueTime = new ArrayList<>();

        // AC-3 / E-AC-3 access unit being assembled
        private byte[] au = new byte[8192];
        private int auLen, auSamples, auRate, auPositions;
        private boolean auHasDependent, skipDependents;
        private String auMime;
        private long auTimeUs = C.TIME_UNSET, nextTimeUs = C.TIME_UNSET;

        // TrueHD rechunking
        private byte[] chunk = new byte[32768];
        private int chunkLen, chunkAus, thdRate, thdChannels;
        private long chunkTimeUs;
        private boolean thdSynced;
        private double thdNextUs = C.TIME_UNSET, thdAuUs = 1e6 * 40 / 48000;

        private final ParsableByteArray wrap = new ParsableByteArray();
        private final ParsableBitArray bits = new ParsableBitArray();

        /** Diagnostics: invalid / unusable frames dropped. */
        public int dropped;
        public int samplesOut, formatsOut;

        public DolbyReader(String language, int roleFlags) { this.language = language; this.roleFlags = roleFlags; }

        @Override public void seek() {
            pesLen = 0;
            pesTimeUs = C.TIME_UNSET;
            queue.clear(); queueTime.clear();
            auLen = 0; auTimeUs = C.TIME_UNSET; nextTimeUs = C.TIME_UNSET; skipDependents = false;
            chunkLen = chunkAus = 0; thdSynced = false; thdNextUs = C.TIME_UNSET;
        }

        @Override public void createTracks(ExtractorOutput o, TsPayloadReader.TrackIdGenerator g) {
            g.generateNewId();
            formatId = g.getFormatId();
            out = o.track(g.getTrackId(), C.TRACK_TYPE_AUDIO);
        }

        @Override public void packetStarted(long timeUs, int flags) { pesLen = 0; pesTimeUs = timeUs; }

        @Override public void consume(ParsableByteArray data) {
            int n = data.bytesLeft();
            if (pesLen + n > pes.length) pes = java.util.Arrays.copyOf(pes, Math.max(pes.length * 2, pesLen + n));
            data.readBytes(pes, pesLen, n);
            pesLen += n;
        }

        @Override public void packetFinished(boolean isEndOfInput) {
            if (pesLen > 0) onPes(pes, pesLen, pesTimeUs);
            pesLen = 0;
            pesTimeUs = C.TIME_UNSET;
            if (isEndOfInput) flush();
        }

        /** Emits everything still pending (end of input). */
        void flush() {
            if (mode == MODE_PROBE && !queue.isEmpty()) decideDolby();
            emitAu();
            if (chunkAus > 0) emitChunk();
        }

        void onPes(byte[] b, int n, long t) {
            boolean dolby = n >= 2 && (b[0] & 0xFF) == 0x0B && (b[1] & 0xFF) == 0x77;
            if (mode == MODE_PROBE) {
                if (!dolby && tilesTrueHd(b, n)) {
                    mode = MODE_TRUEHD;
                    queue.clear(); queueTime.clear(); // AC-3 core frames of the TrueHD PID: not used
                    trueHd(b, n, t);
                    return;
                }
                if (!dolby) { dropped++; return; }
                queue.add(java.util.Arrays.copyOf(b, n));
                queueTime.add(t);
                if (queue.size() >= PROBE_MAX_PES) decideDolby();
                return;
            }
            if (mode == MODE_TRUEHD) {
                if (!dolby) trueHd(b, n, t); // AC-3 core interleaved in the TrueHD PID is ignored
                return;
            }
            if (dolby) dolbyPes(b, n, t); else dropped++;
        }

        private void decideDolby() {
            mode = MODE_DOLBY;
            for (int i = 0; i < queue.size(); i++) { byte[] q = queue.get(i); dolbyPes(q, q.length, queueTime.get(i)); }
            queue.clear(); queueTime.clear();
        }

        /** True if b[0..n) is exactly a sequence of plausible TrueHD access units. */
        static boolean tilesTrueHd(byte[] b, int n) {
            int o = 0, count = 0;
            while (o + 4 <= n) {
                int len = (((b[o] & 0x0F) << 8) | (b[o + 1] & 0xFF)) * 2;
                if (len < 4 || o + len > n) return false;
                o += len; count++;
            }
            return count > 0 && o == n;
        }

        // ---------------------------------------------------------------- AC-3 / E-AC-3
        private void dolbyPes(byte[] b, int n, long t) {
            int o = 0;
            boolean first = true;
            while (o + 8 <= n) {
                if ((b[o] & 0xFF) != 0x0B || (b[o + 1] & 0xFF) != 0x77) { dropped++; return; }
                Ac3Util.SyncFrameInfo fi;
                try {
                    bits.reset(b, n);
                    bits.setPosition(o * 8);
                    fi = Ac3Util.parseAc3SyncframeInfo(bits);
                } catch (RuntimeException e) { dropped++; return; }
                int fs = fi.frameSize;
                if (fs < 8 || o + fs > n || fi.sampleRate <= 0 || fi.channelCount <= 0 || fi.sampleCount <= 0 || fi.mimeType == null) {
                    dropped++; return;
                }
                boolean eac3 = ((b[o + 5] & 0xFF) >> 3) > 10;
                int strmtyp = eac3 ? (b[o + 2] & 0xFF) >> 6 : 0;
                int substream = eac3 ? ((b[o + 2] & 0xFF) >> 3) & 7 : 0;
                long ft = first ? t : C.TIME_UNSET;
                first = false;
                if (strmtyp == 0 || strmtyp == 2) {          // independent (AC-3 is always independent)
                    if (substream != 0) { skipDependents = true; o += fs; continue; } // other programme: not used
                    skipDependents = false;
                    emitAu();
                    int pos = positions(b, o, n, eac3, false);
                    if (pos == 0) { dropped++; o += fs; skipDependents = true; continue; }
                    ensureAu(fs);
                    System.arraycopy(b, o, au, 0, fs);
                    auLen = fs;
                    auTimeUs = ft != C.TIME_UNSET ? ft : nextTimeUs;
                    auSamples = fi.sampleCount;
                    auRate = fi.sampleRate;
                    auMime = fi.mimeType;
                    auPositions = pos;
                    auHasDependent = false;
                } else if (strmtyp == 1) {                    // dependent: belongs to the current access unit
                    int pos = (!skipDependents && auLen > 0 && fi.sampleRate == auRate) ? positions(b, o, n, true, true) : 0;
                    if (pos != 0 && Integer.bitCount(auPositions | pos) <= 8) { // decoders output at most 7.1
                        ensureAu(auLen + fs);
                        System.arraycopy(b, o, au, auLen, fs);
                        auLen += fs;
                        auPositions |= pos;
                        auHasDependent = true;
                    } else {
                        dropped++;
                    }
                } else {
                    dropped++;
                }
                o += fs;
            }
        }

        private void ensureAu(int size) { if (size > au.length) au = java.util.Arrays.copyOf(au, Math.max(size, au.length * 2)); }

        private void emitAu() {
            if (auLen == 0) return;
            int len = auLen;
            auLen = 0;
            if (auTimeUs == C.TIME_UNSET) { dropped++; return; } // no timestamp yet (start / after seek): wait for a PTS
            String mime = auHasDependent ? MimeTypes.AUDIO_E_AC3 : auMime;
            int ch = Integer.bitCount(auPositions);
            maybeFormat(mime, ch, auRate);
            wrap.reset(au, len);
            out.sampleData(wrap, len);
            out.sampleMetadata(auTimeUs, C.BUFFER_FLAG_KEY_FRAME, len, 0, null);
            samplesOut++;
            nextTimeUs = auTimeUs + (long) auSamples * 1_000_000L / auRate;
            auTimeUs = C.TIME_UNSET;
        }

        /** Speaker positions coded in this frame (acmod/lfeon, or chanmap for dependent E-AC-3). 0 if unparseable. */
        private int positions(byte[] b, int o, int n, boolean eac3, boolean dependent) {
            try {
                bits.reset(b, n);
                if (!eac3) {
                    bits.setPosition(o * 8 + 48);      // after sync(16) crc1(16) fscod(2) frmsizecod(6) bsid(5) bsmod(3)
                    int acmod = bits.readBits(3);
                    if ((acmod & 1) != 0 && acmod != 1) bits.skipBits(2);
                    if ((acmod & 4) != 0) bits.skipBits(2);
                    if (acmod == 2) bits.skipBits(2);
                    return ACMOD[acmod] | (bits.readBit() ? LFE : 0);
                }
                bits.setPosition(o * 8 + 16);
                int strmtyp = bits.readBits(2);
                bits.skipBits(3 + 11);                 // substreamid, frmsiz
                bits.skipBits(2 + 2);                  // fscod, fscod2/numblkscod
                int acmod = bits.readBits(3);
                boolean lfe = bits.readBit();
                bits.skipBits(5 + 5);                  // bsid, dialnorm
                if (bits.readBit()) bits.skipBits(8);  // compre/compr
                if (acmod == 0) { bits.skipBits(5); if (bits.readBit()) bits.skipBits(8); }
                if (dependent && strmtyp == 1 && bits.readBit()) {
                    int map = bits.readBits(16), p = 0;
                    for (int i = 0; i < 16; i++) if ((map & (1 << (15 - i))) != 0) p |= CHANMAP[i];
                    return p;
                }
                return ACMOD[acmod] | (lfe ? LFE : 0);
            } catch (RuntimeException e) {
                return 0;
            }
        }

        // ---------------------------------------------------------------- TrueHD
        private void trueHd(byte[] b, int n, long t) {
            int o = 0;
            boolean first = true;
            while (o + 4 <= n) {
                int len = (((b[o] & 0x0F) << 8) | (b[o + 1] & 0xFF)) * 2;
                if (len < 4 || o + len > n) { dropped++; return; }
                double auT = first && t != C.TIME_UNSET ? t : thdNextUs;
                first = false;
                boolean major = len >= 12 && (b[o + 4] & 0xFF) == 0xF8 && (b[o + 5] & 0xFF) == 0x72
                    && (b[o + 6] & 0xFF) == 0x6F && (b[o + 7] & 0xFF) == 0xBA;
                if (major && !parseMajorSync(b, o + 8)) major = false;
                if (major) thdSynced = true;
                if (!thdSynced || auT == C.TIME_UNSET) { // wait for a major sync (decoder restart point) and a timestamp
                    if (auT != C.TIME_UNSET) thdNextUs = auT + thdAuUs;
                    o += len;
                    continue;
                }
                if (chunkAus == 0) chunkTimeUs = Math.round(auT);
                if (chunkLen + len > chunk.length) chunk = java.util.Arrays.copyOf(chunk, Math.max(chunk.length * 2, chunkLen + len));
                System.arraycopy(b, o, chunk, chunkLen, len);
                chunkLen += len;
                chunkAus++;
                thdNextUs = auT + thdAuUs;
                if (chunkAus >= Ac3Util.TRUEHD_RECHUNK_SAMPLE_COUNT) emitChunk();
                o += len;
            }
        }

        /** Parses rate and channel count after the F8726FBA format sync. False if invalid. */
        private boolean parseMajorSync(byte[] b, int p) {
            if (p + 4 > b.length) return false;
            int rateBits = (b[p] & 0xFF) >> 4;
            if (!(rateBits <= 2 || (rateBits >= 8 && rateBits <= 10))) return false;
            int base = (rateBits & 8) != 0 ? 44100 : 48000;
            int rate = base << (rateBits & 7);
            int v = ((b[p + 1] & 0xFF) << 16) | ((b[p + 2] & 0xFF) << 8) | (b[p + 3] & 0xFF);
            int arr1 = (v >> 15) & 0x1F, arr2 = v & 0x1FFF;
            int ch = count(arr2);
            if (ch == 0) ch = count(arr1);
            if (ch <= 0 || ch > 16) return false;
            thdRate = rate;
            thdChannels = Math.min(ch, 8); // decoders output at most the 8-channel presentation
            thdAuUs = 1e6 * 40 / base;     // one access unit = 40 samples at 48 / 44.1 kHz (scaled for higher rates)
            return true;
        }

        private static int count(int arrangement) {
            int c = 0;
            for (int i = 0; i < THD_CH.length; i++) if ((arrangement & (1 << i)) != 0) c += THD_CH[i];
            return c;
        }

        private void emitChunk() {
            int len = chunkLen;
            chunkLen = 0;
            chunkAus = 0;
            maybeFormat(MimeTypes.AUDIO_TRUEHD, thdChannels, thdRate);
            wrap.reset(chunk, len);
            out.sampleData(wrap, len);
            out.sampleMetadata(chunkTimeUs, C.BUFFER_FLAG_KEY_FRAME, len, 0, null);
            samplesOut++;
        }

        private void maybeFormat(String mime, int channels, int rate) {
            if (format != null && mime.equals(format.sampleMimeType) && format.channelCount == channels && format.sampleRate == rate) return;
            format = new Format.Builder()
                .setId(formatId)
                .setContainerMimeType(MimeTypes.VIDEO_MP2T)
                .setSampleMimeType(mime)
                .setChannelCount(channels)
                .setSampleRate(rate)
                .setLanguage(language)
                .setRoleFlags(roleFlags)
                .build();
            out.format(format);
            formatsOut++;
        }
    }
}
