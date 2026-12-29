import in.roomstage.player.BatteryLog;
import in.roomstage.player.DisplayRefresh;
import in.roomstage.player.Prefs;
import in.roomstage.player.Recents;
import in.roomstage.player.SubtitleStyle;
import in.roomstage.player.VideoGeometry;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import ref.VideoGeometry023;

/**
 * 0.2.4 host tests (JVM, not a device): new aspect presets and "Original size", per-video geometry record, pinch zoom/pan
 * limits, unchanged 0.2.3 geometry for the old modes, refresh-rate matching choice, battery drain arithmetic, Recent list,
 * subtitle style defaults.
 */
public class V24Tests {
    static int pass = 0, fail = 0;
    static void check(String n, boolean ok, String d) { System.out.println((ok ? "PASS " : "FAIL ") + n + "  " + d); if (ok) pass++; else fail++; }
    static String s(int[] r) { return "[" + r[0] + "," + r[1] + "," + r[2] + "," + r[3] + "]"; }

    public static void main(String[] a) {
        int W = 2880, H = 1800; // Xiaomi Pad 6 landscape
        float src = 1920f / 1080f;

        // --- old modes are bit-identical to 0.2.3 (random sizes, ratios, scales, pans, including garbage values) ---
        Random r = new Random(24);
        int diffs = 0, n = 0;
        for (int i = 0; i < 20000; i++) {
            int w = 200 + r.nextInt(3800), h = 200 + r.nextInt(3800), mode = r.nextInt(8);
            float ar = i % 97 == 0 ? Float.NaN : .5f + r.nextFloat() * 3, car = i % 89 == 0 ? 0f : .3f + r.nextFloat() * 4;
            float sx = .2f + r.nextFloat() * 3, sy = .2f + r.nextFloat() * 3, px = r.nextFloat() - .5f, py = r.nextFloat() - .5f;
            int[] x = VideoGeometry.rect(w, h, ar, mode, car, sx, sy, px, py);
            int[] y = VideoGeometry023.rect(w, h, ar, mode, car, sx, sy, px, py);
            VideoGeometry.Spec g = new VideoGeometry.Spec();
            g.aspect = mode; g.customW = car; g.customH = 1f; g.sx = sx; g.sy = sy; g.px = px; g.py = py;
            int[] z = VideoGeometry.rect(w, h, ar, g, 1920, 1080); // pixel size must not matter for the old modes
            n++;
            if (!Arrays.equals(x, y) || !Arrays.equals(z, y)) diffs++;
        }
        check("V24.geo.unchanged: modes 0-7 identical to 0.2.3 (20000 random cases, both signatures)", diffs == 0, diffs + "/" + n + " differ");

        int[] p235 = VideoGeometry.rect(W, H, src, Prefs.ASPECT_235, 1, 1, 1, 0, 0);
        check("V24.geo.2.35: full width 2880 x 1226, centred", p235[2] - p235[0] == 2880 && p235[3] - p235[1] == 1226 && p235[1] + p235[3] == H, s(p235));
        int[] p240 = VideoGeometry.rect(W, H, src, Prefs.ASPECT_240, 1, 1, 1, 0, 0);
        check("V24.geo.2.40: 2880 x 1200", p240[2] - p240[0] == 2880 && p240[3] - p240[1] == 1200, s(p240));
        int[] p219 = VideoGeometry.rect(W, H, src, Prefs.ASPECT_21_9, 1, 1, 1, 0, 0);
        check("V24.geo.21:9: 2880 x 1234", p219[2] - p219[0] == 2880 && p219[3] - p219[1] == 1234, s(p219));
        int[] org = VideoGeometry.rect(W, H, 2.4f, Prefs.ASPECT_ORIGINAL, 1, 1, 1, 0, 0, 1920, 800);
        check("V24.geo.original: 1920x800 source shown 1:1 (1920 x 800 px), centred", org[2] - org[0] == 1920 && org[3] - org[1] == 800
            && org[0] + org[2] == W && org[1] + org[3] == H, s(org));
        int[] org4k = VideoGeometry.rect(W, H, 16f / 9, Prefs.ASPECT_ORIGINAL, 1, 1, 1, 0, 0, 3840, 2160);
        check("V24.geo.original 4K on a 2880 px screen: 3840 x 2160, cropped evenly (mpv video-unscaled)", org4k[2] - org4k[0] == 3840 && org4k[0] == -480, s(org4k));
        int[] orgUnknown = VideoGeometry.rect(W, H, src, Prefs.ASPECT_ORIGINAL, 1, 1, 1, 0, 0, 0, 0);
        int[] fit = VideoGeometry.rect(W, H, src, Prefs.ASPECT_FIT, 1, 1, 1, 0, 0);
        check("V24.geo.original without pixel size falls back to Fit", Arrays.equals(orgUnknown, fit), s(orgUnknown) + " vs " + s(fit));
        // 0.4.0: the dialog offers Fit / Original / Stretch / Custom only (older ratio presets migrate, see V40Tests ASPECT.migrate-*);
        // all 12 names stay so stored 0.2.x-0.3.x records still decode
        boolean listed = Prefs.ASPECT_NAMES.length == 12;
        boolean[] seen = new boolean[Prefs.ASPECT_NAMES.length];
        for (int m : Prefs.ASPECT_ORDER) { if (m < 0 || m >= seen.length || seen[m]) listed = false; else seen[m] = true; }
        check("V24.geo.dialog order lists each offered preset once (0.4.0: Fit, Original, Stretch, Custom); stored 0.2.x indexes unchanged (Custom = 7)",
            listed && Prefs.ASPECT_CUSTOM == 7 && Prefs.ASPECT_239 == 6, Arrays.toString(Prefs.ASPECT_ORDER));

        // --- per-video geometry record ---
        VideoGeometry.Spec g = new VideoGeometry.Spec();
        g.aspect = Prefs.ASPECT_240; g.customW = 21; g.customH = 9; g.sx = 1.23f; g.sy = .77f; g.px = -.125f; g.py = .3f;
        VideoGeometry.Spec back = VideoGeometry.Spec.decode(g.encode());
        check("V24.spec.roundtrip: per-video record encodes/decodes exactly", back != null && back.aspect == g.aspect && back.customW == g.customW
            && back.customH == g.customH && back.sx == g.sx && back.sy == g.sy && back.px == g.px && back.py == g.py, g.encode());
        boolean robust = VideoGeometry.Spec.decode(null) == null && VideoGeometry.Spec.decode("") == null && VideoGeometry.Spec.decode("2;0;1;1;1;1;0;0") == null
            && VideoGeometry.Spec.decode("1;99;1;1;1;1;0;0") == null && VideoGeometry.Spec.decode("1;0;1;1;NaN;1;0;0") == null && VideoGeometry.Spec.decode("1;x;1;1;1;1;0;0") == null;
        check("V24.spec.robust: missing/garbled/unknown-version/out-of-range records -> null (global default used)", robust, "");

        // --- pinch zoom / pan limits ---
        VideoGeometry.Spec z = new VideoGeometry.Spec();
        z.sx = 1f; z.sy = 1.5f;
        VideoGeometry.zoom(z, 10f);
        check("V24.zoom.max: stops when one axis reaches 300 %, ratio kept", Math.abs(z.sy - 3f) < 1e-5 && Math.abs(z.sx - 2f) < 1e-5, z.sx + " x " + z.sy);
        VideoGeometry.zoom(z, .001f);
        check("V24.zoom.min: stops when one axis reaches 25 %, ratio kept", Math.abs(z.sx - .25f) < 1e-5 && Math.abs(z.sy - .375f) < 1e-5, z.sx + " x " + z.sy);
        VideoGeometry.Spec q = new VideoGeometry.Spec();
        VideoGeometry.zoom(q, Float.NaN); VideoGeometry.zoom(q, -2f); VideoGeometry.pan(q, Float.NaN, Float.POSITIVE_INFINITY);
        VideoGeometry.pan(q, .8f, -.2f);
        check("V24.pan: clamped to +-50 %, NaN/negative inputs ignored", q.sx == 1f && q.sy == 1f && q.px == .5f && Math.abs(q.py + .2f) < 1e-6, q.px + "," + q.py);

        // --- display refresh choice ---
        float[] phone = {60, 90, 120, 144};
        float[] pad = {30, 48, 50, 60, 90, 120, 144};
        check("V24.refresh: 23.976 fps on 60/90/120/144 -> 120 Hz", pick(23.976f, phone) == 120f, "" + pick(23.976f, phone));
        check("V24.refresh: 23.976 fps with a 48 Hz mode -> 48 Hz (30 Hz excluded, below 45)", pick(23.976f, pad) == 48f, "" + pick(23.976f, pad));
        check("V24.refresh: 25 fps with 50 Hz -> 50; without 50/100 -> no change", pick(25f, pad) == 50f && DisplayRefresh.pick(25f, phone) == -1, "");
        check("V24.refresh: 29.97/30 -> 60, 59.94 -> 60, 50 -> 50", pick(29.97f, phone) == 60f && pick(30f, pad) == 60f && pick(59.94f, phone) == 60f && pick(50f, pad) == 50f, "");
        check("V24.refresh: unknown/garbage frame rate -> no change", DisplayRefresh.pick(-1f, phone) == -1 && DisplayRefresh.pick(Float.NaN, phone) == -1
            && DisplayRefresh.pick(24f, null) == -1 && DisplayRefresh.pick(1000f, phone) == -1, "");

        // --- battery drain arithmetic ---
        BatteryLog b = new BatteryLog();
        b.sample(0, 80, 4_000_000, false);          // 80 % of a 5000 mAh pack
        b.sample(60_000, 80, 3_990_000, false);
        check("V24.battery: under 3 min -> still measuring", Double.isNaN(b.pctPerHour()), b.label(false));
        b.sample(30 * 60_000, 79, 3_900_000, false); // 100 mAh in 30 min, full = 3.9 Ah / 0.79
        double rate = b.pctPerHour(), want = 100_000.0 / (3_900_000 * 100.0 / 79) * 100 / .5;
        check("V24.battery: charge-counter drain = 100 mAh / 30 min on ~4.94 Ah -> ~4.05 %/h", Math.abs(rate - want) < 1e-9, String.format("%.3f %%/h  %s", rate, b.label(false)));
        BatteryLog c = new BatteryLog();
        c.sample(0, 70, 0, false); c.sample(20 * 60_000, 70, 0, false);
        boolean waiting = Double.isNaN(c.pctPerHour());
        c.sample(60 * 60_000, 66, 0, false);
        check("V24.battery: whole-% gauge fallback (no charge counter): 4 % in 1 h -> 4 %/h", waiting && Math.abs(c.pctPerHour() - 4) < 1e-9, c.label(false));
        c.sample(61 * 60_000, 66, 0, true);
        c.sample(62 * 60_000, 67, 0, false);
        check("V24.battery: charging restarts the measurement", Double.isNaN(c.pctPerHour()), c.label(false));

        // --- Recent list ---
        String st = "";
        for (int i = 0; i < 25; i++) st = Recents.push(st, "content://v/" + i, Recents.MAX);
        st = Recents.push(st, "content://v/10", Recents.MAX);
        List<String> l = Recents.list(st);
        check("V24.recent: newest first, no duplicates, max 20", l.size() == 20 && l.get(0).equals("content://v/10") && l.get(1).equals("content://v/24")
            && l.indexOf("content://v/10") == l.lastIndexOf("content://v/10") && !l.contains("content://v/4"), l.get(0) + " " + l.get(1) + " … " + l.get(19));
        check("V24.recent: remove + empty/null input", !Recents.list(Recents.remove(st, "content://v/10")).contains("content://v/10") && Recents.list(null).isEmpty()
            && Recents.list("").isEmpty(), "");

        // --- subtitle style defaults = the 0.1.0-0.2.3 look ---
        check("V24.substyle.defaults: white text, black outline 12 %, sans (index 0 everywhere)", SubtitleStyle.color(0) == 0xFFFFFFFF
            && SubtitleStyle.outlineColor(0) == 0xFF000000 && SubtitleStyle.DEFAULT_OUTLINE == .12f && SubtitleStyle.font(0).equals("sans-serif"), "");
        check("V24.substyle.robust: bad indexes -> defaults, outline clamped 0..30 %", SubtitleStyle.color(-3) == 0xFFFFFFFF && SubtitleStyle.color(99) == 0xFFFFFFFF
            && SubtitleStyle.outline(5f) == .30f && SubtitleStyle.outline(-1f) == 0f && SubtitleStyle.outline(Float.NaN) == .12f, "");

        System.out.println("SUMMARY pass=" + pass + " fail=" + fail);
    }

    static float pick(float fps, float[] rates) { int i = DisplayRefresh.pick(fps, rates); return i < 0 ? -1 : rates[i]; }
}
