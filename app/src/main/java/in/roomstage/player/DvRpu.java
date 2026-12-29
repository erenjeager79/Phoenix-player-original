// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

/**
 * 0.3.0: Dolby Vision RPU conversion, profile 7 (UHD Blu-ray, dual layer) -> profile 8.1 (single layer, HDR10 base).
 *
 * Same result as libdovi / dovi_tool "mode 2" (what Kodi 21 uses for its "convert DV7 to 8.1" setting), host-tested
 * byte for byte against dovi_tool's own test vectors and the dovi_tool 2.3.4 binary:
 *  - header: el_spatial_resampling_filter_flag = 0, disable_residual_flag = 1 (= "no enhancement layer");
 *  - mapping: the NLQ (enhancement-layer) part is dropped, partitions set to 1x1; for MEL the reshaping curves are kept
 *    (they are identity anyway), for FEL they are replaced by the identity mapping (the BL alone is the picture);
 *  - DM data: the profile 8.1 YCbCr->RGB / RGB->LMS coefficients, signal_color_space = 0; all display-management
 *    metadata (L1 brightness, L2/L8 trims, L5 active area, L6 MaxCLL/FALL, L9, L11 ...) is copied bit for bit;
 *  - CRC-32 recomputed, emulation-prevention bytes added again.
 * Pure Java (no Android), so it runs in the host tests.
 *
 * 0.3.1: Level 5 "active area" (letterbox) fix. Encodes made from a UHD Blu-ray (cropped to 1920x804, 3840x1608 ...) often
 * keep the disc's L5 offsets (top 276 / bottom 277 rows for 3840x2160). Some Dolby Vision display pipelines (seen on the
 * Xiaomi Pad 6, in every player) apply them to the smaller picture and show only a thin strip. When the offsets cannot
 * belong to the decoded picture ({@link #l5Wrong}), they are set to 0 = "no bars", which is what dovi_tool --crop writes
 * (byte-identical output, host-tested); only the four 13-bit offsets change, then the CRC is recomputed.
 */
public final class DvRpu {
    private DvRpu() { }

    /** What one parsed RPU looked like (for tests and the info overlay). */
    public static final class Info {
        public int profile = -1;
        /** 0 = no NLQ data (P8, or use_prev), 1 = MEL, 2 = FEL. */
        public int elType;
        public boolean converted;
        /** 0.3.1: an L5 block was found (offsets left, right, top, bottom as in the stream) and whether it was zeroed. */
        public boolean l5Present, l5Fixed;
        public final int[] l5 = new int[4];
        /** 0.3.2: the RPU was read completely (structure and CRC-32 valid). */
        public boolean parsed;
    }

    /** 0.3.1: what to do with the L5 active area. */
    public static final int L5_KEEP = 0, L5_AUTO = 1, L5_ZERO = 2;

    /**
     * 0.3.1: L5 offsets that cannot belong to a decoded picture of w x h: bars covering half the picture or more, or top/bottom
     * bars on a picture that is already cropped wider than 1.86:1 (its bars were cut away, the offsets come from the disc).
     * Unknown size -> false (kept).
     */
    public static boolean l5Wrong(int left, int right, int top, int bottom, int w, int h) {
        if (w <= 0 || h <= 0) return false;
        int v = top + bottom, hz = left + right;
        if (v == 0 && hz == 0) return false;
        if (2 * v >= h || 2 * hz >= w) return true;
        return v > 0 && w * 100L > h * 186L;
    }

    /**
     * 0.3.1: one RPU NAL (as {@link #convertNal(byte[], int, int, Info)}) with the profile 8.1 conversion ({@code to81}) and/or
     * the L5 fix for a w x h picture. Without {@code to81}: null when nothing changes (the caller keeps the original bytes).
     */
    public static byte[] convertNal(byte[] b, int s, int e, boolean to81, int l5Mode, int w, int h, Info info) {
        if (b == null || e - s < 8 || ((b[s] >> 1) & 0x3F) != 62) return null;
        byte[] p = VideoProbe.unescape(b, s + 2, e);
        byte[] out;
        try { out = convert(p, to81, l5Mode, w, h, !to81, info); } catch (RuntimeException ex) { return null; }
        if (out == null) return null;
        byte[] esc = escape(out);
        byte[] nal = new byte[esc.length + 2];
        nal[0] = b[s];
        nal[1] = b[s + 1];
        System.arraycopy(esc, 0, nal, 2, esc.length);
        return nal;
    }

