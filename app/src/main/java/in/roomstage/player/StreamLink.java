// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 0.2.6: links handed over by other apps (Stremio and similar) -- pure helpers, host-tested.
 *  - Stremio torrents: http://127.0.0.1:11470/<infohash>/<index>  (stable -> resume by the link itself)
 *  - debrid / direct:  https://host/.../<token>/<file name>?...    (tokens expire -> resume by title, else file name)
 */
public final class StreamLink {
    private StreamLink() { }

    public static boolean isHttp(String uri) {
        if (uri == null) return false;
        String u = uri.toLowerCase(Locale.US);
        return u.startsWith("http://") || u.startsWith("https://");
    }

    public static boolean isLocalServer(String uri) {
        try {
            String h = new URI(uri).getHost();
            return h != null && (h.equals("127.0.0.1") || h.equals("localhost") || h.equals("::1") || h.equals("[::1]"));
        } catch (Exception e) { return false; }
    }

    /** Last path segment, URL-decoded ("Movie.2019.2160p.mkv"), or "" if the path has none. */
    public static String fileName(String uri) {
        try {
            String path = new URI(uri.replace(" ", "%20")).getRawPath();
            if (path == null) return "";
            while (path.endsWith("/")) path = path.substring(0, path.length() - 1);
            int i = path.lastIndexOf('/');
            String seg = i >= 0 ? path.substring(i + 1) : path;
            return URLDecoder.decode(seg.replace("+", "%2B"), StandardCharsets.UTF_8.name());
        } catch (Exception e) { return ""; }
    }

    static boolean looksLikeFile(String name) { return name.matches("(?i).+\\.(mkv|mp4|m4v|mov|avi|webm|ts|m2ts|mts|wmv|flv|mpg|mpeg|vob|ogv|3gp)$"); }

    /**
     * Key used for resume position, per-video picture settings and subtitle delay.
     * Local files and the Stremio local server keep the full link; remote http(s) links use the title (if the
     * calling app sent one), else a file name in the path, else the link without its query string.
     */
    public static String resumeKey(String uri, String title) {
        if (!isHttp(uri) || isLocalServer(uri)) return uri;
        if (title != null && !title.trim().isEmpty()) return "stream:" + title.trim().toLowerCase(Locale.ROOT);
        String f = fileName(uri);
        if (looksLikeFile(f)) return "stream-file:" + f.toLowerCase(Locale.ROOT);
        int q = uri.indexOf('?');
        return q > 0 ? uri.substring(0, q) : uri;
    }

    /** Title to show: the caller's title, else the file name, else the host. */
    public static String displayTitle(String uri, String title) {
        if (title != null && !title.trim().isEmpty()) return title.trim();
        String f = fileName(uri);
        if (!f.isEmpty() && (looksLikeFile(f) || !isLocalServer(uri))) return f;
        if (isLocalServer(uri)) return "Stremio stream" + (f.isEmpty() ? "" : " #" + f);
        try { return new URI(uri).getHost(); } catch (Exception e) { return uri; }
    }

    /** MIME type for a subtitle link / name; null if it cannot be told. */
    public static String subtitleMime(String nameOrUrl) {
        if (nameOrUrl == null) return null;
        String s = nameOrUrl.toLowerCase(Locale.US);
        int q = s.indexOf('?');
        String path = q >= 0 ? s.substring(0, q) : s;
        if (path.endsWith(".vtt") || path.contains("subtitles.vtt")) return "text/vtt";
        if (path.endsWith(".srt")) return "application/x-subrip";
        if (path.endsWith(".ass") || path.endsWith(".ssa")) return "text/x-ssa";
        if (path.endsWith(".ttml") || path.endsWith(".dfxp") || path.endsWith(".xml")) return "application/ttml+xml";
        return null;
    }

    /** MX Player style "headers" extra: {"Name", "value", "Name2", "value2"} -> map (odd trailing entry ignored). */
    public static Map<String, String> headers(String[] kv) {
        Map<String, String> m = new LinkedHashMap<>();
        if (kv == null) return m;
        for (int i = 0; i + 1 < kv.length; i += 2) {
            if (kv[i] == null || kv[i].trim().isEmpty() || kv[i + 1] == null) continue;
            String k = kv[i].trim();
            if (k.indexOf('\n') >= 0 || k.indexOf('\r') >= 0 || kv[i + 1].indexOf('\n') >= 0 || kv[i + 1].indexOf('\r') >= 0) continue;
            m.put(k, kv[i + 1]);
        }
        return m;
    }

    /** Start position from the "position" extra (ms; MX Player sends int, VLC long); 0 if absent/invalid. */
    public static long position(Object extra) {
        if (extra instanceof Integer) return Math.max(0, (Integer) extra);
        if (extra instanceof Long) return Math.max(0, (Long) extra);
        if (extra instanceof String) try { return Math.max(0, Long.parseLong(((String) extra).trim())); } catch (NumberFormatException ignored) { }
        return 0;
    }
}
