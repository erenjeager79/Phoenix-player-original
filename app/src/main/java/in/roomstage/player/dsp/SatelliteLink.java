// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.dsp;

import java.util.Locale;

/**
 * A1-7 "Satellite Surrounds" -- the wire format and the receiving side.
 *
 * <p>The master sends only the two rear channels, because that is the whole point: the phone already plays everything
 * else, and the satellites exist to make "discrete" literal. Each datagram carries the master's timestamp, which is what
 * lets the receiver work out the clock offset and place the packet in its 60 ms playout window.</p>
 *
 * <p>This class is pure: it builds bytes, parses bytes and decides whether a packet is still in time. The socket lives
 * in {@link SatelliteNet} and nowhere else, which is what makes the network rule checkable instead of aspirational.</p>
 */
public final class SatelliteLink {

    /** 'P','H','S','T'. */
    public static final int MAGIC = 0x50485354;

    /** magic, seq, master timestamp (ms), frames, channels. */
    public static final int HEADER = 4 + 4 + 8 + 2 + 1 + 1;

    public static final int MAX_FRAMES = 1024;

    /** Back left and back right in a 5.1 bed (FL FR C LFE BL BR). */
    public static final int REAR_L = 4, REAR_R = 5;

    public static final class Packet {
        public long seq;
        public long masterTsMs;
        public int frames;
        public int channels;
    }

    private SatelliteLink() {
    }

    /** Builds one datagram from an interleaved 2-channel block. Writes into {@code into} when it is big enough. */
    public static byte[] build(float[] rear, int frames, int channels, long seq, long masterTsMs, byte[] into) {
        int need = HEADER + frames * channels * 2;
        byte[] out = into != null && into.length >= need ? into : new byte[need];
        putInt(out, 0, MAGIC);
        putInt(out, 4, (int) seq);
        putLong(out, 8, masterTsMs);
        out[16] = (byte) (frames & 0xFF);
        out[17] = (byte) ((frames >> 8) & 0xFF);
        out[18] = (byte) channels;
        out[19] = 0;
        int at = HEADER;
        for (int i = 0; i < frames * channels; i++) {
            int v = Math.round(Math.max(-1f, Math.min(1f, rear[i])) * 32767f);
            out[at++] = (byte) (v & 0xFF);
            out[at++] = (byte) ((v >> 8) & 0xFF);
        }
        return out;
    }

    /** True when the datagram is one of ours and is internally consistent. */
    public static boolean parse(byte[] pkt, int len, Packet out) {
        if (pkt == null || len < HEADER) return false;
        if (getInt(pkt, 0) != MAGIC) return false;
        int frames = (pkt[16] & 0xFF) | ((pkt[17] & 0xFF) << 8);
        int channels = pkt[18] & 0xFF;
        if (frames <= 0 || frames > MAX_FRAMES || channels <= 0 || channels > 2) return false;
        if (len != HEADER + frames * channels * 2) return false;
        out.seq = getInt(pkt, 4) & 0xFFFFFFFFL;
        out.masterTsMs = getLong(pkt, 8);
        out.frames = frames;
        out.channels = channels;
        return true;
    }

    /** Decodes the payload back to floats. Returns the number of samples written. */
    public static int decode(byte[] pkt, int len, float[] out) {
        int samples = (len - HEADER) / 2;
        if (out == null || out.length < samples) return 0;
        for (int i = 0; i < samples; i++) {
            int lo = pkt[HEADER + 2 * i] & 0xFF;
            int hi = pkt[HEADER + 2 * i + 1];
            out[i] = (short) ((hi << 8) | lo) / 32768f;
        }
        return samples;
    }

    /**
     * The receiving half: one offset estimate, one playout window, and counters that only ever count. A packet that
     * arrives after its moment is dropped and said out loud -- it is never stretched into place.
     */
    public static final class Receiver {
        private final SatelliteSync sync = new SatelliteSync();
        private final Packet pkt = new Packet();
        public int played, dropped, corrupted;
        public long lastSeq = -1, outOfOrder;

        /** True when the datagram was decoded into {@code out} and is playable now. */
        public boolean accept(byte[] buf, int len, long arrivalMs, float[] out) {
            if (!parse(buf, len, pkt)) {
                corrupted++;
                return false;
            }
            if (lastSeq >= 0 && pkt.seq < lastSeq) outOfOrder++;
            lastSeq = pkt.seq;
            sync.onPacket(pkt.masterTsMs, arrivalMs);
            long due = sync.offsetMs() + pkt.masterTsMs + SatelliteSync.PLAYOUT_MS;
            if (arrivalMs > due) {
                dropped++;
                return false;
            }
            int n = decode(buf, len, out);
            if (n <= 0) {
                corrupted++;
                return false;
            }
            played++;
            return true;
        }

        public long offsetMs() {
            return sync.offsetMs();
        }

        public String line() {
            return String.format(Locale.US, "satellite receiver: offset %d ms, %d blocks played, %d dropped, %d out of"
                + " order, %d corrupt", offsetMs(), played, dropped, outOfOrder, corrupted);
        }
    }

    static void putInt(byte[] b, int at, int v) {
        b[at] = (byte) v;
        b[at + 1] = (byte) (v >> 8);
        b[at + 2] = (byte) (v >> 16);
        b[at + 3] = (byte) (v >> 24);
    }

    static void putLong(byte[] b, int at, long v) {
        for (int i = 0; i < 8; i++) b[at + i] = (byte) (v >> (8 * i));
    }

    static int getInt(byte[] b, int at) {
        return (b[at] & 0xFF) | ((b[at + 1] & 0xFF) << 8) | ((b[at + 2] & 0xFF) << 16) | ((b[at + 3] & 0xFF) << 24);
    }

    static long getLong(byte[] b, int at) {
        long v = 0;
        for (int i = 7; i >= 0; i--) v = (v << 8) | (b[at + i] & 0xFFL);
        return v;
    }
}
