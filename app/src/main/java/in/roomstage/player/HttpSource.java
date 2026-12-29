// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 0.2.6: random access over http(s) Range requests for reading chapters of a stream (pure Java, host-tested against a
 * local server). 64 KB blocks, small LRU cache, at most {@link #MAX_REQUESTS} requests so a slow torrent is never
 * hammered. Servers without Range support (no 206) are refused: we never download a whole film just for chapters.
 */
public final class HttpSource implements Chapters.Source {
    public static final int BLOCK = 64 * 1024, MAX_REQUESTS = 24;
    private final String url;
    private final Map<String, String> headers;
    private final int timeoutMs;
    private long length = -2;
    private int requests;
    private final LinkedHashMap<Long, byte[]> cache = new LinkedHashMap<Long, byte[]>(16, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Long, byte[]> e) { return size() > 32; }
    };

    public HttpSource(String url, Map<String, String> headers, int timeoutMs) {
        this.url = url;
        this.headers = headers == null ? new LinkedHashMap<>() : headers;
        this.timeoutMs = timeoutMs;
    }

    public int requests() { return requests; }

    @Override public long length() throws IOException {
        if (length == -2) block(0);
        return length;
    }

    @Override public int read(long pos, byte[] b, int off, int len) throws IOException {
        long n = length();
        if (pos >= n || len <= 0) return pos >= n ? -1 : 0;
        int done = 0;
        while (done < len && pos + done < n) {
            long p = pos + done;
            long bi = p / BLOCK;
            byte[] blk = block(bi);
            int bo = (int) (p - bi * BLOCK);
            if (bo >= blk.length) break;
            int k = Math.min(len - done, blk.length - bo);
            System.arraycopy(blk, bo, b, off + done, k);
            done += k;
        }
        return done == 0 ? -1 : done;
    }

    private byte[] block(long index) throws IOException {
        byte[] c = cache.get(index);
        if (c != null) return c;
        if (++requests > MAX_REQUESTS) throw new IOException("request budget used up");
        long from = index * BLOCK, to = from + BLOCK - 1;
        if (length >= 0) to = Math.min(to, length - 1);
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        try {
            h.setConnectTimeout(timeoutMs);
            h.setReadTimeout(timeoutMs);
            h.setInstanceFollowRedirects(true);
            for (Map.Entry<String, String> e : headers.entrySet()) h.setRequestProperty(e.getKey(), e.getValue());
            h.setRequestProperty("Range", "bytes=" + from + "-" + to);
            h.setRequestProperty("Accept-Encoding", "identity");
            int code = h.getResponseCode();
            if (code != 206) throw new IOException("no range support (HTTP " + code + ")");
            String cr = h.getHeaderField("Content-Range"); // bytes a-b/total
            if (length < 0) {
                int slash = cr == null ? -1 : cr.lastIndexOf('/');
                if (slash < 0 || cr.endsWith("*")) throw new IOException("unknown length");
                length = Long.parseLong(cr.substring(slash + 1).trim());
            }
            int want = (int) (Math.min(to, length - 1) - from + 1);
            byte[] out = new byte[Math.max(0, want)];
            int got = 0;
            try (InputStream in = h.getInputStream()) {
                while (got < want) { int r = in.read(out, got, want - got); if (r < 0) break; got += r; }
            }
            if (got < want) out = java.util.Arrays.copyOf(out, got);
            cache.put(index, out);
            return out;
        } finally {
            h.disconnect();
        }
    }
}
