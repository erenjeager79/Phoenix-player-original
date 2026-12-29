import in.roomstage.cinema.*;
import in.roomstage.player.dsp.*;
import java.io.*;
import java.nio.*;
import java.nio.file.*;

/**
 * Real-content headroom study (host JVM). Input: raw float32 interleaved 48 kHz excerpts (private, not shipped).
 * For each layout: rendered peak with protection bypassed, then output RMS / peak / limiter activity with the
 * unchanged 0.13 MasterDynamics using (a) the 0.13 linear worst-case estimate and (b) the power-sum estimate.
 * Also runs the stereo (Lo/Ro) version through the unchanged 0.13 stereo path as a loudness reference.
 */
public class HeadroomStudy {
    static Binaural.Dataset data;
    static final int B = 256;

    public static void main(String[] a) throws Exception {
        data = new Binaural.Dataset(new FileInputStream(a[0]));
        String dir = a[1];
        study(dir + "/M51_60s.f32", 6);
        study(dir + "/M71_60s.f32", 8);
        stereo(dir + "/M51_LoRo_60s.f32");
    }

    static float[] load(String f) throws IOException {
        byte[] b = Files.readAllBytes(Paths.get(f));
        FloatBuffer fb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
        float[] x = new float[fb.remaining()]; fb.get(x); return x;
    }

    static String stats(float[] y, int frames, String label, DiscreteRenderer.Processor p, double[] limStats) {
        double e = 0, pk = 0;
        int start = 48000 * 5; // skip first 5 s (leveler settling)
        for (int i = start * 2; i < frames * 2; i++) { e += y[i] * y[i]; pk = Math.max(pk, Math.abs(y[i])); }
        double rms = Math.sqrt(e / ((frames - start) * 2));
        return String.format("%-34s RMS %6.1f dBFS  peak %6.1f dBFS%s", label, 20 * Math.log10(rms), 20 * Math.log10(pk),
            limStats == null ? "" : String.format("  limiter active %4.1f%% of blocks, max %.1f dB", limStats[0], limStats[1]));
    }

    static void study(String f, int c) throws IOException {
        float[] x = load(f); int frames = x.length / c / B * B;
        DiscreteRenderer.Bank bank = DiscreteRenderer.Bank.prepare(data, c, true, false, true);
        System.out.println("=== " + DiscreteRenderer.layoutName(c) + " (" + f.replaceAll(".*/", "") + "), estimates: linear " + String.format("%.2f (%.1f dB)", bank.chainPeak, 20 * Math.log10(.9 / bank.chainPeak)) + ", power " + String.format("%.2f (%.1f dB)", bank.powerPeak, 20 * Math.log10(.9 / Math.max(.9, bank.powerPeak))));
        // input stats
        double ie = 0, ipk = 0; for (float v : x) { ie += v * v; ipk = Math.max(ipk, Math.abs(v)); }
        System.out.println(String.format("input: per-channel mean RMS %.1f dBFS, peak %.1f dBFS", 10 * Math.log10(ie / x.length), 20 * Math.log10(ipk)));
        // raw renderer (no dynamics)
        float[] y = run(new DiscreteRenderer.Processor(bank, null, new DialogueClarity.Settings(false, .5f)), x, c, frames, null);
        System.out.println(stats(y, frames, "renderer, protection bypassed", null, null));
        for (int mode : new int[]{DiscreteRenderer.Bank.HEADROOM_LINEAR, DiscreteRenderer.Bank.HEADROOM_POWER}) {
            for (boolean lev : new boolean[]{false, true}) {
                MasterDynamics.Settings ds = new MasterDynamics.Settings(true, lev, lev ? .5f : 0f);
                DiscreteRenderer.Processor p = new DiscreteRenderer.Processor(DiscreteRenderer.Bank.prepare(data, c, true, false, true), ds, new DialogueClarity.Settings(false, .5f));
                p.headroomMode = mode;
                double[] lim = new double[2];
                float[] o = run(p, x, c, frames, lim);
                System.out.println(stats(o, frames, (mode == 0 ? "LINEAR" : "POWER ") + (lev ? " + leveler(0.5)" : " protection only"), p, lim));
            }
        }
    }

    static float[] run(DiscreteRenderer.Processor p, float[] x, int c, int frames, double[] lim) {
        float[] in = new float[c * B], out = new float[2 * B], y = new float[frames * 2];
        int blocks = frames / B, active = 0; double mx = 0;
        for (int b = 0; b < blocks; b++) {
            System.arraycopy(x, b * B * c, in, 0, B * c);
            p.process(in, out);
            System.arraycopy(out, 0, y, b * 2 * B, 2 * B);
            if (lim != null && b >= 48000 * 5 / B) { if (p.reductionDb > .1f) active++; mx = Math.max(mx, p.reductionDb); }
        }
        if (lim != null) { lim[0] = 100.0 * active / (blocks - 48000 * 5 / B); lim[1] = mx; }
        return y;
    }

    static void stereo(String f) throws IOException {
        float[] x = load(f); int frames = x.length / 2 / B * B;
        System.out.println("=== Stereo Lo/Ro fold-down of the 5.1 through UNCHANGED 0.13 stereo path (5.1-style movie)");
        for (boolean lev : new boolean[]{false, true}) {
            Scene s = Scene.movie(Scene.MOVIE_51);
            MasterDynamics.Settings ds = new MasterDynamics.Settings(true, lev, lev ? .5f : 0f);
            Binaural.Processor p = new Binaural.Processor(Binaural.Bank.prepare(data, s), ds, new DialogueClarity.Settings(false, .5f));
            float[] in = new float[2 * B], out = new float[2 * B], y = new float[frames * 2];
            int active = 0, blocks = frames / B; double mx = 0;
            for (int b = 0; b < blocks; b++) {
                System.arraycopy(x, b * 2 * B, in, 0, 2 * B); p.process(in, out); System.arraycopy(out, 0, y, b * 2 * B, 2 * B);
                if (b >= 48000 * 5 / B) { if (p.reductionDb > .1f) active++; mx = Math.max(mx, p.reductionDb); }
            }
            System.out.println(stats(y, frames, "0.13 stereo" + (lev ? " + leveler(0.5)" : " protection only"), null, new double[]{100.0 * active / (blocks - 48000 * 5 / B), mx}));
        }
    }
}
