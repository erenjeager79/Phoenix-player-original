// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.dsp;

/**
 * The tap between the audio thread and the network thread: a fixed ring of rear-channel blocks.
 *
 * <p>The audio thread must never wait for a socket, so {@link #write} drops the oldest block when the ring is full and
 * counts the loss. The sender never blocks either: an empty ring simply means nothing to send. Everything is allocated
 * once in the constructor, so ten minutes of film does not allocate a byte.</p>
 */
public final class SatelliteTap {

    public static final int BLOCK_FRAMES = 480;   // 10 ms at 48 kHz
    public static final int BLOCKS = 16;          // 160 ms of slack: more than the 60 ms playout needs

    private final int blockFrames, blocks;
    private final float[][] ring;
    private final int[] lengths;
    private int writeAt, readAt, count;
    private long writes, drops, reads;

    public SatelliteTap() {
        this(BLOCK_FRAMES, BLOCKS);
    }

    public SatelliteTap(int blockFrames, int blocks) {
        this.blockFrames = Math.max(1, blockFrames);
        this.blocks = Math.max(2, blocks);
        this.ring = new float[this.blocks][this.blockFrames * 2];
        this.lengths = new int[this.blocks];
    }

    /**
     * Called on the audio thread with the interleaved bed. Copies the two rear channels into the ring. Never allocates,
     * never blocks, and a full ring costs the oldest block rather than a late frame of the film.
     */
    public void write(float[] bed, int frames, int channels, int rearL, int rearR) {
        int n = Math.min(frames, blockFrames);
        if (n <= 0 || bed == null) return;
        if (count == blocks) {
            readAt = (readAt + 1) % blocks;
            count--;
            drops++;
        }
        float[] slot = ring[writeAt];
        for (int f = 0; f < n; f++) {
            int base = f * channels;
            int rl = base + rearL < bed.length ? base + rearL : base;
            int rr = base + rearR < bed.length ? base + rearR : base;
            slot[2 * f] = bed[rl];
            slot[2 * f + 1] = bed[rr];
        }
        lengths[writeAt] = n;
        writeAt = (writeAt + 1) % blocks;
        count++;
        writes++;
    }

    /** Called by the sender. Returns the frames copied, or -1 when the ring is empty. */
    public int read(float[] out) {
        if (count == 0) return -1;
        float[] slot = ring[readAt];
        int n = lengths[readAt];
        int want = Math.min(n * 2, out.length);
        System.arraycopy(slot, 0, out, 0, want);
        readAt = (readAt + 1) % blocks;
        count--;
        reads++;
        return want / 2;
    }

    public int pending() { return count; }
    public long writes() { return writes; }
    public long drops() { return drops; }
    public long reads() { return reads; }
    public int blockFrames() { return blockFrames; }
}
