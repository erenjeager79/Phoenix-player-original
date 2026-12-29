package in.roomstage.player.video;

import java.nio.ByteBuffer;

/** Tests only (never in the APK): reaches the package-private host demuxer natives of the RS_HOST library build. */
public final class FfVideoTestHooks {
    private FfVideoTestHooks() { }
    public static long demuxOpen(String path, Object[] info) { return FfVideo.nDemuxOpen(path, info); }
    public static int demuxRead(long h, ByteBuffer buf, long[] meta) { return FfVideo.nDemuxRead(h, buf, meta); }
    public static void demuxClose(long h) { FfVideo.nDemuxClose(h); }
}
