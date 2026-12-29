// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.dsp;

import in.roomstage.cinema.Binaural;
import in.roomstage.cinema.DialogueClarity;
import in.roomstage.cinema.MasterDynamics;
import in.roomstage.cinema.Scene;

/**
 * Discrete multichannel (1, 3..8 channels) to binaural, using the UNCHANGED RoomStage 0.13
 * SADIE D1 bank, FFT, DialogueClarity and MasterDynamics.
 *
 * Every real channel is rendered through the measured HRIR of its own virtual speaker at the
 * 0.13 movie-layout azimuths (5.1: front +-30, surround +-110; 7.1: front +-30, side +-90,
 * back +-150; centre 0). No upmixing, decorrelation, reverb, EQ or source separation.
 *
 * Bass (same rule as 0.13 movie modes): each channel keeps its band above the existing ~120 Hz
 * first-order split, and its low band goes 85 % to its own speaker and 15 % to the bass bus
 * (front centre). LFE is low-passed (2nd order, same corner) into the bass bus at unity
 * ("Standard"), or dropped ("Off"). Never boosted.
 *
 * Optional Top (default OFF): one third of the centre channel's high band moves to the 0.13 Top
 * position (same 2/3 : 1/3 centre/top split as 0.13's .16/.08). Dialogue Clarity: the 0.13 EQ
 * delta of the REAL centre channel's high band, through the centre HRIR only.
 *
 * Headroom: a frequency-grid estimate is passed to the unchanged MasterDynamics (protection and
 * final limiter unchanged). Default is the power-sum estimate (channels treated as independent);
 * the 0.13 linear worst-case sum is available as "Maximum headroom". Measured on real 5.1/7.1
 * content, linear made discrete playback 7-9 dB quieter than the 0.13 stereo path with zero
 * limiting, while power-sum matched the 0.13 stereo loudness within about 1 dB with the limiter
 * active in under 1 % of blocks (tests/headroom-study.txt). OFF ("bypass") is a fixed ITU-style Lo/Ro stereo fold-down with
 * the same 128-sample alignment as 0.13's dry path, cross-faded over the 0.13 eight blocks.
 *
 * Speaker layout (0.2.0, user-adjustable, defaults = the 0.13 positions above): front L/R azimuth,
 * 5.1 surround azimuth, 7.1 side and back azimuths, and visible Centre and Surround level trims
 * (like an AV receiver's speaker levels). Positions only pick a different measured HRIR from the
 * same SADIE D1 grid (same interpolation as 0.13); trims are plain channel gains that are included
 * in the headroom estimate, so a positive trim can never bypass peak protection.
 *
 * Speed (0.2.0): the signal spectra are computed two real streams per complex FFT and both ears
 * come back from one inverse FFT (standard real-pair packing), multiply-accumulate runs over the
 * 257 non-redundant bins only. Same maths as Phase 0, about 2-3x less CPU; the Phase 0 renderer is
 * kept in tests/ref as the equivalence reference.
 *
 * Real-time rules: all memory is allocated in constructors; process() allocates nothing,
 * takes no locks and performs no I/O. Bank preparation (HRIR interpolation, FFT) happens off
 * the audio thread.
 */
public final class DiscreteRenderer {
    public static final int B = Binaural.B, N = Binaural.N;
    public static final float LP = .01558524f;          // identical coefficient to 0.13
    public static final float BASS_SHARE = .15f;         // 0.13 movie low band: 85 % own / 15 % bus
    public static final int FL = 0, FR = 1, FC = 2, LFE = 3, BL = 4, BR = 5, SL = 6, SR = 7, BC = 8;
    public static final String[] ROLE_NAMES = {"Front L", "Front R", "Centre", "LFE", "Back L", "Back R", "Side L", "Side R", "Back C"};
    private static final float DOWN = .70710677f;

    // Stream slots: 0..7 own channel streams, 8 bass bus, 9 LFE, 10 top (centre high band), 11 clarity delta.
    static final int S_BASS = 8, S_LFE = 9, S_TOP = 10, S_CLAR = 11, STREAMS = 12;