    /** 0.3.1: unescaped payload with the L5 fix only (tests); null when invalid or unchanged. */
    public static byte[] fixL5Payload(byte[] p, int l5Mode, int w, int h, Info info) {
        try { return convert(p, false, l5Mode, w, h, true, info); } catch (RuntimeException ex) { return null; }
    }

    // ------------------------------------------------------------------ NAL level

    /**
     * b[s..e) = one HEVC UNSPEC62 NAL unit starting at its 2-byte NAL header (0x7C 0x01), emulation-prevention bytes
     * included, no start code. Returns the profile 8.1 NAL (header + escaped payload), or null to keep the original
     * (not an RPU, not profile 7, or not parsable: same as Kodi, which keeps the NAL when libdovi fails).
     */
    public static byte[] convertNal(byte[] b, int s, int e, Info info) {
        if (b == null || e - s < 8 || ((b[s] >> 1) & 0x3F) != 62) return null;
        byte[] p = VideoProbe.unescape(b, s + 2, e);
        byte[] out = convertPayload(p, true, info);
        if (out == null) return null;
        byte[] esc = escape(out);
        byte[] nal = new byte[esc.length + 2];
        nal[0] = b[s];
        nal[1] = b[s + 1];
        System.arraycopy(esc, 0, nal, 2, esc.length);
        return nal;
    }

    /**
     * Unescaped RPU payload (starts with the 0x19 rpu_nal_prefix, ends with CRC-32 + 0x80, trailing zero bytes allowed)
     * -> unescaped converted payload. {@code to81} false = re-serialise unchanged (used by the tests to prove the parser
     * walks every field exactly). Null if the RPU is invalid or (for to81) not profile 7.
     */
    public static byte[] convertPayload(byte[] p, boolean to81, Info info) {
        try {
            return convert(p, to81, L5_KEEP, 0, 0, false, info);
        } catch (RuntimeException ex) { // malformed data never reaches the decoder as a "converted" RPU
            return null;
        }
    }

