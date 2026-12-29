// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.video;

import java.nio.ByteBuffer;

/**
 * 0.4.5: when a video is too fast for the phone's decoder (iQOO Z9: HEVC rated 4K60, a 4K 120 fps file dropped 2077 of 2254
 * frames), pictures that no other picture depends on are left out before they reach the decoder. Nothing else is affected
 * by leaving them out, so the picture stays clean; the decoder gets less work and the video plays at a lower frame rate
 * (about half for the usual B-picture / temporal-layer structures) instead of falling behind and jumping between keyframes.
 *
 * <p>Which pictures (from the first slice NAL unit of the access unit, Annex-B as Media3 hands it to the decoder):
 * <ul>
 * <li>HEVC / Dolby Vision (HEVC based): a "sub-layer non-reference" picture (nal_unit_type 0, 2, 4, 6, 8, 10, 12, 14) in the
 * highest temporal sub-layer of the stream (TemporalId = sps_max_sub_layers_minus1). Such a picture is not used by any
 * other picture. Unknown SPS: nothing is left out.
 * <li>H.264: a non-IDR slice with nal_ref_idc 0.
 * </ul>
 * An access unit that carries parameter sets (VPS / SPS / PPS) is always kept.
 *
 * <p>When: only for 47 fps and more (dropping pictures from 24/30 fps films would show), from the start when the decoder
 * says it cannot do this size at this frame rate, or once more than 1 in 5 frames were dropped within a second (at least
 * 20 frames counted). It stays on for that video (no switching back and forth).
 */
public final class FrameSkip {
    public static final int NONE = 0, HEVC = 1, AVC = 2;
    static final float MIN_FPS = 47f;

    /** Info overlay line ("" when not active). */
    public static volatile String status = "";

    private int codec = NONE;
    private int maxTid = -1;
    private float fps;
    private int width, height;
    private boolean active;
    private String reason = "";
    private long skipped;
    private long winStartMs = -1;
    private int winRendered, winDropped;

    /** New video format: codec, size, frame rate (0 = unknown), HEVC sps_max_sub_layers_minus1 from the initialization data (-1 = unknown). */
    public void configure(int codec, int width, int height, float fps, int maxTid) {
        boolean same = codec == this.codec && width == this.width && height == this.height && fps == this.fps;
        this.codec = codec;
        this.width = width;
        this.height = height;
        this.fps = fps;
        if (maxTid >= 0) this.maxTid = maxTid;
        if (!same) { active = false; reason = ""; skipped = 0; winStartMs = -1; }
        updateStatus();
    }

    /** The decoder's own answer for this size and frame rate: when it cannot, skipping starts at once. */
    public void decoderCapability(boolean canFullRate) {
        if (!active && !canFullRate && fps >= MIN_FPS && codec != NONE) activate("the decoder is rated below " + rateText());
    }

    /** Called often while playing with the renderer's counters; checks one-second windows. */
    public void onCounters(long nowMs, int rendered, int dropped) {
        if (active || codec == NONE || (fps > 0 && fps < MIN_FPS)) return;
        if (winStartMs < 0) { winStartMs = nowMs; winRendered = rendered; winDropped = dropped; return; }
        if (nowMs - winStartMs < 1000) return;
        int r = rendered - winRendered, d = dropped - winDropped;
        winStartMs = nowMs;
        winRendered = rendered;
        winDropped = dropped;
        if (r + d >= 20 && d * 5 > r + d) activate("the decoder dropped " + (100 * d / (r + d)) + " % of frames");
    }

    /** Seek / restart: a fresh measuring window (an active skip stays). */
    public void resetWindow() { winStartMs = -1; }

    private void activate(String why) {
        active = true;
        reason = why;
        updateStatus();
    }

    public boolean active() { return active; }
    public long skipped() { return skipped; }

    /** True when this access unit should be left out (and counts it). */
    public boolean shouldSkip(ByteBuffer data, int start, int end, boolean keyFrame) {
        if (!active || data == null) return false;
        if (codec == HEVC && maxTid < 0) maxTid = hevcSpsMaxTid(data, start, end); // in-band SPS (normally with keyframes)
        if (keyFrame) return false;
        if (!nonReference(codec, data, start, end, maxTid)) return false;
        skipped++;
        if ((skipped & 63) == 1) updateStatus();
        return true;
    }

    private String rateText() {
        return width + "\u00d7" + height + " at " + (fps > 0 ? Math.round(fps) + " fps" : "this frame rate");
    }

    private void updateStatus() {
        status = active ? "leaving out pictures nothing depends on (" + reason + " for " + rateText() + ") \u00b7 " + skipped + " left out" : "";
    }

    // ------------------------------------------------------------------ bitstream
    /** Is the access unit in data[start, end) a picture no other picture uses? (see class comment) */
    public static boolean nonReference(int codec, ByteBuffer d, int start, int end, int maxTid) {
        int i = start;
        while (true) {
            int nal = nextNal(d, i, end);
            if (nal < 0 || nal + 1 >= end) return false;
            int b0 = d.get(nal) & 0xFF;
            if (codec == HEVC) {
                int type = (b0 >> 1) & 0x3F;
                if (type >= 32 && type <= 34) return false; // VPS / SPS / PPS (e.g. the codec setup Media3 puts before a sample): keep
                if (type <= 31) { // first slice decides
                    int tid = (d.get(nal + 1) & 7) - 1;
                    return maxTid >= 0 && tid == maxTid && type <= 14 && (type & 1) == 0;
                }
            } else if (codec == AVC) {
                int type = b0 & 0x1F;
                if (type == 7 || type == 8) return false; // SPS / PPS: keep
                if (type >= 1 && type <= 5) return type != 5 && (b0 & 0x60) == 0;
            } else return false;
            i = nal + 1;
        }
    }

    /** sps_max_sub_layers_minus1 of the first HEVC SPS (NAL type 33) in data[start, end), or -1. */
    public static int hevcSpsMaxTid(ByteBuffer d, int start, int end) {
        int i = start;
        while (true) {
            int nal = nextNal(d, i, end);
            if (nal < 0 || nal + 2 >= end) return -1;
            if (((d.get(nal) & 0xFF) >> 1 & 0x3F) == 33) return (d.get(nal + 2) & 0xFF) >> 1 & 7;
            i = nal + 1;
        }
    }

    /** sps_max_sub_layers_minus1 from codec initialization data (Annex-B VPS/SPS/PPS, as Media3 builds csd-0), or -1. */
    public static int hevcSpsMaxTid(java.util.List<byte[]> init) {
        if (init == null) return -1;
        for (byte[] b : init) {
            int t = hevcSpsMaxTid(ByteBuffer.wrap(b), 0, b.length);
            if (t >= 0) return t;
        }
        return -1;
    }

    /** Offset of the first byte after the next 00 00 01 start code at or after i, or -1. */
    static int nextNal(ByteBuffer d, int i, int end) {
        for (int k = Math.max(i, 0); k + 2 < end; k++) {
            if (d.get(k) == 0 && d.get(k + 1) == 0 && d.get(k + 2) == 1) return k + 3;
        }
        return -1;
    }
}