    /** Android / WAVE channel order for each channel count. Stereo (2) is handled by 0.13 itself. */
    public static int[] roles(int count) {
        switch (count) {
            case 1: return new int[]{FC};
            case 2: return new int[]{FL, FR};
            case 3: return new int[]{FL, FR, FC};
            case 4: return new int[]{FL, FR, BL, BR};
            case 5: return new int[]{FL, FR, FC, BL, BR};
            case 6: return new int[]{FL, FR, FC, LFE, BL, BR};
            case 7: return new int[]{FL, FR, FC, LFE, BL, BR, BC};
            case 8: return new int[]{FL, FR, FC, LFE, BL, BR, SL, SR};
            default: return null;
        }
    }

    public static String layoutName(int count) {
        switch (count) {
            case 1: return "Mono";
            case 2: return "Stereo";
            case 3: return "3.0";
            case 4: return "Quad 4.0";
            case 5: return "5.0";
            case 6: return "5.1";
            case 7: return "6.1";
            case 8: return "7.1";
            default: return count + " ch";
        }
    }

    /** Default (0.13 movie-layout) azimuth in degrees, positive = listener's left (Scene.direction convention). */
    public static double azimuth(int role, int count) {
        return azimuth(role, count, Layout.DEFAULT);
    }

    public static double azimuth(int role, int count, Layout lay) {
        boolean seven = count == 8;
        switch (role) {
            case FL: return lay.frontAz;
            case FR: return -lay.frontAz;
            case FC: return 0;
            case BL: return seven ? lay.backAz : lay.surroundAz;
            case BR: return seven ? -lay.backAz : -lay.surroundAz;
            case SL: return lay.sideAz;
            case SR: return -lay.sideAz;
            case BC: return 180;
            default: return 0;
        }
    }

    /**
     * User speaker layout for discrete sources. Immutable; DEFAULT reproduces the 0.13 positions with 0 dB trims.
     * Values are clamped to physically sensible ranges.
     */
    public static final class Layout {
        public static final Layout DEFAULT = new Layout(30, 110, 90, 150, 0, 0);
        public static final double FRONT_MIN = 20, FRONT_MAX = 45, SURR_MIN = 90, SURR_MAX = 135, SIDE_MIN = 60, SIDE_MAX = 110, BACK_MIN = 120, BACK_MAX = 165;
        public static final float TRIM_MIN = -10, TRIM_MAX = 6;
        public final double frontAz, surroundAz, sideAz, backAz;
        public final float centreDb, surroundDb;

        public Layout(double frontAz, double surroundAz, double sideAz, double backAz, float centreDb, float surroundDb) {
            this.frontAz = clamp(frontAz, FRONT_MIN, FRONT_MAX);
            this.surroundAz = clamp(surroundAz, SURR_MIN, SURR_MAX);
            this.sideAz = clamp(sideAz, SIDE_MIN, SIDE_MAX);
            this.backAz = clamp(backAz, BACK_MIN, BACK_MAX);
            this.centreDb = (float) clamp(centreDb, TRIM_MIN, TRIM_MAX);
            this.surroundDb = (float) clamp(surroundDb, TRIM_MIN, TRIM_MAX);
        }

        private static double clamp(double v, double lo, double hi) { return Double.isFinite(v) ? Math.max(lo, Math.min(hi, v)) : lo; }

        public boolean isDefault() {
            return frontAz == 30 && surroundAz == 110 && sideAz == 90 && backAz == 150 && centreDb == 0 && surroundDb == 0;
        }

        /** Channel gain for a role; exactly 1f at 0 dB. */
        public float gain(int role) {
            float db = role == FC ? centreDb : (role == BL || role == BR || role == SL || role == SR || role == BC) ? surroundDb : 0f;
            return db == 0 ? 1f : (float) Math.pow(10, db / 20.0);
        }

        @Override public String toString() {
            return String.format(java.util.Locale.US, "front ±%.0f°, 5.1 surround ±%.0f°, 7.1 side ±%.0f° back ±%.0f°, centre %+.1f dB, surround %+.1f dB", frontAz, surroundAz, sideAz, backAz, centreDb, surroundDb);
        }
    }

