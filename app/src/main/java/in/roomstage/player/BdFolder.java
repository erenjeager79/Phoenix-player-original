// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 0.2.6: a Blu-ray folder (BDMV) inside a folder the user granted (Storage Access Framework tree). Lists
 * PLAYLIST / CLIPINF / STREAM and parses the playlists with {@link Bluray}. Background thread only.
 */
public final class BdFolder {
    public final Uri tree;
    public final String bdmvDocId;
    public final String name;
    public final List<Bluray.Playlist> playlists = new ArrayList<>();
    public final Map<String, Uri> playlistUris = new HashMap<>();
    public final Map<String, Uri> streams = new HashMap<>();   // clip id -> .m2ts document
    private final Map<String, Uri> clipinfs = new HashMap<>(); // clip id -> .clpi document
    private final Map<String, long[]> clipTimes = new HashMap<>();
    private final ContentResolver cr;

    private BdFolder(ContentResolver cr, Uri tree, String bdmvDocId, String name) {
        this.cr = cr; this.tree = tree; this.bdmvDocId = bdmvDocId; this.name = name;
    }

    /** Child documents of a folder: display name -> {docId, mime}. */
    static Map<String, String[]> children(ContentResolver cr, Uri tree, String docId) {
        Map<String, String[]> m = new LinkedHashMap<>();
        Uri u = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId);
        try (Cursor c = cr.query(u, new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null)) {
            while (c != null && c.moveToNext()) m.put(c.getString(1), new String[]{c.getString(0), c.getString(2)});
        } catch (Exception ignored) { }
        return m;
    }

    static String findIgnoreCase(Map<String, String[]> m, String name) {
        for (Map.Entry<String, String[]> e : m.entrySet()) if (e.getKey().equalsIgnoreCase(name)) return e.getValue()[0];
        return null;
    }

    /** Loads a BDMV folder; null if it has no PLAYLIST or STREAM folder. */
    public static BdFolder load(ContentResolver cr, Uri tree, String bdmvDocId, String name) {
        Map<String, String[]> top = children(cr, tree, bdmvDocId);
        String pl = findIgnoreCase(top, "PLAYLIST"), st = findIgnoreCase(top, "STREAM"), ci = findIgnoreCase(top, "CLIPINF");
        if (pl == null || st == null) return null;
        BdFolder f = new BdFolder(cr, tree, bdmvDocId, name);
        for (Map.Entry<String, String[]> e : children(cr, tree, st).entrySet()) {
            String id = Bluray.clipId(e.getKey());
            if (id != null) f.streams.put(id, DocumentsContract.buildDocumentUriUsingTree(tree, e.getValue()[0]));
        }
        if (ci != null) for (Map.Entry<String, String[]> e : children(cr, tree, ci).entrySet()) {
            String n = e.getKey();
            if (n.toLowerCase(Locale.ROOT).endsWith(".clpi")) f.clipinfs.put(n.substring(0, n.length() - 5), DocumentsContract.buildDocumentUriUsingTree(tree, e.getValue()[0]));
        }
        int parsed = 0;
        for (Map.Entry<String, String[]> e : children(cr, tree, pl).entrySet()) {
            if (!e.getKey().toLowerCase(Locale.ROOT).endsWith(".mpls") || parsed >= 400) continue;
            Uri u = DocumentsContract.buildDocumentUriUsingTree(tree, e.getValue()[0]);
            try {
                byte[] b = readSmall(cr, u, 1 << 20);
                Bluray.Playlist p = Bluray.parseMpls(e.getKey(), b);
                boolean ok = !p.items.isEmpty();
                for (Bluray.PlayItem i : p.items) if (!f.streams.containsKey(i.clip)) { ok = false; break; }
                if (ok) { f.playlists.add(p); f.playlistUris.put(p.name, u); }
                parsed++;
            } catch (Exception ignored) { }
        }
        return f;
    }

    /** CLPI presentation start/end of a clip (cached), or null. */
    public long[] clipTimes(String clip) {
        if (clipTimes.containsKey(clip)) return clipTimes.get(clip);
        long[] t = null;
        Uri u = clipinfs.get(clip);
        if (u != null) try { t = Bluray.clipTimes(readSmall(cr, u, 4 << 20)); } catch (Exception ignored) { }
        clipTimes.put(clip, t);
        return t;
    }

    public List<Bluray.Playlist> titles() { return Bluray.titles(playlists, 60_000); }

    static byte[] readSmall(ContentResolver cr, Uri u, int max) throws IOException {
        try (InputStream in = cr.openInputStream(u)) {
            if (in == null) throw new IOException("cannot open " + u);
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[16384];
            int n;
            while ((n = in.read(b)) > 0) { o.write(b, 0, n); if (o.size() > max) throw new IOException("file too large"); }
            return o.toByteArray();
        }
    }
}
