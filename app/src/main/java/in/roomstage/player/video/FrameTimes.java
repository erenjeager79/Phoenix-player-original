package in.roomstage.player.video;

import java.util.PriorityQueue;

/**
 * 0.4.4: display times for the app's FFmpeg decoder when a file stores frame times in decode order.
 *
 * <p>Normally every packet carries its presentation time, and a picture leaves the decoder with its own packet's time, in display
 * order, so the times rise. Some files (seen with VC-1 on an iQOO Z9: every 4th picture 120 ms "late", the decoder never behind)
 * carry times in decode order instead. Then each reference picture, which is decoded before the B-pictures shown ahead of it,
 * comes out with a time 2-3 frames too early, and the renderer drops it as late.
 *
 * <p>Signature (both needed): packet times only ever rise, and a picture comes out with a time below the previous picture's.
 * Files with real presentation times and B-pictures have packet times that go back and forth, so they never match; if packet
 * times ever go back, the mode is off for good for this stream.
 *
 * <p>Typical source: VC-1 in MKV ("VfW compatibility mode" stores decode-order times). In this mode, a picture that comes out
 * right after a packet went in gets that packet's time minus (pipeline delay + 1 frame). The pipeline delay is measured, not
 * assumed: a B-picture leaves the decoder without reordering, so the smallest gap between the newest packet time and an outgoing
 * picture's own time is the decoder + deinterlace-filter delay (0 frames for FFmpeg's vc1 alone, 1 frame more when progressive
 * pictures pass through bwdif). Pictures the decoder discards (B-pictures without references after a seek) therefore leave no
 * gap or shift. Pictures that
 * come out without a new packet (end of stream) get the smallest time not given out yet. Not used for deinterlaced output (two
 * pictures per packet). Single-threaded (the decoder thread); {@link #reordering()} may be read from any thread.
 */
public final class FrameTimes {
    private static final int MAX_PENDING = 256;
    private final PriorityQueue<Long> unused = new PriorityQueue<>();
    private long lastOwn = Long.MIN_VALUE, lastIn = Long.MIN_VALUE, frameUs = Long.MAX_VALUE, lagUs = Long.MAX_VALUE;
    private long firstIn = Long.MIN_VALUE;
    private int inputsSinceFlush;
    private boolean freshInput, inputsWentBack;
    private volatile boolean reorder;
    private volatile int resorted;

    /** A packet with this time went into the decoder. */
    public void input(long timeUs) {
        if (lastIn != Long.MIN_VALUE) {
            if (timeUs < lastIn) { inputsWentBack = true; reorder = false; } // real presentation times: never re-sort
            else if (timeUs > lastIn && inputsSinceFlush > 0) frameUs = (timeUs - firstIn) / inputsSinceFlush; // average step (MKV rounds to ms)
        }
        if (inputsSinceFlush == 0) firstIn = timeUs;
        if (timeUs >= lastIn || lastIn == Long.MIN_VALUE) inputsSinceFlush++;
        lastIn = timeUs;
        freshInput = true;
        if (unused.size() >= MAX_PENDING) unused.poll();
        unused.add(timeUs);
    }

    /** A picture came out carrying its packet's time; returns the time to show it at. */
    public long output(long ownUs) {
        if (!reorder && !inputsWentBack && lastOwn != Long.MIN_VALUE && ownUs < lastOwn && frameUs != Long.MAX_VALUE) reorder = true;
        lastOwn = ownUs;
        boolean afterInput = freshInput;
        freshInput = false;
        if (afterInput && !inputsWentBack && lastIn >= ownUs) lagUs = Math.min(lagUs, lastIn - ownUs);
        if (!reorder) { unused.remove(ownUs); return ownUs; }
        long t;
        if (afterInput && lagUs != Long.MAX_VALUE) {
            t = lastIn - lagUs - frameUs;
            long upTo = t + frameUs / 2; // its own (ms-rounded) packet time, and times of discarded pictures
            while (!unused.isEmpty() && unused.peek() <= upTo) unused.poll();
        } else {
            Long s = unused.poll();
            t = s != null ? s : ownUs;
        }
        if (t != ownUs) resorted++;
        return t;
    }

    /** Seek: forget pending times (the stream's order type, frame duration and pipeline delay are kept). */
    public void flush() { unused.clear(); lastOwn = Long.MIN_VALUE; lastIn = Long.MIN_VALUE; firstIn = Long.MIN_VALUE; inputsSinceFlush = 0; freshInput = false; }

    /** The file stores decode-order times and pictures get re-sorted times. */
    public boolean reordering() { return reorder; }

    /** Pictures that got a different time than their packet's. */
    public int resorted() { return resorted; }
}