    /** Complex response of the 0.13 first-order low-pass at FFT bin k: out[0]=re, out[1]=im. */
    static void lowpass(int k, double[] out) {
        double w = 2 * Math.PI * k / N, b = 1 - LP, dr = 1 - b * Math.cos(w), di = b * Math.sin(w), den = dr * dr + di * di;
        out[0] = LP * dr / den;
        out[1] = -LP * di / den;
    }

    public static final class Bank {
        public final int count;
        public final int[] role;
        public final boolean enabled, top;
        public final float lfeGain;
        public final int centreIndex, lfeIndex;
        public final Layout layout;
        public final float[] gain;          // per-channel input gain (level trims); LFE always 1
        final float[][][] ownR, ownI;      // [channel][ear][N]
        final float[][] bassR, bassI, lfeR, lfeI, topR, topI, clarR, clarI;
        public final float[] downL, downR;
        public final float chainPeak, dialogueChainPeak, downPeak, powerPeak, powerDialoguePeak;

        public static Bank prepare(Binaural.Dataset data, int count, boolean enabled, boolean top, boolean lfe) {
            return new Bank(data, count, enabled, top, lfe, Layout.DEFAULT);
        }

        public static Bank prepare(Binaural.Dataset data, int count, boolean enabled, boolean top, boolean lfe, Layout layout) {
            return new Bank(data, count, enabled, top, lfe, layout == null ? Layout.DEFAULT : layout);
        }

