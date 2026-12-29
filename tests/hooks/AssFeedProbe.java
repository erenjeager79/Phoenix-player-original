package in.roomstage.player.subs;

import java.nio.charset.StandardCharsets;

/** 0.2.8 test hook: AssRenderer's sample hand-over into a real AssFeed, applied to libass like AssView's render thread. */
public final class AssFeedProbe {
    final AssFeed feed = new AssFeed();

    public static int dialogueBody(byte[] b, long[] d) { return AssRenderer.dialogueBody(b, d); }
    public static long time(String s) { byte[] b = s.getBytes(StandardCharsets.US_ASCII); return AssRenderer.time(b, 0, b.length); }

    public void reset(byte[] header) { feed.reset(header); }
    public void sample(byte[] b, long startMs) { AssRenderer.handleSample(feed, b, startMs); }

    public void applyTo(Ass ass) {
        AssFeed.Cmd c;
        while ((c = feed.queue.poll()) != null) switch (c.type) {
            case AssFeed.RESET: ass.newTrack(c.data); break;
            case AssFeed.FILE: ass.readFile(c.data); break;
            case AssFeed.CHUNK: ass.chunk(c.data, 0, c.data.length, c.a, c.b); break;
            case AssFeed.FONT: if (c.data != null) ass.addFont(c.name, c.data); break;
            case AssFeed.OFF: ass.freeTrack(); break;
        }
    }
}
