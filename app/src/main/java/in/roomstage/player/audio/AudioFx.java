// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.audio;

/**
 * 0.4.8 video → audio: the pure maths and bookkeeping of the converter (host-tested, no Android classes): format table,
 * WAV header + size patch, fade / volume / normalise gain, channel remap, linear resampler, trim sample maths, copy-merge
 * compatibility, output naming, progress fractions and the conversion history. The Android pipeline (MediaExtractor /
 * MediaCodec / MediaMuxer) lives in {@link AudioConvert}.
 */
public final class AudioFx {
    private AudioFx() {}

    // ------------------------------------------------------------------ formats
    public static final int FMT_COPY = 0, FMT_WAV = 1, FMT_FLAC = 2, FMT_AAC = 3, FMT_OPUS = 4, FMT_MP3 = 5;
    public static final String[] FMT_NAMES = {"Original (copy)", "WAV (lossless PCM)", "FLAC (lossless)",
        "AAC 320 kbps", "Opus 256 kbps", "MP3 320 kbps"};
    public static final String[] FMT_EXT = {"m4a", "wav", "flac", "m4a", "webm", "mp3"};
    /** Encoder mime per format; null for copy / WAV (no encoder). */
    public static final String[] FMT_ENCODER = {null, null, "audio/flac", "audio/mp4a-latm", "audio/opus", "audio/mpeg"};

    public static String extFor(int fmt) { return FMT_EXT[fmt < 0 || fmt >= FMT_EXT.length ? FMT_WAV : fmt]; }

    public static String mimeFor(int fmt) {
        switch (fmt) {
            case FMT_COPY: return "audio/mp4";
            case FMT_WAV: return "audio/wav";
            case FMT_FLAC: return "audio/flac";
            case FMT_AAC: return "audio/mp4";
            case FMT_OPUS: return "audio/webm";
            default: return "audio/mpeg";
        }
    }

    // ------------------------------------------------------------------ WAV
    /** 44-byte canonical RIFF/WAVE header for PCM (little-endian). */
    public static byte[] wavHeader(long dataBytes, int rate, int ch, int bits) {
        int byteRate = rate * ch * bits / 8, align = ch * bits / 8;
        byte[] h = new byte[44];
        putAscii(h, 0, "RIFF"); putLe(h, 4, 36 + dataBytes); putAscii(h, 8, "WAVE");
        putAscii(h, 12, "fmt "); putLe(h, 16, 16); putLeShort(h, 20, (short) 1); // PCM
        putLeShort(h, 22, (short) ch); putLe(h, 24, rate); putLe(h, 28, byteRate);
        putLeShort(h, 32, (short) align); putLeShort(h, 34, (short) bits);
        putAscii(h, 36, "data"); putLe(h, 40, dataBytes);
        return h;
    }

    /** Patches the RIFF and data sizes of a WAV file once the payload length is known. */
    public static void patchWavSizes(java.io.File f, long dataBytes) throws java.io.IOException {
        try (java.io.RandomAccessFile r = new java.io.RandomAccessFile(f, "rw")) {
            r.seek(4); putLeBuf(r, 36 + dataBytes);
            r.seek(40); putLeBuf(r, dataBytes);
        }
    }

    // ------------------------------------------------------------------ gains
    /** Envelope at time t of a dur-second clip: fade in over inS, fade out over outS (0 = off), 0..1. */
    public static double fadeGain(double t, double dur, double inS, double outS) {
        double g = 1;
        if (inS > 0 && t < inS) g = Math.min(g, t / inS);
        if (outS > 0 && t > dur - outS) g = Math.min(g, Math.max(0, (dur - t) / outS));
        return Math.max(0, Math.min(1, g));
    }

    /** Multiplies PCM in place by g, clipping to the 16-bit range. */
    public static void applyGain(short[] pcm, int off, int len, double g) {
        if (g == 1) return;
        for (int i = off; i < off + len; i++) {
            int v = (int) Math.round(pcm[i] * g);
            pcm[i] = (short) Math.max(-32768, Math.min(32767, v));
        }
    }

    /** Peak → −1 dBFS gain (0.891251), capped at ×8; silence gives 1. */
    public static double normaliseGain(double peak) {
        if (!(peak > 0)) return 1;
        return Math.min(8, 0.8912509 / peak);
    }

