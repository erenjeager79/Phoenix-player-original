package in.roomstage.player.subs;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.exoplayer.BaseRenderer;
import androidx.media3.exoplayer.FormatHolder;
import androidx.media3.exoplayer.RendererCapabilities;
import androidx.media3.exoplayer.source.MediaSource;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * 0.2.8: renderer for ASS/SSA subtitle tracks when "Full ASS styling" is on. It sits before Media3's TextRenderer, so the
 * track selector gives it the ASS tracks (AssParserFactory stops Media3 from turning them into plain cues first); every other
 * subtitle format still goes to the TextRenderer. Samples are handed to AssFeed; AssView draws them with libass.
 *
 * Muxed (Matroska): format.initializationData = {Media3's dialogue format line, CodecPrivate}; each sample is
 * "Dialogue: 0:00:00:00,H:MM:SS:CC," (end = duration) + the MKV block "ReadOrder,Layer,Style,Name,MarginL,MarginR,MarginV,Effect,Text".
 * Side-loaded file: one sample with the whole .ass/.ssa file.
 */
public final class AssRenderer extends BaseRenderer {
    private final DecoderInputBuffer buffer = new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    private boolean inputEnded, started;
    private byte[] lastHeader;
    private AssFeed feed;

    public AssRenderer() { super(C.TRACK_TYPE_TEXT); }

    @Override public String getName() { return "PhoenixAss"; }

    @Override
    public int supportsFormat(Format format) {
        if (Ass.active() && MimeTypes.TEXT_SSA.equals(format.sampleMimeType)) return RendererCapabilities.create(C.FORMAT_HANDLED);
        return RendererCapabilities.create(MimeTypes.isText(format.sampleMimeType) ? C.FORMAT_UNSUPPORTED_SUBTYPE : C.FORMAT_UNSUPPORTED_TYPE);
    }

    @Override
    protected void onEnabled(boolean joining, boolean mayRenderStartOfStream) { feed = AssFeed.current; inputEnded = false; }

    @Override
    protected void onStreamChanged(Format[] formats, long startPositionUs, long offsetUs, MediaSource.MediaPeriodId id) {
        inputEnded = false;
        started = false; // new item: new track even if the header is the same
        newFormat(formats.length > 0 ? formats[0] : null);
    }

    /** A format read again after a seek (same header) keeps the events; a different header starts a new track. */
    private void newFormat(Format format) {
        byte[] h = header(format);
        if (started && java.util.Arrays.equals(h, lastHeader)) return;
        started = true;
        lastHeader = h;
        if (feed != null) feed.reset(h);
    }

    @Override
    protected void onPositionReset(long positionUs, boolean joining, boolean sampleStreamIsResetToKeyFrame) {
        inputEnded = false; // events already given to libass stay (it skips duplicates by ReadOrder)
    }

    @Override
    protected void onDisabled() { if (feed != null) feed.off(); feed = null; started = false; lastHeader = null; }

    @Override
    public void render(long positionUs, long elapsedRealtimeUs) {
        AssFeed f = feed;
        if (f == null) return;
        FormatHolder fh = getFormatHolder();
        for (int guard = 0; !inputEnded && guard < 256; guard++) {
            fh.clear();
            buffer.clear();
            int r = readSource(fh, buffer, 0);
            if (r == C.RESULT_FORMAT_READ) {
                if (fh.format != null) newFormat(fh.format);
            } else if (r == C.RESULT_BUFFER_READ) {
                if (buffer.isEndOfStream()) { inputEnded = true; break; }
                buffer.flip();
                ByteBuffer d = buffer.data;
                if (d == null || !d.hasRemaining()) continue;
                byte[] b = new byte[d.remaining()];
                d.get(b);
                long startMs = (buffer.timeUs - getStreamOffsetUs()) / 1000;
                handleSample(f, b, startMs);
            } else break;
        }
        f.position((positionUs - getStreamOffsetUs()) / 1000);
    }

    @Override public boolean isReady() { return true; }
    @Override public boolean isEnded() { return inputEnded; }

    // ---------------------------------------------------------------- sample parsing (pure Java, host-tested)
    /** CodecPrivate of a muxed track, or null (side-loaded files carry their header in the sample). */
    static byte[] header(Format f) {
        if (f == null || f.initializationData.size() < 2) return null;
        return f.initializationData.get(1);
    }

    static void handleSample(AssFeed f, byte[] b, long startMs) {
        long[] dur = new long[1];
        int off = dialogueBody(b, dur);
        if (off >= 0) {
            byte[] body = java.util.Arrays.copyOfRange(b, off, trimEnd(b, off));
            f.chunk(body, startMs, dur[0]);
        } else if (looksLikeScript(b)) f.file(b);
    }

    private static int trimEnd(byte[] b, int off) {
        int e = b.length;
        while (e > off && (b[e - 1] == 0 || b[e - 1] == '\n' || b[e - 1] == '\r')) e--;
        return e;
    }

    /**
     * For "Dialogue: <start>,<end>,<rest>": returns the offset of rest and puts end - start (ms) in dur[0]; -1 otherwise.
     * Times: H:MM:SS:CC (Media3's Matroska form) or H:MM:SS.CC.
     */
    static int dialogueBody(byte[] b, long[] dur) {
        final byte[] p = "Dialogue: ".getBytes(StandardCharsets.US_ASCII);
        if (b.length < p.length + 4) return -1;
        for (int i = 0; i < p.length; i++) if (b[i] != p[i]) return -1;
        int c1 = indexOf(b, ',', p.length), c2 = c1 < 0 ? -1 : indexOf(b, ',', c1 + 1);
        if (c2 < 0) return -1;
        long s = time(b, p.length, c1), e = time(b, c1 + 1, c2);
        if (s < 0 || e < 0) return -1;
        dur[0] = Math.max(0, e - s);
        return c2 + 1;
    }

    private static int indexOf(byte[] b, char c, int from) { for (int i = from; i < b.length; i++) if (b[i] == c) return i; return -1; }

    /** "H:MM:SS:CC" / "H:MM:SS.CC" / "H:MM:SS.mmm" -> ms, or -1. */
    static long time(byte[] b, int from, int to) {
        long[] f = new long[4];
        int n = 0, digits = 0, lastDigits = 0;
        for (int i = from; i < to; i++) {
            int c = b[i];
            if (c == ' ') continue;
            if (c >= '0' && c <= '9') { f[n] = f[n] * 10 + (c - '0'); digits++; }
            else if ((c == ':' || c == '.') && n < 3) { n++; digits = 0; }
            else return -1;
            lastDigits = digits;
        }
        if (n != 3) return -1;
        long frac = lastDigits == 3 ? f[3] : lastDigits == 1 ? f[3] * 100 : f[3] * 10;
        return ((f[0] * 60 + f[1]) * 60 + f[2]) * 1000 + frac;
    }

    static boolean looksLikeScript(byte[] b) {
        String head = new String(b, 0, Math.min(b.length, 4096), StandardCharsets.UTF_8);
        return head.contains("[Script Info]") || head.contains("[Events]") || head.contains("[V4+ Styles]") || head.contains("[V4 Styles]");
    }
}