    private static byte[] convert(byte[] p, boolean to81, int l5Mode, int fw, int fh, boolean nullIfSame, Info info) {
        int end = p.length;
        while (end > 0 && p[end - 1] == 0) end--; // trailing zero bytes are not part of the RPU
        if (end < 7 || (p[0] & 0xFF) != 0x19 || (p[end - 1] & 0xFF) != 0x80) return null;
        int crcAt = end - 5;
        long crcStored = ((p[crcAt] & 0xFFL) << 24) | ((p[crcAt + 1] & 0xFFL) << 16) | ((p[crcAt + 2] & 0xFFL) << 8) | (p[crcAt + 3] & 0xFFL);
        if (crc32(p, 1, crcAt) != crcStored) return null;
        R r = new R(p, end * 8);
        r.pos = 8;
        // ---- rpu_data_header()
        if (r.u(6) != 2) return null; // rpu_type
        int rpuFormat = (int) r.u(11);
        int vdrRpuProfile = (int) r.u(4);
        int vdrRpuLevel = (int) r.u(4);
        boolean seqInfo = r.bit();
        if (!seqInfo) return null; // libdovi rejects these too (bl_bit_depth would be 0)
        boolean chromaResamplingExplicit = r.bit();
        int coefType = (int) r.u(2);
        long log2Denom = coefType == 0 ? r.ue() : 0;
        int normIdc = (int) r.u(2);
        boolean blFullRange = r.bit();
        boolean fmt0 = (rpuFormat & 0x700) == 0;
        long blBdM8 = 0, elBdRaw = 0, vdrBdM8 = 0; boolean spatialFilter = false, elSpatial = false, disableResidual = false; int reserved3 = 0;
        if (fmt0) {
            blBdM8 = r.ue(); elBdRaw = r.ue(); vdrBdM8 = r.ue();
            spatialFilter = r.bit(); reserved3 = (int) r.u(3); elSpatial = r.bit(); disableResidual = r.bit();
        }
        int denomLen;
        if (coefType == 0) denomLen = (int) log2Denom; else if (coefType == 1) denomLen = 32; else return null;
        boolean dmPresent = r.bit();
        boolean usePrev = r.bit();
        long prevId = usePrev ? r.ue() : 0;
        // header.validate() of libdovi
        if (vdrRpuLevel != 0 || blBdM8 != 2 || (elBdRaw & 0xFF) != 2 || vdrBdM8 > 6 || log2Denom > 23) return null;
        int profile;
        if (vdrRpuProfile == 0 && blFullRange) profile = 5;
        else if (vdrRpuProfile == 1) profile = elSpatial && !disableResidual ? (vdrBdM8 == 4 ? 7 : 4) : 8;
        else profile = 0;
        if ((profile == 7 || profile == 8) && vdrRpuProfile != 1) return null;
        if (profile == 5 && !(vdrRpuProfile == 0 && blFullRange)) return null;
        if (info != null) info.profile = profile;
        if (to81 && profile != 7) return null;
        int blBits = (int) blBdM8 + 8, elBits = (int) (elBdRaw & 0xFF) + 8;

        // ---- rpu_data_mapping()
        int mapStart = -1, pivEnd = -1, piecesStart = -1, piecesEnd = -1, nlqHdrStart = -1;
        long vdrRpuId = 0, mapCs = 0, mapChroma = 0;
        int elType = 0;
        boolean hasNlq = false;
        if (!usePrev) {
            mapStart = r.pos;
            vdrRpuId = r.ue(); mapCs = r.ue(); mapChroma = r.ue();
            if (mapCs != 0 || mapChroma != 0) return null;
            int[] pieces = new int[3];
            for (int c = 0; c < 3; c++) {
                long npm2 = r.ue();
                if (npm2 >= 8) return null;
                for (int i = 0; i < npm2 + 2; i++) r.u(blBits);
                pieces[c] = (int) npm2 + 1;
            }
            pivEnd = r.pos;
            hasNlq = fmt0 && !disableResidual;
            if (hasNlq) {
                nlqHdrStart = r.pos;
                if (r.u(3) != 0) return null; // nlq_method_idc: linear dead zone only
                long pv0 = r.u(blBits), pv1 = r.u(blBits);
                if (profile == 7 && pv0 + pv1 != 1023) return null; // libdovi profile 7 validation
            } else if (profile == 7) return null;
            r.ue(); r.ue(); // num_x/y_partitions_minus1
            piecesStart = r.pos;
            for (int c = 0; c < 3; c++) {
                for (int i = 0; i < pieces[c]; i++) {
                    long idc = r.ue();
                    if (idc == 0) { // polynomial
                        long order = r.ue();
                        if (order > 1) return null;
                        if (order == 0 && r.bit()) return null; // linear interpolation: libdovi does not support it either
                        for (int j = 0; j < order + 2; j++) { if (coefType == 0) r.se(); r.u(denomLen); }
                    } else if (idc == 1) { // MMR
                        int order = (int) r.u(2);
                        if (order > 2) return null;
                        if (coefType == 0) r.se();
                        r.u(denomLen);
                        for (int j = 0; j < order + 1; j++) for (int k = 0; k < 7; k++) { if (coefType == 0) r.se(); r.u(denomLen); }
                    } else return null;
                }
            }
            piecesEnd = r.pos;
            if (hasNlq) {
                boolean mel = true;
                for (int c = 0; c < 3; c++) {
                    long off = r.u(elBits);
                    long inMaxInt = coefType == 0 ? r.ue() : 0;
                    long inMax = r.u(denomLen);
                    long slopeInt = coefType == 0 ? r.ue() : 0;
                    long slope = r.u(denomLen);
                    long thrInt = coefType == 0 ? r.ue() : 0;
                    long thr = r.u(denomLen);
                    if (off != 0 || inMaxInt != 1 || inMax != 0 || slopeInt != 0 || slope != 0 || thrInt != 0 || thr != 0) mel = false;
                }
                elType = mel ? 1 : 2;
            }
        }
        if (info != null) info.elType = elType;

        // ---- vdr_dm_data_payload()
        int dmStart = r.pos, dmFixedEnd = -1;
        boolean compressed = reserved3 == 1;
        long affected = 0, currentId = 0, sceneRefresh = 0;
        int[][] dmSections = null; // per section: {numBlocks, then per block: lenStart(bit), payloadEnd(bit)}
        long[] dmTail = null; // signal_eotf .. source_diagonal (fields after the colour matrices)
        if (dmPresent) {
            affected = r.ue(); currentId = r.ue(); sceneRefresh = r.ue();
            if (affected > 15) return null;
            if (!compressed) {
                for (int i = 0; i < 9; i++) r.u(16);
                for (int i = 0; i < 3; i++) r.u(32);
                for (int i = 0; i < 9; i++) r.u(16);
                dmTail = new long[]{r.u(16), r.u(16), r.u(16), r.u(32), r.u(5), r.u(2), r.u(2), r.u(2), r.u(12), r.u(12), r.u(10)};
                if (dmTail[4] < 8 || dmTail[4] > 16) return null;
                if (dmTail[1] == 0 && dmTail[2] == 0 && dmTail[3] == 0 && dmTail[0] != 65535) return null;
            }
            dmFixedEnd = r.pos;
            int[] s29 = dmSection(r, 13);
            int[] s40 = r.available() >= 56 ? dmSection(r, 14) : null;
            dmSections = s40 == null ? new int[][]{s29} : new int[][]{s29, s40};
        }
        int dmEnd = r.pos;
        while ((r.pos & 7) != 0) if (r.bit()) return null; // rpu_alignment_zero_bit
        int remStart = r.pos, remEnd = r.end - 40;
        if (remEnd < remStart) return null;
        r.pos = remEnd;
        if (r.u(32) != crcStored || r.u(8) != 0x80) return null;
        if (info != null) info.parsed = true; // 0.3.2 (diagnostics)

        // ---- 0.3.1: L5 active area (CM v2.9 section only; at most one L5 block)
        int l5Block = -1;
        if (dmSections != null) {
            int[] s29 = dmSections[0];
            for (int i = 0; i < s29[0] && l5Block < 0; i++) {
                R t = new R(p, r.end);
                t.pos = s29[1 + 2 * i];
                long len = t.ue();
                if (t.u(8) != 5 || len < 7) continue;
                int[] off = {(int) t.u(13), (int) t.u(13), (int) t.u(13), (int) t.u(13)};
                if (info != null) { info.l5Present = true; System.arraycopy(off, 0, info.l5, 0, 4); }
                boolean any = (off[0] | off[1] | off[2] | off[3]) != 0;
                boolean fix = l5Mode == L5_ZERO ? any : l5Mode == L5_AUTO && l5Wrong(off[0], off[1], off[2], off[3], fw, fh);
                if (fix) l5Block = i;
            }
        }
        if (nullIfSame && !to81 && l5Block < 0) return null;
        if (info != null) info.l5Fixed = l5Block >= 0;

        // ---- write
        W w = new W(p.length + 64);
        w.u(8, 0x19);
        w.u(6, 2); w.u(11, rpuFormat); w.u(4, vdrRpuProfile); w.u(4, vdrRpuLevel); w.bit(true);
        w.bit(chromaResamplingExplicit); w.u(2, coefType);
        if (coefType == 0) w.ue(log2Denom);
        w.u(2, normIdc); w.bit(blFullRange);
        if (fmt0) {
            w.ue(blBdM8); w.ue(elBdRaw); w.ue(vdrBdM8); w.bit(spatialFilter); w.u(3, reserved3);
            w.bit(to81 ? false : elSpatial);
            w.bit(to81 ? true : disableResidual);
        }
        w.bit(dmPresent); w.bit(usePrev);
        if (usePrev) w.ue(prevId);
        if (!usePrev) {
            if (to81 && elType == 2) { // FEL: identity mapping (libdovi set_empty_p81_mapping)
                w.ue(vdrRpuId); w.ue(mapCs); w.ue(mapChroma);
                for (int c = 0; c < 3; c++) { w.ue(0); w.u(blBits, 0); w.u(blBits, 1023); }
                w.ue(0); w.ue(0);
                for (int c = 0; c < 3; c++) {
                    w.ue(0); w.ue(0); w.bit(false); // polynomial, order 1 (minus1 = 0), no linear interpolation
                    if (coefType == 0) w.se(0);
                    w.u(denomLen, 0);
                    if (coefType == 0) w.se(1);
                    w.u(denomLen, 0);
                }
            } else if (to81) { // MEL (or no NLQ): curves kept, NLQ dropped, 1x1 partitions
                w.copy(p, mapStart, pivEnd);
                w.ue(0); w.ue(0);
                w.copy(p, piecesStart, piecesEnd);
            } else w.copy(p, mapStart, dmStart);
        }
        if (dmPresent) {
            if (to81 && !compressed) {
                R t = new R(p, r.end);
                t.pos = dmStart;
                w.ue(t.ue()); w.ue(t.ue()); w.ue(t.ue());
                int[] coef = {9574, 0, 13802, 9574, -1540, -5348, 9574, 17610, 0};
                for (int v : coef) w.u(16, v & 0xFFFF);
                w.u(32, 16777216L); w.u(32, 134217728L); w.u(32, 134217728L);
                int[] lms = {7222, 8771, 390, 2654, 12430, 1300, 0, 422, 15962};
                for (int v : lms) w.u(16, v & 0xFFFF);
                w.u(16, dmTail[0]); w.u(16, dmTail[1]); w.u(16, dmTail[2]); w.u(32, dmTail[3]);
                w.u(5, dmTail[4]); w.u(2, 0); w.u(2, dmTail[6]); w.u(2, dmTail[7]);
                w.u(12, dmTail[8]); w.u(12, dmTail[9]); w.u(10, dmTail[10]);
            } else w.copy(p, dmStart, dmFixedEnd);
            for (int k = 0; k < dmSections.length; k++) {
                int[] s = dmSections[k];
                w.ue(s[0]);
                w.align();
                for (int i = 0; i < s[0]; i++) {
                    if (k == 0 && i == l5Block) { // ue(length), u(8) level 5 copied; the four 13-bit offsets -> 0; rest of the payload copied
                        R t = new R(p, r.end);
                        t.pos = s[1 + 2 * i];
                        t.ue(); t.u(8);
                        w.copy(p, s[1 + 2 * i], t.pos);
                        w.u(52, 0);
                        w.copy(p, t.pos + 52, s[2 + 2 * i]);
                    } else w.copy(p, s[1 + 2 * i], s[2 + 2 * i]); // ue(length), u(8) level, payload: bit for bit
                }
            }
        }
        w.align();
        if (remEnd > remStart) { w.copy(p, remStart, remEnd); w.align(); }
        byte[] body = w.toBytes();
        long crc = crc32(body, 1, body.length);
        byte[] out = java.util.Arrays.copyOf(body, body.length + 5);
        out[body.length] = (byte) (crc >>> 24); out[body.length + 1] = (byte) (crc >>> 16);
        out[body.length + 2] = (byte) (crc >>> 8); out[body.length + 3] = (byte) crc;
        out[body.length + 4] = (byte) 0x80;
        if (info != null) info.converted = to81;
        return out;
    }

