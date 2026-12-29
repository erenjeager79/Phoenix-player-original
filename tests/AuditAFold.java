import in.roomstage.player.dsp.DiscreteRenderer;
import in.roomstage.player.dsp.RoomStageEngine;
import in.roomstage.player.dsp.SpeakerDownmix;
import in.roomstage.cinema.MasterDynamics;

/** 0.13.1 Audit A harness: measures the speaker fold that is in the APK today. No Android. */
public final class AuditAFold {
    static final int B = RoomStageEngine.B;

    static SpeakerDownmix dev(int count, boolean lfe) {
        // dynamics OFF for the matrix measurements: we want the fold, not the leveler
        return new SpeakerDownmix(count, lfe, new MasterDynamics.Settings(false, false, 0));
    }

    /** Feed one impulse in one channel, return the peak of L and R (in dB). */
    static double[] impulse(int count, int channel, boolean lfe, double amp) {
        SpeakerDownmix d = dev(count, lfe);
        float[] in = new float[B * count], out = new float[2 * B];
        in[channel] = (float) amp;
        d.process(in, out);
        double pl = 0, pr = 0;
        for (int n = 0; n < B; n++) { pl = Math.max(pl, Math.abs(out[2 * n])); pr = Math.max(pr, Math.abs(out[2 * n + 1])); }
        return new double[]{ pl, pr };
    }

    static String db(double v) { return v <= 0 ? "-inf" : String.format("%+.2f", 20 * Math.log10(v)); }

    public static void main(String[] a) {
        int[] counts = {1, 2, 6, 8};
        String[] names = { "FL", "FR", "FC", "LFE", "BL", "BR", "SL", "SR", "BC" };
        System.out.println("== A-1 matrix gains, 5.1, LFE off (impulse 0.25, dynamics off)");
        int[] r6 = DiscreteRenderer.roles(6);
        for (int ch = 0; ch < 6; ch++) {
            double[] g = impulse(6, ch, false, 0.25);
            System.out.printf("  %-4s -> L %s dB   R %s dB%n", names[r6[ch]], db(g[0] / 0.25), db(g[1] / 0.25));
        }
        System.out.println("== A-1b matrix gains with an unknown/unusual layout (8ch)");
        int[] r8 = DiscreteRenderer.roles(8);
        for (int ch = 0; ch < 8; ch++) {
            double[] g = impulse(8, ch, false, 0.25);
            System.out.printf("  %-4s -> L %s dB   R %s dB%n", names[r8[ch]], db(g[0] / 0.25), db(g[1] / 0.25));
        }

        System.out.println("== A-4 coherent vs incoherent sum: 5.1, same 0.1 amplitude in every channel");
        SpeakerDownmix d = dev(6, false);
        float[] in = new float[B * 6], out = new float[2 * B];
        for (int n = 0; n < B; n++) for (int c = 0; c < 6; c++) in[n * 6 + c] = 0.1f;
        d.process(in, out);
        double peak = 0; for (int n = 0; n < B; n++) peak = Math.max(peak, Math.abs(out[2 * n]));
        System.out.printf("  L peak %s dB for 0.1 in every channel (power-sum estimate says %s dB)%n",
            db(peak), db(d.estimate() * 0.1));

        System.out.println("== A-5 LFE: is it folded full band? (LFE only, sine at 4 frequencies, LFE on)");
        for (double hz : new double[]{50, 120, 200, 400, 1000}) {
            SpeakerDownmix dl = dev(6, true);
            float[] li = new float[B * 6], lo = new float[2 * B];
            double acc = 0; int n = 0;
            for (int blk = 0; blk < 40; blk++) {
                java.util.Arrays.fill(li, 0f);
                for (int k = 0; k < B; k++) { li[k * 6 + 3] = (float) (0.2 * Math.sin(2 * Math.PI * hz * (blk * B + k) / 48000.0)); }
                dl.process(li, lo);
                for (int k = 0; k < B; k++) { acc += lo[2 * k] * lo[2 * k]; n++; }
            }
            System.out.printf("  LFE %5.0f Hz -> %s dB RMS%n", hz, db(Math.sqrt(acc / n)));
        }

        System.out.println("== A-3 dynamics signature: step from silence to -6 dBFS, protection+leveler on");
        SpeakerDownmix dd = new SpeakerDownmix(6, false, new MasterDynamics.Settings(true, true, 1));
        float[] si = new float[B * 6], so = new float[2 * B];
        for (int blk = 0; blk < 60; blk++) {
            java.util.Arrays.fill(si, 0f);
            if (blk >= 5) for (int k = 0; k < B; k++) si[k * 6] = (float) (0.5 * Math.sin(2 * Math.PI * 440 * (blk * B + k) / 48000.0));
            dd.process(si, so);
            if (blk % 6 == 0 || blk == 5 || blk == 6)
                System.out.printf("  t=%5.2f s  leveler %+6.2f dB  limiter %6.2f dB reduction%n",
                    blk * B / 48000.0, 20 * Math.log10(Math.max(1e-9, dd.dynamics.levelerGain)), dd.reductionDb);
        }
    }
}
