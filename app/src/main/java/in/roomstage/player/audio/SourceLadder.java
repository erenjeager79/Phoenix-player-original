// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.audio;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import androidx.media3.common.C;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.FileDataSource;
import androidx.media3.datasource.TransferListener;
import in.roomstage.player.AppDataSource;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.List;

/**
 * 0.4.42 — <b>the reason "Convert video to audio…" failed with
 * {@code ContentDataSource$ContentDataSourceException}.</b>
 *
 * <p>0.4.9 gave the converter the same extractor stack playback uses, but not the same way of reaching
 * the bytes: it opened every source through one {@code DefaultDataSource} and, for a {@code content://}
 * video, that means {@code ContentDataSource} — one {@code openAssetFileDescriptor} call, and if the
 * provider says no, the conversion is over. Playback rarely notices, because the player keeps the file
 * open for the whole session; a conversion opens the same URI a second time, from a background thread,
 * often while the player still holds it, and providers that hand out a fresh descriptor only to the
 * foreground, or only in stream mode, or not at all (cloud / MediaStore entries whose id has moved)
 * refuse exactly that call. The user saw the toast, not a conversion.
 *
 * <p>So the converter now tries four ways to read the same file, in order, and stops at the first that
 * answers:
 *
 * <ol>
 *   <li><b>playback</b> — {@link AppDataSource} + {@code DefaultDataSource}, byte-for-byte what the
 *       player itself uses (Blu-ray 192-byte packets included). If this works, the conversion reads
 *       exactly what the picture was read from;</li>
 *   <li><b>file descriptor</b> — {@code ContentResolver.openFileDescriptor("r")} read through a
 *       {@link FileChannel}, which is seekable and needs no {@code AssetFileDescriptor} length at all.
 *       This is the rung that saves providers whose {@code openAssetFileDescriptor} is unhappy but
 *       whose {@code openFile} is fine;</li>
 *   <li><b>the real file</b> — resolve the document / MediaStore URI to a path and read it as a file,
 *       with the resolver out of the loop entirely. This is what rescues a URI whose MediaStore id has
 *       been re-scanned;</li>
 *   <li><b>one copy</b> — stream the file once into the app cache and convert from that copy. Slow and
 *       it costs disk, so it is last, but any file that can be streamed at all converts through it.</li>
 * </ol>
 *
 * <p>The rung that worked is remembered, so a seek inside a conversion does not walk the ladder again.
 * Failures are collected, never swallowed: {@link #failure()} answers with the deepest real message,
 * which {@code AudioFx.convertError} turns into a sentence.
 */
public final class SourceLadder implements DataSource {

    public static final int VIA_PLAYBACK = 0, VIA_FD = 1, VIA_PATH = 2, VIA_COPY = 3;
    private static final String[] NAMES = {"direct", "file descriptor", "file path", "cache copy"};

    private final Context ctx;
    private final Uri uri;
    private final List<TransferListener> pass = new ArrayList<>();
    private DataSource active;
    private int locked = -1;
    private int used = -1;
    private File copy;
    private IOException failure;

    public SourceLadder(Context ctx, Uri uri) {
        this.ctx = ctx.getApplicationContext();
        this.uri = uri;
    }

    /** Which way the bytes are being read (0..3), or −1 before the first open. */
    public int via() { return used; }

    /** Human name of that way, for the details screen and for error text. */
    public String viaName() { return used < 0 ? "not opened yet" : NAMES[used]; }

    /** The last real failure on every rung, or null if an open never failed. */
    public IOException failure() { return failure; }

    /** True when the source had to be copied into the cache first (slow, but it always works). */
    public boolean copied() { return used == VIA_COPY; }

    @Override
    public void addTransferListener(TransferListener l) { if (l != null) pass.add(l); }

    /** The URI media3 thinks it is reading: the source itself, whichever rung serves it. */
    @Override public Uri getUri() { return uri; }

    @Override
    public long open(DataSpec spec) throws IOException {
        closeActive();
        IOException first = null;
        // The rung that worked last time is tried first; the rest follow in their fixed order.
        int[] order = new int[4];
        int k = 0;
        if (locked >= 0) order[k++] = locked;
        for (int i = 0; i < 4; i++) if (i != locked) order[k++] = i;

        for (int i = 0; i < 4; i++) {
            int rung = order[i];
            DataSource ds = null;
            try {
                ds = create(rung);
                long len = ds.open(spec);
                active = ds;
                locked = rung;
                used = rung;
                return len;
            } catch (IOException e) {
                if (first == null) first = e; else first.addSuppressed(e);
                failure = e;
                closeQuietly(ds);
            } catch (RuntimeException e) {
                // a provider can throw SecurityException / IllegalStateException instead of an IOException
                IOException io = new IOException(e.toString(), e);
                if (first == null) first = io; else first.addSuppressed(io);
                failure = io;
                closeQuietly(ds);
            }
        }
        throw new IOException("No way to read " + describeUri(uri) + " (tried a direct open, a file descriptor, "
            + "its path and a copy)", first);
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        if (active == null) throw new IOException("The file is not open");
        return active.read(buffer, offset, length);
    }