    /** num_ext_blocks + alignment + blocks; returns {num, start/end bit of each block (from its length field to its last payload bit)}. */
    private static int[] dmSection(R r, int maxBlocks) {
        long n = r.ue();
        if (n > maxBlocks) throw new IllegalStateException("too many DM blocks");
        while ((r.pos & 7) != 0) if (r.bit()) throw new IllegalStateException("dm_alignment_zero_bit");
        int[] s = new int[1 + 2 * (int) n];
        s[0] = (int) n;
        for (int i = 0; i < n; i++) {
            s[1 + 2 * i] = r.pos;
            long len = r.ue();
            r.u(8);
            if (len > 4096 || r.pos + len * 8 > r.end) throw new IllegalStateException("DM block length");
            r.pos += (int) len * 8;
            s[2 + 2 * i] = r.pos;
        }
        return s;
    }

    // ------------------------------------------------------------------ helpers

    /** CRC-32/MPEG-2 (poly 0x04C11DB7, init 0xFFFFFFFF, no reflection, no final xor) over b[s..e). */
    public static long crc32(byte[] b, int s, int e) {
        int crc = 0xFFFFFFFF;
        for (int i = s; i < e; i++) {
            crc ^= (b[i] & 0xFF) << 24;
            for (int k = 0; k < 8; k++) crc = (crc & 0x80000000) != 0 ? (crc << 1) ^ 0x04C11DB7 : crc << 1;
        }
        return crc & 0xFFFFFFFFL;
    }

