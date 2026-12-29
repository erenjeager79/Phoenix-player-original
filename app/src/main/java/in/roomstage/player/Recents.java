// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import java.util.ArrayList;
import java.util.List;

/** 0.2.4 "Recent" list: newest first, no duplicates, bounded (pure, host-tested). Stored as newline-separated URIs. */
public final class Recents {
    private Recents() { }

    public static final int MAX = 20;

    public static String push(String stored, String uri, int max) {
        List<String> l = list(stored);
        l.remove(uri);
        l.add(0, uri);
        while (l.size() > max) l.remove(l.size() - 1);
        return String.join("\n", l);
    }

    public static String remove(String stored, String uri) {
        List<String> l = list(stored);
        l.remove(uri);
        return String.join("\n", l);
    }

    public static List<String> list(String stored) {
        List<String> l = new ArrayList<>();
        if (stored == null) return l;
        for (String s : stored.split("\n")) if (!s.trim().isEmpty() && !l.contains(s)) l.add(s);
        return l;
    }
}
