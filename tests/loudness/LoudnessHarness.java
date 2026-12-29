import in.roomstage.cinema.*;
import in.roomstage.player.dsp.*;
import java.io.*;
import java.nio.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;

/**
 * Renders one interleaved float32 48 kHz file through the real RoomStageEngine in a named configuration and writes
 * interleaved stereo float32. Prints limiter statistics. Used by tests/loudness/measure.py (host measurement, not device).
 * Usage: LoudnessHarness GRID IN.f32 CHANNELS OUT.f32 CONFIG
 *   CONFIG = rs:<boostDb>[:<centreDb>]  RoomStage binaural default (POWER headroom, protection on, leveler off)
 *          | rsoff:<boostDb>             RoomStage OFF (Phase 0 fold-down)
 *          | spk:<boostDb>[:lfe]         Speaker stereo downmix (boost 0..12; above 6 = pre-gain into the limiter, as the app)
 */
public class LoudnessHarness {
    public static void main(String[] a) throws Exception {
        Binaural.Dataset data = new Binaural.Dataset(new FileInputStream(a[0]));
        int ch = Integer.parseInt(a[2]);
        String[] cfg = a[4].split(":");
        float boost = Float.parseFloat(cfg[1]);
        MasterDynamics.Settings dyn = new MasterDynamics.Settings(true, false, .5f, Math.min(6f, boost)); // 0.13 output volume part (max +6)
        boolean enabled = !cfg[0].equals("rsoff");
        RoomStageEngine.Settings s = new RoomStageEngine.Settings(enabled, Scene.MOVIE_51, false, true, new DialogueClarity.Settings(false, .5f), dyn);
        if (cfg[0].equals("rs") && cfg.length > 2) s.layout = new DiscreteRenderer.Layout(30, 110, 90, 150, Float.parseFloat(cfg[2]), 0);
        if (cfg[0].equals("spk")) { s.speaker = true; s.speakerLfe = cfg.length > 2 && cfg[2].equals("lfe"); s.speakerPreDb = Math.max(0f, boost - 6f); } // 0.2.2: +6..+12 = pre-gain
        RoomStageEngine e = new RoomStageEngine(data, s);
        e.configure(ch);
        try (FileChannel in = FileChannel.open(Paths.get(a[1])); FileChannel out = FileChannel.open(Paths.get(a[3]), StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
            int chunk = 4800;
            ByteBuffer ib = ByteBuffer.allocate(chunk * ch * 4).order(ByteOrder.LITTLE_ENDIAN);
            ByteBuffer ob = ByteBuffer.allocate((chunk + 256) * 8).order(ByteOrder.LITTLE_ENDIAN);
            float[] fin = new float[chunk * ch], fout = new float[2 * (chunk + 256)];
            while (true) {
                ib.clear();
                int r = 0; while (ib.hasRemaining()) { int k = in.read(ib); if (k < 0) break; r += k; }
                int frames = r / (4 * ch);
                if (frames == 0) break;
                ib.flip();
                ib.asFloatBuffer().get(fin, 0, frames * ch);
                int w = e.process(fin, frames, fout);
                ob.clear(); ob.asFloatBuffer().put(fout, 0, 2 * w); ob.limit(8 * w);
                while (ob.hasRemaining()) out.write(ob);
                if (frames < chunk) break;
            }
            int w = e.drain(fout);
            ob.clear(); ob.asFloatBuffer().put(fout, 0, 2 * w); ob.limit(8 * w);
            while (ob.hasRemaining()) out.write(ob);
        }
        MasterDynamics d = e.dynamics();
        System.out.printf("STATS %s limited=%.3f%% estimate=%.3f preamp=%.2fdB%n", a[4], 100.0 * d.limitedSamples / Math.max(1, d.processedFrames), e.diagChainPeak,
            20 * Math.log10(Math.min(1, MasterDynamics.HEADROOM / Math.max(MasterDynamics.HEADROOM, e.diagChainPeak))));
    }
}
