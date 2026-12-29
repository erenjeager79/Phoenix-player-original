// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

/**
 * 0.4.7: the Dolby Vision step at the decoder input, the last step every frame passes before MediaCodec, whatever way it
 * came (MKV reader, probe, {@link DvConvert}, any source). It makes the letterbox fix independent of the extractor chain:
 *  - {@link #MODE_L5}: the decoder is a Dolby Vision decoder; an RPU whose Level 5 letterbox offsets cannot belong to the
 *    picture ({@link DvRpu#l5Wrong}: offsets written for the 2160-row disc picture on a cropped 804-row encode) is rewritten
 *    with the offsets set to 0, exactly as {@link DvConvert} does. RPUs already fixed upstream are left alone (idempotent).
 *  - {@link #MODE_STRIP}: the decoder is a plain HEVC decoder; Dolby Vision NAL units (62 RPU, 63 enhancement layer) are
 *    removed so the decoder shows the whole HDR10 base layer and applies no Dolby Vision metadata.
 * Base-layer NAL units are never touched; encrypted buffers are never touched (the caller checks). Pure Java, host-tested.
 */
public final class DvInput {
    public static final int MODE_OFF = 0, MODE_L5 = 1, MODE_STRIP = 2;
    public static final int R_SAME = 0, R_CHANGED = 1, R_NO_ROOM = 2;

    private byte[] in = new byte[0];
    /** Last frame: an L5 block that does not fit the picture was found and could not be rewritten. */
    public boolean unfixable;
    /** Last frame: it carried Dolby Vision NAL units. */
    public boolean hadDv;

    /** Processes the buffer's bytes [0, limit) in place (position 0, limit = new size afterwards). */
    public int process(ByteBuffer data, int mode, int w, int h, VideoPath.Counters k) {
        unfixable = false; hadDv = false;
        if (mode == MODE_OFF || data == null) return R_SAME;
        int n = data.limit();
        if (n <= 4) return R_SAME;
        if (in.length < n) in = new byte[Math.max(n, in.length + (in.length >> 1))];
        int p0 = data.position();
        data.position(0);
        data.get(in, 0, n);
        data.position(p0);
        byte[] out = processArray(in, n, mode, w, h, k);
        if (out == null) return R_SAME;
        if (out.length > data.capacity()) { if (k != null) k.decNoRoom++; if (mode == MODE_L5) unfixable = true; return R_NO_ROOM; }
        data.clear();
        data.put(out, 0, out.length);
        data.flip();
        return R_CHANGED;
    }

    /** One Annex B access unit b[0, n) -> the changed unit, or null when nothing changes. */
    public byte[] processArray(byte[] b, int n, int mode, int w, int h, VideoPath.Counters k) {
        unfixable = false; hadDv = false;
        if (mode == MODE_OFF) return null;
        int first = DvConvert.nextStart(b, 0, n);
        if (first < 0) return null;
        ByteArrayOutputStream o = null;
        int copied = 0;
        for (int pos = first; pos >= 0; ) {
            int nal = pos + 3;
            int next = DvConvert.nextStart(b, nal, n);
            int nalEnd = next < 0 ? n : next;
            int type = nal < n ? (b[nal] >> 1) & 0x3F : -1;
            int end = nalEnd;
            while (end > nal && b[end - 1] == 0) end--; // zero bytes that belong to the next 4-byte start code
            int unitStart = pos;
            if (unitStart > copied && b[unitStart - 1] == 0) unitStart--;
            if (type == 62 || type == 63) hadDv = true;
            if (type == 62 && k != null) k.decRpu++;
            if (mode == MODE_STRIP && (type == 62 || type == 63)) {
                if (o == null) o = new ByteArrayOutputStream(n);
                o.write(b, copied, unitStart - copied);
                copied = end;
                if (type == 62 && k != null) k.decStripped++;
            } else if (mode == MODE_L5 && type == 62) {
                DvRpu.Info ri = new DvRpu.Info();
                byte[] conv = DvRpu.convertNal(b, nal, end, false, DvRpu.L5_AUTO, w, h, ri);
                if (!ri.parsed && conv == null && k != null) k.decUnreadable++;
                if (ri.l5Present) {
                    int[] f = ri.l5;
                    if (k != null && (long) f[0] + f[1] + f[2] + f[3] >= (long) k.decL5Left + k.decL5Right + k.decL5Top + k.decL5Bottom) {
                        k.decL5Left = f[0]; k.decL5Right = f[1]; k.decL5Top = f[2]; k.decL5Bottom = f[3]; k.decW = w; k.decH = h;
                    }
                    if (DvRpu.l5Wrong(f[0], f[1], f[2], f[3], w, h)) {
                        if (k != null) k.decL5Wrong++;
                        if (conv == null) unfixable = true;
                    }
                }
                if (conv != null) {
                    if (o == null) o = new ByteArrayOutputStream(n + 16);
                    o.write(b, copied, nal - copied); // everything before this RPU incl. its start code, unchanged
                    o.write(conv, 0, conv.length);
                    copied = end;
                    if (k != null) k.decL5Fixed++;
                }
            }
            pos = next;
        }
        if (o == null) return null;
        o.write(b, copied, n - copied);
        return o.toByteArray();
    }