        private Bank(Binaural.Dataset data, int count, boolean enabled, boolean topRequested, boolean lfeOn, Layout lay) {
            int[] r = roles(count);
            if (r == null || count == 2) throw new IllegalArgumentException("Unsupported discrete layout " + count);
            this.count = count;
            this.role = r;
            this.enabled = enabled;
            this.layout = lay;
            int c = -1, l = -1;
            for (int i = 0; i < count; i++) { if (r[i] == FC) c = i; if (r[i] == LFE) l = i; }
            centreIndex = c;
            lfeIndex = l;
            top = topRequested && c >= 0;
            lfeGain = lfeOn && l >= 0 ? 1f : 0f;
            gain = new float[count];
            for (int i = 0; i < count; i++) gain[i] = r[i] == LFE ? 1f : lay.gain(r[i]);
            Binaural.FFT f = new Binaural.FFT();
            float[] hl = new float[256], hr = new float[256];
            ownR = new float[count][][];
            ownI = new float[count][][];
            for (int i = 0; i < count; i++) {
                if (r[i] == LFE) continue;
                data.interpolate(azimuth(r[i], count, lay), 0, hl, hr);
                ownR[i] = new float[2][N];
                ownI[i] = new float[2][N];
                spectrum(f, hl, 1, ownR[i][0], ownI[i][0]);
                spectrum(f, hr, 1, ownR[i][1], ownI[i][1]);
            }
            // Bass bus: 0.13 source 5 ("Sub"/bass bus) is placed at azimuth 0, ear height, 1.2 m.
            data.interpolate(0, 0, hl, hr);
            bassR = new float[2][N]; bassI = new float[2][N];
            spectrum(f, hl, 1, bassR[0], bassI[0]);
            spectrum(f, hr, 1, bassR[1], bassI[1]);
            if (lfeGain > 0) {
                lfeR = new float[2][N]; lfeI = new float[2][N];
                spectrum(f, hl, lfeGain, lfeR[0], lfeI[0]);
                spectrum(f, hr, lfeGain, lfeR[1], lfeI[1]);
            } else { lfeR = null; lfeI = null; }
            if (c >= 0) {
                float centreWeight = top ? 2f / 3f : 1f;
                data.interpolate(0, 0, hl, hr);
                clarR = new float[2][N]; clarI = new float[2][N];
                spectrum(f, hl, centreWeight, clarR[0], clarI[0]);
                spectrum(f, hr, centreWeight, clarR[1], clarI[1]);
            } else { clarR = null; clarI = null; }
            if (top) {
                // 0.13 Top geometry (Scene.movie: listener (0,1.3,0), top (0,3.0,.5)), same distance law.
                Scene s = Scene.movie(Scene.MOVIE_51);
                double dx = s.x[Scene.TOP] - s.x[Scene.LISTENER], dy = s.y[Scene.TOP] - s.y[Scene.LISTENER], dz = s.z[Scene.TOP] - s.z[Scene.LISTENER];
                double dist = Math.sqrt(dx * dx + dy * dy + dz * dz), horizontal = Math.hypot(dx, dz);
                double az = Math.toDegrees(Math.atan2(-dx, dz)), el = Math.toDegrees(Math.atan2(dy, horizontal));
                float d = (float) Math.min(1, 1.2 / Math.max(.35, dist));
                float[] tl = new float[256], tr = new float[256], cl = new float[256], cr = new float[256];
                data.interpolate(az, el, tl, tr);
                data.interpolate(0, 0, cl, cr);
                float[] dl = new float[256], drr = new float[256];
                for (int n = 0; n < 256; n++) { dl[n] = (d * tl[n] - cl[n]) / 3f; drr[n] = (d * tr[n] - cr[n]) / 3f; }
                topR = new float[2][N]; topI = new float[2][N];
                spectrum(f, dl, 1, topR[0], topI[0]);
                spectrum(f, drr, 1, topR[1], topI[1]);
            } else { topR = null; topI = null; }

            downL = new float[count];
            downR = new float[count];
            for (int i = 0; i < count; i++) {
                switch (r[i]) {
                    case FL: downL[i] = 1; break;
                    case FR: downR[i] = 1; break;
                    case FC: downL[i] = DOWN; downR[i] = DOWN; break;
                    case BL: case SL: downL[i] = DOWN; break;
                    case BR: case SR: downR[i] = DOWN; break;
                    case BC: downL[i] = .5f; downR[i] = .5f; break;
                    default: break; // LFE omitted in the fold-down, as in standard Lo/Ro
                }
            }
            float sl = 0, sr = 0;
            for (int i = 0; i < count; i++) { sl += downL[i] * gain[i]; sr += downR[i] * gain[i]; }
            downPeak = Math.max(sl, sr);

            // Frequency-grid headroom estimates. "Linear" follows 0.13 Bank.chainPeak exactly: per input,
            // combine its paths as complex responses, then sum magnitudes over inputs (worst case: every
            // channel full-scale and in phase at the same frequency). "Power" sums the same per-input
            // magnitudes as power (channels treated as independent). The dialogue term is added linearly
            // to both, as in 0.13. Level trims scale each input's magnitude (they are applied at the input).
            double[] lp = new double[2];
            double max = 0, expanded = 0, pmax = 0, pexpanded = 0;
            for (int ear = 0; ear < 2; ear++) for (int k = 0; k < N; k++) {
                lowpass(k, lp);
                double ownRe = 1 - BASS_SHARE * lp[0], ownIm = -BASS_SHARE * lp[1];
                double hiRe = 1 - lp[0], hiIm = -lp[1];
                double lp2Re = lp[0] * lp[0] - lp[1] * lp[1], lp2Im = 2 * lp[0] * lp[1];
                double bRe = bassR[ear][k], bIm = bassI[ear][k];
                double row = 0, pow = 0;
                for (int i = 0; i < count; i++) {
                    double tRe, tIm;
                    if (r[i] == LFE) {
                        tRe = lfeGain * (bRe * lp2Re - bIm * lp2Im);
                        tIm = lfeGain * (bRe * lp2Im + bIm * lp2Re);
                    } else {
                        double hRe = ownR[i][ear][k], hIm = ownI[i][ear][k];
                        tRe = hRe * ownRe - hIm * ownIm + BASS_SHARE * (bRe * lp[0] - bIm * lp[1]);
                        tIm = hRe * ownIm + hIm * ownRe + BASS_SHARE * (bRe * lp[1] + bIm * lp[0]);
                        if (i == c && topR != null) {
                            double dRe = topR[ear][k], dIm = topI[ear][k];
                            tRe += dRe * hiRe - dIm * hiIm;
                            tIm += dRe * hiIm + dIm * hiRe;
                        }
                    }
                    double m = Math.hypot(tRe, tIm) * gain[i];
                    row += m;
                    pow += m * m;
                }
                double dialog = clarR == null ? 0 : Math.hypot(clarR[ear][k], clarI[ear][k]) * Math.hypot(hiRe, hiIm) * DialogueClarity.deltaMagnitude(k * 48000.0 / N) * gain[c];
                max = Math.max(max, row);
                expanded = Math.max(expanded, row + dialog);
                pmax = Math.max(pmax, Math.sqrt(pow));
                pexpanded = Math.max(pexpanded, Math.sqrt(pow) + dialog);
            }
            powerPeak = (float) pmax;
            powerDialoguePeak = (float) pexpanded;
            chainPeak = (float) max;
            dialogueChainPeak = (float) expanded;
        }

