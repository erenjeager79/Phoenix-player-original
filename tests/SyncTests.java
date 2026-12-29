import androidx.media3.exoplayer.Renderer;
import in.roomstage.player.audio.OffsetRenderer;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

/**
 * 0.2.4 host test (JVM, real Media3 1.9.0 ForwardingRenderer, recording fake renderer): OffsetRenderer shifts exactly the
 * renderer-position arguments, forwards everything else unchanged, and picks up live offset changes.
 */
public class SyncTests {
    static int pass = 0, fail = 0;
    static void check(String n, boolean ok, String d) { System.out.println((ok ? "PASS " : "FAIL ") + n + "  " + d); if (ok) pass++; else fail++; }

    public static void main(String[] a) throws Exception {
        final List<String> log = new ArrayList<>();
        Renderer fake = (Renderer) Proxy.newProxyInstance(Renderer.class.getClassLoader(), new Class<?>[]{Renderer.class}, (p, m, args) -> {
            StringBuilder s = new StringBuilder(m.getName());
            if (args != null) for (Object o : args) s.append(' ').append(o instanceof Object[] ? "[]" : String.valueOf(o));
            log.add(s.toString());
            Class<?> rt = m.getReturnType();
            if (rt == long.class) return args != null && args.length > 0 && args[0] instanceof Long ? (Long) args[0] : 0L;
            if (rt == boolean.class) return Boolean.FALSE;
            if (rt == int.class) return 0;
            return null;
        });
        final long T = 1_000_000_000_000L; // ExoPlayer's renderer time base
        OffsetRenderer text = new OffsetRenderer(fake, -1_500_000); // subtitle delay +1.5 s
        text.render(T + 10_000_000, 77);
        text.resetPosition(T + 20_000_000, true);
        long dur = text.getDurationToProgressUs(T + 5_000_000, 88);
        text.enable(null, new androidx.media3.common.Format[0], null, T + 1_000_000, false, true, 123, 456, null);
        check("SYNC.text: render/resetPosition/getDurationToProgressUs/enable get position - 1.5 s; other arguments untouched",
            log.get(0).equals("render " + (T + 8_500_000) + " 77") && log.get(1).equals("resetPosition " + (T + 18_500_000) + " true")
                && log.get(2).equals("getDurationToProgressUs " + (T + 3_500_000) + " 88") && dur == T + 3_500_000
                && log.get(3).equals("enable null [] null " + (T - 500_000) + " false true 123 456 null"), log.toString());
        log.clear();
        text.setOffsetUs(250_000); // live change: subtitles 0.25 s earlier
        text.render(T, 1);
        check("SYNC.live: a new offset applies from the next call", log.get(0).equals("render " + (T + 250_000) + " 1"), log.toString());
        log.clear();
        OffsetRenderer zero = new OffsetRenderer(fake, 0);
        zero.render(T + 42, 9);
        zero.getTrackType();
        zero.isReady();
        zero.handleMessage(1, "surface");
        check("SYNC.zero: offset 0 forwards identical values; other calls pass straight through",
            log.size() == 4 && log.get(0).equals("render " + (T + 42) + " 9") && log.get(1).equals("getTrackType") && log.get(2).equals("isReady")
                && log.get(3).equals("handleMessage 1 surface"), log.toString());
        log.clear();
        OffsetRenderer video = new OffsetRenderer(fake, 120_000); // audio delay +120 ms -> picture 120 ms earlier
        video.render(T + 1_000_000, 5);
        video.supportsResetPositionWithoutKeyFrameReset(T);
        check("SYNC.video: audio delay +120 ms -> video renderer position + 120 ms", log.get(0).equals("render " + (T + 1_120_000) + " 5")
            && log.get(1).equals("supportsResetPositionWithoutKeyFrameReset " + (T + 120_000)), log.toString());
        System.out.println("SUMMARY pass=" + pass + " fail=" + fail);
    }
}
