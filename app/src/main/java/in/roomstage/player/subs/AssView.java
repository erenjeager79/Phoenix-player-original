package in.roomstage.player.subs;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Process;
import android.view.View;

import java.io.File;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 0.2.8: draws full ASS/SSA subtitles (libass) over the video. libass runs on this view's own thread ("ass-render"): it
 * applies AssFeed's queue, renders the newest playback position at the size of the video rectangle on screen, and hands the
 * changed area (a premultiplied RGBA box) to the UI thread, which copies it into a Bitmap and draws it 1:1 at its position.
 * Nothing here runs on the playback thread, so heavy typesetting can drop subtitle frames but never video or audio.
 */
public final class AssView extends View {
    public final AssFeed feed = new AssFeed();

    private HandlerThread thread;
    private Handler worker;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final AtomicBoolean scheduled = new AtomicBoolean();

    // set on the UI thread, read on the render thread
    private volatile int frameL, frameT, frameW, frameH, videoW, videoH;
    private volatile float scale = 1f;
    private volatile int sizeSerial;

    // render thread only
    private Ass ass;
    private boolean hadFonts;
    private ByteBuffer buf;
    private long lastMs = Long.MIN_VALUE;
    private int lastSizeSerial = -1;
    private long fileKey;
    private boolean pictureShown;
    /** The current track as commands (RESET/FILE + CHUNKs), replayed when the libass instance is recreated for a new video. */
    private final java.util.ArrayList<AssFeed.Cmd> log = new java.util.ArrayList<>();
    private volatile boolean uiBusy; // buf handed to the UI and not copied yet

    // UI thread only
    private Bitmap shown;
    private int shownX, shownY;
    private boolean hasPicture;

    /** Last render time in ms (render thread), for the info overlay. */
    public volatile float lastRenderMs;
    public volatile String status = "idle";

    public AssView(Context c) {
        super(c);
        setWillNotDraw(false);
        feed.setWake(this::schedule);
    }

    /** Starts the render thread (the system fonts are scanned on it, the first time an ASS track is shown). */
    public void start() {
        if (thread != null) return;
        thread = new HandlerThread("ass-render", Process.THREAD_PRIORITY_DISPLAY);
        thread.start();
        worker = new Handler(thread.getLooper());
        schedule();
    }

    public void release() {
        HandlerThread t = thread;
        thread = null;
        if (t == null) return;
        Handler w = worker;
        w.post(() -> { if (ass != null) { ass.release(); ass = null; } t.quitSafely(); });
        ui.post(() -> { shown = null; hasPicture = false; invalidate(); });
    }

    /** Video rectangle on screen (view pixels), like SubtitleOverlay.setVideoRect. */
    public void setVideoRect(int l, int t, int r, int b) {
        if (l == frameL && t == frameT && r - l == frameW && b - t == frameH) return;
        frameL = l; frameT = t; frameW = r - l; frameH = b - t;
        sizeSerial++;
        schedule();
        invalidate();
    }

    /** The video's own size (pixel aspect for libass; 0 = unknown). */
    public void setVideoSize(int w, int h) {
        if (w == videoW && h == videoH) return;
        videoW = w; videoH = h;
        sizeSerial++;
        schedule();
    }

    /** User size multiplier for ASS text (1 = as authored). */
    public void setScale(float s) { if (s != scale) { scale = s; sizeSerial++; schedule(); } }

    private void schedule() {
        Handler w = worker;
        if (w != null && !scheduled.getAndSet(true)) w.post(this::pass);
    }

