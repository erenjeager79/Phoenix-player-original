import in.roomstage.cinema.*;
import in.roomstage.player.dsp.*;
import java.io.*;
import java.util.*;

/** Host (JVM) tests for the discrete renderer and engine. Not Android-device evidence. */
public class DiscreteTests {
    static int pass = 0, fail = 0;
    static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "PASS " : "FAIL ") + name + "  " + detail);
        if (ok) pass++; else fail++;
    }
    static Binaural.Dataset data;
    static final int B = 256;

    public static void main(String[] a) throws Exception {
        data = new Binaural.Dataset(new FileInputStream(a[0]));
        mapping(6); mapping(8); mapping(5); mapping(7); mapping(1); mapping(3); mapping(4);
        lfeOff();
        topReference();
        clarityIsolation();
        bypassExact();
        transitions();
        resetEqualsFresh();
        chunkIndependence();
        stereoBitExact();
        fitReachesStereoEngine();
        combinedPath();
        fitScope();
        fitState();
        fitTransition();
        roleContract();
        routeLabels();
        protection();
        contentHeadroom();
        contentHeadroomProtection();
        contentHeadroomState();
        contentHeadroomChunk();
        contentHeadroomEngine();
        allocationAndCpu();
        headroomTable();
        System.out.println("SUMMARY pass=" + pass + " fail=" + fail);
    }

    // ---------- reference helpers (double precision, time domain) ----------
    static double[] hrir(double az, double el, int ear) {
        float[] l = new float[256], r = new float[256];
        data.interpolate(az, el, l, r);
        double[] h = new double[256];
        for (int i = 0; i < 256; i++) h[i] = ear == 0 ? l[i] : r[i];
        return h;
    }
    static double[] conv(double[] x, double[] h) {
        double[] y = new double[x.length];
        for (int n = 0; n < x.length; n++) { double s = 0; for (int k = 0; k < h.length && k <= n; k++) s += h[k] * x[n - k]; y[n] = s; }
        return y;
    }
    static double[] lp(double[] x) { double a = 0; double[] y = new double[x.length]; for (int n = 0; n < x.length; n++) { a += DiscreteRenderer.LP * (x[n] - a); y[n] = a; } return y; }
    static double[] add(double[] p, double[] q, double g) { double[] y = p.clone(); for (int i = 0; i < y.length; i++) y[i] += g * q[i]; return y; }
    static double[] noise(int n, long seed, double amp) { Random r = new Random(seed); double[] x = new double[n]; for (int i = 0; i < n; i++) x[i] = r.nextGaussian() * amp; return x; }

    static float[][] runDiscrete(DiscreteRenderer.Processor p, double[][] chans, int frames) {
        int c = chans.length; float[] in = new float[c * B], out = new float[2 * B];
        float[][] y = new float[2][frames];
        for (int blk = 0; blk < frames / B; blk++) {
            for (int n = 0; n < B; n++) for (int ch = 0; ch < c; ch++) in[n * c + ch] = (float) chans[ch][blk * B + n];
            p.process(in, out);
            for (int n = 0; n < B; n++) { y[0][blk * B + n] = out[2 * n]; y[1][blk * B + n] = out[2 * n + 1]; }
        }
        return y;
    }

    // ---------- tests ----------
    static void mapping(int count) {
        int frames = B * 40;
        int[] roles = DiscreteRenderer.roles(count);
        double worst = 0; StringBuilder ild = new StringBuilder();
        for (int ch = 0; ch < count; ch++) {
            DiscreteRenderer.Processor p = new DiscreteRenderer.Processor(DiscreteRenderer.Bank.prepare(data, count, true, false, true), null, new DialogueClarity.Settings(false, .5f));
            double[][] in = new double[count][frames];
            in[ch] = noise(frames, 11 + ch, .1);
            float[][] y = runDiscrete(p, in, frames);
            double[] x = in[ch], low = lp(x);
            double[][] ref = new double[2][];
            for (int ear = 0; ear < 2; ear++) {
                double[] hb = hrir(0, 0, ear);
                if (roles[ch] == DiscreteRenderer.LFE) ref[ear] = conv(lp(low), hb);
                else ref[ear] = add(conv(add(x, low, -.15), hrir(DiscreteRenderer.azimuth(roles[ch], count), 0, ear)), conv(low, hb), .15);
            }
            double el = 0, er = 0;
            for (int ear = 0; ear < 2; ear++) for (int n = 0; n < frames; n++) worst = Math.max(worst, Math.abs(y[ear][n] - ref[ear][n]));
            for (int n = B; n < frames; n++) { el += y[0][n] * y[0][n]; er += y[1][n] * y[1][n]; }
            ild.append(String.format(" %s:%+.1fdB", DiscreteRenderer.ROLE_NAMES[roles[ch]], 10 * Math.log10(el / er)));
        }
        check("MAP." + DiscreteRenderer.layoutName(count) + " every channel == reference own-HRIR + 15% bass-bus convolution", worst < 2e-5, String.format("max|diff|=%.2e ; L/R energy:%s", worst, ild));
    }

    static void lfeOff() {
        int frames = B * 20; double[][] in = new double[6][frames]; in[3] = noise(frames, 3, .3);
        DiscreteRenderer.Processor p = new DiscreteRenderer.Processor(DiscreteRenderer.Bank.prepare(data, 6, true, false, false), null, new DialogueClarity.Settings(false, .5f));
        float[][] y = runDiscrete(p, in, frames); double m = 0;
        for (float[] e : y) for (float v : e) m = Math.max(m, Math.abs(v));
        check("LFE.off: LFE-only input gives exact silence", m == 0, "max=" + m);
    }

    static void topReference() {
        int frames = B * 40; double[][] in = new double[6][frames]; in[2] = noise(frames, 5, .1);
        DiscreteRenderer.Processor p = new DiscreteRenderer.Processor(DiscreteRenderer.Bank.prepare(data, 6, true, true, true), null, new DialogueClarity.Settings(false, .5f));
        float[][] y = runDiscrete(p, in, frames);
        Scene s = Scene.movie(Scene.MOVIE_51);
        double dx = s.x[Scene.TOP] - s.x[Scene.LISTENER], dy = s.y[Scene.TOP] - s.y[Scene.LISTENER], dz = s.z[Scene.TOP] - s.z[Scene.LISTENER];
        double dist = Math.sqrt(dx * dx + dy * dy + dz * dz), el = Math.toDegrees(Math.atan2(dy, Math.hypot(dx, dz))), d = Math.min(1, 1.2 / Math.max(.35, dist));
        double[] x = in[2], low = lp(x), high = add(x, low, -1); double worst = 0;
        for (int ear = 0; ear < 2; ear++) {
            double[] hc = hrir(0, 0, ear), ht = hrir(0, el, ear), hd = new double[256];
            for (int i = 0; i < 256; i++) hd[i] = (d * ht[i] - hc[i]) / 3;
            double[] ref = add(add(conv(add(x, low, -.15), hc), conv(low, hc), .15), conv(high, hd), 1);
            for (int n = 0; n < frames; n++) worst = Math.max(worst, Math.abs(y[ear][n] - ref[n]));
        }
        check("TOP.on: centre high band 2/3 centre + 1/3 Top (0.13 split, distance law), low band untouched", worst < 2e-5, String.format("max|diff|=%.2e, top elevation %.1f deg, distance gain %.3f", worst, el, d));
    }

    static void clarityIsolation() {
        int frames = B * 60; double[][] in = new double[8][frames];
        for (int ch = 0; ch < 8; ch++) if (ch != 2) in[ch] = noise(frames, 20 + ch, .05);
        // Renderer only (dynamics bypassed): Clarity must touch nothing but the real centre.
        DiscreteRenderer.Processor on = new DiscreteRenderer.Processor(DiscreteRenderer.Bank.prepare(data, 8, true, false, true), null, new DialogueClarity.Settings(true, 1f));
        DiscreteRenderer.Processor off = new DiscreteRenderer.Processor(DiscreteRenderer.Bank.prepare(data, 8, true, false, true), null, new DialogueClarity.Settings(false, 1f));
        float[][] a = runDiscrete(on, in, frames), b = runDiscrete(off, in, frames);
        check("CLARITY.isolation: silent centre -> Clarity ON renderer output bit-identical to OFF (no other channel touched)", Arrays.deepEquals(a, b), "");
        // With dynamics ON, Clarity ON also reserves its worst-case EQ headroom (0.13 peakWithDialogue rule), so
        // output level differs slightly even with a silent centre. Reported, not hidden.
        DiscreteRenderer.Processor onD = new DiscreteRenderer.Processor(DiscreteRenderer.Bank.prepare(data, 8, true, false, true), MasterDynamics.Settings.defaults(), new DialogueClarity.Settings(true, 1f));
        DiscreteRenderer.Processor offD = new DiscreteRenderer.Processor(DiscreteRenderer.Bank.prepare(data, 8, true, false, true), MasterDynamics.Settings.defaults(), new DialogueClarity.Settings(false, 1f));
        float[][] ad = runDiscrete(onD, in, frames), bd = runDiscrete(offD, in, frames);
        double ea = 0, eb = 0; for (int e = 0; e < 2; e++) for (int n = frames / 2; n < frames; n++) { ea += ad[e][n] * ad[e][n]; eb += bd[e][n] * bd[e][n]; }
        DiscreteRenderer.Bank cb = DiscreteRenderer.Bank.prepare(data, 8, true, false, true);
        System.out.println(String.format("INFO CLARITY.headroom with dynamics: silent-centre level ON vs OFF = %+.2f dB (estimate %.2f -> %.2f, same rule as 0.13 stereo)", 10 * Math.log10(ea / eb), cb.chainPeak, cb.dialogueChainPeak));
        in[2] = noise(frames, 99, .05);
        DiscreteRenderer.Processor on2 = new DiscreteRenderer.Processor(DiscreteRenderer.Bank.prepare(data, 8, true, false, true), null, new DialogueClarity.Settings(true, 1f));
        DiscreteRenderer.Processor off2 = new DiscreteRenderer.Processor(DiscreteRenderer.Bank.prepare(data, 8, true, false, true), null, new DialogueClarity.Settings(false, 1f));
        float[][] c = runDiscrete(on2, in, frames), d = runDiscrete(off2, in, frames);
        double diff = 0, tot = 0; for (int e = 0; e < 2; e++) for (int n = 0; n < frames; n++) { diff += (c[e][n] - d[e][n]) * (c[e][n] - d[e][n]); tot += d[e][n] * d[e][n]; }
        check("CLARITY.active: real centre present -> Clarity changes output", diff > 0, String.format("delta energy %.1f dB re output", 10 * Math.log10(diff / tot)));
    }

    static void bypassExact() {
        int frames = B * 20; double[][] in = new double[8][frames];
        for (int ch = 0; ch < 8; ch++) in[ch] = noise(frames, 40 + ch, .05);
        DiscreteRenderer.Bank bank = DiscreteRenderer.Bank.prepare(data, 8, false, false, true);
        DiscreteRenderer.Processor p = new DiscreteRenderer.Processor(bank, null, new DialogueClarity.Settings(false, 1f));
        float[][] y = runDiscrete(p, in, frames); double worst = 0;
        for (int n = 128; n < frames; n++) {
            double l = 0, r = 0; for (int ch = 0; ch < 8; ch++) { l += bank.downL[ch] * (float) in[ch][n - 128]; r += bank.downR[ch] * (float) in[ch][n - 128]; }
            worst = Math.max(worst, Math.max(Math.abs(l - y[0][n]), Math.abs(r - y[1][n])));
        }
        check("OFF.fold-down: Lo/Ro (C,surrounds -3 dB, LFE omitted) delayed 128 samples (0.13 dry alignment)", worst < 1e-6, String.format("max|diff|=%.2e", worst));
    }

    static double maxHfDbfs(float[][] y, int from, int to) {
        // >8 kHz energy in 20 ms windows via a simple 4th-order high-pass (two biquads, RBJ, Q .707/1.3).
        double worst = -300;
        for (int ear = 0; ear < 2; ear++) {
            double[] s = y[ear].length > 0 ? new double[y[ear].length] : null;
            double[][] co = {biquadHp(8000, .5412), biquadHp(8000, 1.3066)};
            double[] x = new double[y[ear].length]; for (int i = 0; i < x.length; i++) x[i] = y[ear][i];
            for (double[] c : co) { double z1 = 0, z2 = 0; for (int i = 0; i < x.length; i++) { double in = x[i], out = c[0] * in + z1; z1 = c[1] * in - c[3] * out + z2; z2 = c[2] * in - c[4] * out; x[i] = out; } }
            int w = 960; for (int st = from; st + w <= to; st += w / 2) { double e = 0; for (int i = st; i < st + w; i++) e += x[i] * x[i]; worst = Math.max(worst, 10 * Math.log10(e / w + 1e-30)); }
        }
        return worst;
    }
    static double[] biquadHp(double f, double q) {
        double w = 2 * Math.PI * f / 48000, al = Math.sin(w) / (2 * q), c = Math.cos(w), a0 = 1 + al;
        return new double[]{(1 + c) / 2 / a0, -(1 + c) / a0, (1 + c) / 2 / a0, -2 * c / a0, (1 - al) / a0};
    }

    static void transitions() {
        int frames = B * 600; double[][] in = new double[8][frames];
        double[] fr = {110, 220, 440, 880, 1320, 1760, 2500, 3300};
        for (int ch = 0; ch < 8; ch++) for (int n = 0; n < frames; n++) in[ch][n] = .02 * Math.sin(2 * Math.PI * fr[ch] * n / 48000 + ch);
        String[] names = {"ON->OFF->ON", "Top OFF->ON->OFF", "LFE Std->Off->Std"};
        double worstAll = -300; String worstName = "";
        for (int t = 0; t < 3; t++) {
            DiscreteRenderer.Bank base = DiscreteRenderer.Bank.prepare(data, 8, true, false, true);
            DiscreteRenderer.Bank alt = t == 0 ? DiscreteRenderer.Bank.prepare(data, 8, false, false, true) : t == 1 ? DiscreteRenderer.Bank.prepare(data, 8, true, true, true) : DiscreteRenderer.Bank.prepare(data, 8, true, false, false);
            DiscreteRenderer.Processor p = new DiscreteRenderer.Processor(base, MasterDynamics.Settings.defaults(), new DialogueClarity.Settings(true, .5f));
            int c = 8; float[] buf = new float[c * B], out = new float[2 * B]; float[][] y = new float[2][frames];
            for (int blk = 0; blk < frames / B; blk++) {
                if (blk == 200) p.pending = alt; if (blk == 400) p.pending = base;
                for (int n = 0; n < B; n++) for (int ch = 0; ch < c; ch++) buf[n * c + ch] = (float) in[ch][blk * B + n];
                p.process(buf, out);
                for (int n = 0; n < B; n++) { y[0][blk * B + n] = out[2 * n]; y[1][blk * B + n] = out[2 * n + 1]; }
            }
            double hf = maxHfDbfs(y, B * 100, frames);
            System.out.println(String.format("INFO TRANS %-18s max >8 kHz energy (20 ms) = %.1f dBFS", names[t], hf));
            if (hf > worstAll) { worstAll = hf; worstName = names[t]; }
        }
        check("TRANS: no clicks (>8 kHz <= -70 dBFS with <=3.3 kHz input) for ON/OFF, Top and LFE switches", worstAll <= -70, String.format("worst %.1f dBFS (%s)", worstAll, worstName));
    }

    static void resetEqualsFresh() {
        int frames = B * 200; double[][] in = new double[6][frames];
        for (int ch = 0; ch < 6; ch++) in[ch] = noise(frames, 60 + ch, .1);
        DiscreteRenderer.Processor p = new DiscreteRenderer.Processor(DiscreteRenderer.Bank.prepare(data, 6, true, true, true), MasterDynamics.Settings.defaults(), new DialogueClarity.Settings(true, 1f));
        runDiscrete(p, in, frames); p.reset();
        DiscreteRenderer.Processor q = new DiscreteRenderer.Processor(DiscreteRenderer.Bank.prepare(data, 6, true, true, true), MasterDynamics.Settings.defaults(), new DialogueClarity.Settings(true, 1f));
        check("RESET: reset processor == freshly constructed (200 blocks)", Arrays.deepEquals(runDiscrete(p, in, frames), runDiscrete(q, in, frames)), "");
    }

    static void chunkIndependence() {
        int frames = 48000 * 3 + 77, c = 6; Random r = new Random(7);
        float[] in = new float[frames * c]; for (int i = 0; i < in.length; i++) in[i] = (float) (r.nextGaussian() * .1);
        RoomStageEngine e1 = new RoomStageEngine(data, RoomStageEngine.Settings.defaults()), e2 = new RoomStageEngine(data, RoomStageEngine.Settings.defaults());
        e1.configure(c); e2.configure(c);
        float[] o1 = new float[frames * 2 + 512], o2 = new float[frames * 2 + 512];
        int w1 = e1.process(in, frames, o1); float[] t1 = new float[512]; int d1 = e1.drain(t1); System.arraycopy(t1, 0, o1, w1 * 2, d1 * 2); w1 += d1;
        int w2 = 0, pos = 0; float[] chunk = new float[4096 * c], tmp = new float[2 * (4096 + 256)];
        while (pos < frames) { int n = Math.min(1 + r.nextInt(4096), frames - pos); System.arraycopy(in, pos * c, chunk, 0, n * c); int w = e2.process(chunk, n, tmp); System.arraycopy(tmp, 0, o2, w2 * 2, w * 2); w2 += w; pos += n; }
        float[] t2 = new float[512]; int d2 = e2.drain(t2); System.arraycopy(t2, 0, o2, w2 * 2, d2 * 2); w2 += d2;
        check("ENGINE.chunking: random chunk sizes give bit-identical output to one big call (incl. end-of-stream drain)", w1 == frames && w2 == frames && Arrays.equals(o1, o2), "frames " + w1 + "/" + w2);
    }

    static void stereoBitExact() {
        int frames = 48000 * 4, c = 2; Random r = new Random(9);
        float[] in = new float[frames * c]; for (int i = 0; i < in.length; i++) in[i] = (float) (r.nextGaussian() * .1);
        boolean all = true;
        for (int mode : new int[]{Scene.MOVIE_51, Scene.MOVIE_71}) for (boolean top : new boolean[]{false, true}) for (boolean en : new boolean[]{true, false}) {
            RoomStageEngine.Settings s = new RoomStageEngine.Settings(en, mode, top, true, new DialogueClarity.Settings(true, .5f), MasterDynamics.Settings.defaults());
            RoomStageEngine e = new RoomStageEngine(data, s); e.configure(2);
            float[] o = new float[frames * 2]; e.process(in, frames, o);
            Scene scene = Scene.movie(mode); scene.topEnabled = top; scene.enabled = en;
            Binaural.Processor ref = new Binaural.Processor(Binaural.Bank.prepare(data, scene), MasterDynamics.Settings.defaults(), new DialogueClarity.Settings(true, .5f));
            float[] blkIn = new float[512], blkOut = new float[512], o2 = new float[frames * 2];
            for (int b = 0; b < frames / B; b++) { System.arraycopy(in, b * 512, blkIn, 0, 512); ref.process(blkIn, blkOut); System.arraycopy(blkOut, 0, o2, b * 512, 512); }
            all &= Arrays.equals(o, o2);
        }
        check("STEREO.bit-exact: stereo sources == unchanged 0.13 Binaural.Processor (5.1/7.1-style x Top x ON/OFF, Clarity, dynamics)", all, "8/8 combinations");
    }

    static float[] stereoFit(Binaural.Dataset data, HrtfFit.Preset fit) {
        return stereoFit(data, fit, new MasterDynamics.Settings(false, false, 0));
    }

    static float[] stereoFit(Binaural.Dataset data, HrtfFit.Preset fit, MasterDynamics.Settings dynamics) {
        int frames = 48000 * 2;
        RoomStageEngine.Settings s = new RoomStageEngine.Settings(true, Scene.MOVIE_51, false, true,
                new DialogueClarity.Settings(false, .5f), dynamics);
        RoomStageEngine e = new RoomStageEngine(data, s);
        e.configure(2);
        e.setHead(0f, fit);
        e.refreshHead();
        float[] in = new float[frames * 2], out = new float[frames * 2];
        Random r = new Random(17);
        for (int i = 0; i < frames; i++) {
            float v = (float) (.005 * Math.sin(2 * Math.PI * 220 * i / 48000.0) + .0015 * r.nextGaussian());
            in[2 * i] = v;
            in[2 * i + 1] = v;
        }
        e.process(in, frames, out);
        return out;
    }

    static double stereoRms(float[] x) {
        double e = 0;
        int first = 24000 * 2;
        for (int i = first; i < x.length; i++) e += x[i] * (double) x[i];
        return 10 * Math.log10(e / ((x.length - first) / 2.0));
    }

    static void fitReachesStereoEngine() {
        float[] neutral = stereoFit(data, HrtfFit.neutral());
        float[] quiet = stereoFit(data, HrtfFit.choose(1, 1, 2));
        float[] loud = stereoFit(data, HrtfFit.choose(1, 1, 0));
        double q = stereoRms(quiet) - stereoRms(neutral), l = stereoRms(loud) - stereoRms(neutral);
        check("FIT.stereoEngineTrim", Math.abs(q + 3.0) < .05 && Math.abs(l - 3.0) < .05,
                String.format(Locale.US, "real RoomStageEngine stereo path with dynamics off: quiet %+.3f dB, loud %+.3f dB", q, l));
        MasterDynamics.Settings protection = new MasterDynamics.Settings(true, false, 0);
        float[] pn = stereoFit(data, HrtfFit.neutral(), protection);
        float[] pq = stereoFit(data, HrtfFit.choose(1, 1, 2), protection);
        float[] pl = stereoFit(data, HrtfFit.choose(1, 1, 0), protection);
        double pqDb = stereoRms(pq) - stereoRms(pn), plDb = stereoRms(pl) - stereoRms(pn);
        check("FIT.stereoEngineProtectionTrim", Math.abs(pqDb + 3.0) < .05 && Math.abs(plDb - 3.0) < .05,
                String.format(Locale.US, "same stereo engine with protection only (leveler off): quiet %+.3f dB, loud %+.3f dB", pqDb, plDb));
    }

    static final class CombinedRun {
        final float[] bed, out;
        CombinedRun(float[] bed, float[] out) { this.bed = bed; this.out = out; }
    }

    static RoomStageEngine.Settings dryEngineSettings() {
        return new RoomStageEngine.Settings(true, Scene.MOVIE_51, false, true,
                new DialogueClarity.Settings(false, .5f), new MasterDynamics.Settings(false, false, 0));
    }

    static CombinedRun combined(float[] stereo, HrtfFit.Preset fit) {
        int frames = stereo.length / 2;
        SpatialUnmix fold = new SpatialUnmix();
        fold.setIdentity(false);
        fold.setStrength(1f);
        fold.setFit(fit == null ? 1f : fit.width, fit == null ? 0f : fit.trimDb);
        fold.reset();
        float[] bed = new float[frames * SpatialUnmix.OUT];
        fold.process(stereo, frames, bed);
        RoomStageEngine engine = new RoomStageEngine(data, dryEngineSettings());
        engine.configure(SpatialUnmix.OUT);
        if (fit != null) { engine.setHead(0f, fit); engine.refreshHead(); }
        float[] out = new float[frames * 2];
        int written = engine.process(bed, frames, out);
        if (written != frames) throw new IllegalStateException("combined output frames " + written + "/" + frames);
        return new CombinedRun(bed, out);
    }

    static float[] directRenderer(float[] bed) {
        int frames = bed.length / SpatialUnmix.OUT;
        DiscreteRenderer.Processor p = new DiscreteRenderer.Processor(
                DiscreteRenderer.Bank.prepare(data, SpatialUnmix.OUT, true, false, true),
                new MasterDynamics.Settings(false, false, 0), new DialogueClarity.Settings(false, .5f));
        float[] out = new float[frames * 2], block = new float[SpatialUnmix.OUT * B], blockOut = new float[2 * B];
        for (int at = 0; at < frames; at += B) {
            System.arraycopy(bed, at * SpatialUnmix.OUT, block, 0, block.length);
            p.process(block, blockOut);
            System.arraycopy(blockOut, 0, out, at * 2, blockOut.length);
        }
        return out;
    }

    static float[] directEngine(float[] bed, HrtfFit.Preset fit) {
        int frames = bed.length / SpatialUnmix.OUT;
        RoomStageEngine engine = new RoomStageEngine(data, dryEngineSettings());
        engine.configure(SpatialUnmix.OUT);
        engine.setHead(0f, fit);
        engine.refreshHead();
        float[] out = new float[frames * 2];
        int written = engine.process(bed, frames, out);
        if (written != frames) throw new IllegalStateException("direct output frames " + written + "/" + frames);
        return out;
    }

    static float[] testProgramme(int frames) {
        float[] x = new float[frames * 2];
        Random r = new Random(0x51a7);
        for (int i = 0; i < frames; i++) {
            double t = i / 48000.0;
            double centre = .04 * Math.sin(2 * Math.PI * 220 * t) + .025 * Math.sin(2 * Math.PI * 440 * t);
            x[2 * i] = (float) (centre + .025 * r.nextGaussian());
            x[2 * i + 1] = (float) (centre + .025 * r.nextGaussian());
        }
        return x;
    }

    static float[] testTone(int frames, boolean antiPhase) {
        float[] x = new float[frames * 2];
        for (int i = 0; i < frames; i++) {
            float v = (float) (.2 * Math.sin(2 * Math.PI * 440 * i / 48000.0));
            x[2 * i] = v;
            x[2 * i + 1] = antiPhase ? -v : v;
        }
        return x;
    }

    static double channelEnergy(float[] bed, int channel, int firstFrame) {
        double e = 0, frames = bed.length / SpatialUnmix.OUT;
        for (int i = firstFrame; i < frames; i++) {
            float v = bed[i * SpatialUnmix.OUT + channel];
            e += v * (double) v;
        }
        return e;
    }

    static void combinedPath() {
        int frames = B * 400;
        CombinedRun programme = combined(testProgramme(frames), HrtfFit.neutral());
        check("COMBINED.route-parity", Arrays.equals(programme.out, directRenderer(programme.bed)),
                "SpatialUnmix bed -> RoomStageEngine/DiscreteRenderer equals the direct renderer on the identical bed");
        CombinedRun front = combined(testTone(frames, false), HrtfFit.neutral());
        CombinedRun rear = combined(testTone(frames, true), HrtfFit.neutral());
        int first = frames / 4;
        double ff = channelEnergy(front.bed, 0, first) + channelEnergy(front.bed, 1, first) + channelEnergy(front.bed, 2, first);
        double fr = channelEnergy(front.bed, 4, first) + channelEnergy(front.bed, 5, first);
        double rf = channelEnergy(rear.bed, 0, first) + channelEnergy(rear.bed, 1, first) + channelEnergy(rear.bed, 2, first);
        double rr = channelEnergy(rear.bed, 4, first) + channelEnergy(rear.bed, 5, first);
        double flfe = channelEnergy(front.bed, 3, first), rlfe = channelEnergy(rear.bed, 3, first);
        check("COMBINED.front-rear", ff > fr && rr > rf && flfe == 0 && rlfe == 0,
                String.format(Locale.US, "coherent front front/rear energy %.3e/%.3e; anti-phase rear front/rear %.3e/%.3e; LFE silent",
                        ff, fr, rf, rr));
    }

    static void fitScope() {
        int frames = B * 200;
        float[] programme = testProgramme(frames);
        CombinedRun neutral = combined(programme, HrtfFit.neutral());
        CombinedRun trim = combined(programme, HrtfFit.choose(1, 1, 2));
        CombinedRun width = combined(programme, HrtfFit.choose(1, 0, 1));
        CombinedRun elevation = combined(programme, HrtfFit.choose(0, 1, 1));
        double trimDb = stereoRms(trim.out) - stereoRms(neutral.out);
        float[] directNeutral = directEngine(neutral.bed, HrtfFit.neutral());
        float[] directFit = directEngine(neutral.bed, HrtfFit.choose(0, 0, 0));
        check("FIT.combined-scope", Math.abs(trimDb + 3.0) < .05 && !Arrays.equals(neutral.out, width.out)
                        && Arrays.equals(neutral.out, elevation.out)
                        && Arrays.equals(directNeutral, directFit),
                String.format(Locale.US, "fold trim %+.3f dB; width changes output; elevation is unchanged on fold; "
                        + "all axes are unchanged on direct discrete input", trimDb));
    }

    static RoomStageEngine stereoEngine(boolean enabled, HrtfFit.Preset fit, boolean preconfigure) {
        RoomStageEngine.Settings base = dryEngineSettings();
        RoomStageEngine.Settings s = new RoomStageEngine.Settings(enabled, base.stereoMode, base.top, base.lfe,
                base.clarity, base.dynamics);
        RoomStageEngine e = new RoomStageEngine(data, s);
        if (preconfigure) e.setHead(0f, fit);
        e.configure(2);
        if (!preconfigure) e.setHead(0f, fit);
        e.refreshHead();
        return e;
    }

    static float[] runStereoChunks(RoomStageEngine e, float[] in, boolean chunked) {
        int frames = in.length / 2;
        float[] out = new float[frames * 2 + 512], tail = new float[512];
        int written;
        if (!chunked) {
            written = e.process(in, frames, out);
        } else {
            written = 0;
            int pos = 0;
            Random r = new Random(19);
            float[] part = new float[4096 * 2], tmp = new float[2 * (4096 + B)];
            while (pos < frames) {
                int n = Math.min(1 + r.nextInt(4096), frames - pos);
                System.arraycopy(in, pos * 2, part, 0, n * 2);
                int w = e.process(part, n, tmp);
                System.arraycopy(tmp, 0, out, written * 2, w * 2);
                written += w;
                pos += n;
            }
        }
        int drained = e.drain(tail);
        System.arraycopy(tail, 0, out, written * 2, drained * 2);
        written += drained;
        if (written != frames) throw new IllegalStateException("stereo output frames " + written + "/" + frames);
        return out;
    }

    static void fitState() {
        int frames = B * 100 + 77;
        float[] in = testProgramme(frames);
        HrtfFit.Preset fit = HrtfFit.choose(0, 0, 2);
        RoomStageEngine whole = stereoEngine(true, fit, false), chunked = stereoEngine(true, fit, false);
        float[] a = runStereoChunks(whole, in, false), b = runStereoChunks(chunked, in, true);
        boolean chunkEqual = Arrays.equals(a, b);
        whole.reset();
        float[] afterReset = runStereoChunks(whole, in, false);
        RoomStageEngine fresh = stereoEngine(true, fit, true);
        boolean resetEqual = Arrays.equals(afterReset, runStereoChunks(fresh, in, false));
        float[] offNeutral = runStereoChunks(stereoEngine(false, HrtfFit.neutral(), false), in, false);
        float[] offFit = runStereoChunks(stereoEngine(false, fit, false), in, false);
        check("FIT.state", chunkEqual && resetEqual && Arrays.equals(offNeutral, offFit),
                "non-neutral fit: random chunks == whole, reset == fresh current-bank engine, disabled route == neutral");
    }

    static void fitTransition() {
        int frames = B * 200;
        float[][] y = new float[2][frames];
        RoomStageEngine e = stereoEngine(true, HrtfFit.neutral(), false);
        for (int block = 0; block < frames / B; block++) {
            if (block == 50) { e.setHead(0f, HrtfFit.choose(1, 1, 2)); e.refreshHead(); }
            if (block == 100) { e.setHead(0f, HrtfFit.choose(1, 1, 0)); e.refreshHead(); }
            if (block == 150) { e.setHead(0f, HrtfFit.neutral()); e.refreshHead(); }
            float[] in = new float[2 * B], out = new float[2 * B];
            for (int n = 0; n < B; n++) {
                float v = (float) (.02 * Math.sin(2 * Math.PI * 1000 * (block * B + n) / 48000.0));
                in[2 * n] = in[2 * n + 1] = v;
            }
            e.process(in, B, out);
            for (int n = 0; n < B; n++) { y[0][block * B + n] = out[2 * n]; y[1][block * B + n] = out[2 * n + 1]; }
        }
        double hf = maxHfDbfs(y, B * 10, frames);
        check("FIT.transition", hf <= -70, String.format(Locale.US,
                "neutral -> quiet -> loud -> neutral fit changes: max >8 kHz energy %.1f dBFS (gate -70)", hf));
    }

    static void roleContract() {
        int[] five = DiscreteRenderer.roles(6), seven = DiscreteRenderer.roles(8), sixOne = DiscreteRenderer.roles(7);
        boolean order = Arrays.equals(five, new int[]{DiscreteRenderer.FL, DiscreteRenderer.FR, DiscreteRenderer.FC,
                DiscreteRenderer.LFE, DiscreteRenderer.BL, DiscreteRenderer.BR})
                && Arrays.equals(seven, new int[]{DiscreteRenderer.FL, DiscreteRenderer.FR, DiscreteRenderer.FC,
                DiscreteRenderer.LFE, DiscreteRenderer.BL, DiscreteRenderer.BR, DiscreteRenderer.SL, DiscreteRenderer.SR});
        // 0.13.4: Android's CHANNEL_OUT_6POINT1 is "same as 5.1 with the addition of the back center channel"
        // (AudioFormat, canonical position masks): FL FR FC LFE BL BR BC. This used to be {BC, SL, SR}, so a real
        // 6.1 file had its back pair rendered from behind and a side, and its back centre from the right side.
        boolean sixOneAndroid = Arrays.equals(sixOne, new int[]{DiscreteRenderer.FL, DiscreteRenderer.FR, DiscreteRenderer.FC,
                DiscreteRenderer.LFE, DiscreteRenderer.BL, DiscreteRenderer.BR, DiscreteRenderer.BC})
                && DiscreteRenderer.azimuth(DiscreteRenderer.BC, 7) == 180
                && DiscreteRenderer.azimuth(DiscreteRenderer.BL, 7) == 110
                && DiscreteRenderer.azimuth(DiscreteRenderer.BR, 7) == -110;
        boolean angles = DiscreteRenderer.azimuth(DiscreteRenderer.BL, 6) == 110
                && DiscreteRenderer.azimuth(DiscreteRenderer.BR, 6) == -110
                && DiscreteRenderer.azimuth(DiscreteRenderer.BL, 8) == 150
                && DiscreteRenderer.azimuth(DiscreteRenderer.BR, 8) == -150
                && DiscreteRenderer.azimuth(DiscreteRenderer.SL, 8) == 90
                && DiscreteRenderer.azimuth(DiscreteRenderer.SR, 8) == -90;
        AvrCalibration old = new AvrCalibration();
        old.load("SL 1.5 2.00; SR -2.5 3.00");
        boolean aliases = old.trimDb[4] == 1.5f && old.trimDb[5] == -2.5f
                && old.metres[4] == 2f && old.metres[5] == 3f
                && "BL".equals(AvrCalibration.NAMES[4]) && "BR".equals(AvrCalibration.NAMES[5]);
        check("ROUTE.roles", order && sixOneAndroid && angles && aliases,
                "5.1 = FL FR FC LFE BL BR at ±110°; 6.1 = FL FR FC LFE BL BR BC (Android mask, back pair ±110°, BC 180°); "
                        + "7.1 = FL FR FC LFE BL BR SL SR at back ±150°/side ±90°; legacy SL/SR calibration aliases load into the same slots");
    }

    static void routeLabels() {
        RoomStageEngine.Settings off = new RoomStageEngine.Settings(false, Scene.MOVIE_51, false, true,
                new DialogueClarity.Settings(false, .5f), new MasterDynamics.Settings(false, false, 0));
        RoomStageEngine e = new RoomStageEngine(data, off);
        e.configure(2);
        boolean stereoOff = e.layoutLabel().contains("spatial off") && !e.layoutLabel().contains("5.1-style");
        e.configure(6);
        boolean discreteOff = e.layoutLabel().contains("fold-down") && e.layoutLabel().contains("spatial off")
                && !e.layoutLabel().contains("discrete →");
        check("ROUTE.off-label", stereoOff && discreteOff,
                "disabled stereo and multichannel routes say dry/fold-down, not an active spatial layout: "
                        + e.layoutLabel());
    }

    static void protection() {
        // Worst case for the power-sum estimate: identical full-scale signal on every channel (coherent sum).
        double worst = 0; StringBuilder sb = new StringBuilder();
        for (int c : new int[]{6, 8}) for (int sig = 0; sig < 3; sig++) {
            int frames = B * 400; double[][] in = new double[c][frames];
            double[] x = sig == 0 ? noise(frames, 5, .35) : new double[frames];
            if (sig == 1) for (int n = 0; n < frames; n++) x[n] = Math.signum(Math.sin(2 * Math.PI * 60 * n / 48000.0)); // full-scale bass square
            if (sig == 2) for (int n = 0; n < frames; n++) x[n] = Math.sin(2 * Math.PI * 2500 * n / 48000.0);         // full-scale 2.5 kHz
            for (int ch = 0; ch < c; ch++) in[ch] = x;
            DiscreteRenderer.Processor p = new DiscreteRenderer.Processor(DiscreteRenderer.Bank.prepare(data, c, true, true, true), MasterDynamics.Settings.defaults(), new DialogueClarity.Settings(true, 1f));
            float[][] y = runDiscrete(p, in, frames); double pk = 0;
            for (float[] e : y) for (float v : e) { if (!Float.isFinite(v)) pk = 99; pk = Math.max(pk, Math.abs(v)); }
            worst = Math.max(worst, pk);
            sb.append(String.format(" %dch/%s: peak %.3f;", c, new String[]{"noise", "square", "2.5k"}[sig], pk));
        }
        check("PROTECT: coherent full-scale input on all channels (Top+Clarity ON, POWER estimate) never exceeds 0.13 ceiling .944, no NaN", worst <= .9441, sb.toString());
    }

    /** Content-aware discrete headroom: compare long steady-state windows, never same-block RMS across the FFT delay. */
    static double[][] contentInput(int c, boolean coherent, int frames) {
        double[][] in = new double[c][frames];
        Random r = new Random(42);
        for (int n = 0; n < frames; n++) for (int ch = 0; ch < c; ch++)
            in[ch][n] = coherent ? .05 * Math.sin(2 * Math.PI * 30 * n / 48000.0) : .05 * r.nextGaussian();
        return in;
    }

    static double renderedGain(double[][] in, float[][] y, int first) {
        double inputEnergy = 0, outputEnergy = 0;
        for (int n = first; n < in[0].length; n++) {
            for (double[] channel : in) inputEnergy += channel[n] * channel[n];
            for (int ear = 0; ear < 2; ear++) outputEnergy += y[ear][n] * (double) y[ear][n];
        }
        return inputEnergy == 0 ? 0 : Math.sqrt((outputEnergy / 2) / (inputEnergy / in.length));
    }

    static void contentHeadroom() {
        boolean ok = true;
        StringBuilder detail = new StringBuilder();
        for (int c : new int[]{6, 8}) for (boolean coherent : new boolean[]{true, false}) {
            int frames = B * 750; // four seconds; measure after one second of filter settling
            double[][] in = contentInput(c, coherent, frames);
            DiscreteRenderer.Bank bank = DiscreteRenderer.Bank.prepare(data, c, true, false, true);
            DiscreteRenderer.Processor raw = new DiscreteRenderer.Processor(bank, null, new DialogueClarity.Settings(false, .5f));
            float[][] rawY = runDiscrete(raw, in, frames);
            DiscreteRenderer.Processor p = new DiscreteRenderer.Processor(
                    DiscreteRenderer.Bank.prepare(data, c, true, false, true),
                    new MasterDynamics.Settings(false, false, 0), new DialogueClarity.Settings(false, .5f));
            p.corrected = true;
            runDiscrete(p, in, frames);
            double actual = renderedGain(in, rawY, 48000);
            boolean one;
            if (coherent) {
                one = p.lastEstimate >= actual * .95 && p.lastEstimate <= bank.chainPeak * 1.01
                        && p.lastEstimate > bank.powerPeak * 1.4;
            } else {
                one = Math.abs(p.lastEstimate - bank.powerPeak) < .001 && p.lastRealGain < bank.powerPeak;
            }
            ok &= one;
            detail.append(String.format(Locale.US, " %dch/%s actual %.3f told %.3f real %.3f power %.3f linear %.3f;",
                    c, coherent ? "coherent-30Hz" : "independent", actual, p.lastEstimate, p.lastRealGain,
                    bank.powerPeak, bank.chainPeak));
        }
        check("HEADROOM.content-aware: coherent low frequency is measured, independent content keeps the power estimate",
                ok, detail.toString());
    }

    static void contentHeadroomProtection() {
        boolean ok = true;
        StringBuilder detail = new StringBuilder();
        for (int c : new int[]{6, 8}) {
            int frames = B * 400;
            double[][] in = new double[c][frames];
            for (int ch = 0; ch < c; ch++) for (int n = 0; n < frames; n++)
                in[ch][n] = Math.signum(Math.sin(2 * Math.PI * 60 * n / 48000.0));
            DiscreteRenderer.Processor p = new DiscreteRenderer.Processor(
                    DiscreteRenderer.Bank.prepare(data, c, true, true, true), MasterDynamics.Settings.defaults(),
                    new DialogueClarity.Settings(true, 1f));
            p.corrected = true;
            float[][] y = runDiscrete(p, in, frames);
            double peak = 0;
            boolean finite = true;
            for (float[] ear : y) for (float v : ear) {
                if (!Float.isFinite(v)) finite = false;
                peak = Math.max(peak, Math.abs(v));
            }
            ok &= finite && peak <= .9441;
            detail.append(String.format(Locale.US, " %dch peak %.4f finite %s;", c, peak, finite));
        }
        check("HEADROOM.protection: corrected coherent bass remains finite and below the .944 ceiling", ok, detail.toString());
    }

    static void contentHeadroomState() {
        int frames = B * 200;
        double[][] in = contentInput(6, false, frames);
        DiscreteRenderer.Processor p = new DiscreteRenderer.Processor(
                DiscreteRenderer.Bank.prepare(data, 6, true, true, true), MasterDynamics.Settings.defaults(),
                new DialogueClarity.Settings(true, 1f));
        p.corrected = true;
        runDiscrete(p, in, frames);
        p.reset();
        DiscreteRenderer.Processor q = new DiscreteRenderer.Processor(
                DiscreteRenderer.Bank.prepare(data, 6, true, true, true), MasterDynamics.Settings.defaults(),
                new DialogueClarity.Settings(true, 1f));
        q.corrected = true;
        check("HEADROOM.reset: corrected processor equals a fresh current-bank processor",
                Arrays.deepEquals(runDiscrete(p, in, frames), runDiscrete(q, in, frames)), "");
    }

    static void contentHeadroomChunk() {
        int frames = 48000 * 2 + 77, c = 6;
        Random r = new Random(7);
        float[] in = new float[frames * c];
        for (int i = 0; i < in.length; i++) in[i] = (float) (r.nextGaussian() * .05);
        RoomStageEngine.Settings s = RoomStageEngine.Settings.defaults();
        s.correctedDiscrete = true;
        RoomStageEngine whole = new RoomStageEngine(data, s), chunked = new RoomStageEngine(data, s);
        whole.configure(c); chunked.configure(c);
        float[] a = new float[frames * 2], b = new float[frames * 2];
        int wa = whole.process(in, frames, a);
        float[] tail = new float[512];
        int drained = whole.drain(tail);
        System.arraycopy(tail, 0, a, wa * 2, drained * 2);
        wa += drained;
        int wb = 0, pos = 0;
        Random chunks = new Random(19);
        float[] part = new float[4096 * c], tmp = new float[2 * (4096 + B)];
        while (pos < frames) {
            int n = Math.min(1 + chunks.nextInt(4096), frames - pos);
            System.arraycopy(in, pos * c, part, 0, n * c);
            int w = chunked.process(part, n, tmp);
            System.arraycopy(tmp, 0, b, wb * 2, w * 2);
            wb += w; pos += n;
        }
        drained = chunked.drain(tail);
        System.arraycopy(tail, 0, b, wb * 2, drained * 2);
        wb += drained;
        check("HEADROOM.chunking: corrected engine output is independent of random input chunk sizes",
                wa == frames && wb == frames && Arrays.equals(a, b), "frames " + wa + "/" + wb);
    }

    static void contentHeadroomEngine() {
        RoomStageEngine.Settings s = RoomStageEngine.Settings.defaults();
        boolean defaultOff = !s.correctedDiscrete;
        s.correctedDiscrete = true;
        RoomStageEngine e = new RoomStageEngine(data, s);
        e.configure(6);
        boolean configured = e.discreteRenderer() != null && e.discreteRenderer().corrected;
        int frames = B * 20;
        float[] tone = new float[frames * 6], rendered = new float[frames * 2];
        for (int n = 0; n < frames; n++) for (int ch = 0; ch < 6; ch++)
            tone[n * 6 + ch] = (float) (.05 * Math.sin(2 * Math.PI * 30 * n / 48000.0));
        int written = e.process(tone, frames, rendered);
        float power = DiscreteRenderer.Bank.prepare(data, 6, true, false, true).powerPeak;
        float liveEstimate = e.discreteRenderer().lastEstimate;
        boolean live = written == frames && liveEstimate > power;
        e.setDynamics(new MasterDynamics.Settings(false, false, 0));
        boolean preserved = e.settings().correctedDiscrete && e.discreteRenderer().corrected;
        s.correctedDiscrete = false;
        e.setSettings(s);
        boolean cleared = !e.settings().correctedDiscrete && !e.discreteRenderer().corrected;
        check("HEADROOM.engine-setting: opt-in default, live configure, dynamics preservation and clear",
                defaultOff && configured && live && preserved && cleared,
                String.format(Locale.US, "live coherent estimate %.3f vs power %.3f", liveEstimate, power));
    }

    static void allocationAndCpu() {
        com.sun.management.ThreadMXBean mx = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        long tid = Thread.currentThread().getId();
        StringBuilder sb = new StringBuilder(); boolean noAlloc = true;
        Random r = new Random(1);
        for (int c : new int[]{2, 6, 8}) {
            RoomStageEngine.Settings s = new RoomStageEngine.Settings(true, Scene.MOVIE_51, true, true, new DialogueClarity.Settings(true, 1f), MasterDynamics.Settings.defaults());
            RoomStageEngine e = new RoomStageEngine(data, s); e.configure(c);
            float[][] pre = new float[32][c * B]; for (float[] x : pre) for (int i = 0; i < x.length; i++) x[i] = (float) (r.nextGaussian() * .05);
            float[] out = new float[2 * B];
            for (int k = 0; k < 4000; k++) e.process(pre[k & 31], B, out); // warm-up / JIT
            double best = 1e9;
            for (int round = 0; round < 5; round++) {
                long a0 = mx.getThreadAllocatedBytes(tid), t0 = System.nanoTime();
                for (int k = 0; k < 4000; k++) e.process(pre[k & 31], B, out);
                long dt = System.nanoTime() - t0, al = mx.getThreadAllocatedBytes(tid) - a0;
                best = Math.min(best, dt / 1000.0 / 4000);
                if (round >= 2 && al > 1024) noAlloc = false;
                if (round == 4) sb.append(String.format(" %dch: %.1f us/block (%.0fx realtime), alloc %d B;", c, best, 5333.3 / best, al));
            }
        }
        check("RT.no-allocation in steady-state processing (Top+Clarity+dynamics ON)", noAlloc, sb.toString());
        System.out.println("INFO CPU host JVM (not Android):" + sb);
    }

    static void headroomTable() {
        StringBuilder sb = new StringBuilder();
        for (int c : new int[]{1, 3, 4, 5, 6, 7, 8}) {
            DiscreteRenderer.Bank b = DiscreteRenderer.Bank.prepare(data, c, true, false, true);
            double pre = Math.min(1, .90 / Math.max(.90, b.chainPeak));
            sb.append(String.format(" %s: chainPeak %.2f -> pre-attenuation %.1f dB;", DiscreteRenderer.layoutName(c), b.chainPeak, 20 * Math.log10(pre)));
        }
        Scene s = Scene.movie(Scene.MOVIE_51); Binaural.Bank st = Binaural.Bank.prepare(data, s);
        sb.append(String.format(" [0.13 stereo 5.1-style: chainPeak %.2f -> %.1f dB]", st.chainPeak, 20 * Math.log10(Math.min(1, .9 / Math.max(.9, st.chainPeak)))));
        System.out.println("INFO HEADROOM (0.13 linear worst-case convention):" + sb);
    }
}
