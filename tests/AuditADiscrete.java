import in.roomstage.cinema.Binaural;
import in.roomstage.cinema.DialogueClarity;
import in.roomstage.cinema.MasterDynamics;
import in.roomstage.cinema.Scene;
import in.roomstage.player.dsp.DiscreteRenderer;
import in.roomstage.player.dsp.HrtfFit;
import in.roomstage.player.dsp.RoomStageEngine;
import in.roomstage.player.dsp.SpatialUnmix;

import java.io.FileInputStream;
import java.util.Arrays;
import java.util.Locale;
import java.util.Random;

/**
 * Host measurement for the combined stereo-fold/discrete path. No Android and no listening claim.
 * Usage: java AuditADiscrete app/src/main/assets/sadie-d1-grid.bin
 */
public final class AuditADiscrete {
    static final int SR = 48000;
    static final int B = 256;
    static final int FRAMES = SR * 2;
    static final int SKIP = SR / 2;
    static final MasterDynamics.Settings DRY = new MasterDynamics.Settings(false, false, 0);
    static final DialogueClarity.Settings NO_CLARITY = new DialogueClarity.Settings(false, .5f);
    static Binaural.Dataset data;

    static final class Run {
        final float[] bed;
        final float[] out;
        Run(float[] bed, float[] out) { this.bed = bed; this.out = out; }
    }

    static RoomStageEngine engine(MasterDynamics.Settings dynamics) {
        RoomStageEngine.Settings s = new RoomStageEngine.Settings(
                true, Scene.MOVIE_51, false, true, NO_CLARITY, dynamics);
        RoomStageEngine e = new RoomStageEngine(data, s);
        e.configure(6);
        return e;
    }

    /** The same graph as the audio processor for a stereo source with the fold enabled. */
    static Run full(float[] in, HrtfFit.Preset fit, float strength, MasterDynamics.Settings dynamics) {
        int frames = in.length / 2;
        SpatialUnmix fold = new SpatialUnmix();
        fold.setIdentity(false);
        fold.setStrength(strength);
        fold.setFit(fit == null ? 1f : fit.width, fit == null ? 0f : fit.trimDb);
        fold.reset();
        RoomStageEngine engine = engine(dynamics);
        if (fit != null) {
            engine.setHead(0f, fit);
            engine.refreshHead();
        }
        float[] bed = new float[frames * SpatialUnmix.OUT];
        fold.process(in, frames, bed);
        float[] out = new float[frames * 2];
        int written = engine.process(bed, frames, out);
        if (written != frames) throw new IllegalStateException("unexpected output frames " + written + "/" + frames);
        return new Run(bed, out);
    }

    /** A discrete six-channel input directly into the engine, with the same live head-fit calls. */
    static float[] direct(float[] bed, HrtfFit.Preset fit) {
        int frames = bed.length / 6;
        RoomStageEngine engine = engine(DRY);
        if (fit != null) {
            engine.setHead(0f, fit);
            engine.refreshHead();
        }
        float[] out = new float[frames * 2];
        int written = engine.process(bed, frames, out);
        if (written != frames) throw new IllegalStateException("unexpected direct frames " + written + "/" + frames);
        return out;
    }

    static float[] programme() {
        float[] x = new float[FRAMES * 2];
        Random r = new Random(0x51a7);
        double bl = 0, br = 0;
        for (int i = 0; i < FRAMES; i++) {
            double t = i / (double) SR;
            double wl = r.nextGaussian(), wr = r.nextGaussian();
            bl = .98 * bl + .02 * wl;
            br = .98 * br + .02 * wr;
            double centre = .12 * Math.sin(2 * Math.PI * 220 * t)
                    + .08 * Math.sin(2 * Math.PI * 440 * t);
            x[2 * i] = (float) (centre + .10 * bl + .025 * wl);
            x[2 * i + 1] = (float) (centre + .10 * br + .025 * wr);
        }
        return x;
    }