    /**
     * What the decoder-input step does for a track: decoder MIME type (MediaCodecInfo.mimeType), the format the codec was
     * configured with (sample MIME, codecs, size, our {@link DvCompat.Info}), whether the stream carries RPUs (probe) and with
     * which profile. Pure (tests).
     * @return {mode, reason index} — see {@link #WHY}
     */
    public static int[] decide(String decoderMime, String sampleMime, String codecs, Object customData, int w, int h,
                               boolean streamRpu, int streamRpuProfile, boolean fixL5) {
        boolean dvDecoder = androidx.media3.common.MimeTypes.VIDEO_DOLBY_VISION.equals(decoderMime);
        boolean hevcDecoder = androidx.media3.common.MimeTypes.VIDEO_H265.equals(decoderMime);
        if (!dvDecoder && !hevcDecoder) return new int[]{MODE_OFF, 0};
        DvCompat.Info i = customData instanceof DvCompat.Info ? (DvCompat.Info) customData : null;
        int profile = -1; boolean hevcBased = false;
        if (i != null) { profile = i.to81 ? 8 : i.profile; hevcBased = i.to81 || i.fromRpu || hevcCodecs(i.codecs) || i.codecs == null; }
        if (profile < 0) {
            int[] pl = DvCompat.parse(codecs);
            if (pl != null) { profile = pl[0]; hevcBased = hevcCodecs(codecs); }
        }
        if (profile < 0 && streamRpu && androidx.media3.common.MimeTypes.VIDEO_H265.equals(sampleMime)) { profile = streamRpuProfile; hevcBased = true; }
        if (profile < 0 && !streamRpu) return new int[]{MODE_OFF, 0};
        if (!hevcBased) return new int[]{MODE_OFF, 1};
        if (dvDecoder) {
            if (!fixL5) return new int[]{MODE_OFF, 2};
            if (!(h <= 1200 || w * 100L > h * 186L)) return new int[]{MODE_OFF, 3};
            return new int[]{MODE_L5, 4};
        }
        if (profile == 5) return new int[]{MODE_OFF, 5}; // no HDR10 picture inside: removing the RPU would not help
        return new int[]{MODE_STRIP, 6};
    }

    public static final String[] WHY = {
        "not Dolby Vision", "Dolby Vision on H.264/AV1 (not handled here)", "letterbox fix off",
        "full-height picture (letterbox data cannot be wrong)", "Dolby Vision decoder: letterbox data checked on every frame",
        "profile 5 on the HEVC decoder (no HDR10 picture inside)", "plain HEVC decoder: Dolby Vision data removed, full HDR10 picture"};

    private static boolean hevcCodecs(String c) {
        if (c == null) return false;
        String s = c.trim();
        return s.startsWith("dvhe.") || s.startsWith("dvh1.") || s.startsWith("hev1") || s.startsWith("hvc1");
    }
}