        private static void spectrum(Binaural.FFT f, float[] ir, float gain, float[] re, float[] im) {
            java.util.Arrays.fill(re, 0);
            java.util.Arrays.fill(im, 0);
            for (int n = 0; n < 256; n++) re[n] = ir[n] * gain;
            f.run(re, im, false);
        }

        public static final int HEADROOM_LINEAR = 0, HEADROOM_POWER = 1;

        public float peak(float dialogueAmount, int mode) {
            if (!enabled) return downPeak;
            float amount = Math.max(0, Math.min(1, dialogueAmount));
            if (mode == HEADROOM_POWER) return powerPeak + amount * (powerDialoguePeak - powerPeak);
            return chainPeak + amount * (dialogueChainPeak - chainPeak);
        }
    }

    public static final class Processor {
        static final int H = N / 2 + 1; // non-redundant bins of a real signal's spectrum
        static final float INV_N = 1f / N;
        public final int count;
        private final FastFft fft = new FastFft();
        // Time domain: newest block per stream, and the previous block (overlap-save history).
        private final float[][] cur = new float[STREAMS][B], prev = new float[STREAMS][B];
        // Half spectra (bins 0..N/2) of each stream's [prev | cur] frame.
        private final float[][] sr = new float[STREAMS][H], si = new float[STREAMS][H];
        private final float[] pr = new float[N], pi = new float[N];   // packed FFT work
        private final int[] active = new int[STREAMS];
        private final float[] lp1 = new float[8], lp2 = new float[8];
        private final float[] gainNow = new float[8];
        private final float[] centreStem = new float[B], centreDelta = new float[B];
        private final float[] yLr = new float[H], yLi = new float[H], yRr = new float[H], yRi = new float[H];
        private final float[] old = new float[2 * B], fresh = new float[2 * B];
        private final float[][] dryRing = new float[8][512];   // >= B + 128 so a whole block can be written before reading
        private int dryHead = 0;
        private final boolean[] streamActive = new boolean[STREAMS];
        private boolean dialogueSignal, topSignal;
        private Bank current, target;
        private int fade = 0;
        public final DialogueClarity dialogue = new DialogueClarity();
        public volatile DialogueClarity.Settings dialogueSettings;
        public final MasterDynamics dynamics;
        public volatile MasterDynamics.Settings dynamicsSettings;
        public volatile Bank pending;
        public float reductionDb = 0;
        /** Headroom estimate passed to MasterDynamics: Bank.HEADROOM_LINEAR (0.13 convention) or HEADROOM_POWER. */
        public volatile int headroomMode = Bank.HEADROOM_POWER;
        /** Opt-in content-aware discrete headroom. False preserves the original power/linear behaviour exactly. */
        public volatile boolean corrected = false;
        /** Live values told to dynamics, and the bounded gain measured from the rendered FFT frame. */
        public volatile float lastEstimate = Float.NaN, lastRealGain = Float.NaN;
        private float gainEnv = 0f;
        private static final float GAIN_DECAY = (float) Math.exp(-1.0 / (2.0 * 48000 / B));
        private double previousInputPower;
        private boolean previousInputValid;

        public Processor(Bank bank, MasterDynamics.Settings dyn, DialogueClarity.Settings clarity) {
            count = bank.count;
            current = bank;
            pending = bank;
            dialogueSettings = clarity;
            dynamicsSettings = dyn;
            dynamics = dyn == null ? null : new MasterDynamics(48000, 2, dyn);
            for (int i = 0; i < count; i++) gainNow[i] = bank.gain[i];
        }

