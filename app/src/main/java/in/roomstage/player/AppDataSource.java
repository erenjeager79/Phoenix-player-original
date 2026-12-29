// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import android.content.Context;
import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.datasource.ByteArrayDataSource;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.TransferListener;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Media3 data source used by the player (0.2.2). Everything goes to Media3's normal DefaultDataSource, except URIs of the
 * form {@code rsmem://sub/<id>}: those are served from memory. External subtitle files are read from the picked URI,
 * decoded / delay-shifted in memory and handed to Media3 this way — no copy is written to app storage.
 *
 * 0.2.3: Blu-ray / AVCHD 192-byte-packet transport streams (.m2ts/.mts) are detected by content on the first open at
 * position 0 (no extra open, no file-name dependence) and presented to Media3 as a plain 188-byte TS (see M2tsStrip).
 * The decision is remembered per URI so later opens at other positions (seeking) map positions exactly.
 * {@link #isM2ts(Uri)} lets RsExtractorsFactory use the Blu-ray payload readers for those files only.
 */
public final class AppDataSource implements DataSource {
    public static final String SCHEME = "rsmem";
    private static final Map<String, byte[]> MEMORY = new ConcurrentHashMap<>();

    /** Holds the bytes of the current external subtitle (one at a time) and returns the URI Media3 should open. */
    public static Uri hold(byte[] data) {
        String id = Long.toHexString(System.nanoTime());
        MEMORY.clear();
        MEMORY.put(id, data);
        return Uri.parse(SCHEME + "://sub/" + id);
    }

    public static void clear() { MEMORY.clear(); }

    /** URI string -> whether the file is a 192-byte-packet (BD/AVCHD) transport stream. Bounded. */
    private static final Map<String, Boolean> M2TS = new ConcurrentHashMap<>();

    /** True if this URI was opened and detected as a 192-byte-packet transport stream. */
    public static boolean isM2ts(Uri uri) { return uri != null && Boolean.TRUE.equals(M2TS.get(uri.toString())); }

    public static final int HTTP_CONNECT_TIMEOUT_MS = 20_000, HTTP_READ_TIMEOUT_MS = 60_000;

    public static final class Factory implements DataSource.Factory {
        private final DefaultDataSource.Factory upstream;
        public Factory(Context c) { this(c, null); }
        /** 0.2.6: http/https (Stremio, debrid, direct links): cross-protocol redirects, long read timeout (torrent pieces), extra headers. */
        public Factory(Context c, Map<String, String> headers) {
            androidx.media3.datasource.DefaultHttpDataSource.Factory http = new androidx.media3.datasource.DefaultHttpDataSource.Factory()
                .setUserAgent("PhoenixPlayer/" + BuildInfo.VERSION).setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(HTTP_CONNECT_TIMEOUT_MS).setReadTimeoutMs(HTTP_READ_TIMEOUT_MS);
            if (headers != null && !headers.isEmpty()) http.setDefaultRequestProperties(headers);
            upstream = new DefaultDataSource.Factory(c, http);
        }
        @Override public DataSource createDataSource() { return new AppDataSource(upstream.createDataSource()); }
    }

    private final DataSource upstream;
    private final List<TransferListener> listeners = new java.util.ArrayList<>();
    private DataSource active;
    // M2TS stripping state (only used while a 192-byte-packet file is open)
    private boolean strip;
    private final M2tsStrip.Stripper stripper = new M2tsStrip.Stripper();
    private long logicalRemaining = C.LENGTH_UNSET;
    private byte[] raw;
    // Bytes read ahead during detection, served before reading upstream again
    private byte[] pre;
    private int preOff, preLen;

    private AppDataSource(DataSource upstream) { this.upstream = upstream; }

    @Override public void addTransferListener(TransferListener l) { upstream.addTransferListener(l); listeners.add(l); }

    @Override
    public long open(DataSpec spec) throws IOException {
        if (SCHEME.equals(spec.uri.getScheme())) {
            byte[] b = MEMORY.get(spec.uri.getLastPathSegment());
            if (b == null) throw new IOException("External subtitle no longer in memory");
            ByteArrayDataSource m = new ByteArrayDataSource(b);
            for (TransferListener l : listeners) m.addTransferListener(l);
            active = m;
            return active.open(spec);
        }
        active = upstream;
        strip = false; pre = null; preOff = preLen = 0; logicalRemaining = C.LENGTH_UNSET;
        String key = spec.uri.toString();
        Boolean known = M2TS.get(key);
        if (Boolean.TRUE.equals(known)) return openStripped(spec);
        if (known != null || spec.position != 0) return upstream.open(spec);
        // First open at position 0: read a few packets ahead and decide by content.
        long len = upstream.open(spec);
        byte[] b = new byte[M2tsStrip.PROBE_BYTES];
        int n = 0;
        while (n < b.length) {
            int r = upstream.read(b, n, b.length - n);
            if (r == C.RESULT_END_OF_INPUT) break;
            n += r;
        }
        boolean m2 = M2tsStrip.looksM2ts(b, n);
        if (M2TS.size() > 64) M2TS.clear();
        M2TS.put(key, m2);
        if (!m2) { pre = b; preOff = 0; preLen = n; return len; }
        if (spec.length != C.LENGTH_UNSET) { upstream.close(); return openStripped(spec); } // bounded request: reopen mapped
        pre = b; preOff = 0; preLen = n;
        strip = true;
        stripper.reset(0);
        logicalRemaining = len == C.LENGTH_UNSET ? C.LENGTH_UNSET : M2tsStrip.logicalOf(len);
        return logicalRemaining;
    }

    private long openStripped(DataSpec spec) throws IOException {
        long l = spec.position;
        long phys = M2tsStrip.physicalOf(l);
        DataSpec.Builder b = spec.buildUpon().setPosition(phys);
        if (spec.length != C.LENGTH_UNSET) b.setLength(M2tsStrip.physicalEnd(l + spec.length) - phys);
        long r = upstream.open(b.build());
        strip = true;
        stripper.reset((int) (phys % M2tsStrip.PACKET));
        logicalRemaining = r == C.LENGTH_UNSET ? C.LENGTH_UNSET : M2tsStrip.logicalOf(phys + r) - M2tsStrip.logicalOf(phys);
        return logicalRemaining;
    }

    private int rawRead(byte[] buf, int off, int len) throws IOException {
        if (preOff < preLen) {
            int k = Math.min(len, preLen - preOff);
            System.arraycopy(pre, preOff, buf, off, k);
            preOff += k;
            return k;
        }
        return upstream.read(buf, off, len);
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        if (active != upstream) return active.read(buffer, offset, length);
        if (length == 0) return 0;
        if (!strip) return rawRead(buffer, offset, length);
        if (logicalRemaining == 0) return C.RESULT_END_OF_INPUT;
        if (raw == null) raw = new byte[64 * 1024];
        while (true) {
            int want = Math.min(length, raw.length);
            if (logicalRemaining != C.LENGTH_UNSET) want = (int) Math.min(want, logicalRemaining + M2tsStrip.HEADER);
            int r = rawRead(raw, 0, want);
            if (r == C.RESULT_END_OF_INPUT) return C.RESULT_END_OF_INPUT;
            int w = stripper.strip(raw, 0, r, buffer, offset);
            if (w > 0) {
                if (logicalRemaining != C.LENGTH_UNSET) logicalRemaining -= w;
                return w;
            }
            // only header bytes were read; keep reading (never return 0 for a non-empty request)
        }
    }

    @Override public Uri getUri() { return active == null ? null : active.getUri(); }

    @Override public Map<String, List<String>> getResponseHeaders() { return active == null ? Collections.emptyMap() : active.getResponseHeaders(); }

    @Override
    public void close() throws IOException {
        DataSource a = active;
        active = null;
        strip = false; pre = null; preOff = preLen = 0;
        if (a != null) a.close();
    }
}
