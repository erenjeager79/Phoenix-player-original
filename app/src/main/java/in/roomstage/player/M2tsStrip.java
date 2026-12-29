// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

/**
 * Blu-ray / AVCHD transport streams (.m2ts, .mts) use 192-byte packets: a 4-byte TP_extra_header followed by a normal
 * 188-byte TS packet. Media3 1.9.0's TsExtractor only recognises 188-byte packets (sniff() returns false, measured on a
 * real BD clip), so those files could not be opened at all. AppDataSource uses this class to present such a file to
 * Media3 as a plain 188-byte TS stream: the 4 header bytes of every packet are removed and positions are mapped exactly.
 *
 * Pure Java (no Android types) so it is covered by the host tests. Nothing here runs on the audio thread.
 */
public final class M2tsStrip {
    public static final int PACKET = 192, HEADER = 4, TS = 188;
    /** Bytes read from the start of a file to decide (5 packets). */
    public static final int PROBE_BYTES = HEADER + PACKET * 4 + 1;

    private M2tsStrip() {}

    /** True if the first bytes look like 192-byte BD packets (sync 0x47 at 4, 196, 388, 580, 772) and NOT like plain TS. */
    public static boolean looksM2ts(byte[] b, int n) {
        if (n < PROBE_BYTES) return false;
        for (int k = 0; k < 5; k++) if (b[HEADER + PACKET * k] != 0x47) return false;
        boolean plain = true;
        for (int k = 0; k < 4 && plain; k++) plain = b[TS * k] == 0x47;
        return !plain;
    }

    /** Number of logical (188-stream) bytes contained in physical bytes [0, phys). */
    public static long logicalOf(long phys) {
        long within = phys % PACKET;
        return (phys / PACKET) * TS + Math.max(0, within - HEADER);
    }

    /** Physical offset of the logical byte at {@code logical}. */
    public static long physicalOf(long logical) {
        return (logical / TS) * PACKET + HEADER + (logical % TS);
    }

    /** Physical end offset (exclusive) that ends exactly after logical byte {@code logicalEnd - 1}. */
    public static long physicalEnd(long logicalEnd) {
        long r = logicalEnd % TS;
        return r == 0 ? (logicalEnd / TS) * PACKET : (logicalEnd / TS) * PACKET + HEADER + r;
    }

    /** Stateful copier: feed raw physical bytes, receive the 188-byte stream. */
    public static final class Stripper {
        private int pos; // position of the next physical byte within its 192-byte packet

        /** @param positionInPacket position of the first fed byte within its packet (0..191) */
        public void reset(int positionInPacket) { pos = positionInPacket; }

        /** Copies the TS payload bytes of src[so, so+n) to dst[doff..]; returns the number of bytes written (≤ n). */
        public int strip(byte[] src, int so, int n, byte[] dst, int doff) {
            int w = 0, i = 0;
            while (i < n) {
                if (pos < HEADER) {
                    int k = Math.min(HEADER - pos, n - i);
                    i += k; pos += k;
                } else {
                    int k = Math.min(PACKET - pos, n - i);
                    System.arraycopy(src, so + i, dst, doff + w, k);
                    i += k; w += k; pos += k;
                    if (pos == PACKET) pos = 0;
                }
            }
            return w;
        }
    }
}
