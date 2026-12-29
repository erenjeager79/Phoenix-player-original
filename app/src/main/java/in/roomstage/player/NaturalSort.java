// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import java.util.Comparator;
import java.util.Locale;

/** 0.2.6: "E2" before "E10", case-insensitive, leading zeros ignored (pure, host-tested). */
public final class NaturalSort implements Comparator<String> {
    public static final NaturalSort INSTANCE = new NaturalSort();

    @Override
    public int compare(String a, String b) {
        if (a == null) return b == null ? 0 : -1;
        if (b == null) return 1;
        String x = a.toLowerCase(Locale.ROOT), y = b.toLowerCase(Locale.ROOT);
        int i = 0, j = 0;
        while (i < x.length() && j < y.length()) {
            char c = x.charAt(i), d = y.charAt(j);
            if (Character.isDigit(c) && Character.isDigit(d)) {
                int si = i, sj = j;
                while (si < x.length() && x.charAt(si) == '0') si++;
                while (sj < y.length() && y.charAt(sj) == '0') sj++;
                int ei = si, ej = sj;
                while (ei < x.length() && Character.isDigit(x.charAt(ei))) ei++;
                while (ej < y.length() && Character.isDigit(y.charAt(ej))) ej++;
                int li = ei - si, lj = ej - sj;
                if (li != lj) return li - lj;
                for (int k = 0; k < li; k++) {
                    int diff = x.charAt(si + k) - y.charAt(sj + k);
                    if (diff != 0) return diff;
                }
                // equal numbers: fewer leading zeros first ("2" < "02"), then continue
                int zi = si - i, zj = sj - j;
                if (zi != zj) return zi - zj;
                i = ei; j = ej;
            } else {
                if (c != d) return c - d;
                i++; j++;
            }
        }
        int r = (x.length() - i) - (y.length() - j);
        return r != 0 ? r : a.compareTo(b);
    }
}
