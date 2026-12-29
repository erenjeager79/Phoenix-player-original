package in.roomstage.player.video;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.decoder.Decoder;
import androidx.media3.decoder.DecoderException;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.decoder.VideoDecoderOutputBuffer;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * 0.2.7: Media3 {@link Decoder} around libroomstageVideo.so. One worker thread sends access units to FFmpeg and moves every
 * finished picture (with bwdif: one per field) into an output buffer. The picture stays in native memory
 * ({@code decoderPrivate} = AVFrame handle) until it is rendered into the Surface as YV12 or the buffer is released.
 * Flush (seek) is generation-based: pictures of an older generation are dropped wherever they are.
 */
public final class FfVideoDecoder implements Decoder<DecoderInputBuffer, VideoDecoderOutputBuffer, FfVideoDecoder.FfVideoException> {
    public static final class FfVideoException extends DecoderException {
        public FfVideoException(String m) { super(m); }
    }

    private static final int NUM_IN = 8, NUM_OUT = 12;

    public final String codec;
    public final boolean deinterlace;
    private final long ctx;
    private final Object lock = new Object();
    private final ArrayDeque<DecoderInputBuffer> freeIn = new ArrayDeque<>(), queuedIn = new ArrayDeque<>();
    private final ArrayDeque<VideoDecoderOutputBuffer> freeOut = new ArrayDeque<>(), readyOut = new ArrayDeque<>();
    private final List<VideoDecoderOutputBuffer> allOut = new ArrayList<>();
    private final long[] meta = new long[4];
    private final Thread thread;
    private DecoderInputBuffer dequeuedIn;
    private boolean flushPending, released, closed;
    private int generation;
    private long startUs = C.TIME_UNSET;
    private FfVideoException error;
    private ByteBuffer scratch;

    // diagnostics (read from the UI thread)
    public volatile long framesOut, decodeNs, inputs;
    public volatile int width, height;
    /** 0.13.1: worker threads handed to the decoder. */
    public final int threadsUsed;
    public volatile boolean interlacedSeen, fullRange, chroma422;
    /** 0.4.4: display times for files that store decode-order times (decoder thread only, except the read-only getters). */
    final FrameTimes times = new FrameTimes();
    /** 0.3.0: bits per sample of the last picture, and its chroma layout (0 = 4:2:0, 1 = 4:2:2, 2 = 4:4:4, 3 = mono). */
    public volatile int bitDepth = 8, chroma;
    /** FFmpeg AVColorSpace of the last picture (0.2.7.1 info line). */
    public volatile int avColorSpace = 2;

