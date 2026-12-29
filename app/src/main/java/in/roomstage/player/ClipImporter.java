// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;

/**
 * 0.4.28 — bake a local video into the button's animation (90 frames, 3 s, 192 px, real speed, clean matte).
 *
 * <h2>Why this rewrite</h2>
 * 0.4.27 tried to decode into an {@link ImageReader} RGBA surface. On the user's phone that failed and the code fell
 * back to {@link MediaMetadataRetriever} (the "basic reader" line in the menu), so frames came from sparse
 * keyframes and the timing was lumpy. There were two further faults: the whole clip was squeezed into the loop (so
 * a 6 s clip played 4× fast), and the background was removed with one distance threshold (so edges fringed and
 * glows were chopped).
 *
 * <h2>What happens now</h2>
 * <ol>
 *   <li><b>Decode (universal).</b> {@link MediaCodec} gives raw YUV via {@link MediaCodec#getOutputImage(int)} —
 *       no surface, no GL, no {@code ImageReader} quirks — and it is converted to RGB in code, honouring the
 *       stream's colour standard (BT.601/709) and range (limited/full), the crop rectangle and the rotation. The
 *       surface path and the retriever remain as fallbacks, and the report records which one ran.</li>
 *   <li><b>Timing (1:1).</b> Frame <i>i</i> is taken at {@code i / 30 s} of the clip, so the button plays at the
 *      clip's real speed. If the clip is shorter than 3 s its frames repeat to fill the loop — a repeat of a loop
 *      is still real speed, a squeeze is not.</li>
 *   <li><b>Matte (real key).</b> The background type is decided once from the first frame — green screen, blue
 *      screen, black, white, or a flat colour of any kind — and each frame is matted with the matching algorithm
 *      (chroma distance, luma ramp or colour distance), then <b>eroded 1 px, feathered, de-spilled and
 *      decontaminated</b> so edges do not halo. Busy borders are not keyed at all: they stay a round window.</li>
 *   <li><b>Report.</b> Everything is written to {@code diag.txt} and shown under "My animation… → Diagnostics".</li>
 * </ol>
 */
public final class ClipImporter {

    /** What happened, for the toast the activity shows. */
    public static final class Result {
        public final boolean ok;
        public final int frames;
        public final String keyType;
        public final boolean moved;
        public final String message;

        Result(boolean ok, int frames, String keyType, boolean moved, String message) {
            this.ok = ok;
            this.frames = frames;
            this.keyType = keyType;
            this.moved = moved;
            this.message = message;
        }
    }

    /** Below this mean luma difference (0..255) the loop counts as a still image. Identical frames score 0. */
    private static final float MOTION_EPS = 0.25f;
    /** Convert at most this large when decoding (then scale to the frame size) — keeps 4K imports quick. */
    private static final int DECODE_MAX = 384;

    // the matte decision, shared by every frame of one import
    static final String KEY_NONE = "round window";
    static final String KEY_GREEN = "green screen";
    static final String KEY_BLUE = "blue screen";
    static final String KEY_DARK = "dark background";
    static final String KEY_BRIGHT = "bright background";
    static final String KEY_FLAT = "flat colour";

    private ClipImporter() { }

    /** 0.4.32: a friendly default name from the picked file ("video_20261209_175456.mp4" → "video 20261209 175456"). */
    static String nameFrom(Uri uri) {
        try {
            String p = uri.getLastPathSegment();
            if (p == null) return "";
            int slash = p.lastIndexOf('/');
            if (slash >= 0) p = p.substring(slash + 1);
            int dot = p.lastIndexOf('.');
            if (dot > 0) p = p.substring(0, dot);
            p = p.replace('_', ' ').trim();
            if (p.length() > 28) p = p.substring(0, 28).trim();
            return p;
        } catch (Exception e) {
            return "";
        }
    }

    /** Blocking: call from a worker thread. */
    public static Result importFrom(Context ctx, Uri uri) { return importFrom(ctx, uri, 0, ClipMatte.ERASE_AUTO); }