    /** Analytically decidable stereo stimuli for routing and front/back measurements. */
    static float[] tone(String kind) {
        float[] x = new float[FRAMES * 2];
        Random r = new Random(0x22);
        for (int i = 0; i < FRAMES; i++) {
            double v = .20 * Math.sin(2 * Math.PI * 440 * i / (double) SR);
            switch (kind) {
                case "front": x[2 * i] = (float) v; x[2 * i + 1] = (float) v; break;
                case "rear": x[2 * i] = (float) v; x[2 * i + 1] = (float) -v; break;
                case "left": x[2 * i] = (float) v; x[2 * i + 1] = 0f; break;
                case "right": x[2 * i] = 0f; x[2 * i + 1] = (float) v; break;
                case "diffuse":
                    x[2 * i] = (float) (.12 * r.nextGaussian());
                    x[2 * i + 1] = (float) (.12 * r.nextGaussian());
                    break;
                default: throw new IllegalArgumentException(kind);
            }
        }
        return x;
    }

    static double energy(float[] x, int ear) {
        double e = 0;
        int frames = x.length / 2;
        for (int i = SKIP; i < frames; i++) {
            double v = x[2 * i + ear];
            e += v * v;
        }
        return e;
    }

    static double bedEnergy(float[] bed, int channel) {
        double e = 0;
        int frames = bed.length / SpatialUnmix.OUT;
        for (int i = SKIP; i < frames; i++) {
            double v = bed[i * SpatialUnmix.OUT + channel];
            e += v * v;
        }
        return e;
    }

    static double allBedEnergy(float[] bed) {
        double e = 0;
        for (int c = 0; c < SpatialUnmix.OUT; c++) e += bedEnergy(bed, c);
        return e;
    }

    static double correlation(float[] x) {
        double ll = 0, rr = 0, lr = 0;
        int frames = x.length / 2;
        for (int i = SKIP; i < frames; i++) {
            double l = x[2 * i], r = x[2 * i + 1];
            ll += l * l; rr += r * r; lr += l * r;
        }
        return lr / Math.sqrt(Math.max(1e-30, ll * rr));
    }

    static double rmsDb(float[] x) {
        return 10 * Math.log10(Math.max(1e-30, (energy(x, 0) + energy(x, 1)) / (2.0 * (x.length / 2 - SKIP))));
    }

    static double lrDb(float[] x) {
        return 10 * Math.log10(Math.max(1e-30, energy(x, 0)) / Math.max(1e-30, energy(x, 1)));
    }

    static double maxDiff(float[] a, float[] b) {
        if (a.length != b.length) return Double.POSITIVE_INFINITY;
        double d = 0;
        for (int i = 0; i < a.length; i++) d = Math.max(d, Math.abs(a[i] - b[i]));
        return d;
    }

    static boolean same(float[] a, float[] b) {
        return Arrays.equals(a, b);
    }

    static void metrics(String label, Run run) {
        double surround = (bedEnergy(run.bed, 4) + bedEnergy(run.bed, 5))
                / Math.max(1e-30, allBedEnergy(run.bed));
        System.out.printf(Locale.US,
                "%s: rms %.2f dBFS; L/R energy %+.2f dB; interaural corr %.4f; surround-bed share %.2f%%; peak %.4f%n",
                label, rmsDb(run.out), lrDb(run.out), correlation(run.out), 100 * surround, peak(run.out));
    }

    static double peak(float[] x) {
        double p = 0;
        for (float v : x) p = Math.max(p, Math.abs(v));
        return p;
    }

    static void routing() {
        int[] roles = DiscreteRenderer.roles(6);
        System.out.println("== routing: SpatialUnmix bed order vs DiscreteRenderer roles(6) ==");
        System.out.println("SpatialUnmix order: FL, FR, FC, LFE, BL, BR (Android 5.1 back-surround order)");
        for (int c = 0; c < 6; c++) {
            System.out.printf(Locale.US, "bed ch%d -> %s; renderer azimuth %+.1f deg%n",
                    c, DiscreteRenderer.ROLE_NAMES[roles[c]], DiscreteRenderer.azimuth(roles[c], 6));
        }
    }

