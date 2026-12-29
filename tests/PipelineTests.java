import androidx.media3.common.C;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.audio.AudioProcessingPipeline;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.ToInt16PcmAudioProcessor;
import com.google.common.collect.ImmutableList;
import in.roomstage.cinema.*;
import in.roomstage.player.audio.*;
import in.roomstage.player.dsp.*;
import java.io.FileInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;

/**
 * Host test of the REAL Media3 1.9.0 AudioProcessingPipeline with the processors DefaultAudioSink uses when float
 * output is disabled: ToInt16 -> [RoomStageChain: Sonic resampler -> RoomStage -> Sonic speed]. JVM, not Android.
 */
public class PipelineTests {
    static int pass = 0, fail = 0;
    static void check(String n, boolean ok, String d) { System.out.println((ok ? "PASS " : "FAIL ") + n + "  " + d); if (ok) pass++; else fail++; }
    static Binaural.Dataset data;

    public static void main(String[] a) throws Exception {
        data = new Binaural.Dataset(new FileInputStream(a[0]));
        for (int enc : new int[]{C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_FLOAT})
            for (int ch : new int[]{2, 6, 8}) basic(enc, ch, 48000);
        basic(C.ENCODING_PCM_16BIT, 6, 44100);
        basic(C.ENCODING_PCM_16BIT, 10, 48000);
        matchesEngine();
        speed();
        formatChange();
        System.out.println("SUMMARY pass=" + pass + " fail=" + fail);
    }

    static RoomStageChain chain() {
        return new RoomStageChain(new RoomStageAudioProcessor(new RoomStageEngine(data, RoomStageEngine.Settings.defaults())));
    }

    static AudioProcessingPipeline pipeline(RoomStageChain c) {
        ImmutableList.Builder<AudioProcessor> b = ImmutableList.builder();
        b.add(new ToInt16PcmAudioProcessor());
        b.add(c.getAudioProcessors());
        return new AudioProcessingPipeline(b.build());
    }

    static ByteBuffer input(int enc, int ch, int frames, long seed) {
        int bps = enc == C.ENCODING_PCM_16BIT ? 2 : enc == C.ENCODING_PCM_24BIT ? 3 : 4;
        ByteBuffer bb = ByteBuffer.allocateDirect(frames * ch * bps).order(ByteOrder.nativeOrder());
        Random r = new Random(seed);
        for (int i = 0; i < frames * ch; i++) {
            double v = Math.sin(i * 0.001 * (1 + i % ch)) * 0.3 + r.nextGaussian() * 0.02;
            if (bps == 2) bb.putShort((short) Math.round(v * 32767));
            else if (bps == 3) { int s = (int) Math.round(v * 8388607); bb.put((byte) s); bb.put((byte) (s >> 8)); bb.put((byte) (s >> 16)); }
            else bb.putFloat((float) v);
        }
        bb.flip();
        return bb;
    }

    /** Feeds in random-sized chunks, drains output; returns output bytes. */
    static ByteBuffer run(AudioProcessingPipeline p, ByteBuffer in, int inBytesPerFrame, long seed) {
        Random r = new Random(seed);
        ByteBuffer out = ByteBuffer.allocate(Math.max(1 << 16, in.capacity() * 8)).order(ByteOrder.nativeOrder());
        while (in.hasRemaining()) {
            int n = Math.min(in.remaining(), (1 + r.nextInt(5000)) * inBytesPerFrame); // whole frames, as DefaultAudioSink delivers
            ByteBuffer chunk = in.slice().order(ByteOrder.nativeOrder());
            chunk.limit(n);
            p.queueInput(chunk);
            in.position(in.position() + (n - chunk.remaining()));
            ByteBuffer o;
            while ((o = p.getOutput()).hasRemaining()) out.put(o);
        }
        p.queueEndOfStream();
        for (int guard = 0; guard < 1000 && !p.isEnded(); guard++) { ByteBuffer o = p.getOutput(); out.put(o); }
        out.flip();
        return out;
    }

    static String name(int enc, int ch, int rate) { return String.format("PIPE.%s %dch %d Hz", enc == 2 ? "pcm16" : enc == C.ENCODING_PCM_24BIT ? "pcm24" : "float", ch, rate); }