    /** Adds emulation-prevention bytes (00 00 0x with x <= 3 -> 00 00 03 0x). */
    public static byte[] escape(byte[] p) {
        byte[] o = new byte[p.length + p.length / 2 + 4];
        int n = 0, zeros = 0;
        for (byte x : p) {
            int v = x & 0xFF;
            if (zeros >= 2 && v <= 3) { o[n++] = 3; zeros = 0; }
            o[n++] = x;
            zeros = v == 0 ? zeros + 1 : 0;
        }
        return java.util.Arrays.copyOf(o, n);
    }

    private static final class R {
        final byte[] b; final int end; int pos;
        R(byte[] b, int endBits) { this.b = b; this.end = endBits; }
        boolean bit() {
            if (pos >= end) throw new IndexOutOfBoundsException();
            boolean v = ((b[pos >> 3] >> (7 - (pos & 7))) & 1) != 0; pos++; return v;
        }
        long u(int n) { long v = 0; for (int i = 0; i < n; i++) v = (v << 1) | (bit() ? 1 : 0); return v; }
        long ue() { int z = 0; while (!bit()) { if (++z > 32) throw new IllegalStateException("ue"); } return z == 0 ? 0 : (1L << z) - 1 + u(z); }
        long se() { long k = ue(); return (k & 1) != 0 ? (k + 1) / 2 : -(k / 2); }
        int available() { return end - pos; }
    }

    private static final class W {
        byte[] b; int pos;
        W(int cap) { b = new byte[Math.max(64, cap)]; }
        void bit(boolean v) {
            if ((pos >> 3) >= b.length) b = java.util.Arrays.copyOf(b, b.length * 2);
            if (v) b[pos >> 3] |= (byte) (0x80 >>> (pos & 7));
            pos++;
        }
        void u(int n, long v) { for (int i = n - 1; i >= 0; i--) bit(((v >>> i) & 1) != 0); }
        void ue(long v) { long x = v + 1; int len = 64 - Long.numberOfLeadingZeros(x); for (int i = 0; i < len - 1; i++) bit(false); u(len, x); }
        void se(long v) { ue(v > 0 ? 2 * v - 1 : -2 * v); }
        void align() { while ((pos & 7) != 0) bit(false); }
        void copy(byte[] src, int from, int to) { for (int i = from; i < to; i++) bit(((src[i >> 3] >> (7 - (i & 7))) & 1) != 0); }
        byte[] toBytes() { return java.util.Arrays.copyOf(b, (pos + 7) >> 3); }
    }
}