    // ---------------------------------------------------------------- render thread
    private void pass() {
        scheduled.set(false);
        if (uiBusy) return; // the UI re-schedules after copying
        boolean dataChanged = false;
        AssFeed.Cmd c;
        while ((c = feed.queue.poll()) != null) {
            // libass (and the system font scan) starts with the first ASS track or attached font, not for every video
            if (ass == null && (c.type == AssFeed.RESET || c.type == AssFeed.FILE || c.type == AssFeed.FONT && c.data != null)) createAss();
            if (ass == null) continue;
            if (c.type == AssFeed.FONT && "-new-video-".equals(c.name)) {
                if (hadFonts) { // drop the previous file's attached fonts: new instance, current track replayed into it
                    ass.release(); ass = null; hadFonts = false; fileKey = 0;
                    createAss();
                    lastSizeSerial = -1;
                    if (ass != null) for (AssFeed.Cmd l : log) apply(l);
                    dataChanged = true;
                }
                continue;
            }
            dataChanged |= apply(c);
            if (c.type == AssFeed.RESET || c.type == AssFeed.FILE || c.type == AssFeed.OFF) log.clear();
            if ((c.type == AssFeed.RESET || c.type == AssFeed.FILE || c.type == AssFeed.CHUNK) && log.size() < 200000) log.add(c);
        }
        long ms = feed.positionMs;
        if (ass == null || ms == Long.MIN_VALUE || !ass.hasTrack() || frameW <= 0 || frameH <= 0) {
            if (pictureShown) publishEmpty();
            return;
        }
        if (feed.fontsPending()) { // this file's attached fonts are still being read: wait a little (re-checked every 100 ms)
            Handler w = worker;
            if (w != null) w.postDelayed(this::schedule, 100);
            lastSizeSerial = -1; // render with force once the fonts are in
            return;
        }
        boolean force = dataChanged;
        int ss = sizeSerial;
        if (ss != lastSizeSerial) {
            lastSizeSerial = ss;
            ass.setSize(frameW, frameH, videoW, videoH, scale);
            force = true;
        }
        if (!force && ms == lastMs) return;
        lastMs = ms;
        long t0 = System.nanoTime();
        if (buf == null) buf = ByteBuffer.allocateDirect(256 * 1024);
        int r = ass.render(ms, force, buf);
        if (r < 0) {
            int need = -r;
            buf = ByteBuffer.allocateDirect(Math.max(need, buf.capacity() * 2));
            r = ass.render(ms, true, buf);
        }
        lastRenderMs = (System.nanoTime() - t0) / 1e6f;
        if (r == 2) { if (pictureShown) publishEmpty(); }
        else if (r == 1) publish(ass.box().clone());
    }

    /** @return true if the picture may have changed */
    private boolean apply(AssFeed.Cmd c) {
        switch (c.type) {
            case AssFeed.RESET: ass.newTrack(c.data); fileKey = 0; return true;
            case AssFeed.FILE: {
                long k = key(c.data);
                if (k != fileKey || !ass.hasTrack()) { ass.readFile(c.data); fileKey = k; return true; }
                return false;
            }
            case AssFeed.CHUNK: ass.chunk(c.data, 0, c.data.length, c.a, c.b); return true;
            case AssFeed.FONT: if (c.data != null) { ass.addFont(c.name, c.data); hadFonts = true; return true; } return false;
            case AssFeed.OFF: ass.freeTrack(); fileKey = 0; return true;
        }
        return false;
    }

    private void createAss() {
        String def = null;
        for (String f : new String[]{"/system/fonts/Roboto-Regular.ttf", "/system/fonts/NotoSans-Regular.ttf", "/system/fonts/DroidSans.ttf"})
            if (new File(f).canRead()) { def = f; break; }
        long t0 = System.nanoTime();
        status = "scanning system fonts";
        Ass a = new Ass(Ass.ANDROID_FONTS, def, "Roboto");
        if (!a.ok()) { status = "libass failed to start: " + Ass.version(); return; }
        ass = a;
        int[] fs = Ass.fontStats();
        status = fs[0] + " system font faces (" + Math.round((System.nanoTime() - t0) / 1e6) + " ms)";
    }

    private static long key(byte[] d) {
        long h = d.length;
        for (int i = 0; i < d.length; i += Math.max(1, d.length / 4096)) h = h * 31 + d[i];
        return h == 0 ? 1 : h;
    }

    private void publishEmpty() {
        pictureShown = false;
        ui.post(() -> { hasPicture = false; invalidate(); });
    }

    private void publish(int[] box) {
        pictureShown = true;
        uiBusy = true;
        final ByteBuffer b = buf;
        ui.post(() -> {
            try {
                int w = box[2], h = box[3];
                if (shown == null || shown.getAllocationByteCount() < w * h * 4) {
                    shown = Bitmap.createBitmap(Math.max(w, 1), Math.max(h, 1), Bitmap.Config.ARGB_8888);
                    shown.setPremultiplied(true);
                } else if (shown.getWidth() != w || shown.getHeight() != h) shown.reconfigure(w, h, Bitmap.Config.ARGB_8888);
                b.rewind();
                shown.copyPixelsFromBuffer(b); // bytes R, G, B, A (premultiplied), as rs_ass.c writes them
                shownX = box[0]; shownY = box[1];
                hasPicture = true;
            } catch (RuntimeException e) {
                hasPicture = false;
            }
            invalidate();
            uiBusy = false;
            schedule();
        });
    }

    // ---------------------------------------------------------------- UI thread
    @Override
    protected void onDraw(Canvas canvas) {
        if (!hasPicture || shown == null) return;
        canvas.drawBitmap(shown, frameL + shownX, frameT + shownY, null);
    }

    /** One line for the info overlay. */
    public String infoLine() {
        return "ASS (libass): " + status + (feed.attachedFonts > 0 ? " + " + feed.attachedFonts + " attached" : "") + (feed.showing() ? String.format(java.util.Locale.US, ", render %.1f ms", lastRenderMs) : "");
    }
}