    static void basic(int enc, int ch, int rate) throws Exception {
        RoomStageChain c = chain();
        AudioProcessingPipeline p = pipeline(c);
        AudioProcessor.AudioFormat outF = p.configure(new AudioProcessor.AudioFormat(rate, ch, enc));
        p.flush(AudioProcessor.StreamMetadata.DEFAULT);
        int frames = rate * 3 + 123;
        if (ch > 8) {
            check(name(enc, ch, rate) + " unsupported -> pipeline not operational (sink bypasses it), status says NOT processing",
                !p.isOperational() && !c.roomStage.processing && outF.channelCount == ch && c.roomStage.status.contains("NOT"), outF + " / " + c.roomStage.status);
            return;
        }
        ByteBuffer out = run(p, input(enc, ch, frames, ch), ch * (enc == C.ENCODING_PCM_16BIT ? 2 : enc == C.ENCODING_PCM_24BIT ? 3 : 4), 7);
        String name = name(enc, ch, rate);
        int outFrames = out.remaining() / 8;
        int expected = rate == 48000 ? frames : (int) Math.round(frames * 48000.0 / rate);
        boolean finite = true; float pk = 0;
        for (int i = 0; i < out.remaining() / 4; i++) { float v = out.getFloat(i * 4); finite &= Float.isFinite(v); pk = Math.max(pk, Math.abs(v)); }
        boolean fmtOk = outF.sampleRate == 48000 && outF.channelCount == 2 && outF.encoding == C.ENCODING_PCM_FLOAT;
        boolean countOk = rate == 48000 ? outFrames == expected : Math.abs(outFrames - expected) <= 64;
        check(name + " -> RoomStage active, float stereo 48 kHz, frame count preserved, finite, <= ceiling", fmtOk && c.roomStage.processing && countOk && finite && pk <= .9441f,
            String.format("out %s, frames %d/%d, peak %.3f, %s", outF, outFrames, expected, pk, c.roomStage.status));
    }

    /** Pipeline output (16-bit input) == engine run directly on the same int16-quantised samples. */
    static void matchesEngine() throws Exception {
        int ch = 6, frames = 48000 * 2;
        RoomStageChain c = chain();
        AudioProcessingPipeline p = pipeline(c);
        p.configure(new AudioProcessor.AudioFormat(48000, ch, C.ENCODING_PCM_16BIT));
        p.flush(AudioProcessor.StreamMetadata.DEFAULT);
        ByteBuffer in = input(C.ENCODING_PCM_16BIT, ch, frames, 3);
        float[] f = new float[frames * ch];
        for (int i = 0; i < f.length; i++) f[i] = in.getShort(i * 2) / 32768f;
        ByteBuffer out = run(p, in, ch * 2, 11);
        RoomStageEngine e = new RoomStageEngine(data, RoomStageEngine.Settings.defaults());
        e.configure(ch);
        float[] ref = new float[frames * 2 + 512];
        int w = e.process(f, frames, ref);
        float[] t = new float[512]; int d = e.drain(t); System.arraycopy(t, 0, ref, w * 2, d * 2);
        boolean same = out.remaining() == frames * 8;
        for (int i = 0; same && i < frames * 2; i++) same = out.getFloat(i * 4) == ref[i];
        check("PIPE.bit-exact: Media3 pipeline output == RoomStageEngine on the same samples (6ch, random chunks + EOS)", same, "");
    }

    static void speed() throws Exception {
        RoomStageChain c = chain();
        AudioProcessingPipeline p = pipeline(c);
        c.applyPlaybackParameters(new PlaybackParameters(1.5f));
        AudioProcessor.AudioFormat outF = p.configure(new AudioProcessor.AudioFormat(48000, 8, C.ENCODING_PCM_16BIT));
        p.flush(AudioProcessor.StreamMetadata.DEFAULT);
        int frames = 48000 * 4;
        ByteBuffer out = run(p, input(C.ENCODING_PCM_16BIT, 8, frames, 5), 16, 9);
        int of = out.remaining() / 8;
        check("PIPE.speed 1.5x: Sonic after RoomStage, float stereo, duration scaled", Math.abs(of - frames / 1.5) < 2000 && outF.encoding == C.ENCODING_PCM_FLOAT && outF.channelCount == 2,
            "frames " + of + " (expected ~" + (int) (frames / 1.5) + "), media duration for 1 s playout = " + c.getMediaDuration(1_000_000) + " us");
    }

    static void formatChange() throws Exception {
        RoomStageChain c = chain();
        AudioProcessingPipeline p = pipeline(c);
        p.configure(new AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_16BIT));
        p.flush(AudioProcessor.StreamMetadata.DEFAULT);
        run(p, input(C.ENCODING_PCM_16BIT, 2, 48000, 1), 4, 1);
        String s1 = c.roomStage.status;
        AudioProcessingPipeline p2 = pipeline(c); // DefaultAudioSink builds a new pipeline object on reconfigure with same processors
        p2.configure(new AudioProcessor.AudioFormat(48000, 8, C.ENCODING_PCM_16BIT));
        p2.flush(AudioProcessor.StreamMetadata.DEFAULT);
        ByteBuffer out = run(p2, input(C.ENCODING_PCM_16BIT, 8, 48000, 2), 16, 2);
        String s2 = c.roomStage.status;
        // 0.5.0: a stereo source with the stereo fold on is presented to the discrete renderer as 5.1,
        // so the label is the renderer's, plus the "(stereo fold)" note. The switch to 7.1 must still be discrete.
        check("PIPE.track switch stereo -> 7.1 reconfigures to discrete renderer", s1.contains("5.1 discrete") && s1.contains("stereo fold") && s2.contains("7.1 discrete") && !s2.contains("stereo fold") && out.remaining() == 48000 * 8, s1 + " | " + s2);
    }
}
