// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import androidx.media3.common.C;
import androidx.media3.common.DataReader;
import androidx.media3.common.Format;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.extractor.TrackOutput;
import java.io.EOFException;
import java.io.IOException;

/**
 * 0.3.0 Dolby Vision profile 7 -> 8.1 on the fly (pure Media3 API, host-tested).
 *
 * A video track output that, once its format says so ({@link DvCompat.Info#to81}), rewrites every access unit before it
 * reaches the decoder: enhancement-layer NAL units (HEVC type 63) are removed and the RPU (type 62) is converted with
 * {@link DvRpu}. Base-layer NAL units are copied byte for byte, sample times and flags are unchanged. Any other format
 * passes straight through with no copy. Encrypted samples are never touched.
 *
 * 0.3.1: also fixes impossible Level 5 letterbox offsets ({@link DvRpu#l5Wrong}) in Dolby Vision tracks (profile 8/5, and
 * while converting 7 -> 8.1) when {@link DvCompat#fixL5} is on. For a track that is not converted, only the RPU NAL units
 * whose L5 is wrong are rewritten; every other byte, NAL unit and sample is unchanged, and the sample's own bytes are the
 * only ones looked at (no merging of bytes between samples, so TS behaves exactly as without this class).
 */
public final class DvConvert implements TrackOutput {
    private final TrackOutput d;
    private boolean on;
    /** 0.3.1: true = 7 -> 8.1 conversion; false with {@link #on} = L5 fix only. L5 mode and the picture size of the track. */
    private boolean to81;
    /** 0.3.2: Dolby Vision profile 8 played as plain HDR10: RPU NAL units removed ({@link DvCompat#stripDv}). */
    private boolean strip;
    private int l5Mode = DvRpu.L5_KEEP, fw, fh;
    /** False until the first format: bytes written before it (TS readers emit VPS/SPS/PPS before the format) are kept here
     *  so that, if the format turns conversion on, the first access unit is still complete. Flushed unchanged otherwise. */
    private boolean seenFormat;
    private byte[] buf = new byte[1 << 16];
    private int len;
    private final ParsableByteArray pba = new ParsableByteArray();

    /** Counters for the info overlay (whole file). */
    public static final class Stats {
        public volatile long samples, rpus, converted, kept, elDropped, elBytes, fel, mel;
        /** 0.3.1: RPUs whose L5 letterbox offsets were zeroed; the last original offsets (left, right, top, bottom) and picture size. */
        public volatile long l5Fixed;
        public volatile int l5Left, l5Right, l5Top, l5Bottom, width, height;
        /** 0.3.2 diagnostics: RPU NAL units that could not be read, RPUs carrying an L5 block, the largest L5 offsets seen
         *  (left, right, top, bottom), samples without a start code, RPUs removed (option), whether L5 was checked. */
        public volatile long rpuBad, l5Seen, noStart, stripped;
        public volatile int seenL, seenR, seenT, seenB;
        public volatile boolean l5Check, strip;
    }

    public static volatile Stats stats = new Stats();

    public DvConvert(TrackOutput d) { this.d = d; }

    public static boolean wants(Format f) { return f != null && f.customData instanceof DvCompat.Info && ((DvCompat.Info) f.customData).to81; }

    /** 0.3.1: a track going to the Dolby Vision decoder (declared, or found in the stream) whose L5 should be checked. */
    public static boolean wantsL5(Format f) {
        return f != null && DvCompat.fixL5 && f.width > 0 && f.height > 0
            && androidx.media3.common.MimeTypes.VIDEO_DOLBY_VISION.equals(f.sampleMimeType) // for the DV decoder only (an HEVC base layer is left as 0.3.0)
            // full-height pictures taller than 1200 rows (UHD 16:9) cannot get wrong disc offsets: they are left alone (no copy)
            && (f.height <= 1200 || f.width * 100L > f.height * 186L);
    }

    @Override public void format(Format f) {
        boolean c = wants(f), sp = !c && DvCompat.isStripped(f), l = !sp && wantsL5(f), w = c || l || sp;
        emitPending(pEnd);
        if (!w) flushRaw(); // bytes before the format go out in their original order, before it
        to81 = c;
        strip = sp;
        stats.l5Check = l; stats.strip = sp;
        l5Mode = l ? DvRpu.L5_AUTO : DvRpu.L5_KEEP;
        fw = f.width; fh = f.height;
        if (l || sp) { stats.width = fw; stats.height = fh; }
        on = w;
        seenFormat = true;
        d.format(f);
    }

    @Override public void durationUs(long durationUs) { d.durationUs(durationUs); }

    /** Seek / release: bytes of an unfinished sample are dropped (the extractor starts again at a sync sample). */
    public void reset() { len = 0; pending = false; pCrypto = null; }

    private boolean buffering() { return on || !seenFormat; }

    private void ensure(int n) { if (buf.length < len + n) buf = java.util.Arrays.copyOf(buf, Math.max(len + n, buf.length * 2)); }