    @Override
    public void close() {
        closeActive();
        if (copy != null) {
            try { if (!copy.delete()) copy.deleteOnExit(); } catch (RuntimeException ignored) { }
            copy = null;
        }
        pass.clear();
    }

    private void closeActive() {
        if (active != null) {
            closeQuietly(active);
            active = null;
        }
    }

    private static void closeQuietly(DataSource ds) {
        if (ds == null) return;
        try { ds.close(); } catch (RuntimeException | IOException ignored) { }
    }

    private DataSource create(int rung) throws IOException {
        switch (rung) {
            case VIA_PLAYBACK: {
                DataSource ds = new AppDataSource.Factory(ctx, null).createDataSource();
                for (TransferListener l : pass) ds.addTransferListener(l);
                return ds;
            }
            case VIA_FD: {
                DataSource ds = new FdDataSource(ctx.getContentResolver(), uri);
                for (TransferListener l : pass) ds.addTransferListener(l);
                return ds;
            }
            case VIA_PATH: {
                String p = pathOf(ctx, uri);
                if (p == null) throw new IOException("No file path for " + describeUri(uri));
                DataSource ds = new FileDataSource();
                for (TransferListener l : pass) ds.addTransferListener(l);
                return new Rewritten(ds, Uri.fromFile(new File(p)));
            }
            case VIA_COPY: {
                if (copy == null) copy = copyToCache();
                DataSource ds = new FileDataSource();
                for (TransferListener l : pass) ds.addTransferListener(l);
                return new Rewritten(ds, Uri.fromFile(copy));
            }
            default:
                throw new IOException("Unknown reader");
        }
    }

    /** Streams the whole source into the app cache, once. Any error deletes the partial file. */
    private File copyToCache() throws IOException {
        File out = new File(ctx.getCacheDir(), "convert-" + Integer.toHexString(uri.toString().hashCode()) + ".tmp");
        if (out.isFile() && out.length() > 0) return out;
        InputStream in = null;
        FileOutputStream o = null;
        try {
            in = "file".equals(uri.getScheme())
                ? new FileInputStream(new File(uri.getPath()))
                : ctx.getContentResolver().openInputStream(uri);
            if (in == null) throw new IOException("The file could not be opened for reading");
            o = new FileOutputStream(out);
            byte[] buf = new byte[262_144];
            int n;
            long total = 0, cap = 6L * 1024 * 1024 * 1024;   // a 6 GB ceiling: a conversion is not a backup tool
            while ((n = in.read(buf)) > 0) {
                o.write(buf, 0, n);
                total += n;
                if (total > cap) throw new IOException("The file is larger than 6 GB");
            }
            o.flush();
            if (total == 0) throw new IOException("The file is empty");
            return out;
        } catch (IOException | RuntimeException e) {
            try { out.delete(); } catch (RuntimeException ignored) { }
            throw e instanceof IOException ? (IOException) e : new IOException(e.toString(), e);
        } finally {
            if (in != null) try { in.close(); } catch (IOException ignored) { }
            if (o != null) try { o.close(); } catch (IOException ignored) { }
        }
    }

    /** A data source whose DataSpec URI is replaced: the ladder, not the caller, knows where the bytes live. */
    private static final class Rewritten implements DataSource {
        private final DataSource inner;
        private final Uri target;
        Rewritten(DataSource inner, Uri target) { this.inner = inner; this.target = target; }
        @Override public void addTransferListener(TransferListener l) { inner.addTransferListener(l); }
        @Override public Uri getUri() { return target; }
        @Override public long open(DataSpec spec) throws IOException { return inner.open(spec.buildUpon().setUri(target).build()); }
        @Override public int read(byte[] b, int off, int len) throws IOException { return inner.read(b, off, len); }
        @Override public void close() { try { inner.close(); } catch (IOException ignored) { } }
    }

    /**
     * Reads a URI through {@code openFileDescriptor} and a seekable {@link FileChannel}.
     *
     * <p>Deliberately never asks the provider for a length or an {@code AssetFileDescriptor}: some
     * providers answer {@code openAssetFileDescriptor} with a null length or refuse it outright while
     * {@code openFile} (what this uses) is fine. If the descriptor turns out to be a pipe the channel
     * reports 0 bytes, and the read falls back to the stream, which still works — it just cannot seek.
     */
    static final class FdDataSource implements DataSource {
        private final ContentResolver cr;
        private final Uri uri;
        private ParcelFileDescriptor pfd;
        private FileInputStream in;
        private FileChannel ch;
        private long remaining = C.LENGTH_UNSET;

