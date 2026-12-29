// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.audio;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.media.MediaCodec;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.decoder.SimpleDecoderOutputBuffer;
import androidx.media3.decoder.ffmpeg.FfmpegChannelOrder;
import androidx.media3.decoder.ffmpeg.FfmpegExpose;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 0.4.9 video → audio: probes videos, remuxes or re-encodes their audio (format table and pure maths live in {@link AudioFx}),
 * applies trim / fade / volume / normalise / channel settings, merges in list order and publishes the result to
 * {@code Music/Phoenix Player} through MediaStore (IS_PENDING while writing, so a cancelled run leaves no junk).
 *
 * <p>0.4.9: reading goes through {@link TolerantReader} — the same extractor stack playback uses — so files the player
 * opens (still-downloading / damaged MKVs, Blu-ray) probe and convert too; 0.4.8's platform MediaExtractor refused them
 * (greyed trim, no output). The output is written straight into the pending MediaStore file (no cache copy: big WAV/FLAC
 * no longer needs double the space), and WAV refuses lengths that would pass the 4 GB RIFF limit.
 *
 * <p>Copy: reader → MediaMuxer, bit-perfect; the container follows the codec (AAC → m4a, Opus/Vorbis → webm, others
 * attempted in MP4 with a clear error when the muxer refuses). Re-encode: decode → PCM → (trim, remap, resample, gain) →
 * MediaCodec encode → muxer (AAC/Opus) or a hand-written container (WAV/FLAC/MP3). Decoding uses the device's MediaCodec
 * first and falls back to the app's bundled FFmpeg decoder (the one playback uses for E-AC-3) when the device has none.
 *
 * <p>Runs synchronously on one background thread; the caller posts {@link Listener} callbacks to the UI.
 */
public final class AudioConvert {
    private AudioConvert() {}

    // ------------------------------------------------------------------ model
    public static final class Source {
        public final Uri uri;
        public final String name;
        public Source(Uri uri, String name) { this.uri = uri; this.name = name; }
    }

    public static final class Job {
        public final ArrayList<Source> sources = new ArrayList<>();
        public int format = AudioFx.FMT_COPY;
        /** µs; −1 = no trim (single source only). */
        public long trimStartUs = -1, trimEndUs = -1;
        public double fadeInS, fadeOutS, volume = 1;
        public boolean normalise;
        /** 0 keep, 1 stereo, 2 mono. */
        public int channels = 0;
        public String outName;
    }

    public interface Listener {
        void progress(float frac, String stage);
        void done(Uri out, String name, String error);
    }

    /** Probe result: what the UI shows and what the pipeline needs. */
    public static final class Track {
        public String mime, name;
        public int rate, channels;
        public long durationUs;
    }

    private static final class Cancelled extends RuntimeException { Cancelled() { super(null, null, false, false); } }

    // ------------------------------------------------------------------ probing / availability
    /** Reads the audio track's shape with the playback extractor stack (0.4.9; the platform MediaExtractor refused many playable files). */
    public static Track probe(Context ctx, Uri uri) throws IOException {
        try (TolerantReader r = new TolerantReader(ctx, uri)) {
            TolerantReader.Info i = r.open();
            Track t = new Track();
            t.mime = i.mime;
            t.rate = i.rate;
            t.channels = i.channels;
            t.durationUs = i.durationUs;
            t.name = displayName(ctx, uri);
            return t;
        } catch (IOException | RuntimeException e) {
            // 0.4.42: the dialog shows this under Trim, so it has to read like English
            throw new IOException(AudioFx.convertError(e, displayName(ctx, uri)), e);
        }
    }