    @Override
    public int sampleData(DataReader input, int length, boolean allowEndOfInput, int part) throws IOException {
        if (!buffering() || part != SAMPLE_DATA_PART_MAIN) { emitPending(pEnd); flushRaw(); return d.sampleData(input, length, allowEndOfInput, part); }
        ensure(length);
        int n = input.read(buf, len, length);
        if (n == C.RESULT_END_OF_INPUT) {
            if (allowEndOfInput) return C.RESULT_END_OF_INPUT;
            throw new EOFException();
        }
        len += n;
        return n;
    }

    @Override
    public void sampleData(ParsableByteArray data, int length, int part) {
        if (!buffering() || part != SAMPLE_DATA_PART_MAIN) { emitPending(pEnd); flushRaw(); d.sampleData(data, length, part); return; }
        ensure(length);
        data.readBytes(buf, len, length);
        len += length;
    }

    /*
     * One sample is kept back (the "pending" sample, always at buf[0, pEnd)) until the next sample's metadata (or the end of
     * the input) shows where it really ends. Reason: Media3's TS reader (H265Reader) closes an access unit at the first
     * non-VCL NAL unit after the slices, so the enhancement layer and the RPU that follow the base layer are left between
     * two samples, in no sample at all. Those "orphan" bytes belong to the pending access unit; when they hold the RPU it
     * is converted and kept with its own frame. MKV/MP4 have no orphan bytes: the output is the same, one sample later.
     */
    private boolean pending;
    private int pEnd, pFlags;
    private long pTime;
    private CryptoData pCrypto;

    @Override
    public void sampleMetadata(long timeUs, int flags, int size, int offset, CryptoData cryptoData) {
        VideoPath.Counters k = VideoPath.c; // 0.4.7: per-stage frame counters
        k.dvIn++;
        if (!on) { if (!seenFormat) k.dvBeforeFormat++; else k.dvOff++; flushRaw(); d.sampleMetadata(timeUs, flags, size, offset, cryptoData); return; }
        int start = len - offset - size; // bytes between the pending sample and `start` are orphans (see above)
        if (start < (pending ? pEnd : 0) || size < 0 || offset < 0) { // not what this class expects: hand everything over unchanged
            k.dvMismatch++;
            emitPending(pEnd);
            flushRaw();
            d.sampleMetadata(timeUs, flags, size, offset, cryptoData);
            return;
        }
        if (pending) start -= emitPending(start); // the buffer moved down by the bytes that were used
        if (!to81 && !strip && start > 0) { // 0.3.1 L5 fix only: bytes no sample uses go out unchanged, as without this class
            pba.reset(java.util.Arrays.copyOf(buf, start), start);
            d.sampleData(pba, start, SAMPLE_DATA_PART_MAIN);
        }
        // drop what is before this sample (bytes no sample uses), keep this sample + the trailing `offset` bytes
        System.arraycopy(buf, start, buf, 0, len - start);
        len -= start;
        pending = true; pEnd = size; pTime = timeUs; pFlags = flags; pCrypto = cryptoData;
    }

    /** Sends the pending sample: converted over [0, end) (its own bytes + following orphans), or its own bytes unchanged. */
    private int emitPending(int end) {
        if (!pending) return 0;
        pending = false;
        end = to81 || strip ? Math.min(Math.max(end, pEnd), len) : pEnd; // L5 fix only: the sample's own bytes (orphans dropped as Media3 does)
        byte[] out = null;
        if (pCrypto == null && (pFlags & C.BUFFER_FLAG_ENCRYPTED) == 0) { out = transform(buf, 0, end, stats, to81, l5Mode, fw, fh, strip); VideoPath.c.dvTransformed++; }
        else VideoPath.c.dvEncrypted++;
        int outLen, used;
        if (out != null) { pba.reset(out, out.length); outLen = out.length; used = end; }
        else { pba.reset(java.util.Arrays.copyOf(buf, pEnd), pEnd); outLen = pEnd; used = pEnd; }
        d.sampleData(pba, outLen, SAMPLE_DATA_PART_MAIN);
        d.sampleMetadata(pTime, pFlags, outLen, 0, pCrypto);
        pCrypto = null;
        System.arraycopy(buf, used, buf, 0, len - used);
        len -= used;
        return used;
    }

    /** End of the input: the last sample goes out with everything after it (its enhancement layer / RPU in TS). */
    public void endOfInput() {
        if (pending) { emitPending(len); if (to81 || strip) len = 0; else flushRaw(); }
    }

    private void flushRaw() {
        if (len == 0) return;
        pba.reset(java.util.Arrays.copyOf(buf, len), len);
        d.sampleData(pba, len, SAMPLE_DATA_PART_MAIN);
        len = 0;
    }

    /**
     * One HEVC access unit in Annex B form (what Media3's MKV/MP4/TS extractors hand to the decoder) -> the same unit
     * with type-63 NAL units removed and type-62 RPUs converted to profile 8.1. Null = nothing to change (no start code
     * found, or no DV NAL units in it): the caller keeps the original bytes.
     */
    public static byte[] transform(byte[] b, int s, int e, Stats st) { return transform(b, s, e, st, true, DvRpu.L5_KEEP, 0, 0); }