        FdDataSource(ContentResolver cr, Uri uri) { this.cr = cr; this.uri = uri; }

        @Override public void addTransferListener(TransferListener l) { }
        @Override public Uri getUri() { return uri; }

        @Override public long open(DataSpec spec) throws IOException {
            pfd = cr.openFileDescriptor(uri, "r");
            if (pfd == null) throw new IOException("The provider returned no file for " + describeUri(uri));
            long size = pfd.getStatSize();
            in = new FileInputStream(pfd.getFileDescriptor());
            ch = in.getChannel();
            long at = Math.max(0, spec.position);
            try {
                ch.position(at);
            } catch (IOException notSeekable) {
                long left = at;
                while (left > 0) {
                    long s = in.skip(left);
                    if (s <= 0) break;
                    left -= s;
                }
            }
            remaining = spec.length != C.LENGTH_UNSET ? spec.length
                : size > 0 ? Math.max(0, size - at) : C.LENGTH_UNSET;
            return remaining;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            if (length == 0) return 0;
            if (remaining == 0) return C.RESULT_END_OF_INPUT;
            if (remaining != C.LENGTH_UNSET && length > remaining) length = (int) remaining;
            int n;
            try {
                n = ch.read(ByteBuffer.wrap(buffer, offset, length));
            } catch (IOException | RuntimeException e) {
                n = 0;
            }
            if (n == 0) n = in.read(buffer, offset, length);      // pipe: no channel position, stream instead
            if (n < 0) return C.RESULT_END_OF_INPUT;
            if (remaining != C.LENGTH_UNSET) remaining -= n;
            return n;
        }

        @Override
        public void close() {
            if (ch != null) try { ch.close(); } catch (IOException ignored) { }
            if (in != null) try { in.close(); } catch (IOException ignored) { }
            if (pfd != null) try { pfd.close(); } catch (IOException ignored) { }
            ch = null;
            in = null;
            pfd = null;
        }
    }

    /**
     * The file behind a {@code content://} URI, if the URI names one that can be read directly.
     *
     * <p>Documents providers carry the path in the document id ({@code primary:Movies/a.mkv} →
     * {@code /storage/emulated/0/Movies/a.mkv}); MediaStore rows carry it in {@code DATA}. Both are read
     * here, and the answer is only returned when the path exists and is readable, so a stale row simply
     * fails this rung and the copy rung takes over.
     */
    static String pathOf(Context ctx, Uri uri) {
        if (uri == null) return null;
        if ("file".equals(uri.getScheme())) return readable(uri.getPath());
        try {
            String doc = uri.getPath();
            if (doc != null) {
                if (doc.contains("%3A") || doc.contains("%2F")) doc = Uri.decode(doc);
                int i = doc.indexOf("/document/");
                if (i >= 0) {
                    String id = doc.substring(i + "/document/".length());
                    String p = fromDocId(id);
                    if (p != null) return p;
                }
            }
        } catch (RuntimeException ignored) { }
        try (Cursor c = ctx.getContentResolver().query(uri, new String[]{MediaStore.MediaColumns.DATA}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String p = c.getString(0);
                String ok = readable(p);
                if (ok != null) return ok;
            }
        } catch (RuntimeException ignored) { }
        return null;
    }

    /** {@code primary:Movies/a.mkv} → {@code /storage/emulated/0/Movies/a.mkv}; {@code 1B0F-2C3D:x/y} → {@code /storage/1B0F-2C3D/x/y}. */
    static String fromDocId(String id) {
        String p = pathFromDocId(id);
        return p == null ? null : readable(p);
    }

    /** The pure half of {@link #fromDocId}: the path a document id names, whether or not it exists here. */
    public static String pathFromDocId(String id) {
        if (id == null) return null;
        int colon = id.indexOf(':');
        if (colon <= 0 || colon == id.length() - 1) return null;
        String vol = id.substring(0, colon), rest = id.substring(colon + 1);
        if (rest.isEmpty()) return null;
        if ("primary".equals(vol)) return "/storage/emulated/0/" + rest;
        return "/storage/" + vol + "/" + rest;
    }

    private static String readable(String path) {
        if (path == null || path.isEmpty()) return null;
        File f = new File(path);
        try {
            if (f.isFile() && f.canRead() && f.length() > 0) return path;
        } catch (RuntimeException ignored) { }
        return null;
    }

    /** A short form of the URI for messages: the file name, not the whole document id. */
    static String describeUri(Uri uri) {
        if (uri == null) return "this file";
        String name = uri.getLastPathSegment();
        if (name != null) {
            int colon = name.lastIndexOf(':');
            if (colon >= 0 && colon < name.length() - 1) name = name.substring(colon + 1);
            int slash = name.lastIndexOf('/');
            if (slash >= 0 && slash < name.length() - 1) name = name.substring(slash + 1);
        }
        if (name == null || name.isEmpty()) name = "this file";
        return name;
    }
}