    // ------------------------------------------------------------------ trim
    /** Time (µs) → sample index at rate (floor, clamped to ≥ 0). */
    public static long sampleIndex(long timeUs, int rate) {
        long s = (timeUs * rate) / 1_000_000L;
        return Math.max(0, s);
    }

    /** [skip, take) sample window of a chunk: chunk starts at chunkStartSample on the source timeline. */
    public static long[] trimWindow(long chunkStartSample, long chunkFrames, long startSample, long endSample) {
        long from = Math.max(startSample, chunkStartSample);
        long to = Math.min(endSample, chunkStartSample + chunkFrames);
        if (to <= from) return new long[]{0, 0};
        return new long[]{from - chunkStartSample, to - from};
    }

    // ------------------------------------------------------------------ channels
    /**
     * Interleaved 16-bit remap. keep→target: to mono averages, to stereo from mono duplicates, from >2 ch uses an
     * ITU-style downmix (C / surrounds −3 dB, LFE −6 dB) with a whole-block safety scale instead of clipping.
     * Returns {@code in} itself when nothing changes.
     */
    public static short[] remap(short[] in, int frames, int chFrom, int chTo) {
        if (chFrom == chTo || frames <= 0) return in;
        short[] out = new short[frames * chTo];
        if (chTo == 1) {
            for (int f = 0; f < frames; f++) {
                int sum = 0;
                for (int c = 0; c < chFrom; c++) sum += in[f * chFrom + c];
                out[f] = (short) (sum / chFrom);
            }
            return out;
        }
        if (chFrom == 1) {
            for (int f = 0; f < frames; f++) { out[f * 2] = in[f]; out[f * 2 + 1] = in[f]; }
            return out;
        }
        if (chFrom == 2) { // stereo → stereo of more channels is not a thing here; only called with chTo == 2
            System.arraycopy(in, 0, out, 0, frames * 2);
            return out;
        }
        // >2 → stereo: FL,FR,FC,LFE,BL,BR,SL,SR (Android order); mix in double first so the clip net can see overshoots
        double c707 = 0.70710678, lfe = 0.5;
        double[] mix = new double[frames * 2];
        for (int f = 0; f < frames; f++) {
            int o = f * chFrom;
            mix[f * 2] = in[o] + c707 * in[o + 2] + lfe * (chFrom > 3 ? in[o + 3] : 0)
                + c707 * (chFrom > 4 ? in[o + 4] : 0) + c707 * (chFrom > 6 ? in[o + 6] : 0);
            mix[f * 2 + 1] = in[o + 1] + c707 * in[o + 2] + lfe * (chFrom > 3 ? in[o + 3] : 0)
                + c707 * (chFrom > 5 ? in[o + 5] : 0) + c707 * (chFrom > 7 ? in[o + 7] : 0);
        }
        double peak = 0;
        for (double v : mix) peak = Math.max(peak, Math.abs(v));
        double k = peak > 32767 ? 32767.0 / peak : 1;
        for (int i = 0; i < mix.length; i++) out[i] = (short) Math.round(mix[i] * k);
        return out;
    }

    // ------------------------------------------------------------------ resampler
    /** Chunk-safe linear resampler (stateful across chunks; flush() pads the tail). Identity when rates match. */
    public static final class LinearResampler {
        public final int ch, inRate, outRate;
        private final double ratio;
        private long inPos;
        private double nextIn;
        private short[] tail;
        private boolean hasTail;

        public LinearResampler(int ch, int inRate, int outRate) {
            this.ch = ch; this.inRate = inRate; this.outRate = outRate;
            this.ratio = inRate / (double) outRate;
        }

        public boolean identity() { return inRate == outRate; }

