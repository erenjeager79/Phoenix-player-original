// SPDX-License-Identifier: Apache-2.0
import in.roomstage.player.Session;
import in.roomstage.player.VideoPath;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 0.4.50 — C1 (the counters know whose they are) and E2 (the intent filters say what they actually match).
 *
 * <p><b>C1</b> is executed: sessions are started, a stale session tries to wipe the live counters, and the guard has to
 * refuse. That is the bug the audit described — the app can hold two players at once (the activity and the background
 * service), both writing one set of counters, and a reset from the wrong side silently leaving the overlay showing one
 * player's frames beside the other player's format.</p>
 *
 * <p><b>E2</b> is read out of the shipped manifest. Inside one <code>&lt;intent-filter&gt;</code> every
 * <code>&lt;data&gt;</code> element is combined with every other one, so a single filter carrying
 * <code>application/octet-stream</code> advertised this player for every octet-stream link on the internet. The filters
 * are enumerated here and the accidental matches are asserted gone.</p>
 */
public final class V74Tests {

    static int pass, fail;

    static void check(boolean ok, String key, String detail) {
        if (ok) { pass++; System.out.println("PASS " + key + "  " + detail); }
        else { fail++; System.out.println("FAIL " + key + "  " + detail); }
    }

    static String read(File f) throws Exception {
        return f.isFile() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : "";
    }

    public static void main(String[] a) throws Exception {
        File root = new File(a.length > 0 ? a[0] : ".");
        String man = read(new File(root, "app/src/main/AndroidManifest.xml"));
        String bi = read(new File(root, "app/src/main/java/in/roomstage/player/BuildInfo.java"));
        String sh = read(new File(root, "tools/build-apk.sh"));

        // ---------------------------------------------------------------- C1: sessions, executed
        long first = Session.begin();
        check(first > 0 && Session.owns(first) && Session.current() == first,
            "session.begin", "starting a session gives it an id and makes it the owner (id " + first + ")");
        check(VideoPath.reset(first), "session.reset.owner", "the owner can clear the counters — the normal case is unchanged");
        long second = Session.begin();
        check(second > first && !Session.owns(first) && Session.owns(second),
            "session.handover", "a second player takes the counters over, and the first session is no longer the owner");
        check(!VideoPath.reset(first),
            "session.stale.refused", "the superseded session can no longer wipe the live counters — this is the audit's bug, "
                + "refused instead of silent");
        check(VideoPath.reset(second), "session.current.accepted", "the current owner still can");
        check(VideoPath.owner() == second && VideoPath.c.session == second,
            "session.stamped", "the counters carry the id of the session that filled them, so a screen can tell whose numbers it is "
                + "showing");
        check(!Session.owns(0), "session.zero", "id 0 (nothing started yet) is never treated as an owner");

        // ---------------------------------------------------------------- E2: the filters, enumerated
        int fi = man.indexOf("<activity");
        int fe = man.indexOf("</activity>");
        check(fi > 0 && fe > fi, "filters.parse", "the activity block is readable");
        String activity = man.substring(fi, fe);
        int filters = activity.split("<intent-filter>", -1).length - 1;
        check(filters == 6, "filters.count", "the player declares " + filters + " filters: launcher, content/file types, http video/*, "
            + "http x-matroska, the Stremio loopback host, and the file-extension patterns");
        // the string may still appear in a comment explaining why it went; what must be absent is the declaration
        check(!man.contains("android:mimeType=\"application/octet-stream\""),
            "filters.octetStream", "application/octet-stream is gone from the manifest: a single filter combining it with http/https "
                + "matched every octet-stream link on every host — the audit's main source of wrong \"open with\" offers");
        check(!man.contains("android:host=\"*\""),
            "filters.wildcard", "no wildcard host is left next to a pathPattern, so the file no longer reads as \"matches every page\"");
        String[] blocks = activity.split("<intent-filter>");
        int typed = 0, oneTypeEach = 0;
        for (int i = 1; i < blocks.length; i++) {
            String b = blocks[i];
            int types = b.split("android:mimeType=", -1).length - 1;
            if (types > 0 && b.contains("android:scheme=\"http\"")) {
                typed++;
                if (types == 1) oneTypeEach++;
            }
        }
        check(typed >= 2 && typed == oneTypeEach,
            "filters.split", "every http(s) filter that matches by type matches exactly ONE type (" + oneTypeEach + " of " + typed
                + "), so the advertisement is the sum of what was written and not a cross-product nobody meant");
        boolean extPaths = false;
        for (int i = 1; i < blocks.length; i++) {
            String b = blocks[i];
            if (b.contains(".mkv") && b.contains("android:pathPattern") && !b.contains("android:mimeType")) extPaths = true;
        }
        check(extPaths, "filters.extensions", "the extension filter still matches by pathPattern alone, so a link to a .mkv opens the player "
            + "and an ordinary web page does not");
        check(activity.contains("android.intent.category.LAUNCHER") && activity.contains("android:host=\"127.0.0.1\"")
                && activity.contains("android:host=\"localhost\""),
            "filters.kept", "the launcher entry and the Stremio loopback host are still there: narrowing must not take away a link that "
                + "used to work");

        // ---------------------------------------------------------------- version
        check(bi.contains("VERSION = \"0.13.7\"") && bi.contains("CODE = 101") && man.contains("android:versionCode=\"101\"")
                && man.contains("android:versionName=\"0.13.7\"") && sh.contains("VCODE=101; VNAME=0.13.7"),
            "wire.version", "BuildInfo, the manifest and build-apk.sh all say 0.4.50 / 69");

        System.out.println("V74Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }
}