    /**
     * 0.3.1: {@code to81} as above, plus the L5 fix for a w x h picture. Without {@code to81}: enhancement-layer NAL units stay,
     * only RPUs whose L5 changes are rewritten; null when nothing changes.
     */
    public static byte[] transform(byte[] b, int s, int e, Stats st, boolean to81, int l5Mode, int w, int h) {
        return transform(b, s, e, st, to81, l5Mode, w, h, false);
    }

    /** 0.3.2: {@code drop} = remove the Dolby Vision NAL units (62 RPU, 63 enhancement layer); everything else unchanged. */
    public static byte[] transform(byte[] b, int s, int e, Stats st, boolean to81, int l5Mode, int w, int h, boolean drop) {
        if (st != null) st.samples++;
        int first = nextStart(b, s, e);
        if (first < 0) { if (st != null) st.noStart++; return null; }
        java.io.ByteArrayOutputStream o = null;
        int pos = first; // at a 00 00 01
        int copiedTo = s; // bytes [s, copiedTo) are already decided
        while (pos >= 0) {
            int nal = pos + 3;
            int next = nextStart(b, nal, e);
            int nalEnd = next < 0 ? e : next;
            int type = nal < e ? (b[nal] >> 1) & 0x3F : -1;
            // the NAL's own bytes end before any zero bytes that belong to the next start code (00 00 00 01)
            int end = nalEnd;
            while (end > nal && b[end - 1] == 0) end--;
            int unitStart = pos; // include the 00 00 01, and a leading zero byte of a 4-byte start code
            if (unitStart > copiedTo && b[unitStart - 1] == 0) unitStart--;
            if (drop && (type == 62 || type == 63)) { // 0.3.2: plain HDR10
                if (o == null) o = new java.io.ByteArrayOutputStream(e - s);
                o.write(b, copiedTo, unitStart - copiedTo);
                if (st != null) { if (type == 62) { st.rpus++; st.stripped++; } else { st.elDropped++; st.elBytes += end - unitStart; } }
                copiedTo = end;
            } else if (!to81 && type == 62) { // 0.3.1: L5 fix only
                if (st != null) st.rpus++;
                DvRpu.Info ri = new DvRpu.Info();
                byte[] conv = DvRpu.convertNal(b, nal, end, false, l5Mode, w, h, ri);
                if (st != null) seen(st, ri);
                if (conv != null) {
                    if (o == null) o = new java.io.ByteArrayOutputStream(e - s + 16);
                    o.write(b, copiedTo, nal - copiedTo); // everything before this RPU incl. its start code, unchanged
                    o.write(conv, 0, conv.length);
                    copiedTo = end;
                    if (st != null) l5Stat(st, ri);
                }
            } else if (to81 && (type == 63 || type == 62)) {
                if (o == null) o = new java.io.ByteArrayOutputStream(e - s);
                o.write(b, copiedTo, unitStart - copiedTo); // everything before this unit, unchanged
                if (type == 62) {
                    if (st != null) st.rpus++;
                    DvRpu.Info ri = new DvRpu.Info();
                    byte[] conv = DvRpu.convertNal(b, nal, end, true, l5Mode, w, h, ri);
                    if (st != null) { if (ri.elType == 2) st.fel++; else if (ri.elType == 1) st.mel++; }
                    o.write(b, unitStart, nal - unitStart); // same start code
                    if (conv != null) { o.write(conv, 0, conv.length); if (st != null) { st.converted++; l5Stat(st, ri); } }
                    else { o.write(b, nal, end - nal); if (st != null) st.kept++; }
                } else if (st != null) { st.elDropped++; st.elBytes += end - unitStart; }
                copiedTo = end;
            }
            pos = next;
        }
        if (o == null) return null;
        o.write(b, copiedTo, e - copiedTo);
        return o.toByteArray();
    }

    /** 0.3.2 diagnostics: readable or not; the largest L5 offsets seen. */
    private static void seen(Stats st, DvRpu.Info ri) {
        if (!ri.parsed) { st.rpuBad++; return; }
        if (!ri.l5Present) return;
        st.l5Seen++;
        int[] o = ri.l5;
        if ((long) o[0] + o[1] + o[2] + o[3] > (long) st.seenL + st.seenR + st.seenT + st.seenB) { st.seenL = o[0]; st.seenR = o[1]; st.seenT = o[2]; st.seenB = o[3]; }
    }

    private static void l5Stat(Stats st, DvRpu.Info ri) {
        if (!ri.l5Fixed) return;
        st.l5Fixed++;
        st.l5Left = ri.l5[0]; st.l5Right = ri.l5[1]; st.l5Top = ri.l5[2]; st.l5Bottom = ri.l5[3];
    }

    /** Index of the next 00 00 01 at or after i (searching up to e), or -1. */
    static int nextStart(byte[] b, int i, int e) {
        for (int k = i; k + 2 < e; k++) {
            if ((b[k + 2] & 0xFF) > 1) { k += 2; continue; } // fast skip: neither of the next three bytes can end a start code here
            if (b[k] == 0 && b[k + 1] == 0 && b[k + 2] == 1) return k;
        }
        return -1;
    }
}