        /** Consumes {@code frames} input frames, returns the resampled frames (may be empty). */
        public short[] process(short[] in, int frames) {
            if (frames <= 0) return new short[0];
            if (identity()) { inPos += frames; return java.util.Arrays.copyOf(in, frames * ch); }
            int cap = (int) Math.ceil(frames / ratio) + 4;
            short[] out = new short[cap * ch];
            int o = 0;
            while (o < cap) {
                long k = (long) Math.floor(nextIn);
                long minK = hasTail ? inPos - 1 : inPos;
                if (k < minK || k + 1 > inPos + frames - 1) break; // data spans a chunk boundary: wait for the next call
                double f = nextIn - k;
                for (int c = 0; c < ch; c++) {
                    double a = at(k, in, frames, c), b = at(k + 1, in, frames, c);
                    out[o * ch + c] = (short) Math.round(a * (1 - f) + b * f);
                }
                o++;
                nextIn += ratio;
            }
            tail = java.util.Arrays.copyOfRange(in, (frames - 1) * ch, frames * ch);
            hasTail = true;
            inPos += frames;
            return java.util.Arrays.copyOf(out, o * ch);
        }

        /** Holds the last frame to emit the remaining outputs at the very end of a source. */
        public short[] flush() {
            if (identity() || !hasTail) return new short[0];
            int cap = (int) Math.ceil(1 / ratio) + 4;
            short[] out = new short[cap * ch];
            int o = 0;
            long last = inPos - 1;
            while (o < cap) {
                long k = (long) Math.floor(nextIn);
                if (k > last) break;
                double f = nextIn - k;
                for (int c = 0; c < ch; c++) { // everything left is the held tail frame
                    out[o * ch + c] = tail[c];
                }
                if (f < 0) break; // unreachable; keeps f used
                o++;
                nextIn += ratio;
            }
            return java.util.Arrays.copyOf(out, o * ch);
        }

        private double at(long g, short[] in, int frames, int c) {
            if (g < inPos) return hasTail ? tail[c] : 0; // the previous chunk's last frame (minK guards g >= inPos-1)
            long li = g - inPos;
            if (li >= frames) return 0;
            return in[(int) li * ch + c];
        }
    }

    /** Resample needed? (rate must be legal for the target encoder). */
    public static int targetRate(int fmt, int srcRate) {
        if (fmt == FMT_OPUS) return rateOk(fmt, srcRate) ? srcRate : 48000;
        if (fmt == FMT_AAC || fmt == FMT_MP3) return rateOk(fmt, srcRate) ? srcRate : (srcRate > 44100 ? 48000 : 44100);
        return srcRate;
    }

    public static boolean rateOk(int fmt, int rate) {
        switch (fmt) {
            case FMT_OPUS: return rate == 8000 || rate == 12000 || rate == 16000 || rate == 24000 || rate == 48000;
            case FMT_AAC: return rate == 7350 || rate == 8000 || rate == 11025 || rate == 12000 || rate == 16000
                || rate == 22050 || rate == 24000 || rate == 32000 || rate == 44100 || rate == 48000
                || rate == 64000 || rate == 88200 || rate == 96000;
            case FMT_MP3: return rate == 8000 || rate == 11025 || rate == 12000 || rate == 16000 || rate == 22050
                || rate == 24000 || rate == 32000 || rate == 44100 || rate == 48000;
            default: return rate >= 8000 && rate <= 768000; // copy / WAV / FLAC take any sane rate
        }
    }

    // ------------------------------------------------------------------ copy & merge bookkeeping
    /** All sources identical (mime, rate, channels, codec config) → one stream can carry them back to back. */
    public static boolean copyMergeable(String[] mimes, int[] rates, int[] chs, String[] csds) {
        if (mimes.length == 0) return false;
        for (int i = 1; i < mimes.length; i++) {
            if (!eq(mimes[i], mimes[0]) || rates[i] != rates[0] || chs[i] != chs[0] || !eq(csds[i], csds[0])) return false;
        }
        return true;
    }

    private static boolean eq(String a, String b) { return a == null ? b == null : a.equals(b); }

    // ------------------------------------------------------------------ naming / progress / history
    /** File-system safe output name (illegal characters → space, collapsed, capped); "audio" when nothing is left. */
    public static String sanitiseName(String n) {
        if (n == null) return "audio";
        String s = n.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", " ").replaceAll("\\s+", " ").trim();
        int dot = s.lastIndexOf('.');
        if (dot > 0 && s.length() - dot <= 5) s = s.substring(0, dot); // the extension is chosen by the format
        if (s.length() > 120) s = s.substring(0, 120).trim();
        return s.isEmpty() ? "audio" : s;
    }