    private static String displayName(Context ctx, Uri uri) {
        try (Cursor c = ctx.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null && !n.isEmpty()) return n;
            }
        } catch (RuntimeException ignored) { }
        String p = uri.getLastPathSegment();
        return p == null ? "audio" : p;
    }

    public static boolean hasEncoder(String mime) {
        try {
            MediaFormat f = MediaFormat.createAudioFormat(mime, 48000, 2);
            f.setInteger(MediaFormat.KEY_BIT_RATE, 128000);
            return new MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(f) != null;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** What this device can produce: copy + WAV + AAC always, FLAC / Opus / MP3 only with an encoder. */
    public static boolean[] availableFormats() {
        return new boolean[]{true, true, hasEncoder("audio/flac"), true, hasEncoder("audio/opus"), hasEncoder("audio/mpeg")};
    }

    /** media3 Format → MediaFormat for MediaCodec.configure and MediaMuxer.addTrack (mime, rate, channels, csd). */
    private static MediaFormat toMediaFormat(Format f) {
        MediaFormat mf = new MediaFormat();
        mf.setString(MediaFormat.KEY_MIME, f.sampleMimeType);
        if (f.sampleRate > 0) mf.setInteger(MediaFormat.KEY_SAMPLE_RATE, f.sampleRate);
        if (f.channelCount > 0) mf.setInteger(MediaFormat.KEY_CHANNEL_COUNT, f.channelCount);
        if (f.initializationData != null) {
            for (int i = 0; i < f.initializationData.size(); i++)
                mf.setByteBuffer("csd-" + i, ByteBuffer.wrap(f.initializationData.get(i)));
        }
        if (f.maxInputSize > 0) mf.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, f.maxInputSize);
        return mf;
    }

    // ------------------------------------------------------------------ run
    public static void run(Context ctx, Job job, Listener l, AtomicBoolean cancel) {
        new Runner(ctx, job, l, cancel).run();
    }

    private static final class Runner {
        final Context ctx;
        final Job job;
        final Listener l;
        final AtomicBoolean cancel;
        Track[] tracks;
        boolean trim;
        long totalUs;
        // output (0.4.9: written straight into the pending MediaStore file — no cache copy)
        Uri outUri;
        ParcelFileDescriptor pfd;
        FileChannel outCh;
        // encode-run state
        int targetRate, targetCh;
        double baseGain, totalOutS;
        long outSamples, encFed;
        float lastFrac = -1;
        boolean measure;
        String stageNow = "Converting";
        double peak;
        MediaCodec enc;
        MediaMuxer mux;
        int muxTrack = -1;
        boolean muxStarted;
        long wavBytes;
        int inputStalls, encStalls;

        Runner(Context ctx, Job job, Listener l, AtomicBoolean cancel) {
            this.ctx = ctx.getApplicationContext();
            this.job = job;
            this.l = l;
            this.cancel = cancel;
        }

        void run() {
            String base = null;
            try {
                if (job.sources.isEmpty()) throw new IOException("No videos selected");
                int n = job.sources.size();
                tracks = new Track[n];
                for (int i = 0; i < n; i++) tracks[i] = probe(ctx, job.sources.get(i).uri);
                trim = job.trimStartUs >= 0 && job.trimEndUs > job.trimStartUs && n == 1;
                for (Track t : tracks) {
                    if (t.rate > 0 && !AudioFx.rateOk(job.format, t.rate))
                        throw new IOException("Sample rate " + t.rate + " Hz is not supported by " + AudioFx.FMT_NAMES[job.format]);
                }
                base = AudioFx.sanitiseName(job.outName != null && !job.outName.isEmpty() ? job.outName : tracks[0].name);
                totalUs = 0;
                for (Track t : tracks) totalUs += trim ? job.trimEndUs - job.trimStartUs : Math.max(t.durationUs, 1);
                totalOutS = totalUs / 1e6;
                String ext = AudioFx.extFor(job.format);
                createOut(base, ext);
                if (job.format == AudioFx.FMT_COPY) doCopy(); else doEncode();
                check();
                finishOut();
                l.progress(1f, "Done");
                l.done(outUri, base + "." + ext, null);
            } catch (Cancelled e) {
                cleanup();
                l.done(null, null, "Cancelled");
            } catch (Exception e) {
                cleanup();
                // 0.4.42: a sentence, not "ContentDataSource$ContentDataSourceException"
                String who = job.sources.isEmpty() ? null : job.sources.get(0).name;
                l.done(null, null, AudioFx.convertError(e, who));
            }
        }

        void check() { if (cancel.get()) throw new Cancelled(); }

        void sleep(int ms) {
            try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new Cancelled(); }
        }

        void progress(long doneUs, String stage) {
            float f = (float) AudioFx.progressFrac(doneUs, totalUs);
            if (f - lastFrac >= 0.004f || f >= 1f) { lastFrac = f; l.progress(f, stage); }
        }

        // ------------------------------------------------------------------ copy path
        private void doCopy() throws Exception {
            int n = tracks.length;
            if (n > 1) {
                String[] mimes = new String[n];
                int[] rates = new int[n], chs = new int[n];
                String[] csds = new String[n];
                for (int i = 0; i < n; i++) { mimes[i] = tracks[i].mime; rates[i] = tracks[i].rate; chs[i] = tracks[i].channels; csds[i] = ""; }
                if (!AudioFx.copyMergeable(mimes, rates, chs, csds))
                    throw new IOException("These videos' audio differs (codec / rate / channels) — merge them as WAV, FLAC or AAC instead.");
            }
            String ext = AudioFx.extFor(job.format);
            MediaMuxer muxer = null;
            int trackId = -1;
            long offset = 0;
            boolean ok = false;
            try {
                for (int si = 0; si < n; si++) {
                    check();
                    try (TolerantReader rd = new TolerantReader(ctx, job.sources.get(si).uri)) {
                        rd.open();
                        if (muxer == null) {
                            try {
                                muxer = new MediaMuxer(pfd.getFileDescriptor(), containerFor(tracks[0].mime));
                                trackId = muxer.addTrack(toMediaFormat(rd.format())); // IAE = codec not muxable here
                                muxer.start();
                            } catch (IllegalArgumentException e) {
                                throw new IOException("The " + shortMime(tracks[0].mime) + " audio can't be copied into ." + ext
                                    + " — choose WAV, FLAC or AAC.");
                            }
                        }
                        if (trim) rd.seekTo(job.trimStartUs);
                        MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
                        long firstPts = -1, lastOut = -1;
                        long spanUs = trim ? job.trimEndUs - job.trimStartUs : Math.max(tracks[si].durationUs, 1);
                        while (rd.readSample()) {
                            check();
                            long pts = rd.sampleTimeUs();
                            if (trim && pts >= job.trimEndUs) break;
                            if (trim && pts < job.trimStartUs) continue;
                            if (firstPts < 0) firstPts = pts;
                            ByteBuffer buf = rd.sampleData();
                            buf.position(0);
                            bi.offset = 0;
                            bi.size = rd.sampleSize();
                            bi.presentationTimeUs = pts - firstPts + offset;
                            bi.flags = 0;
                            muxer.writeSampleData(trackId, buf, bi);
                            lastOut = bi.presentationTimeUs;
                            progress(si * spanUs + (pts - firstPts), "Copying " + (si + 1) + "/" + n);
                        }
                        if (lastOut >= 0) offset = lastOut + 1;
                    }
                }
                ok = true;
            } finally {
                if (muxer != null) {
                    try {
                        if (ok) muxer.stop();
                    } finally {
                        try { muxer.release(); } catch (RuntimeException ignored) { }
                    }
                }
            }
        }

        private static String shortMime(String mime) {
            if (mime == null) return "audio";
            String m = mime.startsWith("audio/") ? mime.substring(6) : mime;
            return m.replace("x-", "").replace("-lc", "").replace("-he-aac", "");
        }

        // ------------------------------------------------------------------ re-encode path
        private void doEncode() throws Exception {
            Track t0 = tracks[0];
            targetRate = AudioFx.targetRate(job.format, t0.rate > 0 ? t0.rate : 48000);
            boolean lossless = job.format == AudioFx.FMT_WAV || job.format == AudioFx.FMT_FLAC;
            int maxCh = lossless ? 8 : 2;
            targetCh = job.channels == 1 ? 2 : job.channels == 2 ? 1 : Math.max(1, Math.min(Math.max(t0.channels, 1), maxCh));
            baseGain = job.volume;
            if (job.format == AudioFx.FMT_WAV && (long) (totalOutS * targetRate) * targetCh * 2 > 4_000_000_000L - 44)
                throw new IOException("WAV would be over 4 GB for this length — use FLAC or MP3 instead.");

            if (job.normalise) { // pass 1: peak only, nothing written
                measure = true;
                peak = 0;
                outSamples = 0;
                for (int si = 0; si < tracks.length; si++) {
                    stageNow = "Measuring " + (si + 1) + "/" + tracks.length;
                    decodeSource(si);
                }
                measure = false;
                baseGain *= AudioFx.normaliseGain(peak / 32767.0); // peak is an int16 magnitude; the helper wants 0..1
            }

            openSink();
            outSamples = 0;
            encFed = 0;
            for (int si = 0; si < tracks.length; si++) {
                stageNow = "Converting " + (si + 1) + "/" + tracks.length;
                decodeSource(si);
            }
            closeSink();
        }

        /** Raw container formats write through a seekable channel on the pending file; AAC/Opus get a MediaMuxer on its fd. */
        private void openSink() throws IOException {
            if (job.format == AudioFx.FMT_WAV || job.format == AudioFx.FMT_FLAC || job.format == AudioFx.FMT_MP3) {
                outCh = new FileOutputStream(pfd.getFileDescriptor()).getChannel();
                if (job.format == AudioFx.FMT_WAV) outCh.write(ByteBuffer.wrap(AudioFx.wavHeader(0, targetRate, targetCh, 16)));
                else if (job.format == AudioFx.FMT_FLAC) outCh.write(ByteBuffer.wrap(AudioFx.flacHeader(targetRate, targetCh, 16)));
            } else {
                enc = MediaCodec.createEncoderByType(AudioFx.FMT_ENCODER[job.format]);
                MediaFormat of = MediaFormat.createAudioFormat(AudioFx.FMT_ENCODER[job.format], targetRate, targetCh);
                if (job.format == AudioFx.FMT_AAC) {
                    of.setInteger(MediaFormat.KEY_AAC_PROFILE, 2 /* AAC-LC */);
                    of.setInteger(MediaFormat.KEY_BIT_RATE, 320_000);
                } else if (job.format == AudioFx.FMT_OPUS) {
                    of.setInteger(MediaFormat.KEY_BIT_RATE, 256_000);
                }
                of.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 1 << 18);
                enc.configure(of, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                enc.start();
            }
        }

        /** Hands PCM (already remapped, resampled and gained) to the encoder or the raw file. */
        private void writePcm(short[] s, int frames) throws IOException {
            if (frames <= 0) return;
            if (job.format == AudioFx.FMT_WAV || job.format == AudioFx.FMT_FLAC || job.format == AudioFx.FMT_MP3) {
                byte[] b = new byte[frames * targetCh * 2];
                for (int i = 0, o = 0; i < frames * targetCh; i++, o += 2) {
                    b[o] = (byte) s[i];
                    b[o + 1] = (byte) (s[i] >>> 8);
                }
                if (job.format == AudioFx.FMT_WAV && wavBytes + b.length > 4_000_000_000L - 44)
                    throw new IOException("WAV output would pass 4 GB — use FLAC or MP3 instead.");
                outCh.write(ByteBuffer.wrap(b));
                wavBytes += b.length;
                return;
            }
            int off = 0;
            while (off < frames) {
                int idx = encoderInput();
                ByteBuffer in = enc.getInputBuffer(idx);
                in.clear();
                int n = Math.min(in.capacity() / (2 * targetCh), frames - off);
                ShortBuffer sb = in.asShortBuffer();
                sb.put(s, off * targetCh, (off + n) * targetCh);
                enc.queueInputBuffer(idx, 0, n * targetCh * 2, encFed * 1_000_000L / targetRate, 0);
                encFed += n;
                off += n;
                drainEncoder(false);
            }
        }

        private int encoderInput() throws IOException {
            for (;;) {
                check();
                int i = enc.dequeueInputBuffer(10_000);
                if (i >= 0) return i;
                drainEncoder(false);
                if (++encStalls > 10_000) throw new IOException("The encoder is not consuming audio");
            }
        }

        private void drainEncoder(boolean eos) throws IOException {
            MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
            int tries = 0;
            for (;;) {
                check();
                int oi = enc.dequeueOutputBuffer(bi, eos ? 10_000 : 0);
                if (oi == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (!eos) return;
                    if (++tries > 10_000) throw new IOException("The encoder did not finish the stream");
                    continue;
                }
                tries = 0;
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = enc.getOutputFormat();
                    if (mux == null && job.format != AudioFx.FMT_FLAC && job.format != AudioFx.FMT_MP3) {
                        mux = new MediaMuxer(pfd.getFileDescriptor(),
                            job.format == AudioFx.FMT_OPUS ? MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM : MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
                        muxTrack = mux.addTrack(of);
                        mux.start();
                        muxStarted = true;
                    }
                    continue;
                }
                if (oi < 0) continue;
                if ((bi.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && bi.size > 0) {
                    ByteBuffer ob = enc.getOutputBuffer(oi);
                    ob.position(bi.offset);
                    ob.limit(bi.offset + bi.size);
                    if (muxStarted) {
                        mux.writeSampleData(muxTrack, ob, bi);
                    } else {
                        byte[] chunk = new byte[bi.size];
                        ob.get(chunk);
                        if (job.format == AudioFx.FMT_FLAC && outCh.size() == 42 && chunk.length >= 4
                            && chunk[0] == 'f' && chunk[1] == 'L' && chunk[2] == 'a' && chunk[3] == 'C') {
                            outCh.truncate(0); // the encoder brought its own STREAMINFO — keep theirs, patch it at the end
                            outCh.position(0);
                        }
                        outCh.write(ByteBuffer.wrap(chunk));
                    }
                }
                boolean done = (bi.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                enc.releaseOutputBuffer(oi, false);
                if (done) return;
            }
        }

        private void closeSink() throws IOException {
            if (enc != null) {
                for (;;) {
                    check();
                    int idx = enc.dequeueInputBuffer(10_000);
                    if (idx >= 0) {
                        enc.queueInputBuffer(idx, 0, 0, encFed * 1_000_000L / targetRate, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        break;
                    }
                    drainEncoder(false);
                    if (++encStalls > 10_000) throw new IOException("The encoder did not accept the end of stream");
                }
                drainEncoder(true);
                try { enc.stop(); } catch (RuntimeException ignored) { }
                enc.release();
                enc = null;
            }
            if (outCh != null && job.format == AudioFx.FMT_WAV) {
                outCh.position(0);
                outCh.write(ByteBuffer.wrap(AudioFx.wavHeader(wavBytes, targetRate, targetCh, 16)));
            } else if (outCh != null && job.format == AudioFx.FMT_FLAC) {
                patchFlacTotal(outCh, outSamples);
            }
            if (mux != null) {
                if (muxStarted) mux.stop();
                mux.release();
                mux = null;
            }
        }

        /** Patches the 36-bit total-samples field of whatever STREAMINFO sits at the head of the file (bytes 21..25). */
        private static void patchFlacTotal(FileChannel ch, long total) throws IOException {
            ch.position(0);
            ByteBuffer head = ByteBuffer.allocate(42);
            while (head.hasRemaining() && ch.read(head) >= 0) { }
            head.flip();
            byte[] h = new byte[head.remaining()];
            head.get(h);
            if (h.length < 26) return;
            AudioFx.patchFlacTotalSamples(h, total);
            ch.position(0);
            ch.write(ByteBuffer.wrap(h));
        }

        // ------------------------------------------------------------------ decode (MediaCodec, FFmpeg fallback)
        private void decodeSource(int si) throws Exception {
            check();
            String name = job.sources.get(si).name;
            MediaCodec dec = null;
            FfmpegExpose.Dec fdec = null;
            try (TolerantReader rd = new TolerantReader(ctx, job.sources.get(si).uri)) {
                try {
                    rd.open();
                    Format fmt = rd.format();
                    String mime = fmt.sampleMimeType;
                    boolean first = si == 0;
                    if (trim && first) rd.seekTo(job.trimStartUs);
                    MediaFormat inFmt = toMediaFormat(fmt);

                    Src st = new Src();
                    try {
                        dec = MediaCodec.createDecoderByType(mime);
                    } catch (IOException noCodec) {
                        if (FfmpegExpose.available() && FfmpegExpose.supportsFormat(mime)) {
                            Format ff = new Format.Builder()
                                .setSampleMimeType(mime)
                                .setSampleRate(fmt.sampleRate)
                                .setChannelCount(fmt.channelCount)
                                .setInitializationData(fmt.initializationData)
                                .setMaxInputSize(1 << 16)
                                .build();
                            fdec = FfmpegExpose.create(ff, 1 << 16);
                        } else {
                            throw new IOException("This phone can't decode the " + shortMime(mime) + " audio of " + name);
                        }
                    }

                    if (fdec != null) decodeFfmpeg(rd, fdec, first, st);
                    else decodeCodec(rd, dec, inFmt, first, st, name);
                } finally {
                    if (dec != null) {
                        try { dec.stop(); } catch (RuntimeException ignored) { }
                        dec.release();
                    }
                    if (fdec != null) {
                        try { fdec.release(); } catch (Exception ignored) { }
                    }
                }
            } catch (IOException e) {
                if (e.getMessage() != null && e.getMessage().contains(name)) throw e;
                throw new IOException(e.getMessage() == null ? "Failed to read " + name : e.getMessage() + " (" + name + ")");
            }
        }

        /** Per-source decode state: trim samples on the source timeline, channel/rate as reported, resampler. */
        private final class Src {
            long trimStartS = -2, trimEndS;
            int ch, rate;
            AudioFx.LinearResampler resampler;
            long chunkStart;
            boolean inputDone;
        }

        /** trim (source timeline) → remap → resample → gain/fade → sink (or peak while measuring). */
        private void consume(Src st, short[] s, int frames) throws IOException {
            if (frames <= 0) return;
            if (st.trimStartS != -1) {
                if (st.trimStartS == -2) {
                    st.trimStartS = trim ? AudioFx.sampleIndex(job.trimStartUs, st.rate) : -1;
                    st.trimEndS = trim ? AudioFx.sampleIndex(job.trimEndUs, st.rate) : -1;
                }
                if (st.trimStartS >= 0) {
                    long[] w = AudioFx.trimWindow(st.chunkStart, frames, st.trimStartS, st.trimEndS);
                    if (w[1] == 0) return;
                    if (w[0] > 0 || w[1] != frames) {
                        short[] cut = new short[(int) w[1] * st.ch];
                        System.arraycopy(s, (int) w[0] * st.ch, cut, 0, cut.length);
                        s = cut;
                        frames = (int) w[1];
                    }
                }
            }
            if (st.resampler == null) st.resampler = new AudioFx.LinearResampler(targetCh, st.rate, targetRate);
            s = AudioFx.remap(s, frames, st.ch, targetCh);
            short[] r = st.resampler.process(s, frames);
            push(r, r.length / Math.max(1, targetCh));
        }

        /** Feeds one decoded chunk and writes/records it. */
        private void push(short[] s, int frames) throws IOException {
            if (frames <= 0) return;
            if (measure) {
                for (short v : s) { int a = Math.abs(v); if (a > peak) peak = a; }
            } else {
                double outTime = outSamples / (double) targetRate;
                double g = baseGain * AudioFx.fadeGain(outTime, totalOutS, job.fadeInS, job.fadeOutS);
                AudioFx.applyGain(s, 0, frames * targetCh, g);
                writePcm(s, frames);
            }
            outSamples += frames;
            progress(outSamples * 1_000_000L / Math.max(1, targetRate), stageNow);
        }

        private void decodeCodec(TolerantReader rd, MediaCodec dec, MediaFormat inFmt,
                                 boolean first, Src st, String name) throws Exception {
            dec.configure(inFmt, null, null, 0);
            dec.start();
            MediaFormat decFmt = null;
            boolean inputDone = false;
            ByteBuffer held = null;
            int heldSize = 0;
            long heldPts = 0;
            MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
            for (;;) {
                check();
                if (!inputDone) {
                    if (held == null) {
                        if (!rd.readSample()) { queueEos(dec); inputDone = true; }
                        else if (trim && first && rd.sampleTimeUs() >= job.trimEndUs) { queueEos(dec); inputDone = true; }
                        else { held = rd.sampleData(); heldSize = rd.sampleSize(); heldPts = rd.sampleTimeUs(); }
                    }
                    if (!inputDone && held != null) {
                        int ib = dec.dequeueInputBuffer(10_000);
                        if (ib >= 0) {
                            ByteBuffer b = dec.getInputBuffer(ib);
                            b.clear();
                            if (heldSize > b.remaining()) throw new IOException("An audio frame is too large for the decoder");
                            b.put(held);
                            dec.queueInputBuffer(ib, 0, heldSize, heldPts, 0);
                            held = null;
                        }
                    }
                }
                int ob = dec.dequeueOutputBuffer(bi, inputDone ? 10_000 : 0);
                if (ob == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (inputDone && ++inputStalls > 10_000) throw new IOException("The decoder stalled at the end of " + name);
                    continue;
                }
                inputStalls = 0;
                if (ob == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { decFmt = dec.getOutputFormat(); continue; }
                if (ob < 0) continue;
                if ((bi.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) { dec.releaseOutputBuffer(ob, false); continue; }
                if (bi.size > 0) {
                    if (decFmt == null) decFmt = dec.getOutputFormat();
                    ByteBuffer obuf = dec.getOutputBuffer(ob);
                    obuf.position(bi.offset);
                    obuf.limit(bi.offset + bi.size);
                    int encoding = decFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)
                        ? decFmt.getInteger(MediaFormat.KEY_PCM_ENCODING) : 2 /* PCM 16-bit */;
                    st.ch = decFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    st.rate = decFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    short[] s;
                    int frames;
                    if (encoding == 2) {
                        ShortBuffer sb = obuf.asShortBuffer();
                        frames = sb.remaining() / Math.max(1, st.ch);
                        s = new short[frames * st.ch];
                        sb.get(s);
                    } else if (encoding == 4) { // float → 16-bit
                        FloatBuffer fb = obuf.asFloatBuffer();
                        frames = fb.remaining() / Math.max(1, st.ch);
                        s = new short[frames * st.ch];
                        for (int i = 0; i < s.length; i++) {
                            float v = fb.get(i) * 32767f;
                            s[i] = (short) Math.max(-32768, Math.min(32767, Math.round(v)));
                        }
                    } else {
                        dec.releaseOutputBuffer(ob, false);
                        throw new IOException("Unsupported decoder PCM format (" + encoding + ")");
                    }
                    st.chunkStart = AudioFx.sampleIndex(bi.presentationTimeUs, st.rate);
                    consume(st, s, frames);
                    dec.releaseOutputBuffer(ob, false);
                    if ((bi.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
                    continue;
                }
                boolean eos = (bi.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                dec.releaseOutputBuffer(ob, false);
                if (eos) break;
            }
            if (st.resampler != null && !measure) {
                short[] tail = st.resampler.flush();
                push(tail, tail.length / Math.max(1, targetCh));
            }
        }

        /** FFmpeg fallback (same loop shape as DecoderAudioRenderer's feed): non-blocking SimpleDecoder queues. */
        private void decodeFfmpeg(TolerantReader rd, FfmpegExpose.Dec dec, boolean first, Src st) throws Exception {
            int nulls = 0;
            ByteBuffer held = null;
            int heldSize = 0;
            long heldPts = 0;
            for (;;) {
                check();
                if (!st.inputDone) {
                    if (held == null) {
                        if (!rd.readSample()) {
                            DecoderInputBuffer in = dec.dequeueInputBuffer();
                            if (in == null) { if (++nulls > 20_000) throw new IOException("The decoder stopped accepting audio"); sleep(2); continue; }
                            in.clear();
                            in.timeUs = 0;
                            in.addFlag(C.BUFFER_FLAG_END_OF_STREAM);
                            dec.queueInputBuffer(in);
                            st.inputDone = true;
                        } else if (trim && first && rd.sampleTimeUs() >= job.trimEndUs) {
                            DecoderInputBuffer in = dec.dequeueInputBuffer();
                            if (in == null) { if (++nulls > 20_000) throw new IOException("The decoder stopped accepting audio"); sleep(2); continue; }
                            in.clear();
                            in.timeUs = Math.max(0, rd.sampleTimeUs());
                            in.addFlag(C.BUFFER_FLAG_END_OF_STREAM);
                            dec.queueInputBuffer(in);
                            st.inputDone = true;
                        } else {
                            held = rd.sampleData();
                            heldSize = rd.sampleSize();
                            heldPts = rd.sampleTimeUs();
                        }
                    }
                    if (!st.inputDone && held != null) {
                        DecoderInputBuffer in = dec.dequeueInputBuffer();
                        if (in == null) { if (++nulls > 20_000) throw new IOException("The decoder stopped accepting audio"); sleep(2); continue; }
                        nulls = 0;
                        in.clear();
                        in.ensureSpaceForWrite(heldSize);
                        ByteBuffer dup = held.duplicate();
                        in.data.put(dup);
                        in.flip();
                        in.timeUs = heldPts;
                        dec.queueInputBuffer(in);
                        held = null;
                    }
                }
                SimpleDecoderOutputBuffer out = dec.dequeueOutputBuffer();
                if (out == null) {
                    if (st.inputDone && ++nulls > 20_000) break; // decoder thread finished without an EOS marker
                    sleep(2);
                    continue;
                }
                nulls = 0;
                ByteBuffer d = out.data;
                int bytes = d.remaining();
                if (st.ch <= 0 || st.rate <= 0) {
                    st.ch = Math.max(1, dec.getChannelCount());
                    st.rate = Math.max(1, dec.getSampleRate());
                }
                if (bytes > 0) {
                    int frames = bytes / (2 * Math.max(1, st.ch));
                    ShortBuffer sb = d.asShortBuffer();
                    short[] s = new short[frames * Math.max(1, st.ch)];
                    sb.get(s, 0, Math.min(s.length, sb.remaining()));
                    // 0.13.7 (GOAL I, H1b): FFmpeg's emitted order is not the container order for E-AC-3 7.1 /
                    // DTS 6.1 — playback permutes at the sink (FfmpegChannelOrder, 0.13.5); the export must do the
                    // same here or the written WAV/FLAC has side and back channels swapped.
                    FfmpegChannelOrder.applyShorts(s, st.ch,
                        FfmpegChannelOrder.reorder(rd.format().sampleMimeType, st.ch));
                    st.chunkStart = AudioFx.sampleIndex(out.timeUs, st.rate);
                    consume(st, s, frames);
                }
                boolean eos = out.isEndOfStream();
                out.release();
                if (eos) break;
            }
            if (st.resampler != null && !measure) {
                short[] tail = st.resampler.flush();
                push(tail, tail.length / Math.max(1, targetCh));
            }
        }

        private void queueEos(MediaCodec dec) throws IOException {
            for (;;) {
                check();
                int idx = dec.dequeueInputBuffer(50_000);
                if (idx >= 0) {
                    dec.queueInputBuffer(idx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                    return;
                }
                if (++inputStalls > 10_000) throw new IOException("The decoder did not accept the end of the stream");
            }
        }

        private static int containerFor(String mime) {
            if ("audio/opus".equals(mime) || "audio/vorbis".equals(mime)) return MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM;
            return MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4;
        }

        // ------------------------------------------------------------------ output (0.4.9: straight into the pending MediaStore file)
        private void createOut(String base, String ext) throws IOException {
            ContentValues v = new ContentValues();
            v.put(MediaStore.Audio.Media.DISPLAY_NAME, base + "." + ext);
            v.put(MediaStore.Audio.Media.MIME_TYPE, ext.equals("webm") ? "audio/webm" : ext.equals("mp3") ? "audio/mpeg" : AudioFx.mimeFor(job.format));
            v.put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/Phoenix Player");
            v.put(MediaStore.Audio.Media.IS_PENDING, 1);
            ContentResolver cr = ctx.getContentResolver();
            outUri = cr.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, v);
            if (outUri == null) {
                v.put(MediaStore.Audio.Media.DISPLAY_NAME, base + "-" + System.currentTimeMillis() + "." + ext);
                outUri = cr.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, v);
            }
            if (outUri == null) throw new IOException("Could not create the file in Music/Phoenix Player");
            try {
                pfd = cr.openFileDescriptor(outUri, "rw");
            } catch (RuntimeException | IOException ignored) {
                pfd = null;
            }
            if (pfd == null) {
                try { cr.delete(outUri, null, null); } catch (RuntimeException ignored) { }
                outUri = null;
                throw new IOException("Could not open Music/Phoenix Player for writing");
            }
        }

        /** Closes the file and clears IS_PENDING so the track becomes visible to music apps. */
        private void finishOut() throws IOException {
            closeFd();
            ContentValues done = new ContentValues();
            done.put(MediaStore.Audio.Media.IS_PENDING, 0);
            ctx.getContentResolver().update(outUri, done, null, null);
        }

        private void closeFd() {
            if (outCh != null) {
                try { outCh.close(); } catch (IOException ignored) { }
                outCh = null; // the channel and the pfd below share one descriptor; closing either releases it
            }
            if (pfd != null) {
                try { pfd.close(); } catch (IOException ignored) { }
                pfd = null;
            }
        }

        private void cleanup() {
            try {
                if (enc != null) { enc.release(); enc = null; }
            } catch (RuntimeException ignored) { }
            try {
                if (mux != null) { mux.release(); mux = null; }
            } catch (RuntimeException ignored) { }
            closeFd();
            if (outUri != null) {
                try { ctx.getContentResolver().delete(outUri, null, null); } catch (RuntimeException ignored) { }
                outUri = null;
            }
        }
    }
}