        public void reset() {
            for (float[] a : prev) java.util.Arrays.fill(a, 0);
            for (float[] a : dryRing) java.util.Arrays.fill(a, 0);
            java.util.Arrays.fill(lp1, 0);
            java.util.Arrays.fill(lp2, 0);
            dryHead = 0;
            previousInputPower = 0;
            previousInputValid = false;
            gainEnv = 0f;
            lastEstimate = Float.NaN;
            lastRealGain = Float.NaN;
            if (dynamics != null) dynamics.reset();
            dialogue.reset();
            dialogueSignal = false;
            topSignal = false;
            if (target != null) { current = target; target = null; }
            fade = 0;
            for (int i = 0; i < count; i++) gainNow[i] = current.gain[i];
        }

        public Bank currentBank() { return target != null ? target : current; }

        /** input: interleaved count*B samples; output: interleaved stereo 2*B samples. */
        public void process(float[] input, float[] output) {
            boolean measure = corrected && dynamics != null && headroomMode == Bank.HEADROOM_POWER
                    && target == null && current.enabled && previousInputValid;
            double sqOut = 0, currentInputPower = 0;
            Bank requested = pending;
            if (target == null && requested != current && requested != null && requested.count == count) { target = requested; fade = 0; }
            int[] role = current.role;
            Bank control = target != null ? target : current;
            boolean topWanted = current.top || (target != null && target.top);
            for (int s = 0; s < STREAMS; s++) streamActive[s] = false;
            float[] bassNew = cur[S_BASS], lfeNew = cur[S_LFE], topNew = cur[S_TOP];
            java.util.Arrays.fill(bassNew, 0);
            java.util.Arrays.fill(lfeNew, 0);
            java.util.Arrays.fill(topNew, 0);
            for (int ch = 0; ch < count; ch++) {
                float[] own = cur[ch];
                boolean isLfe = role[ch] == LFE, isCentre = role[ch] == FC;
                float a = lp1[ch], b2 = lp2[ch];
                // Level trim: linear ramp over this block when it changes (fader move, click-free); exact 1f by default.
                float g0 = gainNow[ch], g1 = control.gain[ch];
                boolean unity = g0 == 1f && g1 == 1f, ramp = g0 != g1;
                float dg = ramp ? (g1 - g0) / B : 0f;
                for (int n = 0; n < B; n++) {
                    float v = input[n * count + ch];
                    if (!Float.isFinite(v)) v = 0;
                    v = Math.max(-8, Math.min(8, v));
                    if (dynamics != null) currentInputPower += (double) v * v;
                    if (!unity) v *= ramp ? g0 + dg * (n + 1) : g1;
                    dryRing[ch][(dryHead + n) & 511] = v;
                    a += LP * (v - a);
                    if (isLfe) {
                        b2 += LP * (a - b2);
                        lfeNew[n] = b2;
                    } else {
                        own[n] = v - BASS_SHARE * a;
                        bassNew[n] += BASS_SHARE * a;
                        if (isCentre) { float high = v - a; centreStem[n] = high; topNew[n] = high; }
                    }
                }
                gainNow[ch] = g1;
                lp1[ch] = a; lp2[ch] = b2;
                if (!isLfe) streamActive[ch] = true;
            }
            streamActive[S_BASS] = true;
            streamActive[S_LFE] = current.lfeIndex >= 0;
            // Top stream only when a bank wants it (or history still non-zero).
            boolean topHistory = false;
            float[] topPrev = prev[S_TOP];
            for (int n = 0; n < B; n++) if (topPrev[n] != 0) { topHistory = true; break; }
            if (!topWanted) java.util.Arrays.fill(topNew, 0);
            topSignal = topWanted || topHistory;
            streamActive[S_TOP] = topSignal && current.centreIndex >= 0;
            // Dialogue Clarity: EQ delta of the real centre's high band (0.13 DialogueClarity, unchanged).
            dialogueSignal = false;
            float[] clarNew = cur[S_CLAR], clarPrev = prev[S_CLAR];
            if (current.centreIndex >= 0) {
                dialogue.process(centreStem, centreDelta, B, dialogueSettings);
                for (int n = 0; n < B; n++) {
                    clarNew[n] = centreDelta[n];
                    if (clarPrev[n] != 0 || centreDelta[n] != 0) dialogueSignal = true;
                }
            } else java.util.Arrays.fill(clarNew, 0);
            streamActive[S_CLAR] = dialogueSignal;
            boolean anyEnabled = current.enabled || (target != null && target.enabled);
            if (anyEnabled) spectra();
            // History for the next block (every stream, active or not, exactly as before).
            for (int s = 0; s < STREAMS; s++) System.arraycopy(cur[s], 0, prev[s], 0, B);

            render(current, old);
            if (measure) {
                // The renderer's overlap-save frame is [previous | current]. Compare its full FFT-frame energy
                // with the same two blocks of raw input; same-block time RMS would measure latency, not gain.
                double sqIn = previousInputPower + currentInputPower;
                for (int n = 0; n < N; n++) {
                    double l = pr[n] * INV_N, r = pi[n] * INV_N;
                    sqOut += l * l + r * r;
                }
                float linearEstimate = Math.max(current.peak(dialogue.blockMaxMix, Bank.HEADROOM_LINEAR),
                        control.peak(dialogue.blockMaxMix, Bank.HEADROOM_LINEAR));
                double gainNow = sqIn > 1e-12 ? Math.sqrt(sqOut * count / (2.0 * sqIn)) : 0;
                // Never let a transient make this correction more conservative than Maximum headroom.
                if (gainNow > linearEstimate) gainNow = linearEstimate;
                if (Double.isFinite(gainNow)) {
                    gainEnv = Math.max((float) gainNow, gainEnv * GAIN_DECAY);
                    lastRealGain = (float) gainNow;
                } else {
                    gainEnv *= GAIN_DECAY;
                    lastRealGain = Float.NaN;
                }
            }
            if (target != null) render(target, fresh);
            for (int n = 0; n < B; n++) {
                float l = old[2 * n], r = old[2 * n + 1];
                if (target != null) {
                    float mix = Math.min(1, (fade * B + n + 1) / (8f * B));
                    l += (fresh[2 * n] - l) * mix;
                    r += (fresh[2 * n + 1] - r) * mix;
                }
                output[2 * n] = l;
                output[2 * n + 1] = r;
            }
            dryHead = (dryHead + B) & 511;
            if (dynamics != null) {
                int hm = headroomMode;
                float estimate = Math.max(current.peak(dialogue.blockMaxMix, hm), control.peak(dialogue.blockMaxMix, hm));
                if (measure && hm == Bank.HEADROOM_POWER && gainEnv > estimate) estimate = gainEnv;
                else if (!measure || hm != Bank.HEADROOM_POWER) { gainEnv = 0f; lastRealGain = Float.NaN; }
                lastEstimate = estimate;
                dynamics.process(output, 0, B, estimate, dynamicsSettings);
                reductionDb = dynamics.limiterReductionDb;
            } else {
                lastEstimate = Float.NaN;
                lastRealGain = Float.NaN;
            }
            if (dynamics != null) {
                previousInputPower = currentInputPower;
                // Do not use history from a disabled route or a cross-fade as a settled measurement frame.
                previousInputValid = current.enabled && target == null;
            }
            if (target != null && ++fade >= 8) { current = target; target = null; }
        }