    /**
     * 0.4.42: one readable sentence for a failed conversion, out of the exception chain.
     *
     * <p>The user's screenshot showed a toast that said only
     * {@code ContentDataSource$ContentDataSourceException} — the inner class of a Media3 data source, printed
     * because that exception carries no message. That is a bug report written in a language nobody speaks.
     * This walks the chain (cause by cause, suppressed too), keeps the <em>deepest</em> real message, and
     * turns the three cases that actually happen into English: the app was not allowed to read the file, the
     * file is gone, or the reader itself refused the file. Anything else keeps its own words, with the class
     * name cleaned of its package and its {@code Outer$} prefix so it can never be the whole answer again.
     *
     * @param e    what was thrown
     * @param name the file's name, for the sentence ("this video" when unknown)
     */
    public static String convertError(Throwable e, String name) {
        String who = name == null || name.trim().isEmpty() ? "this video" : name.trim();
        String deepest = null;
        boolean denied = false, gone = false;
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            String m = t.getMessage();
            if (m != null && !m.trim().isEmpty()) deepest = m;
            String low = (t.getClass().getName() + " " + (m == null ? "" : m)).toLowerCase(java.util.Locale.ROOT);
            if (low.contains("eacces") || low.contains("eperm") || low.contains("permission")
                || low.contains("securityexception") || low.contains("denied")) denied = true;
            if (low.contains("filenotfound") || low.contains("no such file") || low.contains("enoent")
                || low.contains("not found")) gone = true;
            Throwable[] sup = t.getSuppressed();
            if (sup != null) for (Throwable x : sup) {
                String sm = x.getMessage();
                if (sm != null && !sm.trim().isEmpty()) deepest = sm;
                String slow = (x.getClass().getName() + " " + (sm == null ? "" : sm)).toLowerCase(java.util.Locale.ROOT);
                if (slow.contains("eacces") || slow.contains("eperm") || slow.contains("permission") || slow.contains("denied")) denied = true;
            }
        }
        if (denied) return "Phoenix Player isn't allowed to read " + who
            + " any more. Open it again with Open video\u2026 and convert once more, or copy it into your own folders first.";
        if (gone) return "The file for " + who + " has moved or been deleted. Open it again with Open video\u2026";
        String detail = cleanReason(deepest);
        // 0.4.42: when nothing in the chain had words, the answer is a sentence anyway. A bare class name
        // was the whole bug — "ContentDataSource$ContentDataSourceException" helps nobody.
        if (detail == null) return "Couldn't convert " + who
            + " \u2014 the file could not be read. Open it again with Open video\u2026";
        return "Couldn't convert " + who + " \u2014 " + detail;
    }

    /** Trims a raw message to something that fits a toast: no trailing stack noise, no 300-character URIs. */
    static String cleanReason(String m) {
        if (m == null) return null;
        String s = m.trim();
        if (s.isEmpty()) return null;
        int at = s.indexOf("\n");
        if (at > 0) s = s.substring(0, at).trim();
        s = s.replace("androidx.media3.datasource.", "").replace("androidx.media3.extractor.", "");
        s = s.replaceAll("content://\\S+", "the file");     // a document id in a toast is not information
        s = s.replaceAll("file://\\S+", "the file");
        int dollar;
        while ((dollar = s.indexOf('$')) > 0) {                // Outer$InnerException → InnerException
            int start = dollar - 1;
            while (start > 0 && (Character.isLetterOrDigit(s.charAt(start)) || s.charAt(start) == '_' || s.charAt(start) == '.')) start--;
            s = s.substring(0, start + 1) + s.substring(dollar + 1);
        }
        if (s.length() > 160) s = s.substring(0, 157).trim() + "\u2026";
        return s;
    }

    public static double progressFrac(long doneUs, long totalUs) {
        if (totalUs <= 0) return 0;
        return Math.max(0, Math.min(1, doneUs / (double) totalUs));
    }

    /** Conversion history: "name|uri" lines, newest first, deduped by uri, capped. */
    public static String histAppend(String hist, String name, String uri, int max) {
        StringBuilder b = new StringBuilder(name.replace('\n', ' ').replace('|', '/') + "|" + uri);
        int n = 1;
        if (hist != null) for (String line : hist.split("\n")) {
            if (line.isEmpty() || line.endsWith("|" + uri) || n >= max) continue;
            b.append('\n').append(line);
            n++;
        }
        return b.toString();
    }

    public static String[] histNames(String hist) { return histSplit(hist, 0); }
    public static String[] histUris(String hist) { return histSplit(hist, 1); }

    private static String[] histSplit(String hist, int part) {
        if (hist == null || hist.isEmpty()) return new String[0];
        String[] lines = hist.split("\n"), out = new String[lines.length];
        int n = 0;
        for (String line : lines) {
            int i = line.lastIndexOf('|');
            if (i <= 0) continue;
            out[n++] = part == 0 ? line.substring(0, i) : line.substring(i + 1);
        }
        return java.util.Arrays.copyOf(out, n);
    }

    // ------------------------------------------------------------------ FLAC container
    /**
     * Synthesises a valid fLaC header ("fLaC" + STREAMINFO) for 16-bit PCM; the total sample count is patched by
     * {@link #patchFlacTotalSamples} once the frames are written (MD5 and frame sizes stay 0 = "unknown", which is legal).
     */
    public static byte[] flacHeader(int rate, int ch, int bits) {
        byte[] h = new byte[42];
        putAscii(h, 0, "fLaC");
        h[4] = (byte) 0x80; // last metadata block, type 0 (STREAMINFO)
        h[5] = 0; h[6] = 0; h[7] = 34;
        // min/max blocksize: legal range, the real size rides in every frame header
        h[8] = 0; h[9] = 16; h[10] = (byte) 0xFF; h[11] = (byte) 0xFF;
        // min/max framesize 0 = unknown (bytes 12..17)
        long field = ((long) rate << 44) | ((long) (ch - 1) << 41) | ((long) (bits - 1) << 36); // total samples = 0
        for (int i = 0; i < 8; i++) h[18 + i] = (byte) (field >>> (56 - 8 * i));
        // md5 = 0 (bytes 26..41) — already zero
        return h;
    }

    /** Patches the 36-bit total-samples field of a synthesised STREAMINFO (file offset 21, low nibble … offset 25). */
    public static void patchFlacTotalSamples(java.io.File f, long total) throws java.io.IOException {
        try (java.io.RandomAccessFile r = new java.io.RandomAccessFile(f, "rw")) {
            r.seek(21);
            int b21 = r.read() & 0xFF;
            r.seek(21);
            r.write((b21 & 0xF0) | (int) ((total >>> 32) & 0xF));
            r.write((int) ((total >>> 24) & 0xFF));
            r.write((int) ((total >>> 16) & 0xFF));
            r.write((int) ((total >>> 8) & 0xFF));
            r.write((int) (total & 0xFF));
        }
    }

    /** 0.4.9: same patch on an in-memory header (the converter writes straight to MediaStore, byte 21 = low nibble … 25). */
    public static void patchFlacTotalSamples(byte[] h, long total) {
        h[21] = (byte) ((h[21] & 0xF0) | (int) ((total >>> 32) & 0xF));
        h[22] = (byte) (total >>> 24);
        h[23] = (byte) (total >>> 16);
        h[24] = (byte) (total >>> 8);
        h[25] = (byte) total;
    }

    /** Reads back the total-samples field (for the host test). */
    public static long readFlacTotalSamples(java.io.File f) throws java.io.IOException {
        try (java.io.RandomAccessFile r = new java.io.RandomAccessFile(f, "r")) {
            r.seek(21);
            long v = r.read() & 0xF;
            for (int i = 0; i < 4; i++) v = (v << 8) | (r.read() & 0xFF);
            return v;
        }
    }

    // ------------------------------------------------------------------ little-endian helpers
    static void putAscii(byte[] b, int off, String s) {
        for (int i = 0; i < s.length(); i++) b[off + i] = (byte) s.charAt(i);
    }

    static void putLe(byte[] b, int off, long v) {
        for (int i = 0; i < 4; i++) b[off + i] = (byte) (v >>> (8 * i));
    }

    static void putLeShort(byte[] b, int off, short v) {
        b[off] = (byte) v; b[off + 1] = (byte) (v >>> 8);
    }

    private static void putLeBuf(java.io.RandomAccessFile r, long v) throws java.io.IOException {
        for (int i = 0; i < 4; i++) r.write((int) (v >>> (8 * i)));
    }
}
