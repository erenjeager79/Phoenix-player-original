// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.audio;

import android.content.Context;
import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.common.DataReader;
import androidx.media3.common.Format;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.datasource.DataSpec;
import androidx.media3.extractor.DefaultExtractorInput;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.PositionHolder;
import androidx.media3.extractor.SeekMap;
import androidx.media3.extractor.TrackOutput;
import in.roomstage.player.RsExtractorsFactory;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * 0.4.9 video→audio reader: opens the file with the SAME extractor stack playback uses ({@link RsExtractorsFactory}
 * → MkvTolerant / VideoProbe / BdTs), so still-downloading or damaged MKVs, Blu-ray streams and everything else the
 * player opens probe and convert exactly like they play. 0.4.8 read with the platform {@code MediaExtractor}, which
 * refuses many files the player handles — that showed up as greyed-out trim sliders and conversions that produced
 * no file on the big movies.
 *
 * <p>0.4.42: the bytes are read through {@link SourceLadder}, which tries the playback stack, then a raw
 * file descriptor, then the file's path, then a cache copy — the {@code ContentDataSourceException} the
 * user saw on "Convert video to audio…" was one provider refusing the second open of a {@code content://}
 * video, and any of the other three ways reads the same bytes.
 *
 * <p>The first track whose {@link Format} is {@code audio/*} is chosen; every other track's bytes are read and
 * discarded. Sample buffers from {@link #readSample()} stay valid until the next {@link #readSample()} or
 * {@link #seekTo}.
 */
public final class TolerantReader implements AutoCloseable {

    /** What the converter needs about the chosen audio track (raw fields; 0 = unknown, as the platform reported). */
    public static final class Info {
        public final String mime;
        public final int rate, channels;
        public final long durationUs;
        Info(String mime, int rate, int channels, long durationUs) {
            this.mime = mime;
            this.rate = rate;
            this.channels = channels;
            this.durationUs = durationUs;
        }
    }

    /** One completed audio sample. */
    private static final class Smp {
        final byte[] data;
        final long pts;
        final int flags;
        Smp(byte[] data, long pts, int flags) { this.data = data; this.pts = pts; this.flags = flags; }
    }

    private final Context ctx;
    private final Uri uri;
    private SourceLadder ds;
    private DefaultExtractorInput input;
    private Extractor extractor;
    private final PositionHolder seekHolder = new PositionHolder();
    private final ArrayDeque<Smp> done = new ArrayDeque<>();
    private Smp cur;
    private TrackSink audioSink;
    private Format audioFormat;
    private SeekMap seekMap;
    private long durationUs;
    private boolean eos;

    public TolerantReader(Context ctx, Uri uri) {
        this.ctx = ctx.getApplicationContext();
        this.uri = uri;
    }

    /**
     * Opens the source, sniffs the same extractor list playback tries, and reads until the audio Format has arrived
     * (a track's Format always precedes its first sample, so no audio data is consumed here).
     */
    public Info open() throws IOException {
        if (extractor != null) throw new IOException("Reader already open");
        openInput(0);
        Extractor[] all = new RsExtractorsFactory().createExtractors(uri, Collections.<String, List<String>>emptyMap());
        for (Extractor e : all) {
            boolean ok;
            try {
                input.resetPeekPosition();
                ok = e.sniff(input);
            } catch (IOException | RuntimeException notThisOne) {
                ok = false;
            }
            if (ok) {
                extractor = e;
                break;
            }
            try { e.release(); } catch (RuntimeException ignored) { }
        }
        if (extractor == null) throw new IOException("This file can't be read (unsupported or damaged)");
        extractor.init(output);
        int guard = 0;
        while (audioFormat == null && !eos) {
            if (++guard > 10_000) break;
            step();
        }
        if (audioFormat == null || audioFormat.sampleMimeType == null || !audioFormat.sampleMimeType.startsWith("audio/"))
            throw new IOException("This file has no audio track");
        // media3 Format carries no duration; the SeekMap (and the legacy durationUs callback) do.
        long d = seekMap != null ? seekMap.getDurationUs() : 0;
        if (d == C.TIME_UNSET || d < 0) d = durationUs;
        return new Info(audioFormat.sampleMimeType, audioFormat.sampleRate, audioFormat.channelCount, d > 0 ? d : 0);
    }

    /** How the bytes are being read: direct / file descriptor / file path / cache copy (−1 = not open). */
    public int via() { return ds == null ? -1 : ds.via(); }

    /** True when this source could only be read after being copied into the cache. */
    public boolean copied() { return ds != null && ds.copied(); }

    /** The chosen track's media3 Format (codec, csd, rate/channels) — set once {@link #open()} returned. */
    public Format format() { return audioFormat; }

    /** Positions the stream at timeUs (trim). The byte-level reposition happens on the next read. */
    public void seekTo(long timeUs) {
        extractor.seek(timeUs, timeUs);
        done.clear();
        cur = null;
        eos = false;
    }

    /** Next audio sample; false at end of input. The returned buffer is valid until the next call. */
    public boolean readSample() throws IOException {
        if (extractor == null) throw new IOException("Reader not open");
        cur = null;
        while (cur == null) {
            if (!done.isEmpty()) cur = done.poll();
            else if (!step()) break;
        }
        return cur != null;
    }

    public long sampleTimeUs() { return cur == null ? 0 : cur.pts; }
    public int sampleSize() { return cur == null ? 0 : cur.data.length; }
    public int sampleFlags() { return cur == null ? 0 : cur.flags; }
    public ByteBuffer sampleData() { return ByteBuffer.wrap(cur.data); }

    /** One extractor step; false at end of input. A byte-level seek is applied by reopening the source. */
    private boolean step() throws IOException {
        int r = extractor.read(input, seekHolder);
        if (r == Extractor.RESULT_SEEK) {
            openInput(seekHolder.position);
            return true;
        }
        if (r == Extractor.RESULT_END_OF_INPUT) {
            eos = true;
            return false;
        }
        return true;
    }

    private void openInput(long byteOffset) throws IOException {
        closeInput();
        long at = Math.max(0, byteOffset);
        // 0.4.42: the ladder, not one ContentDataSource call — a provider that refuses the second open
        // (the ContentDataSourceException the user hit) is read through a file descriptor / path / copy instead.
        ds = new SourceLadder(ctx, uri);
        long remaining = ds.open(new DataSpec.Builder().setUri(uri).setPosition(at).build());
        input = new DefaultExtractorInput(ds, at, remaining);
    }

    private void closeInput() {
        if (ds != null) {
            try { ds.close(); } catch (RuntimeException ignored) { }
            ds = null;
        }
        input = null;
    }

    @Override public void close() {
        if (extractor != null) {
            try { extractor.release(); } catch (RuntimeException ignored) { }
            extractor = null;
        }
        closeInput();
        done.clear();
        cur = null;
    }

    private final ExtractorOutput output = new ExtractorOutput() {
        @Override public TrackOutput track(int id, int type) { return new TrackSink(); }
        @Override public void endTracks() { }
        @Override public void seekMap(SeekMap m) { seekMap = m; }
    };

    /** One track's sink: the first audio Format wins the reader; every other track is read and discarded. */
    private final class TrackSink implements TrackOutput {
        private boolean isAudio;
        private byte[] buf = new byte[8192];
        private int len;
        private final byte[] scratch = new byte[4096];

        @Override public void format(Format f) {
            if (f == null || f.sampleMimeType == null || !f.sampleMimeType.startsWith("audio/")) return;
            if (isAudio) audioFormat = f; // mid-stream update of the chosen track
            else if (audioSink == null) { isAudio = true; audioSink = this; audioFormat = f; }
        }

        @Override public void durationUs(long us) { if (isAudio && us > 0) durationUs = us; }

        @Override public int sampleData(DataReader in, int length, boolean allowEndOfInput, int part) throws IOException {
            if (!isAudio || part != TrackOutput.SAMPLE_DATA_PART_MAIN) return discard(in, length, allowEndOfInput);
            ensure(length);
            int read = 0;
            while (read < length) {
                int n = in.read(buf, len + read, length - read);
                if (n < 0) {
                    if (read == 0 && allowEndOfInput) return C.RESULT_END_OF_INPUT;
                    throw new IOException("Unexpected end of stream");
                }
                read += n;
            }
            len += read;
            return read;
        }

        @Override public void sampleData(ParsableByteArray data, int length, int part) {
            if (!isAudio || part != TrackOutput.SAMPLE_DATA_PART_MAIN) {
                data.skipBytes(length);
                return;
            }
            ensure(length);
            data.readBytes(buf, len, length);
            len += length;
        }

        @Override public void sampleMetadata(long timeUs, int flags, int size, int offset, CryptoData crypto) {
            if (!isAudio) { len = 0; return; }
            if (len > 0) done.add(new Smp(Arrays.copyOf(buf, len), timeUs, flags));
            len = 0;
        }

        /** Streams length bytes out of the input without keeping them (video / subtitle tracks). */
        private int discard(DataReader in, int length, boolean allowEndOfInput) throws IOException {
            int left = length, read = 0;
            while (left > 0) {
                int n = in.read(scratch, 0, Math.min(left, scratch.length));
                if (n < 0) {
                    if (read == 0 && allowEndOfInput) return C.RESULT_END_OF_INPUT;
                    throw new IOException("Unexpected end of stream");
                }
                left -= n;
                read += n;
            }
            return read;
        }

        private void ensure(int add) {
            if (len + add <= buf.length) return;
            int cap = buf.length;
            while (cap < len + add) cap *= 2;
            buf = Arrays.copyOf(buf, cap);
        }
    }
}