    public FfVideoDecoder(Format f, String codec, int threads, boolean deinterlace, int maxInputSize) throws FfVideoException {
        if (!FfVideo.available()) throw new FfVideoException("FFmpeg video library not loaded: " + FfVideo.LOAD_ERROR);
        this.codec = codec;
        this.threadsUsed = threads; // 0.13.1: Details says which number the decoder actually got
        this.deinterlace = deinterlace;
        byte[] extra = extradata(f);
        // 0.13.6 (G3): the grain / frame-delay knobs exist for the app's dav1d only — every other codec opens
        // with the default pair, which builds no options dictionary at all (native side unchanged for them).
        int[] dav1d = "libdav1d".equals(codec) ? FfVideo.dav1dOpenOptions(FfVideo.av1ApplyGrain, FfVideo.av1MaxFrameDelay) : new int[]{-1, 0};
        ctx = FfVideo.nOpen(codec, extra, Math.max(0, f.width), Math.max(0, f.height), threads, deinterlace ? 1 : 0, dav1d[0], dav1d[1]);
        if (ctx == 0) throw new FfVideoException("FFmpeg could not open the " + codec + " decoder");
        for (int i = 0; i < NUM_IN; i++) {
            DecoderInputBuffer b = new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT);
            b.ensureSpaceForWrite(maxInputSize);
            freeIn.add(b);
        }
        for (int i = 0; i < NUM_OUT; i++) {
            VideoDecoderOutputBuffer o = new VideoDecoderOutputBuffer(this::releaseOutput);
            allOut.add(o);
            freeOut.add(o);
        }
        thread = new Thread(this::run, "Phoenix:FfVideo");
        thread.start();
    }

    /** Codec data as FFmpeg expects it: VC-1 = the sequence (+ entry point) header, MPEG-2 / H.264 = all init blobs. */
    static byte[] extradata(Format f) {
        List<byte[]> init = f.initializationData;
        if (init == null || init.isEmpty()) return null;
        int n = 0;
        for (byte[] b : init) n += b.length;
        byte[] r = new byte[n];
        int o = 0;
        for (byte[] b : init) { System.arraycopy(b, 0, r, o, b.length); o += b.length; }
        return r;
    }

    @Override public String getName() { return "ffmpeg-" + codec + (deinterlace ? "+bwdif" : ""); }

    @Override public void setOutputStartTimeUs(long outputStartTimeUs) { synchronized (lock) { startUs = outputStartTimeUs; } }

    @Override
    public DecoderInputBuffer dequeueInputBuffer() throws FfVideoException {
        synchronized (lock) {
            maybeThrow();
            if (dequeuedIn != null) return null;
            dequeuedIn = freeIn.poll();
            return dequeuedIn;
        }
    }

    @Override
    public void queueInputBuffer(DecoderInputBuffer b) throws FfVideoException {
        synchronized (lock) {
            maybeThrow();
            if (b != dequeuedIn) throw new IllegalArgumentException("not the dequeued input buffer");
            dequeuedIn = null;
            queuedIn.add(b);
            lock.notifyAll();
        }
    }

    @Override
    public VideoDecoderOutputBuffer dequeueOutputBuffer() throws FfVideoException {
        synchronized (lock) {
            maybeThrow();
            return readyOut.poll();
        }
    }

    @Override
    public void flush() {
        synchronized (lock) {
            flushPending = true;
            generation++;
            if (dequeuedIn != null) { dequeuedIn.clear(); freeIn.add(dequeuedIn); dequeuedIn = null; }
            while (!queuedIn.isEmpty()) { DecoderInputBuffer b = queuedIn.poll(); b.clear(); freeIn.add(b); }
            while (!readyOut.isEmpty()) readyOut.poll().release();
            lock.notifyAll();
        }
    }

    @Override
    public void release() {
        synchronized (lock) { released = true; lock.notifyAll(); }
        try { thread.join(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        synchronized (lock) {
            for (VideoDecoderOutputBuffer o : allOut) if (o.decoderPrivate != 0) { FfVideo.nFreeFrame(o.decoderPrivate); o.decoderPrivate = 0; }
            if (!closed) { FfVideo.nClose(ctx); closed = true; }
        }
        if (FfVideo.active == this) FfVideo.active = null;
    }

    /** Renders the frame of an output buffer into the surface (YV12). Called by the renderer on the playback thread. */
    public void renderToSurface(VideoDecoderOutputBuffer o, Object surface) throws FfVideoException {
        int r;
        long t0 = System.nanoTime();
        synchronized (lock) {
            if (closed || o.decoderPrivate == 0) return;
            r = FfVideo.nRender(ctx, surface, o.decoderPrivate);
        }
        long dt = System.nanoTime() - t0; // 0.4.3: drawing time (Surface buffer wait + copy)
        renderNs += dt;
        renders++;
        if (dt > renderMaxNs) renderMaxNs = dt;
        FfVideo.markCpuDrawn(surface); // 0.2.7.1 (also after a failed lock: the connection may already exist)
        if (r != 0) throw new FfVideoException("render to surface failed (" + r + ")");
    }

    /** Test hook: tightly packed planes of an output buffer (like FFmpeg's framemd5 input). */
    public byte[] planes(VideoDecoderOutputBuffer o) {
        int n = FfVideo.nCopyPlanes(o.decoderPrivate, null);
        if (n <= 0) return new byte[0];
        byte[] b = new byte[n];
        FfVideo.nCopyPlanes(o.decoderPrivate, b);
        return b;
    }

    /** 0.3.0 test hook: the 8-bit YV12 bytes the Surface would get for this picture (stride = width). */
    public byte[] yv12(VideoDecoderOutputBuffer o) {
        int n = FfVideo.nToYv12(o.decoderPrivate, null);
        if (n <= 0) return new byte[0];
        byte[] b = new byte[n];
        return FfVideo.nToYv12(o.decoderPrivate, b) == n ? b : new byte[0];
    }

    private void releaseOutput(VideoDecoderOutputBuffer o) {
        synchronized (lock) {
            if (o.decoderPrivate != 0) { FfVideo.nFreeFrame(o.decoderPrivate); o.decoderPrivate = 0; }
            o.clear();
            if (!freeOut.contains(o)) freeOut.add(o);
            lock.notifyAll();
        }
    }

    private void maybeThrow() throws FfVideoException { if (error != null) throw error; }

    // ---------------------------------------------------------------- worker thread
    private void run() {
        // 0.4.3: above normal apps and the UI, below audio (the playback thread runs at THREAD_PRIORITY_AUDIO, the system's own
        // decoders at high priority too). At normal priority a single-threaded decode (VC-1) can sit on a little core for a while.
        try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY); } catch (Throwable ignored) { }
        try {
            while (step()) { }
        } catch (InterruptedException ignored) {
        } catch (Throwable t) {
            synchronized (lock) { error = new FfVideoException("FFmpeg video decoder: " + t); }
        }
    }

    private boolean step() throws InterruptedException {
        DecoderInputBuffer in;
        int gen;
        boolean doFlush;
        synchronized (lock) {
            while (!released && queuedIn.isEmpty() && !flushPending) lock.wait();
            if (released) return false;
            doFlush = flushPending;
            flushPending = false;
            in = queuedIn.poll();
            gen = generation;
        }
        if (doFlush) { FfVideo.nFlush(ctx); times.flush(); }
        if (in == null) return true;
        int r;
        boolean eos = in.isEndOfStream();
        if (eos) r = FfVideo.nSend(ctx, null, 0, 0, 0, false);
        else {
            ByteBuffer d = in.data;
            int off = d == null ? 0 : d.position(), size = d == null ? 0 : d.remaining();
            if (d != null && !d.isDirect()) {
                if (scratch == null || scratch.capacity() < size) scratch = ByteBuffer.allocateDirect(Math.max(size, 1 << 20));
                scratch.clear();
                scratch.put(d.duplicate());
                d = scratch;
                off = 0;
            }
            if (size > 0) times.input(in.timeUs); // 0.4.4
            r = size > 0 ? FfVideo.nSend(ctx, d, off, size, in.timeUs, in.isKeyFrame()) : 0;
            inputs++;
        }
        long[] st = new long[4];
        FfVideo.nStats(ctx, st);
        decodeNs = st[1];
        if (st[2] != 0) interlacedSeen = true;
        if (r < 0) {
            synchronized (lock) {
                error = new FfVideoException("FFmpeg " + codec + " error " + r);
                in.clear();
                if (!freeIn.contains(in)) freeIn.add(in);
            }
            return false;
        }
        if (!collect(gen)) return false;
        synchronized (lock) {
            in.clear();
            if (!freeIn.contains(in)) freeIn.add(in);
            if (eos && gen == generation) {
                while (freeOut.isEmpty() && !released && gen == generation) lock.wait();
                if (released) return false;
                if (gen == generation) {
                    VideoDecoderOutputBuffer o = freeOut.pop();
                    o.addFlag(C.BUFFER_FLAG_END_OF_STREAM);
                    readyOut.add(o);
                }
            }
            lock.notifyAll();
        }
        return true;
    }

    /** Ready native frames -> output buffers. Frames of an old generation (flushed meanwhile) are freed. */
    private boolean collect(int gen) throws InterruptedException {
        for (;;) {
            long fr = FfVideo.nReceive(ctx, meta);
            if (fr == 0) return true;
            synchronized (lock) {
                while (freeOut.isEmpty() && !released && gen == generation) lock.wait();
                if (released) { FfVideo.nFreeFrame(fr); return false; }
                if (gen != generation) { FfVideo.nFreeFrame(fr); continue; }
                VideoDecoderOutputBuffer o = freeOut.pop();
                // 0.4.4: deinterlaced output has two pictures per packet (times from bwdif); else re-sort decode-order times
                long showUs = deinterlace && interlacedSeen ? meta[0] : times.output(meta[0]);
                meta[0] = showUs;
                o.init(meta[0], C.VIDEO_OUTPUT_MODE_SURFACE_YUV, null);
                o.width = (int) meta[1];
                o.height = (int) meta[2];
                o.decoderPrivate = fr;
                long flags = meta[3];
                o.colorspace = colorspace((int) (flags >> 8 & 0xff), o.height);
                if (startUs != C.TIME_UNSET && meta[0] < startUs) o.shouldBeSkipped = true;
                width = o.width;
                height = o.height;
                fullRange = (flags & 2) != 0;
                chroma422 = (flags & 4) != 0;
                int bd = (int) (flags >> 20 & 0x1f);
                bitDepth = bd > 0 ? bd : 8;
                chroma = (int) (flags >> 25 & 3);
                avColorSpace = (int) (flags >> 8 & 0xff);
                framesOut++;
                readyOut.add(o);
            }
        }
    }

    static int colorspace(int avcol, int height) {
        switch (avcol) {
            case 1: return VideoDecoderOutputBuffer.COLORSPACE_BT709;
            case 5: case 6: return VideoDecoderOutputBuffer.COLORSPACE_BT601;
            case 9: case 10: return VideoDecoderOutputBuffer.COLORSPACE_BT2020;
            default: return height > 576 ? VideoDecoderOutputBuffer.COLORSPACE_BT709 : VideoDecoderOutputBuffer.COLORSPACE_BT601;
        }
    }

    /** 0.2.7.1: what the decoder delivers, e.g. "8-bit 4:2:0 · BT.709 · limited range" (the file often signals nothing). */
    public String pictureFormat() {
        if (framesOut == 0) return "";
        String cs;
        switch (avColorSpace) {
            case 1: cs = "BT.709"; break;
            case 5: case 6: cs = "BT.601"; break;
            case 9: case 10: cs = "BT.2020"; break;
            default: cs = (height > 576 ? "BT.709" : "BT.601") + " (not signalled, assumed from the size)";
        }
        String sub = chroma == 3 ? "monochrome" : chroma == 2 ? "4:4:4 (shown as 4:2:0)" : chroma == 1 || chroma422 ? "4:2:2 (shown as 4:2:0)" : "4:2:0";
        String depth = bitDepth > 8 ? bitDepth + "-bit (shown as 8-bit, dithered)" : "8-bit";
        return depth + " " + sub + " \u00b7 " + cs + " \u00b7 " + (fullRange ? "full range" : "limited range");
    }

    // 0.4.3 drop diagnostics (written on the playback thread, read for the info overlay)
    private volatile long renderNs, renders, renderMaxNs, drops, dropsDecoderBehind, dropsWaiting, worstLateUs, keyframeSkips;

    /**
     * 0.4.3: the renderer dropped a late picture (earlyUs < 0). If no newer picture was ready, the decoder was behind; if newer
     * pictures were already waiting, the playback/drawing side was late.
     */
    public void noteDrop(long earlyUs) {
        boolean waiting;
        synchronized (lock) { waiting = !readyOut.isEmpty(); }
        drops++;
        if (waiting) dropsWaiting++; else dropsDecoderBehind++;
        if (-earlyUs > worstLateUs) worstLateUs = -earlyUs;
    }

    /** 0.4.3: the renderer found a picture over 0.5 s late (Media3 then tries to skip to the next key frame). */
    public void noteKeyframeSkip() { keyframeSkips++; }

    /** 0.4.4: the file stores decode-order frame times; pictures get re-sorted display times. */
    public boolean timesReordered() { return times.reordering(); }

    /** 0.4.3: e.g. "dropped late: 200 (decoder behind 30 · pictures waiting 170) · worst 120 ms late · drawing avg 3.1 / max 18 ms". */
    public String dropStats() {
        long n = renders;
        String draw = n > 0 ? String.format(java.util.Locale.US, "drawing avg %.1f / max %.0f ms", renderNs / 1e6 / n, renderMaxNs / 1e6) : "";
        if (drops == 0 && keyframeSkips == 0) return draw.isEmpty() ? "" : "no late pictures \u00b7 " + draw;
        return String.format(java.util.Locale.US, "dropped late: %d (decoder behind %d \u00b7 pictures waiting %d) \u00b7 worst %.0f ms late%s%s",
            drops, dropsDecoderBehind, dropsWaiting, worstLateUs / 1000.0, keyframeSkips > 0 ? " \u00b7 over 0.5 s behind " + keyframeSkips + "\u00d7" : "",
            draw.isEmpty() ? "" : " \u00b7 " + draw);
    }

    /** Decode speed: average ms per decoded access unit (decode + deinterlace), or 0. */
    public float msPerInput() { long n = inputs; return n > 0 ? decodeNs / 1e6f / n : 0f; }

    /** 0.13.7 (GOAL I, DG-7): average ms spent drawing one picture on the screen (the lock + copy), or 0. */
    public float drawingMs() { long n = renders; return n > 0 ? renderNs / 1e6f / n : 0f; }
}
