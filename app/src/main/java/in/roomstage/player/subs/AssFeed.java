package in.roomstage.player.subs;

import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * 0.2.8: hand-over from AssRenderer (playback thread) to AssView's render thread, which owns libass. The renderer never
 * waits: it queues the subtitle data and publishes the playback position; the render thread applies the queue in order and
 * renders the newest position.
 */
public final class AssFeed {
    /** The feed of the current player (set by the activity before the player is built; null = nobody draws ASS). */
    public static volatile AssFeed current;

    static final int RESET = 1, FILE = 2, CHUNK = 3, FONT = 4, OFF = 5;

    static final class Cmd {
        final int type; final byte[] data; final long a, b; final String name;
        Cmd(int type, byte[] data, long a, long b, String name) { this.type = type; this.data = data; this.a = a; this.b = b; this.name = name; }
    }

    final ConcurrentLinkedQueue<Cmd> queue = new ConcurrentLinkedQueue<>();
    /** Subtitle time to show (ms), Long.MIN_VALUE = nothing selected. */
    volatile long positionMs = Long.MIN_VALUE;
    volatile int serial;
    private volatile Runnable wake;

    void setWake(Runnable r) { wake = r; }

    private void poke() { serial++; Runnable r = wake; if (r != null) r.run(); }

    /** New muxed ASS track (header = MKV CodecPrivate, may be null). */
    public void reset(byte[] header) { queue.add(new Cmd(RESET, header, 0, 0, null)); poke(); }

    /** A whole side-loaded .ass/.ssa file. */
    public void file(byte[] data) { queue.add(new Cmd(FILE, data, 0, 0, null)); poke(); }

    public void chunk(byte[] data, long startMs, long durMs) { queue.add(new Cmd(CHUNK, data, startMs, durMs, null)); poke(); }

    /** Font attached to the video file (MKV attachment). Fonts stay for the whole playback session. */
    public void font(String name, byte[] data) { queue.add(new Cmd(FONT, data, 0, 0, name)); poke(); }

    /**
     * A different video starts: fonts attached to the previous file are dropped. With expectFonts the first subtitle waits
     * (at most FONT_WAIT_MS) for this file's attached fonts, so it does not flash in a stand-in font.
     */
    public void newVideo(boolean expectFonts) {
        fontsPendingUntilNs = expectFonts ? System.nanoTime() + FONT_WAIT_MS * 1000000L : 0;
        attachedFonts = 0;
        queue.add(new Cmd(FONT, null, 0, 0, "-new-video-"));
        poke();
    }

    /** All attached fonts of the current video have been queued (n of them). */
    public void fontsDone(int n) { attachedFonts = n; fontsPendingUntilNs = 0; poke(); }

    public static final long FONT_WAIT_MS = 3000;
    volatile long fontsPendingUntilNs;
    public volatile int attachedFonts;

    boolean fontsPending() { long u = fontsPendingUntilNs; return u != 0 && System.nanoTime() < u; }

    /** Track deselected / renderer disabled: clear the picture and drop the track. */
    public void off() { positionMs = Long.MIN_VALUE; queue.add(new Cmd(OFF, null, 0, 0, null)); poke(); }

    public void position(long ms) { if (ms != positionMs) { positionMs = ms; poke(); } }

    /** True while an ASS track is selected and being drawn. */
    public boolean showing() { return positionMs != Long.MIN_VALUE; }
}