    /** 0.4.30: import into one of the {@link ClipFrames#SLOTS} clip slots, with the chosen erase strength. */
    public static Result importFrom(Context ctx, Uri uri, int slot, String eraseMode) {
        File d = ClipFrames.dir(ctx, slot);
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        ClipFrames.clearFiles(ctx, slot);
        StringBuilder diag = new StringBuilder();

        Report rep = decodeYuv(ctx, uri, d, diag);
        if (rep == null) rep = decodeSurface(ctx, uri, d, diag);
        if (rep == null) rep = decodeRetriever(ctx, uri, d, diag);
        if (rep == null || rep.frames == 0) {
            ClipFrames.clear(ctx, slot);
            return new Result(false, 0, KEY_NONE, false, "That video could not be read");
        }

        // 0.4.30: the matte, the loop point and the seam are decided once, on the whole clip, then written.
        // 0.4.31: and if any of that throws, the clip still lands as a plain round window — an import must never be
        // able to kill the app (0.4.30 dereferenced a released frame in its guard and did exactly that).
        ClipMatte.Out matte;
        float[] mask = ClipFrames.readMask(ctx, slot);       // 0.4.32: the hand-painted fix-up, if any
        try {
            matte = ClipMatte.bake(rep.raw, ClipFrames.SIZE, eraseMode, d, mask);
        } catch (Throwable t) {
            diag.insert(0, "matte: failed (" + t.getClass().getSimpleName() + ") — frames kept as a round window\n");
            try {
                matte = ClipMatte.fallback(rep.raw, ClipFrames.SIZE, d, mask);
            } catch (Throwable t2) {
                ClipFrames.clear(ctx, slot);
                return new Result(false, 0, KEY_NONE, false, "That video could not be baked");
            }
        }
        if (matte.frames.isEmpty()) {
            ClipFrames.clear(ctx, slot);
            return new Result(false, 0, KEY_NONE, false, "That video produced no frames");
        }
        rep.keyType = matte.keyType;
        rep.keyedArea = matte.keyedArea;
        rep.maxMotion = matte.maxMotion;
        rep.meanMotion = matte.meanMotion;

        int source = rep.frames;
        String fill = matte.fill;
        boolean moved = rep.maxMotion >= MOTION_EPS;
        String summary = ClipFrames.COUNT + " frames · " + ClipFrames.SIZE + " px · " + ClipFrames.DURATION_S + " s · "
            + (KEY_NONE.equals(rep.keyType) ? "round window" : "background keyed") + " · "
            + (moved ? "moving" : "nearly still")
            + (source < ClipFrames.COUNT ? " · " + source + " real" : "");
        ClipFrames.writeMeta(ctx, slot, summary);
        diag.insert(0, "loop: " + ClipFrames.COUNT + " slots · " + ClipFrames.DURATION_S + " s · "
            + ClipFrames.FPS + " fps · " + ClipFrames.SIZE + " px · plays in both states at 30 fps\n"
            + "capture: " + source + " real frames"
            + " · span " + String.format(java.util.Locale.US, "%.2f", rep.spanUs / 1e6d) + " s"
            + (rep.sourceFps > 0 ? " · source " + String.format(java.util.Locale.US, "%.0f", rep.sourceFps) + " fps" : "")
            + "\n"
            + "fill: " + fill + "\n"
            + "seam: cycle " + matte.loopLen + " frames · difference at the loop point "
            + String.format(java.util.Locale.US, "%.3f", matte.seam) + " (0 = identical)\n"
            + "timing: capture clock = last frame + 1/30 s (self-correcting, so skipped frames cannot speed the loop up)\n"
            + "matte: " + rep.keyType + " · keyed " + Math.round(rep.keyedArea * 100) + "% of the frame"
            + " · erase " + matte.eraseMode + " · moving pixels protected " + matte.protectedPct + "%\n"
            + (matte.guard.isEmpty() ? "" : "guard: " + matte.guard + "\n")
            + (matte.maskedPct > 0 ? "mask: hand-painted over " + matte.maskedPct + "% of the frame (it wins over "
                + "the matte)\n" : "")
            + "playback: " + String.format(java.util.Locale.US, "%.1f", matte.fps) + " fps · "
            + String.format(java.util.Locale.US, "%.2f", ClipFrames.COUNT / matte.fps) + " s per loop\n"
            + "motion: max " + String.format(java.util.Locale.US, "%.2f", rep.maxMotion) + ", mean "
            + String.format(java.util.Locale.US, "%.2f", rep.meanMotion)
            + " → " + (moved ? "moving" : "nearly still") + "\n");
        ClipFrames.writeDiag(ctx, slot, diag.toString());
        ClipFrames.writeFps(ctx, slot, matte.fps);         // 0.4.32: a long cycle plays slower, at real speed
        ClipFrames.setSource(ctx, slot, uri.toString());   // 0.4.30: "re-bake" (erase strength) needs the source
        if (ClipFrames.readName(ctx, slot).isEmpty()) ClipFrames.writeName(ctx, slot, nameFrom(uri));

        String msg = "Added to My animation " + (slot + 1) + " (" + ClipFrames.COUNT + " frames, 3 s)"
            + (KEY_NONE.equals(rep.keyType) ? " · round window" : " · " + rep.keyType + " removed")
            + (moved ? "" : " — the clip barely moves");
        return new Result(true, ClipFrames.COUNT, rep.keyType, moved, msg);
    }