        /** Half spectra of all active streams' [prev | cur] frames, two real streams per complex FFT. */
        private void spectra() {
            int na = 0;
            for (int s = 0; s < STREAMS; s++) if (streamActive[s]) active[na++] = s;
            for (int p = 0; p < na; p += 2) {
                int a = active[p], b = p + 1 < na ? active[p + 1] : -1;
                System.arraycopy(prev[a], 0, pr, 0, B);
                System.arraycopy(cur[a], 0, pr, B, B);
                if (b >= 0) { System.arraycopy(prev[b], 0, pi, 0, B); System.arraycopy(cur[b], 0, pi, B, B); }
                else java.util.Arrays.fill(pi, 0);
                fft.run(pr, pi, false);
                float[] ar = sr[a], ai = si[a];
                if (b < 0) {
                    System.arraycopy(pr, 0, ar, 0, H);
                    System.arraycopy(pi, 0, ai, 0, H);
                    continue;
                }
                float[] br = sr[b], bi = si[b];
                for (int k = 0; k < H; k++) {
                    int m = (N - k) & (N - 1);
                    float zr = pr[k], zi = pi[k], wr = pr[m], wi = pi[m];
                    ar[k] = .5f * (zr + wr); ai[k] = .5f * (zi - wi);
                    br[k] = .5f * (zi + wi); bi[k] = .5f * (wr - zr);
                }
            }
        }