    static void fitMeasurements(float[] programme) {
        System.out.println("== live fit through the combined path (dynamics off, clarity off) ==");
        HrtfFit.Preset neutral = HrtfFit.neutral();
        Run base = full(programme, neutral, 1f, DRY);
        metrics("neutral", base);
        Run reportedDepth = full(programme, neutral, .75f, DRY);
        metrics("fold 75% (other controls neutral)", reportedDepth);
        HrtfFit.Preset[] profiles = {
                HrtfFit.choose(0, 1, 1), // elevation only
                HrtfFit.choose(2, 1, 1), // elevation only
                HrtfFit.choose(1, 0, 1), // narrow
                HrtfFit.choose(1, 2, 1), // wide
                HrtfFit.choose(1, 1, 0), // front loud
                HrtfFit.choose(1, 1, 2)  // front quiet
        };
        String[] names = {"high elevation", "low elevation", "narrow", "wide", "front loud", "front quiet"};
        for (int i = 0; i < profiles.length; i++) {
            Run r = full(programme, profiles[i], 1f, DRY);
            System.out.printf(Locale.US,
                    "%s: max|output-neutral| %.3g; bit-identical %s; rms delta %+.2f dB; surround share %.2f%%%n",
                    names[i], maxDiff(r.out, base.out), same(r.out, base.out),
                    rmsDb(r.out) - rmsDb(base.out),
                    100 * (bedEnergy(r.bed, 4) + bedEnergy(r.bed, 5)) / Math.max(1e-30, allBedEnergy(r.bed)));
        }

        System.out.println("== head-fit calls on a direct discrete six-channel input ==");
        float[] directBase = direct(base.bed, neutral);
        for (int i = 0; i < profiles.length; i++) {
            float[] d = direct(base.bed, profiles[i]);
            System.out.printf(Locale.US, "%s: max|direct output-neutral| %.3g; bit-identical %s%n",
                    names[i], maxDiff(d, directBase), same(d, directBase));
        }
    }

    static void spatialMeasurements() {
        System.out.println("== synthetic spatial stimuli through the combined path ==");
        HrtfFit.Preset neutral = HrtfFit.neutral();
        Run front = full(tone("front"), neutral, 1f, DRY);
        Run rear = full(tone("rear"), neutral, 1f, DRY);
        Run left = full(tone("left"), neutral, 1f, DRY);
        Run right = full(tone("right"), neutral, 1f, DRY);
        Run diffuse = full(tone("diffuse"), neutral, 1f, DRY);
        metrics("coherent front", front);
        metrics("anti-phase rear", rear);
        metrics("hard left", left);
        metrics("hard right", right);
        metrics("independent diffuse", diffuse);
        System.out.printf(Locale.US, "front/rear output energy ratio %+.2f dB (same 440 Hz amplitude; anti-phase rear stimulus)%n",
                10 * Math.log10(Math.max(1e-30, energy(front.out, 0) + energy(front.out, 1))
                        / Math.max(1e-30, energy(rear.out, 0) + energy(rear.out, 1))));
    }

    static void dynamicsStep() {
        System.out.println("== discrete renderer dynamics step (front-left sine, protection + leveler on) ==");
        MasterDynamics.Settings on = new MasterDynamics.Settings(true, true, 1);
        RoomStageEngine e = engine(on);
        float[] in = new float[6 * B], out = new float[2 * B];
        int blocks = 300; // 1.6 seconds at 48 kHz
        for (int blk = 0; blk < blocks; blk++) {
            Arrays.fill(in, 0f);
            if (blk >= 20) {
                for (int n = 0; n < B; n++) {
                    int at = blk * B + n;
                    in[n * 6] = (float) (.5 * Math.sin(2 * Math.PI * 440 * at / (double) SR));
                }
            }
            e.process(in, B, out);
            if (blk == 0 || blk == 20 || blk == 25 || blk == 30 || blk == 38 || blk == 45 || blk == 60 || blk == 120 || blk == 299) {
                MasterDynamics d = e.dynamics();
                System.out.printf(Locale.US, "t=%.3f s: leveler %+.3f dB; limiter reduction %.3f dB; output peak %.4f%n",
                        blk * B / (double) SR, 20 * Math.log10(Math.max(1e-12, d.levelerGain)),
                        d.limiterReductionDb, peak(out));
            }
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("usage: AuditADiscrete HRTF-grid");
        data = new Binaural.Dataset(new FileInputStream(args[0]));
        System.out.printf(Locale.US, "method: host JVM; SR=%d; frames=%d; measured window starts at %.3f s; block=%d%n",
                SR, FRAMES, SKIP / (double) SR, B);
        routing();
        float[] programme = programme();
        fitMeasurements(programme);
        spatialMeasurements();
        dynamicsStep();
        System.out.println("== end: measurements only; no perceptual verdict ==");
    }
}