    // ---- per-import report ---------------------------------------------------------------------------

    static final class Report {
        /** Distinct frames actually decoded and written. */
        int frames;
        /** How much of the clip those frames cover (µs). */
        long spanUs;
        /** Frame rate the source claims (0 when it does not say). */
        float sourceFps;
        String keyType = KEY_NONE;
        float keyedArea;
        float maxMotion;
        float meanMotion;
        /** 0.4.30: every captured frame kept in memory until the whole clip has been analysed. */
        final java.util.List<int[]> raw = new java.util.ArrayList<>();
    }

    /** Centre-crop to a square and scale to the frame size — one square frame per captured image. */
    private static Bitmap scaleTo(Bitmap src, int size) {
        int w = src.getWidth(), h = src.getHeight();
        int side = Math.min(w, h);
        int x = (w - side) / 2, y = (h - side) / 2;
        Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(out);
        android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);
        c.drawBitmap(src, new Rect(x, y, x + side, y + side), new Rect(0, 0, size, size), p);
        return out;
    }

    // ---- path 1: raw YUV straight from the codec (works everywhere) ------------------------------------

    private static Report decodeYuv(Context ctx, Uri uri, File dir, StringBuilder diag) {
        MediaExtractor ex = new MediaExtractor();
        MediaCodec codec = null;
        try {
            ex.setDataSource(ctx, uri, null);
            int track = -1;
            MediaFormat fmt = null;
            String mime = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String m = f.getString(MediaFormat.KEY_MIME);
                if (m != null && m.startsWith("video/")) { track = i; fmt = f; mime = m; break; }
            }
            if (track < 0 || fmt == null || mime == null) return null;
            ex.selectTrack(track);

            long durUs = fmt.containsKey(MediaFormat.KEY_DURATION) ? fmt.getLong(MediaFormat.KEY_DURATION) : -1L;
            int srcW = fmt.getInteger(MediaFormat.KEY_WIDTH), srcH = fmt.getInteger(MediaFormat.KEY_HEIGHT);
            int rotation = fmt.containsKey("rotation-degrees") ? fmt.getInteger("rotation-degrees") : 0;
            int colorStd = fmt.containsKey(MediaFormat.KEY_COLOR_STANDARD)
                ? fmt.getInteger(MediaFormat.KEY_COLOR_STANDARD) : MediaFormat.COLOR_STANDARD_BT601_PAL;
            int colorRange = fmt.containsKey(MediaFormat.KEY_COLOR_RANGE)
                ? fmt.getInteger(MediaFormat.KEY_COLOR_RANGE) : MediaFormat.COLOR_RANGE_LIMITED;

            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(fmt, null, null, 0);       // no surface: raw YUV in the output buffers
            codec.start();

            diag.append("decode: MediaCodec YUV").append(" (").append(mime).append(")\n")
                .append("source: ").append(srcW).append("×").append(srcH).append(" · rotation ").append(rotation)
                .append("° · ").append(durUs > 0 ? (durUs / 1000L) + " ms" : "unknown length").append(" · ")
                .append(colorStd == MediaFormat.COLOR_STANDARD_BT709 ? "BT.709" : "BT.601").append(" · ")
                .append(colorRange == MediaFormat.COLOR_RANGE_LIMITED ? "limited range" : "full range").append("\n");

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            Report rep = new Report();
            int[] prevSample = null;
            long frameUs = (long) (1_000_000d / ClipFrames.FPS);
            long targetUs = 0L;
            long firstPtsUs = -1L, lastPtsUs = -1L;
            boolean inputDone = false, eos = false;
            long deadline = System.currentTimeMillis() + 60000L;
            float sumMotion = 0f;
            int motionCount = 0;
            // how fast the source claims to run — a screen recording often lies about this, which is why the
            // capture clock is self-correcting above
            float declaredFps = 0f;
            try {
                if (fmt.containsKey(MediaFormat.KEY_FRAME_RATE)) declaredFps = fmt.getInteger(MediaFormat.KEY_FRAME_RATE);
            } catch (Exception ignored) { }

            while (!eos && rep.frames < ClipFrames.CAPTURE_MAX && System.currentTimeMillis() < deadline) {
                if (!inputDone) {
                    int inIdx = codec.dequeueInputBuffer(4000);
                    if (inIdx >= 0) {
                        ByteBuffer ib = codec.getInputBuffer(inIdx);
                        int sz = ib == null ? -1 : ex.readSampleData(ib, 0);
                        if (sz < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sz, ex.getSampleTime(), 0);
                            ex.advance();
                        }
                    }
                }
                int outIdx = codec.dequeueOutputBuffer(info, 4000);
                if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) continue;
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue;
                if (outIdx < 0) continue;
                boolean last = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                    && info.presentationTimeUs + 800L >= targetUs) {
                    Image img = null;
                    Bitmap bmp = null;
                    try {
                        img = codec.getOutputImage(outIdx);
                        if (img != null) bmp = yuvToBitmap(img, rotation, colorStd, colorRange);
                    } catch (Throwable t) {
                        bmp = null;
                    } finally {
                        try { if (img != null) img.close(); } catch (Exception ignored) { }
                    }
                    if (bmp != null) {
                        Bitmap small = scaleTo(bmp, ClipFrames.SIZE);
                        if (small != bmp) bmp.recycle();
                        int[] captured = new int[ClipFrames.SIZE * ClipFrames.SIZE];
                        small.getPixels(captured, 0, ClipFrames.SIZE, 0, 0, ClipFrames.SIZE, ClipFrames.SIZE);
                        small.recycle();
                        rep.raw.add(captured);   // 0.4.30: matted later, once the whole clip is known
                        rep.frames++;
                        // 0.4.29: the next target is measured from the frame we just took, not from the old
                        // target. Any skipped buffer (a null image, a failed write) therefore stretches the target
                        // forward with it, instead of quietly compressing more source into the same loop.
                        targetUs = info.presentationTimeUs + frameUs;
                        if (firstPtsUs < 0) firstPtsUs = info.presentationTimeUs;
                        lastPtsUs = info.presentationTimeUs;
                    }
                }
                codec.releaseOutputBuffer(outIdx, false);
                if (last) eos = true;
                if (durUs > 0 && info.presentationTimeUs >= durUs) eos = true;   // one pass is enough
            }
            rep.spanUs = firstPtsUs < 0 ? 0L : Math.max(0L, lastPtsUs - firstPtsUs + frameUs);
            rep.sourceFps = declaredFps > 0 ? declaredFps
                : (rep.spanUs > 0 ? rep.frames * 1_000_000f / rep.spanUs : 0f);
            return rep.frames >= 2 ? rep : null;
        } catch (Throwable t) {
            diag.append("decode: MediaCodec YUV failed — ").append(t.getClass().getSimpleName()).append("\n");
            return null;
        } finally {
            try { if (codec != null) codec.stop(); } catch (Exception ignored) { }
            try { if (codec != null) codec.release(); } catch (Exception ignored) { }
            try { ex.release(); } catch (Exception ignored) { }
        }
    }

    /** YUV_420_888 (cropped, sub-sampled for speed) → ARGB bitmap, honouring colour standard, range, rotation. */
    private static Bitmap yuvToBitmap(Image img, int rotation, int colorStd, int colorRange) {
        Rect crop = img.getCropRect();
        int cw = crop != null ? crop.width() : img.getWidth();
        int ch = crop != null ? crop.height() : img.getHeight();
        int ox = crop != null ? crop.left : 0;
        int oy = crop != null ? crop.top : 0;
        int step = Math.max(1, Math.min(cw, ch) / DECODE_MAX);
        int w = Math.max(1, cw / step), h = Math.max(1, ch / step);

        Image.Plane[] p = img.getPlanes();
        ByteBuffer yb = p[0].getBuffer(), ub = p[1].getBuffer(), vb = p[2].getBuffer();
        int ys = p[0].getRowStride(), yp = p[0].getPixelStride();
        int us = p[1].getRowStride(), up = p[1].getPixelStride();
        int vs = p[2].getRowStride(), vp = p[2].getPixelStride();

        boolean limited = colorRange != MediaFormat.COLOR_RANGE_FULL;
        boolean bt709 = colorStd == MediaFormat.COLOR_STANDARD_BT709
            || colorStd == MediaFormat.COLOR_STANDARD_BT2020;
        float off = limited ? 16f : 0f, gain = limited ? 255f / 219f : 1f;
        int[] argb = new int[w * h];
        for (int j = 0; j < h; j++) {
            int sy = oy + j * step;
            int yRow = sy * ys + ox * yp;
            int cRow = (sy >> 1) * us + (ox >> 1) * up;
            int cRowV = (sy >> 1) * vs + (ox >> 1) * vp;
            for (int i = 0; i < w; i++) {
                int sx = ox + i * step;
                int Y = safeGet(yb, yRow + (sx - ox) * yp);
                int U = safeGet(ub, cRow + ((sx - ox) >> 1) * up) - 128;
                int V = safeGet(vb, cRowV + ((sx - ox) >> 1) * vp) - 128;
                float yv = (Y - off) * gain;
                float r, g, b;
                if (bt709) {
                    r = yv + 1.5748f * V;
                    g = yv - 0.1873f * U - 0.4681f * V;
                    b = yv + 1.8556f * U;
                } else {
                    r = yv + 1.402f * V;
                    g = yv - 0.344136f * U - 0.714136f * V;
                    b = yv + 1.772f * U;
                }
                argb[j * w + i] = 0xFF000000 | (clamp8(r) << 16) | (clamp8(g) << 8) | clamp8(b);
            }
        }
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        bmp.setPixels(argb, 0, w, 0, 0, w, h);
        return rotate(bmp, rotation);
    }

    private static int safeGet(ByteBuffer b, int pos) {
        if (b == null) return 128;
        if (pos < 0 || pos >= b.limit()) return 128;
        return b.get(pos) & 0xFF;
    }

    private static Bitmap rotate(Bitmap bmp, int rotation) {
        if (rotation == 0) return bmp;
        Matrix m = new Matrix();
        m.postRotate(rotation);
        Bitmap rot = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
        if (rot != bmp) bmp.recycle();
        return rot;
    }

    // ---- path 2: RGBA ImageReader surface (kept as a fallback) -----------------------------------------

    private static Report decodeSurface(Context ctx, Uri uri, File dir, StringBuilder diag) {
        MediaExtractor ex = new MediaExtractor();
        MediaCodec codec = null;
        ImageReader reader = null;
        try {
            ex.setDataSource(ctx, uri, null);
            int track = -1;
            MediaFormat fmt = null;
            String mime = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String m = f.getString(MediaFormat.KEY_MIME);
                if (m != null && m.startsWith("video/")) { track = i; fmt = f; mime = m; break; }
            }
            if (track < 0 || fmt == null) return null;
            ex.selectTrack(track);
            int w = fmt.getInteger(MediaFormat.KEY_WIDTH), h = fmt.getInteger(MediaFormat.KEY_HEIGHT);
            long durUs = fmt.containsKey(MediaFormat.KEY_DURATION) ? fmt.getLong(MediaFormat.KEY_DURATION) : -1L;
            int rotation = fmt.containsKey("rotation-degrees") ? fmt.getInteger("rotation-degrees") : 0;
            reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3);
            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(fmt, reader.getSurface(), null, 0);   // never re-created: the codec keeps this surface
            codec.start();

            diag.append("decode: MediaCodec surface RGBA (fallback)\n")
                .append("source: ").append(w).append("×").append(h).append(" · rotation ").append(rotation)
                .append("°\n");

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            Report rep = new Report();
            int[] prevSample = null;
            long frameUs = (long) (1_000_000d / ClipFrames.FPS);
            long targetUs = 0L;
            long firstPtsUs = -1L, lastPtsUs = -1L;
            boolean inputDone = false, eos = false;
            long deadline = System.currentTimeMillis() + 60000L;
            float sumMotion = 0f;
            int motionCount = 0;
            while (!eos && rep.frames < ClipFrames.CAPTURE_MAX && System.currentTimeMillis() < deadline) {
                if (!inputDone) {
                    int inIdx = codec.dequeueInputBuffer(4000);
                    if (inIdx >= 0) {
                        ByteBuffer ib = codec.getInputBuffer(inIdx);
                        int sz = ib == null ? -1 : ex.readSampleData(ib, 0);
                        if (sz < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sz, ex.getSampleTime(), 0);
                            ex.advance();
                        }
                    }
                }
                int outIdx = codec.dequeueOutputBuffer(info, 4000);
                if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) continue;
                if (outIdx < 0) continue;
                boolean last = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                codec.releaseOutputBuffer(outIdx, true);
                if (info.presentationTimeUs + 800L >= targetUs || last) {
                    Image im = null;
                    try { im = reader.acquireLatestImage(); } catch (Exception ignored) { }
                    if (im != null) {
                        Bitmap bmp = null;
                        try { bmp = rgbaBitmapFrom(im); } catch (Throwable t) { bmp = null; }
                        try { im.close(); } catch (Exception ignored) { }
                        if (bmp != null) {
                            bmp = rotate(bmp, rotation);
                            Bitmap small = scaleTo(bmp, ClipFrames.SIZE);
                            if (small != bmp) bmp.recycle();
                        int[] captured = new int[ClipFrames.SIZE * ClipFrames.SIZE];
                        small.getPixels(captured, 0, ClipFrames.SIZE, 0, 0, ClipFrames.SIZE, ClipFrames.SIZE);
                        small.recycle();
                        rep.raw.add(captured);   // 0.4.30: matted later, once the whole clip is known
                        rep.frames++;
                            targetUs = info.presentationTimeUs + frameUs;   // self-correcting, as above
                            if (firstPtsUs < 0) firstPtsUs = info.presentationTimeUs;
                            lastPtsUs = info.presentationTimeUs;
                        }
                    }
                }
                if (last) eos = true;
                if (durUs > 0 && info.presentationTimeUs >= durUs) eos = true;
            }
            rep.spanUs = firstPtsUs < 0 ? 0L : Math.max(0L, lastPtsUs - firstPtsUs + frameUs);
            return rep.frames >= 2 ? rep : null;
        } catch (Throwable t) {
            diag.append("decode: surface fallback failed — ").append(t.getClass().getSimpleName()).append("\n");
            return null;
        } finally {
            try { if (codec != null) codec.stop(); } catch (Exception ignored) { }
            try { if (codec != null) codec.release(); } catch (Exception ignored) { }
            try { if (reader != null) reader.close(); } catch (Exception ignored) { }
            try { ex.release(); } catch (Exception ignored) { }
        }
    }

    private static Bitmap rgbaBitmapFrom(Image img) {
        Image.Plane p = img.getPlanes()[0];
        ByteBuffer buf = p.getBuffer();
        int w = img.getWidth(), h = img.getHeight();
        int rowStride = p.getRowStride(), pixelStride = p.getPixelStride();
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        buf.rewind();
        if (pixelStride == 4 && rowStride == w * 4) {
            bmp.copyPixelsFromBuffer(buf);
            return bmp;
        }
        byte[] row = new byte[rowStride];
        int[] px = new int[w * h];
        for (int y = 0; y < h; y++) {
            buf.position(Math.min(buf.limit(), y * rowStride));
            int n = Math.min(rowStride, buf.remaining());
            buf.get(row, 0, n);
            for (int x = 0; x < w; x++) {
                int o = x * pixelStride;
                px[y * w + x] = 0xFF000000 | ((row[o] & 255) << 16) | ((row[o + 1] & 255) << 8) | (row[o + 2] & 255);
            }
        }
        bmp.setPixels(px, 0, w, 0, 0, w, h);
        return bmp;
    }

    // ---- path 3: the retriever, as a last resort -------------------------------------------------------

    private static Report decodeRetriever(Context ctx, Uri uri, File dir, StringBuilder diag) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(ctx, uri);
            long durMs = 1000L;
            try {
                String ms = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                if (ms != null) durMs = Long.parseLong(ms.trim());
            } catch (Exception ignored) { }
            if (durMs <= 0) durMs = 1000L;
            long spanMs = Math.min(durMs, 3000L);       // 1:1: the first 3 s, never the whole clip squeezed
            diag.append("decode: basic reader (keyframes — last resort)\n")
                .append("source: ").append(durMs).append(" ms · sampling first ").append(spanMs).append(" ms\n");
            Report rep = new Report();
            int[] prevSample = null;
            float sumMotion = 0f;
            int motionCount = 0;
            int want = (int) Math.round(spanMs / 1000d * ClipFrames.FPS);
            if (want < 2) want = 2;
            if (want > ClipFrames.COUNT) want = ClipFrames.COUNT;
            for (int i = 0; i < want; i++) {
                long atMs = Math.round(1000d * i / ClipFrames.FPS);
                Bitmap f = r.getFrameAtTime(atMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST);
                if (f == null) continue;
                Bitmap small = scaleTo(f, ClipFrames.SIZE);
                if (small != f) f.recycle();
                        int[] captured = new int[ClipFrames.SIZE * ClipFrames.SIZE];
                        small.getPixels(captured, 0, ClipFrames.SIZE, 0, 0, ClipFrames.SIZE, ClipFrames.SIZE);
                        small.recycle();
                        rep.raw.add(captured);   // 0.4.30: matted later, once the whole clip is known
                        rep.frames++;
            }
            r.release();
            rep.spanUs = (long) (spanMs * 1000d);
            rep.sourceFps = ClipFrames.FPS;
            return rep.frames >= 2 ? rep : null;
        } catch (Exception e) {
            try { r.release(); } catch (Exception ignored) { }
            return null;
        } catch (OutOfMemoryError e) {
            return null;
        }
    }

    // ---- the matte ------------------------------------------------------------------------------------

    /**
     * The background key: decided once from the first frame (which kind of background this is), then applied to
     * every frame with erosion, feathering, spill suppression and colour decontamination.
     */


    private static float smooth(float a, float b, float x) {
        if (b <= a) return x >= b ? 1f : 0f;
        float t = (x - a) / (b - a);
        if (t < 0f) t = 0f;
        else if (t > 1f) t = 1f;
        return t * t * (3f - 2f * t);
    }

    private static float clamp01(float v) { return v < 0f ? 0f : v > 1f ? 1f : v; }

    private static int clamp8(float v) { return v < 0f ? 0 : v > 255f ? 255 : Math.round(v); }

    /** Kept for callers that want to know whether a file looks like video before importing it. */
    public static boolean looksLikeVideo(String mimeOrName) {
        if (mimeOrName == null) return false;
        String s = mimeOrName.toLowerCase(java.util.Locale.ROOT);
        return s.startsWith("video/") || s.endsWith(".mp4") || s.endsWith(".mkv") || s.endsWith(".webm")
            || s.endsWith(".mov") || s.endsWith(".m4v") || s.endsWith(".3gp") || s.endsWith(".gif");
    }
}
