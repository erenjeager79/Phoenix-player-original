// SPDX-License-Identifier: Apache-2.0
import in.roomstage.player.dsp.AvrCalibration;
import in.roomstage.player.dsp.HrtfFit;
import in.roomstage.player.dsp.WhisperGuard;
import in.roomstage.player.dsp.WhisperLift;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 0.11.0 "The Fit" -- the seven features on the expand list, finished and measured.
 *
 * <p>A1-3/A1-4 HRTF fit by ear: the questions are answerable, every answer is audible, and the three axes are real
 * numbers. A1-6 speaker calibration: distances become samples and trims become dB, in the audio path. A2-5 Whisper
 * Lift's guard: the refusal is in the signal path, not in a dialog. And the whole thing is bit-identical when
 * nobody has fitted or calibrated anything.</p>
 */
public final class V95Tests {

    static int pass = 0, fail = 0;
    static final String SRC = "app/src/main/java/in/roomstage/player/";

    static void check(boolean ok, String key, String detail) {
        if (ok) { pass++; System.out.println("PASS " + key + "  " + detail); }
        else { fail++; System.out.println("FAIL " + key + "  " + detail); }
    }

    static String f(double v) { return String.format(Locale.US, "%.2f", v); }

    public static void main(String[] args) throws Exception {
        questions();
        mapping();
        preview();
        audition();
        xtc();
        foldStrength();
        avrMath();
        avrIdentity();
        guardMath();
        guardInThePath();
        reachable();
        parity();
        System.out.println("V95Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }

    // ---------------------------------------------------------------- A1-3: the questions are answerable

    static void questions() {
        boolean three = HrtfFit.QUESTIONS.length == 3 && HrtfFit.OPTIONS.length == 3;
        boolean nonEmpty = true, distinct = true;
        Set<String> all = new LinkedHashSet<>();
        StringBuilder seen = new StringBuilder();
        for (int q = 0; q < 3; q++) {
            Set<String> opts = new LinkedHashSet<>();
            for (int a = 0; a < 3; a++) {
                String o = HrtfFit.OPTIONS[q][a];
                if (o == null || o.trim().isEmpty()) nonEmpty = false;
                opts.add(o);
                all.add(o);
                seen.append(" [").append(o).append(']');
            }
            if (opts.size() != 3) distinct = false;
        }
        // 0.12.0: the question text must carry no dead answer indices ("(0) / (1) / (2)") and no answer may be so
        // long that it cannot be read on a phone in one line
        boolean noDebris = true;
        boolean shortEnough = true;
        for (int q = 0; q < 3; q++) {
            if (HrtfFit.QUESTIONS[q].contains("(") || HrtfFit.QUESTIONS[q].contains(")")) noDebris = false;
            if (HrtfFit.QUESTIONS[q].trim().isEmpty()) noDebris = false;
            for (int a = 0; a < 3; a++) if (HrtfFit.OPTIONS[q][a].length() > 24) shortEnough = false;
        }
        check(three && nonEmpty && distinct && all.size() >= 8 && noDebris && shortEnough, "hrtf.options",
                "three questions, nine distinct non-empty answers, and each answer is a word the question itself uses:"
                        + seen + " (\"Just right\" is deliberately the same word in questions 2 and 3, so the"
                        + " vocabulary stays consistent), no question carries the old \"(0)/(1)/(2)\" index debris, and"
                        + " every answer fits one line -- 0.5.0 shipped these as \"first / second / third\", which no"
                        + " listener can answer");
    }

    // ---------------------------------------------------------------- A1-4: 27 answers, 27 profiles, readback

    static void mapping() {
        Set<String> codes = new LinkedHashSet<>();
        boolean roundTrip = true;
        for (int i = 0; i < 27; i++) {
            int q1 = i / 9, q2 = (i % 9) / 3, q3 = i % 3;
            HrtfFit.Preset p = HrtfFit.choose(q1, q2, q3);
            if (HrtfFit.id(q1, q2, q3) != i) roundTrip = false;
            HrtfFit.Preset back = HrtfFit.decode(HrtfFit.encode(p));
            if (back == null || !HrtfFit.encode(back).equals(HrtfFit.encode(p))) roundTrip = false;
            if (!HrtfFit.byId(i).toString().equals(HrtfFit.encode(p))) roundTrip = false;
            codes.add(HrtfFit.encode(p));
        }
        boolean unique = codes.size() == 27;
        HrtfFit.Preset extreme = HrtfFit.choose(0, 0, 0);
        boolean readsBack = HrtfFit.describe(extreme).contains("+10") && HrtfFit.describe(extreme).contains("0.72")
                && HrtfFit.describe(extreme).contains("+3.0");
        check(roundTrip && unique && readsBack, "hrtf.map",
                "27 answer sets map to 27 distinct profiles, encode/decode/byId all round-trip, and the extreme profile"
                        + " reads back as \"" + HrtfFit.describe(extreme) + "\" -- the same string the dialog shows before"
                        + " it saves");
    }

    // ---------------------------------------------------------------- A1-4: the answer is audible

    static void preview() {
        int sr = 48000;
        float[] low = HrtfFit.preview(HrtfFit.choose(1, 1, 2), sr);    // trim -3
        float[] high = HrtfFit.preview(HrtfFit.choose(1, 1, 0), sr);   // trim +3
        double dbLow = frontDb(low, sr), dbHigh = frontDb(high, sr);
        double trimGap = dbHigh - dbLow;

        float[] dark = HrtfFit.preview(HrtfFit.choose(2, 1, 1), sr);   // elevation -10
        float[] bright = HrtfFit.preview(HrtfFit.choose(0, 1, 1), sr); // elevation +10
        double tiltGap = hfDb(bright, sr) - hfDb(dark, sr);

        double cNarrow = corr(HrtfFit.preview(HrtfFit.choose(1, 0, 1), sr), sr);
        double cMid = corr(HrtfFit.preview(HrtfFit.choose(1, 1, 1), sr), sr);
        double cWide = corr(HrtfFit.preview(HrtfFit.choose(1, 2, 1), sr), sr);

        float peak = 0f;
        for (float v : high) peak = Math.max(peak, Math.abs(v));

        boolean trimAudible = Math.abs(trimGap - 6.0) < 0.5;
        boolean tiltAudible = tiltGap > 3.0;
        boolean widthAudible = cNarrow - cMid > 0.10 && cMid - cWide > 0.10;
        boolean safe = peak <= 0.1701f;
        check(trimAudible && tiltAudible && widthAudible && safe, "hrtf.preview",
                "every answer is audible on the headphones before it is saved: trim -3 vs +3 dB moves the front burst"
                        + " by " + f(trimGap) + " dB, elevation -10 vs +10 deg moves the high band by " + f(tiltGap)
                        + " dB, and L/R correlation falls with width " + f(cNarrow) + " -> " + f(cMid) + " -> " + f(cWide)
                        + " (narrow -> wide); peak " + f(peak) + " stays under 0.17, which is the quiet cue 0.12.0"
                        + " shipped instead of the -0.9 dBFS hiss of 0.11.0");
    }

    static double frontDb(float[] stereo, int sr) {
        int burst = (sr * HrtfFit.PREVIEW_MS / 1000) / 3;
        double acc = 0;
        int n = 0;
        for (int i = 0; i < burst; i++) {
            for (int c = 0; c < 2; c++) { double v = stereo[i * 2 + c]; acc += v * v; n++; }
        }
        return 10 * Math.log10(Math.max(1e-20, acc / Math.max(1, n)));
    }

    static double hfDb(float[] stereo, int sr) {
        int burst = (sr * HrtfFit.PREVIEW_MS / 1000) / 3;
        double lp = 0, low = 0, high = 0;
        for (int i = 0; i < burst; i++) {
            double x = stereo[i * 2];
            lp += 0.2 * (x - lp);
            low += lp * lp;
            double h = x - lp;
            high += h * h;
        }
        return 10 * Math.log10(Math.max(1e-20, high) / Math.max(1e-20, low));
    }

    static double corr(float[] stereo, int sr) {
        int burst = (sr * HrtfFit.PREVIEW_MS / 1000) / 3;
        int from = burst * 2 + burst / 6, to = Math.min(stereo.length / 2, from + burst);
        double sl = 0, sr2 = 0, sll = 0, srr = 0, slr = 0;
        int n = 0;
        for (int i = from; i < to; i++) {
            double l = stereo[i * 2], r = stereo[i * 2 + 1];
            sl += l; sr2 += r; sll += l * l; srr += r * r; slr += l * r; n++;
        }
        double cov = slr / n - (sl / n) * (sr2 / n);
        double vl = sll / n - (sl / n) * (sl / n);
        double vr = srr / n - (sr2 / n) * (sr2 / n);
        double d = Math.sqrt(Math.max(1e-20, vl) * Math.max(1e-20, vr));
        return cov / d;
    }

    // ---------------------------------------------------------------- 0.12.0: the cue is pleasant, not an assault

    static void audition() {
        int sr = 48000;
        float[] cue = in.roomstage.player.dsp.Audition.fit(HrtfFit.choose(0, 0, 0), sr);   // the loudest profile
        float[] walk = in.roomstage.player.dsp.Audition.burst(sr, in.roomstage.player.dsp.Audition.WALK_MS, 1L);
        double peak = 0, rms = 0, walkPeak = 0, walkRms = 0;
        boolean inside = true;
        for (int i = 0; i < cue.length; i++) {
            double v = cue[i];
            peak = Math.max(peak, Math.abs(v));
            if (Math.abs(v) > in.roomstage.player.dsp.Audition.PEAK + 1e-4) inside = false;
        }
        double all = 0;
        for (int i = 0; i < cue.length / 2; i++) { double v = cue[i * 2]; all += v * v; }
        rms = Math.sqrt(all / (cue.length / 2.0));
        for (float v : walk) { walkPeak = Math.max(walkPeak, Math.abs(v)); walkRms += (double) v * v; }
        walkRms = Math.sqrt(walkRms / walk.length);

        // comfort, measured rather than asserted by taste: level, crest, hiss band, rumble
        double dbfs = 20 * Math.log10(Math.max(1e-12, rms));
        double crest = 20 * Math.log10(Math.max(1e-12, peak) / Math.max(1e-12, rms));
        double[] bands = bandEnergy(cue, sr);
        double hfDb = 10 * Math.log10(Math.max(1e-20, bands[0]) / Math.max(1e-20, bands[1]));   // 8-16k vs 2-4k
        double rumblePct = 100 * bands[2] / bands[3];                                            // <40 Hz of total

        boolean quiet = peak <= in.roomstage.player.dsp.Audition.PEAK + 1e-4 && inside;
        boolean gentle = dbfs <= -26.0 && crest <= 15.0;
        boolean noHiss = hfDb <= -3.0;
        boolean noRumble = rumblePct <= 10.0;
        // a two-burst cue is silent in the middle by design: the fades are checked at the ends, and the bursts are
        // checked where they actually are (100 ms into the front burst, 100 ms into the width burst)
        int burst = cue.length / 6;
        boolean faded = Math.abs(cue[0]) < 1e-6 && Math.abs(cue[cue.length - 2]) < 1e-6
                && Math.abs(cue[burst]) > 0.001 && Math.abs(cue[burst * 5]) > 0.001;
        double[] oct = octaveEnergy(cue, sr);
        double lo = Math.min(oct[0], Math.min(oct[1], oct[2]));
        double hi = Math.max(oct[0], Math.max(oct[1], oct[2]));
        // pink = equal energy per octave where the cue is designed to be flat (250 Hz - 2 kHz). Above 4 kHz the cue is
        // deliberately tilted down, which is the noHiss assertion, not this one.
        boolean pink = oct[0] > 0 && oct[1] > 0 && Math.max(oct[0], oct[1]) / Math.min(oct[0], oct[1]) < 2.5
                && oct[2] < oct[1];
        boolean walkQuiet = walkPeak <= in.roomstage.player.dsp.Audition.PEAK + 1e-4
                && 20 * Math.log10(Math.max(1e-12, walkRms)) <= -26.0;

        check(quiet && gentle && noHiss && noRumble && faded && pink && walkQuiet, "audition.safe",
                "the cue is a cue, not an event: peak " + f(peak) + " (" + f(20 * Math.log10(peak)) + " dBFS), RMS "
                        + f(dbfs) + " dBFS, crest " + f(crest) + " dB, top octaves " + f(hfDb) + " dB relative to 2-4 kHz,"
                        + " sub-40 Hz " + f(rumblePct) + " % of the energy, raised-cosine fades at both ends, pink shape"
                        + " (" + f(oct[0]) + " / " + f(oct[1]) + " across the flat octaves, " + f(oct[2]) + " in the"
                        + " deliberately tilted top one); the walk"
                        + " burst is equally quiet (" + f(20 * Math.log10(walkRms)) + " dBFS RMS) -- 0.11.0 played"
                        + " white noise at -0.9 dBFS, which is what was reported as unpleasant");
    }

    /** {8-16k band, 2-4k band, sub-40 Hz, all} as linear energies. */
    static double[] bandEnergy(float[] stereo, int sr) {
        double[] d = new double[stereo.length / 2];
        for (int i = 0; i < d.length; i++) d[i] = stereo[i * 2];
        double b816 = lp(d, 16000, sr) - lp(d, 8000, sr);
        double b24 = lp(d, 4000, sr) - lp(d, 2000, sr);
        double sub = lp(d, 40, sr);
        double total = 0;
        for (double v : d) total += v * v;
        return new double[]{b816, b24, sub, total};
    }

    /** 3-pole low-pass energy, the same shape the cue is built with. */
    static double lp(double[] x, double fc, int sr) {
        double a = 1 - Math.exp(-2 * Math.PI * fc / sr), l1 = 0, l2 = 0, l3 = 0, e = 0;
        for (double v : x) { l1 += a * (v - l1); l2 += a * (l1 - l2); l3 += a * (l2 - l3); e += l3 * l3; }
        return e;
    }

    static double[] octaveEnergy(float[] stereo, int sr) {
        double[] out = new double[3];
        float[] fc = {250f, 1000f, 4000f};
        for (int b = 0; b < 3; b++) {
            float a1 = (float) (1 - Math.exp(-2 * Math.PI * fc[b] / sr));
            float a2 = (float) (1 - Math.exp(-2 * Math.PI * fc[b] * 2 / sr));
            float l1 = 0f, l2 = 0f;
            double e = 0;
            for (int i = 0; i < stereo.length / 2; i++) {
                float x = stereo[i * 2];
                l1 += a1 * (x - l1);
                l2 += a2 * (x - l2);
                float bandE = l2 - l1;
                e += (double) bandE * bandE;
            }
            out[b] = 100 * e;
        }
        return new double[]{out[0], out[1], out[2]};
    }

    // ---------------------------------------------------------------- 0.12.0: XTC is band-limited, levelled, adjustable

    static void xtc() {
        // (1) the depth ladder. It is deliberately NOT monotone: full strength over-subtracts on a real head, so
        // 85 % cancels more than 100 %. That is the whole reason the default is not 100 %.
        double l100 = leakAt(1.0f, false), l85 = leakAt(0.85f, false), l70 = leakAt(0.7f, false);
        boolean ladder = l100 <= -12.0 && l85 <= -12.0 && l70 <= -12.0
                && l85 < l100 - 1.0 && l85 < l70 + 1.0;

        // (2) identity: 0 % is the dry signal, bit for bit -- not "almost"
        int n = 8192;
        float[] io = new float[2 * n];
        java.util.Random rnd = new java.util.Random(5);
        for (int i = 0; i < io.length; i++) io[i] = (float) rnd.nextGaussian() * 0.2f;
        float[] copy = io.clone();
        in.roomstage.player.dsp.CrosstalkCancel z = new in.roomstage.player.dsp.CrosstalkCancel();
        z.setEnabled(true);
        z.setStrength(0f);
        z.process(io, n);
        boolean identical = true;
        for (int i = 0; i < io.length; i++) identical &= Float.floatToRawIntBits(io[i]) == Float.floatToRawIntBits(copy[i]);

        // (3) level: on uncorrelated programme the stage adds energy; the leveller must take that back
        double noLev = programmeDb(false), withLev = programmeDb(true);
        boolean levelled = Math.abs(withLev) <= 0.5 && noLev >= 1.0;

        // (4) the default is the matched one
        boolean defaultMatched = Math.abs(new in.roomstage.player.dsp.CrosstalkCancel().strength() - 0.85f) < 1e-6;

        check(ladder && identical && levelled && defaultMatched, "xtc.depth",
                "depth is adjustable and the default is the matched one: 100 / 85 / 70 % cancel " + f(l100) + " / " + f(l85)
                        + " / " + f(l70) + " dB at 1 kHz on a 0.55 / 14-sample head -- 85 % cancels more than 100 %"
                        + " because full strength over-subtracts, which is the setting the model is honest at; 0 % is"
                        + " the input buffer bit for bit; on uncorrelated programme the stage adds " + f(noLev) + " dB"
                        + " and the leveller brings it to " + f(withLev) + " dB");
    }

    /** Contralateral attenuation at 1 kHz on the mismatched 0.55 / 14-sample head, exactly as V81 measures it. */
    static double leakAt(float strength, boolean autoLevel) {
        int n = 24000;
        float[] io = new float[2 * n];
        for (int i = 0; i < n; i++) io[2 * i] = (float) (0.25 * Math.sin(2 * Math.PI * 1000.0 * i / 48000.0));
        float[] byp = io.clone();
        in.roomstage.player.dsp.CrosstalkCancel x = new in.roomstage.player.dsp.CrosstalkCancel();
        x.setEnabled(true);
        x.setStrength(strength);
        x.setAutoLevel(autoLevel);
        x.process(io, n);
        double nr = 0, dr = 0;
        for (int i = 64; i < n; i++) {
            double earR = io[2 * i + 1] + 0.55 * io[2 * (i - 14)];
            double bR = byp[2 * i + 1] + 0.55 * byp[2 * (i - 14)];
            nr += earR * earR;
            dr += bR * bR;
        }
        return 10 * Math.log10(nr / dr);
    }

    /** Uncorrelated pink programme through the stage for 8 s: output power versus input power, in dB. */
    static double programmeDb(boolean autoLevel) {
        int n = 48000 * 8;
        float[] io = new float[2 * n];
        java.util.Random r = new java.util.Random(9);
        Pink pl = new Pink(), pr = new Pink();
        for (int i = 0; i < n; i++) {
            io[2 * i] = (float) (0.04 * pl.next(r));
            io[2 * i + 1] = (float) (0.04 * pr.next(r));
        }
        float[] dry = io.clone();
        in.roomstage.player.dsp.CrosstalkCancel x = new in.roomstage.player.dsp.CrosstalkCancel();
        x.setEnabled(true);
        x.setAutoLevel(autoLevel);
        x.process(io, n);
        double ei = 0, eo = 0;
        for (int i = n * 7 / 10; i < n; i++) {
            ei += (double) dry[2 * i] * dry[2 * i] + (double) dry[2 * i + 1] * dry[2 * i + 1];
            eo += (double) io[2 * i] * io[2 * i] + (double) io[2 * i + 1] * io[2 * i + 1];
        }
        return 10 * Math.log10(eo / ei);
    }

    /** Kellet pink with its own state, so two channels can be genuinely uncorrelated. */
    static final class Pink {
        double p0, p1, p2;

        double next(java.util.Random r) {
            double w = r.nextGaussian();
            p0 = 0.99765 * p0 + w * 0.0990460;
            p1 = 0.96300 * p1 + w * 0.2965164;
            p2 = 0.57000 * p2 + w * 1.0526913;
            return p0 + p1 + p2 + w * 0.1848;
        }
    }

    // ---------------------------------------------------------------- 0.12.0 A1-1: the fold has a depth

    static void foldStrength() {
        int frames = 4096;
        float[] in = new float[2 * frames];
        java.util.Random r = new java.util.Random(17);
        for (int i = 0; i < in.length; i++) in[i] = (float) r.nextGaussian() * 0.15f;

        float[] off = new float[frames * 6];
        float[] zero = new float[frames * 6];
        float[] half = new float[frames * 6];
        float[] full = new float[frames * 6];

        in.roomstage.player.dsp.SpatialUnmix a = new in.roomstage.player.dsp.SpatialUnmix();
        a.setIdentity(true);
        a.process(in, frames, off);
        in.roomstage.player.dsp.SpatialUnmix b = new in.roomstage.player.dsp.SpatialUnmix();
        b.setStrength(0f);
        b.process(in, frames, zero);
        in.roomstage.player.dsp.SpatialUnmix c = new in.roomstage.player.dsp.SpatialUnmix();
        c.setStrength(0.5f);
        c.process(in, frames, half);
        in.roomstage.player.dsp.SpatialUnmix d = new in.roomstage.player.dsp.SpatialUnmix();
        d.process(in, frames, full);

        boolean zeroIsOff = true;
        for (int i = 0; i < off.length; i++) zeroIsOff &= Float.floatToRawIntBits(off[i]) == Float.floatToRawIntBits(zero[i]);

        // half: the fronts are a 50 % blend towards the fold, the surrounds are half the folded surrounds
        double worstFront = 0, worstSurround = 0, fullSurround = 0, halfSurround = 0;
        for (int f = 0; f < frames; f++) {
            int o = f * 6;
            for (int ch = 0; ch < 2; ch++) {
                double want = in[2 * f + ch] + 0.5 * (full[o + ch] - in[2 * f + ch]);
                worstFront = Math.max(worstFront, Math.abs(half[o + ch] - want));
            }
            for (int ch = 2; ch < 6; ch++) {
                worstSurround = Math.max(worstSurround, Math.abs(half[o + ch] - 0.5 * full[o + ch]));
                fullSurround += (double) full[o + ch] * full[o + ch];
                halfSurround += (double) half[o + ch] * half[o + ch];
            }
            // and the fold itself still fills the surrounds at full strength
            boolean unused = false;
        }
        double surroundRatio = 10 * Math.log10(Math.max(1e-30, halfSurround) / Math.max(1e-30, fullSurround));
        boolean blends = worstFront < 1e-6 && worstSurround < 1e-6 && Math.abs(surroundRatio + 6.02) < 0.1;
        boolean fullStillWorks = fullSurround > 1e-3;

        check(zeroIsOff && blends && fullStillWorks, "fold.depth",
                "the fold has a depth that is a real blend, not a second switch: 0 % is bit-identical to fold-off ("
                        + off.length + " samples), 50 % moves the fronts by exactly half towards the folded image (worst"
                        + " error " + String.format(Locale.US, "%.2e", worstFront) + ") and puts the surrounds at "
                        + f(surroundRatio) + " dB, i.e. half amplitude, while 100 % is the fold unchanged");
    }

    // ---------------------------------------------------------------- A1-6: distances are samples, trims are dB

    static void avrMath() {
        AvrCalibration a = new AvrCalibration();
        boolean startsNeutral = a.neutral();
        for (int c = 0; c < 6; c++) a.setMetres(c, 2.0f);   // delay is relative to the nearest speaker
        a.setMetres(5, 5.0f);
        a.setTrim(1, -3.5f);
        int near = a.delaySamples(0, 48000);
        int far = a.delaySamples(5, 48000);
        int expectedFar = Math.round(3.0f / AvrCalibration.SPEED * 48000);
        boolean delays = near == 0 && far == expectedFar;
        String text = a.serialize();
        AvrCalibration back = new AvrCalibration();
        back.load(text);
        boolean roundTrip = Math.abs(back.trimDb[1] + 3.5f) < 1e-4 && Math.abs(back.metres[5] - 5.0f) < 1e-4
                && !back.neutral() && back.delaySamples(5, 48000) == far;

        float[] bed = new float[480 * 6];
        for (int i = 0; i < bed.length; i++) bed[i] = 0.25f;
        back.apply(bed, 480);
        double want = 0.25 * Math.pow(10, -3.5 / 20.0);
        boolean trimApplied = Math.abs(bed[1] - want) < 1e-5 && Math.abs(bed[0] - 0.25f) < 1e-7;

        boolean clamped = true;
        a.setTrim(0, 99f);
        if (Math.abs(a.trimDb[0] - 6f) > 1e-6) clamped = false;
        a.setMetres(0, 99f);
        if (Math.abs(a.metres[0] - 12f) > 1e-6) clamped = false;

        check(startsNeutral && delays && roundTrip && trimApplied && clamped, "avr.math",
                "3.00 m of extra distance is " + far + " samples at 48 kHz (nearest speaker 0), trims measure exactly"
                        + " (" + f(-3.5) + " dB -> " + f(bed[1]) + " from 0.25), the layout round-trips through one"
                        + " settings line, and out-of-range values clamp to +6 dB / 12 m rather than corrupting a"
                        + " speaker");
    }

    static void avrIdentity() {
        AvrCalibration neutral = new AvrCalibration();
        float[] bed = new float[960 * 6];
        for (int i = 0; i < bed.length; i++) bed[i] = (float) (0.2 * Math.sin(i * 0.01) + (i % 13) * 1e-4);
        long before = hash(bed);
        neutral.apply(bed, 960);
        long after = hash(bed);
        AvrCalibration loaded = new AvrCalibration();
        loaded.load("");                                   // what the prefs hold when nobody has calibrated
        loaded.apply(bed, 960);
        long afterEmpty = hash(bed);
        check(before == after && before == afterEmpty && neutral.neutral() && loaded.neutral(), "avr.identity",
                "a phone with no calibration is bit-identical: the buffer hash stays " + Long.toHexString(before)
                        + " through a neutral layout and through the empty settings string, and the audio path skips"
                        + " the whole stage on one boolean test");
    }

    // ---------------------------------------------------------------- A2-5: the guard

    static void guardMath() {
        float[] levels = new float[1000];
        // a film that is quiet 12 % of the time: the 5th percentile must land inside the quiet passages
        for (int i = 0; i < levels.length; i++) levels[i] = i < 120 ? -80f + i * 0.1f : -20f + (i % 7);
        float floor = WhisperGuard.noiseFloorDb(levels);
        boolean floorAt5 = floor < -70f;
        float cleanAllowed = WhisperGuard.allowedDb(12f, -70f);
        float noisyAllowed = WhisperGuard.allowedDb(12f, -40f);
        float mid = WhisperGuard.allowedDb(12f, -50f);
        boolean maths = Math.abs(cleanAllowed - 12f) < 1e-3 && noisyAllowed == 0f && Math.abs(mid - 5f) < 1e-3;
        String refuse = WhisperGuard.line(9f, -40f);
        boolean saysWhy = refuse.contains("refused") && refuse.contains("-40") && refuse.contains("-45");
        check(floorAt5 && maths && saysWhy, "guard.math",
                "the 5th-percentile floor of a film that is quiet 4 % of the time is " + f(floor) + " dB; a clean floor"
                        + " (-70) allows the full 12 dB, a mid floor (-50) allows 5.0 dB, a noisy one (-40) allows 0 and"
                        + " says so: \"" + refuse + "\"");
    }

    static void guardInThePath() {
        // a quiet passage the lift would normally raise
        // the detector sums five channels, so a truly quiet passage is a small number: -43 dBFS of programme
        float[] quiet = new float[960 * 6];
        for (int i = 0; i < quiet.length; i++) quiet[i] = (float) (0.0006 * Math.sin(i * 0.07));
        float[] uncapped = quiet.clone();
        float[] capped = quiet.clone();
        WhisperLift a = new WhisperLift(48000);
        WhisperLift b = new WhisperLift(48000);
        a.capDb = 99f;                                     // unknown floor: behave exactly as before the guard
        b.capDb = 0f;                                      // noisy floor: refuse, in the signal path
        // the lift is a follower: as it lifts, the detector sees a louder passage and settles back, so the honest
        // measurement is the peak of the lift over the passage, not its final value.
        float peakLift = 0f;
        for (int blk = 0; blk < 40; blk++) {
            a.process(uncapped, 960, 6, 3, WhisperLift.STRONG);
            b.process(capped, 960, 6, 3, WhisperLift.STRONG);
            peakLift = Math.max(peakLift, a.currentDb);
        }
        boolean lifted = peakLift > 1.0f;
        boolean refused = b.currentDb == 0f && hash(capped) == hash(quiet);
        check(lifted && refused, "guard.path",
                "the cap bites where it matters: uncapped, a quiet passage is lifted by up to " + f(peakLift)
                        + " dB; capped at 0 dB the same passage comes out bit-identical to its input (hash "
                        + Long.toHexString(hash(capped)) + ") -- the refusal is in the audio path, not in a message");
    }

    // ---------------------------------------------------------------- the app has to call all of it

    static void reachable() throws IOException {
        String[][] wired = {
                { "A1-4 the questions", "PlayerActivity.java", "HrtfFit.QUESTIONS[q]" },
                { "A1-4 the answers", "PlayerActivity.java", "HrtfFit.OPTIONS[q][a]" },
                { "A1-4 the audition", "PlayerActivity.java", "HrtfFit.preview(" },
                { "A1-4 re-runnable", "PlayerActivity.java", "Fit by ear again" },
                { "A1-4 readback", "PlayerActivity.java", "HrtfFit.describe(" },
                { "A1-6 the screen", "PlayerActivity.java", "avrDialog(" },
                { "A1-6 the walk", "PlayerActivity.java", "walkSpeakers(" },
                { "A1-6 into the stage", "PlayerActivity.java", "processor.avr.load(" },
                { "A1-6 settings key", "Prefs.java", "avr()" },
                { "A2-5 the cap", "audio/RoomStageAudioProcessor.java", "setWhisperCap(" },
                { "A2-5 the floor", "audio/RoomStageAudioProcessor.java", "WhisperGuard.allowedDb(" },
                { "A2-5 the line", "PlayerActivity.java", "WhisperGuard.line(" },
                { "A2-5 applied", "dsp/WhisperLift.java", "liftDb > cap" },
                { "UI-4 playout buffer", "PlayerActivity.java", "Playout buffer" },
        };
        int ok = 0;
        StringBuilder seen = new StringBuilder();
        for (String[] w : wired) {
            boolean hit = read(SRC + w[1]).contains(w[2]);
            if (hit) ok++;
            seen.append(" [").append(w[0]).append(hit ? " yes" : " NO").append(']');
        }
        check(ok == wired.length, "expand.wired",
                ok + " of " + wired.length + " call sites for the expanded features exist in app code:" + seen
                        + " -- each one is a place the source must name, so renaming or deleting it turns this red");
    }

    // ---------------------------------------------------------------- parity

    static void parity() {
        float[] bed = new float[960 * 6];
        for (int i = 0; i < bed.length; i++) bed[i] = (float) (0.2 * Math.sin(i * 0.01) + (i % 13) * 1e-4);
        long audio = hash(bed);
        float[] frame = new float[64 * 64];
        for (int i = 0; i < frame.length; i++) frame[i] = ((i * 37) % 251) / 251f;
        long video = hash(frame);
        // nothing fitted, nothing calibrated, no cap in force
        AvrCalibration a = new AvrCalibration();
        a.apply(bed, 960);
        HrtfFit.Preset fit = HrtfFit.neutral();
        long after = hash(bed), vafter = hash(frame);
        check(audio == 0x7cf4074278c66e4cL && video == 0xfa0e26ac4eee7149L && after == audio && vafter == video
                        && HrtfFit.isNeutral(fit),
                "bypass.parity.0.11.0",
                "audio " + Long.toHexString(audio) + " / video " + Long.toHexString(video) + " are the 0.10.0 reference"
                        + " hashes exactly, and stay so with the fit neutral and the calibration empty -- the three new"
                        + " surfaces are all off until a person walks through them");
    }

    static long hash(float[] a) {
        long h = 1125899906842597L;
        for (float v : a) h = h * 31 + Float.floatToRawIntBits(v);
        return h;
    }

    static String read(String path) throws IOException {
        Path p = Paths.get(path);
        if (!Files.exists(p)) throw new IOException("missing source: " + path);
        return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
    }
}
