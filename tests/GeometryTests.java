import in.roomstage.player.VideoGeometry;

/** Host tests for the video rectangle (aspect presets, custom ratio, independent scale, pan). */
public class GeometryTests {
    static int pass = 0, fail = 0;
    static void check(String n, boolean ok, String d) { System.out.println((ok ? "PASS " : "FAIL ") + n + "  " + d); if (ok) pass++; else fail++; }
    static String s(int[] r) { return "[" + r[0] + "," + r[1] + "," + r[2] + "," + r[3] + "]"; }

    public static void main(String[] a) {
        int W = 2880, H = 1800; // Xiaomi Pad 6 landscape
        float src = 3840f / 1600f; // 2.40:1 4K scope
        int[] fit = VideoGeometry.rect(W, H, src, 0, 1, 1, 1, 0, 0);
        check("GEO.fit: 2.40:1 on 16:10 -> full width, letterboxed, centred", fit[0] == 0 && fit[2] == W && fit[1] == (H - 1200) / 2 && fit[3] - fit[1] == 1200, s(fit));
        int[] fill = VideoGeometry.rect(W, H, src, 1, 1, 1, 1, 0, 0);
        check("GEO.fill: full height, cropped sides", fill[1] == 0 && fill[3] == H && fill[2] - fill[0] == 4320, s(fill));
        int[] custom = VideoGeometry.rect(W, H, src, 7, 2.0f, 1, 1, 0, 0);
        check("GEO.custom ratio 2:1 -> 2880x1440", custom[2] - custom[0] == 2880 && custom[3] - custom[1] == 1440, s(custom));
        int[] sx = VideoGeometry.rect(W, H, src, 0, 1, 1.2f, 1, 0, 0);
        check("GEO.width scale 120% only stretches width (height unchanged), stays centred", sx[2] - sx[0] == 3456 && sx[3] - sx[1] == 1200 && sx[0] + sx[2] == W, s(sx));
        int[] sy = VideoGeometry.rect(W, H, src, 0, 1, 1, 1.5f, 0, 0);
        check("GEO.height scale 150% only stretches height (fills 16:10 screen from 2.40:1)", sy[2] - sy[0] == 2880 && sy[3] - sy[1] == 1800, s(sy));
        int[] pan = VideoGeometry.rect(W, H, src, 0, 1, 1, 1, 0, -.1f);
        check("GEO.pan up 10% moves the picture 180 px up, size unchanged", pan[1] == fit[1] - 180 && pan[3] - pan[1] == 1200, s(pan));
        int[] port = VideoGeometry.rect(1800, 2880, 16f / 9f, 0, 1, 1, 1, 0, 0);
        check("GEO.portrait: 16:9 in portrait -> full width 1800x1013, centred", port[2] - port[0] == 1800 && Math.abs(port[3] - port[1] - 1013) <= 1, s(port));
        int[] bad = VideoGeometry.rect(W, H, src, 7, Float.NaN, Float.NaN, 0f, Float.NaN, 0);
        check("GEO.robust: NaN/0 inputs fall back to source ratio and clamped scale, no crash", bad[2] > bad[0] && bad[3] > bad[1], s(bad));
        System.out.println("SUMMARY pass=" + pass + " fail=" + fail);
    }
}
