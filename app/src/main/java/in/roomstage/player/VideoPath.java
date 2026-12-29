// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import java.util.Locale;

/**
 * 0.4.7: frame counters for every step of the video path of the current video, so one screenshot shows where frames stop:
 * MKV reader (MkvTolerant) -> probe (VideoProbe) -> Dolby Vision fix (DvConvert) -> decoder input (the renderer, last step
 * before MediaCodec). Plus which decoder was chosen, the decoders that were tried, and why a Dolby Vision decoder was not used.
 * Diagnostics only: plain volatile counters (each field has one writer thread).
 */
public final class VideoPath {
    private VideoPath() { }

    public static final class Counters {
        // MKV reader
        public volatile long mkvIn, mkvOut, mkvDropped, mkvRereads;
        public volatile boolean mkv;
        // probe
        public volatile long probeIn, probeOut;
        // Dolby Vision fix in the extractor
        public volatile long dvIn, dvTransformed, dvBeforeFormat, dvOff, dvMismatch, dvEncrypted;
        // decoder input (MediaCodec)
        public volatile long decIn, decRpu, decL5Wrong, decL5Fixed, decStripped, decUnreadable, decNoRoom;
        public volatile int decL5Top, decL5Bottom, decL5Left, decL5Right, decW, decH;
        /** What the decoder-input step does with Dolby Vision data: "", "letterbox fix", "removed (HDR10)". */
        public volatile String inputMode = "", inputWhy = "";
        /** Decoder in use, decoders in the order they were offered, why the order is what it is, failed decoders. */
        public volatile String decoder = "", decoderOrder = "", orderWhy = "", decoderErrors = "";
        public volatile boolean dvDecoderFailed;
        /** 0.4.50 (register C1): the session that filled these counters. */
        public volatile long session;
        /** 0.4.51 (register A4): the sample mime the decoder was handed ("" until the first frame). */
        public volatile String decoderMime = "";
    }

    public static volatile Counters c = new Counters();

    /** 0.4.50 (register C1): the session that owns the counters in {@link #c} (0 = nobody yet). */
    private static volatile long owner;

    public static void reset() { c = new Counters(); }

    /**
     * 0.4.50 (register C1): clear the counters only for the session that owns them. A background player that starts a
     * session of its own cannot wipe the numbers the foreground overlay is reading; and a caller that no longer owns them
     * gets <code>false</code> and can say so.
     */
    public static synchronized boolean reset(long session) {
        if (session != Session.current()) return false;
        Counters fresh = new Counters();
        fresh.session = session;
        c = fresh;
        owner = session;
        return true;
    }

    /** Which session these counters belong to. */
    public static long owner() { return owner; }

    /** The Dolby Vision data was removed at the decoder input although the track is Dolby Vision (safety net). */
    public static boolean safetyNetActive() { return c.decStripped > 0 && "removed (HDR10)".equals(c.inputMode); }

    /** One compact overlay line (null when nothing went through the video path yet). */
    public static String line() {
        Counters k = c;
        if (k.decIn == 0 && k.probeIn == 0 && k.mkvIn == 0) return null;
        StringBuilder s = new StringBuilder("Frames: ");
        if (k.mkv) s.append("read ").append(k.mkvIn).append(" \u2192 ");
        s.append("probe ").append(k.probeOut);
        if (k.dvIn > 0 || k.dvBeforeFormat + k.dvOff + k.dvMismatch > 0) {
            s.append(" \u2192 DV fix ").append(k.dvTransformed).append('/').append(k.dvIn);
            long un = k.dvBeforeFormat + k.dvOff + k.dvMismatch + k.dvEncrypted;
            if (un > 0) s.append(" (passed unchanged ").append(un).append(')');
        }
        s.append(" \u2192 decoder ").append(k.decIn);
        if (k.decRpu > 0) {
            s.append(" (RPU ").append(k.decRpu);
            if (k.decL5Fixed > 0) s.append(", letterbox fixed ").append(k.decL5Fixed);
            if (k.decStripped > 0) s.append(", DV data removed ").append(k.decStripped);
            if (k.decUnreadable > 0) s.append(", unreadable ").append(k.decUnreadable);
            s.append(')');
        }
        return s.toString();
    }

    /** Rows for Details -> HDR: label, value. */
    public static String[][] rows() {
        Counters k = c;
        java.util.List<String[]> r = new java.util.ArrayList<>();
        if (k.mkv) r.add(new String[]{"1 \u00b7 MKV reader", k.mkvIn + " read \u00b7 " + k.mkvOut + " passed on" + (k.mkvDropped > 0 ? " \u00b7 " + k.mkvDropped + " dropped (seek / damage)" : "")
            + (k.mkvRereads > 0 ? " \u00b7 " + k.mkvRereads + " re-reads" : "")});
        r.add(new String[]{"2 \u00b7 Probe", k.probeIn + " in \u00b7 " + k.probeOut + " out"});
        r.add(new String[]{"3 \u00b7 Dolby Vision fix (HEVC)", k.dvIn + " in \u00b7 " + k.dvTransformed + " checked"
            + (k.dvBeforeFormat > 0 ? " \u00b7 " + k.dvBeforeFormat + " before the format" : "")
            + (k.dvOff > 0 ? " \u00b7 " + k.dvOff + " not needed" : "")
            + (k.dvMismatch > 0 ? " \u00b7 " + k.dvMismatch + " size mismatch (passed unchanged)" : "")
            + (k.dvEncrypted > 0 ? " \u00b7 " + k.dvEncrypted + " encrypted" : "")});
        String l5 = k.decL5Top + k.decL5Bottom + k.decL5Left + k.decL5Right == 0 ? "" : String.format(Locale.US, " \u00b7 letterbox data top %d, bottom %d, left %d, right %d for %d\u00d7%d",
            k.decL5Top, k.decL5Bottom, k.decL5Left, k.decL5Right, k.decW, k.decH);
        r.add(new String[]{"4 \u00b7 Decoder input", k.decIn + " frames \u00b7 " + k.decRpu + " with Dolby Vision data" + l5
            + (k.decL5Fixed > 0 ? " \u00b7 letterbox fixed in " + k.decL5Fixed : "")
            + (k.decStripped > 0 ? " \u00b7 Dolby Vision data removed from " + k.decStripped : "")
            + (k.decUnreadable > 0 ? " \u00b7 " + k.decUnreadable + " unreadable" : "")
            + (k.decNoRoom > 0 ? " \u00b7 " + k.decNoRoom + " not rewritten (no room)" : "")});
        if (!k.inputMode.isEmpty()) r.add(new String[]{"Decoder input step", k.inputMode + (k.inputWhy.isEmpty() ? "" : " \u00b7 " + k.inputWhy)});
        if (!k.decoder.isEmpty()) r.add(new String[]{"Decoder", k.decoder});
        if (!k.decoderOrder.isEmpty()) r.add(new String[]{"Decoders offered", k.decoderOrder + (k.orderWhy.isEmpty() ? "" : " \u00b7 " + k.orderWhy)});
        if (!k.decoderErrors.isEmpty()) r.add(new String[]{"Decoder failures", k.decoderErrors});
        return r.toArray(new String[0][]);
    }
}