        private static void mac(float[] yr, float[] yi, float[] ar, float[] ai, float[] hr, float[] hi) {
            for (int k = 0; k < H; k++) {
                float xr = ar[k], xi = ai[k], cr = hr[k], ci = hi[k];
                yr[k] += xr * cr - xi * ci;
                yi[k] += xr * ci + xi * cr;
            }
        }

        private void render(Bank bank, float[] out) {
            if (!bank.enabled) {
                // Fixed Lo/Ro fold-down of the dry input, 128-sample alignment as in 0.13's dry path.
                for (int n = 0; n < B; n++) {
                    int at = (dryHead + n + 512 - 128) & 511;
                    float l = 0, r = 0;
                    for (int ch = 0; ch < count; ch++) { float v = dryRing[ch][at]; l += bank.downL[ch] * v; r += bank.downR[ch] * v; }
                    out[2 * n] = l;
                    out[2 * n + 1] = r;
                }
                return;
            }
            java.util.Arrays.fill(yLr, 0); java.util.Arrays.fill(yLi, 0);
            java.util.Arrays.fill(yRr, 0); java.util.Arrays.fill(yRi, 0);
            for (int ch = 0; ch < count; ch++) if (bank.ownR[ch] != null) {
                mac(yLr, yLi, sr[ch], si[ch], bank.ownR[ch][0], bank.ownI[ch][0]);
                mac(yRr, yRi, sr[ch], si[ch], bank.ownR[ch][1], bank.ownI[ch][1]);
            }
            mac(yLr, yLi, sr[S_BASS], si[S_BASS], bank.bassR[0], bank.bassI[0]);
            mac(yRr, yRi, sr[S_BASS], si[S_BASS], bank.bassR[1], bank.bassI[1]);
            if (bank.lfeR != null && streamActive[S_LFE]) {
                mac(yLr, yLi, sr[S_LFE], si[S_LFE], bank.lfeR[0], bank.lfeI[0]);
                mac(yRr, yRi, sr[S_LFE], si[S_LFE], bank.lfeR[1], bank.lfeI[1]);
            }
            if (bank.topR != null && streamActive[S_TOP]) {
                mac(yLr, yLi, sr[S_TOP], si[S_TOP], bank.topR[0], bank.topI[0]);
                mac(yRr, yRi, sr[S_TOP], si[S_TOP], bank.topR[1], bank.topI[1]);
            }
            if (bank.clarR != null && streamActive[S_CLAR]) {
                mac(yLr, yLi, sr[S_CLAR], si[S_CLAR], bank.clarR[0], bank.clarI[0]);
                mac(yRr, yRi, sr[S_CLAR], si[S_CLAR], bank.clarR[1], bank.clarI[1]);
            }
            // Both ears from one inverse FFT: Z = Yl + j*Yr (Yl, Yr are spectra of real signals).
            pr[0] = yLr[0]; pi[0] = yRr[0];
            pr[N / 2] = yLr[N / 2]; pi[N / 2] = yRr[N / 2];
            for (int k = 1; k < N / 2; k++) {
                float lr = yLr[k], li = yLi[k], rr = yRr[k], ri = yRi[k];
                pr[k] = lr - ri; pi[k] = li + rr;
                pr[N - k] = lr + ri; pi[N - k] = rr - li;
            }
            fft.run(pr, pi, true);
            for (int n = 0; n < B; n++) { out[2 * n] = pr[n + B] * INV_N; out[2 * n + 1] = pi[n + B] * INV_N; }
        }
    }
}
