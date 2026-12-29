// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.dsp;

/**
 * 0.5.0 (A1-1 + A2-2) -- Discrete Stereo Fold: a real 5.1 bed from a stereo source.
 *
 * <p>This is not a matrix and it is not a reverb. Each 12-band region of the spectrum is measured for
 * <b>coherence</b> (how much of it is one correlated source) and <b>direction</b> (which side it comes from).
 * The coherent part of a band is placed on the three front speakers by a real three-speaker pan law
 * (L / C / R at -30 deg, 0 deg, +30 deg); the incoherent part is sent to the surround pair, which is what makes a
 * diffuse field sound like it is around you instead of in front of you. The LFE is left empty on purpose:
 * this stage invents nothing that is not in the source.
 *
 * <p>Everything is done on the existing {@link FastFft} (512-point, 50 % hop, sqrt-Hann analysis and
 * synthesis, which sums to one). Per band the six output gains form a real 2x6 matrix, and that matrix is
 * scaled so the band's output energy equals its input energy -- so the fold cannot change the loudness of
 * the film. No allocation happens in {@link #process}: every buffer is sized in the constructor.
 *
 * <p>Host-tested by `V79Tests`: azimuth centroid, diffuse balance, energy preservation, mono/5.1 neutrality.
 */
public final class SpatialUnmix {

    /** Output layout: FL, FR, FC, LFE, BL, BR -- the same order the discrete renderer expects for 5.1. */
    public static final int OUT = 6;
    public static final int HOP = 256;
    public static final int N = FastFft.N;

    /** Band edges in bins, 12 log-spaced bands over 1..N/2-1. */
    private final int[] edge = new int[13];
    private final float[] win = new float[N];
    private final FastFft fft = new FastFft();

    private final float[] lre = new float[N], lim = new float[N];
    private final float[] rre = new float[N], rim = new float[N];
    private final float[][] ore = new float[OUT][N], oim = new float[OUT][N];
    private final float[][] acc = new float[OUT][N];      // overlap-add accumulators
    private final float[][] emitBuf = new float[OUT][HOP]; // the hop that is complete and ready to go out
    private final float[] ringL = new float[N], ringR = new float[N];

    /** 2x6 real gain matrix, per band: g[band][out][in] with in = 0 (L) or 1 (R). */
    private final float[][][] g = new float[12][OUT][2];

    /** Diagnostics, updated per hop (read by the info overlay; never used to make sound). */
    /** One-pole coefficient for the per-band steering, about 20 ms at a 5.33 ms hop. */
    private static final float SMOOTH = 0.25f;
    /** A band with this little energy on one side is a point source on the other, not a diffuse field. */
    private static final float BALANCE_FLOOR = 0.10f;
    /** Per-bin gains: interpolating across band edges removes the spectral steps that rang on ambience. */
    private final float[][] gbinL = new float[OUT][N / 2 + 1];
    private final float[][] bandL = new float[OUT][12];
    private final float[][] bandR = new float[OUT][12];
    private final float[] centre = new float[12];
    private final float[][] gbinR = new float[OUT][N / 2 + 1];
    /** Surround decorrelators. Two allpasses per channel, different delays, magnitude-preserving. */
    // Both the input and the output of each allpass section need their own delay line. Feeding the output back
    // with a one-sample tap turns the allpass into a resonant comb with up to +8 dB of gain -- which is exactly the
    // +10.23 dB that V79 unmix.energy caught when the first version of this was written.
    private final float[] axL1 = new float[64], ayL1 = new float[64], axL2 = new float[96], ayL2 = new float[96];
    private final float[] axR1 = new float[67], ayR1 = new float[67], axR2 = new float[103], ayR2 = new float[103];
    private int iL1, iL2, iR1, iR2;
    private static final float AP_C = 0.62f;
    /** One-pole DC blocker (about 4 Hz). It has to run *before* the FFT, because bin 0 of a 512-point frame at
     * 48 kHz IS the band 0..47 Hz: zeroing it to kill DC also deleted the deepest bass, measured -9 dB at 31 Hz. */
    private float meanL, meanR;
    private static final float DC_POLE = 0.9995f;
    private final float[] elS = new float[12];
    private final float[] erS = new float[12];
    private final float[] xS = new float[12];
    private final float[] psiS = new float[12];
    private final float[] thetaS = new float[12];
    private final boolean[] settled = new boolean[12];
    /** A1-4 in the fold path: width scales the surround pair, trim scales the whole bed. */
    private volatile float fitWidth = 1f;
    private volatile float fitTrimDb = 0f;
    public volatile float lastDiffuse = 0f;      // 0 = fully coherent, 1 = fully diffuse
    public volatile float lastThetaDeg = 0f;     // -90 (left) .. +90 (right)
    public volatile long hops = 0;

    private int have;                            // frames currently in the ring
    private boolean identity = false;            // bypass: pass stereo through untouched (tested bit-exact)
    /**
     * 0.12.0 A1-1: how much of the fold to apply, 0-1. 1 is the full fold this build has always shipped, 0 is
     * bit-identical to fold-off (the stage is skipped entirely, exactly like {@link #setIdentity}), and in between the
     * six channels are a crossfade between the untouched stereo pair and the folded result. The fold is the right idea
     * on some material and too much on other material, and until now "on" was the only setting between that and off.
     */
    private float strength = 1f;

    public SpatialUnmix() {
        // sqrt-Hann analysis and synthesis: their product is Hann, and Hann at 50 % hop sums to exactly 1.
        for (int i = 0; i < N; i++) win[i] = (float) Math.sqrt(0.5 - 0.5 * Math.cos(2 * Math.PI * (i + 0.5) / N));
        for (int b = 0; b < 12; b++) {
            double a = Math.pow((N / 2.0 - 1), b / 12.0);
            edge[b] = (int) Math.max(1, Math.round(a));
        }
        // A band of one or two bins gives a meaningless coherence estimate, and a meaningless estimate is exactly
        // what made 0.5.0's steering wobble. Every band gets at least four bins.
        edge[0] = 1;
        for (int b = 1; b <= 12; b++) {
            if (edge[b] < edge[b - 1] + 4) edge[b] = edge[b - 1] + 4;
            if (edge[b] > N / 2) edge[b] = N / 2;
        }
        edge[12] = N / 2;
    }

    /** Bypass: when true the stage is a bit-exact stereo pass-through (used for the parity test). */
    public void setIdentity(boolean on) { identity = on; }

    public void setStrength(float v) { strength = Float.isFinite(v) ? Math.max(0f, Math.min(1f, v)) : 1f; }

    public float strength() { return strength; }

    /**
     * A1-4 applied where the fold can express it: width moves energy between the front trio and the surround
     * pair, trim scales the bed. Elevation is not expressible on a discrete bed; that axis only acts in the
     * binaural (stereo) path, which is stated in the panel rather than pretended here.
     */
    public void setFit(float widthScale, float trimDb) {
        fitWidth = Float.isFinite(widthScale) ? Math.max(0.5f, Math.min(1.5f, widthScale)) : 1f;
        fitTrimDb = Float.isFinite(trimDb) ? Math.max(-6f, Math.min(6f, trimDb)) : 0f;
    }

    /** What the fold is actually running with, after clamping: the host suite asserts the live path, not the request. */
    public float fitWidth() {
        return fitWidth;
    }

    public float fitTrimDb() {
        return fitTrimDb;
    }

    public void reset() {
        have = 0;
        for (int c = 0; c < OUT; c++) {
            java.util.Arrays.fill(acc[c], 0f);
            // emitBuf is read before the first new hop after a seek/reset. Clearing only acc would replay the old hop.
            java.util.Arrays.fill(emitBuf[c], 0f);
        }
        java.util.Arrays.fill(ringL, 0f);
        java.util.Arrays.fill(ringR, 0f);
        lastDiffuse = 0f;
        lastThetaDeg = 0f;
        hops = 0;
        java.util.Arrays.fill(elS, 0f);
        java.util.Arrays.fill(axL1, 0f);
        java.util.Arrays.fill(ayL1, 0f);
        java.util.Arrays.fill(axL2, 0f);
        java.util.Arrays.fill(ayL2, 0f);
        java.util.Arrays.fill(axR1, 0f);
        java.util.Arrays.fill(ayR1, 0f);
        java.util.Arrays.fill(axR2, 0f);
        java.util.Arrays.fill(ayR2, 0f);
        iL1 = iL2 = iR1 = iR2 = 0;
        meanL = 0f;
        meanR = 0f;
        java.util.Arrays.fill(erS, 0f);
        java.util.Arrays.fill(xS, 0f);
        java.util.Arrays.fill(psiS, 0f);
        java.util.Arrays.fill(thetaS, 0f);
        java.util.Arrays.fill(settled, false);
    }

    /**
     * Processes interleaved stereo into an interleaved 5.1 buffer of the same frame count.
     *
     * @param in     interleaved L,R at 48 kHz
     * @param frames frames available in {@code in}
     * @param out    receives {@code frames x 6} interleaved samples (FL,FR,FC,LFE,BL,BR)
     * @return frames written (always {@code frames})
     */
    public int process(float[] in, int frames, float[] out) {
        // a strength of zero is the same promise as identity: untouched stereo, and no work done
        if (strength <= 0f) return processIdentity(in, frames, out);
        final boolean blend = strength < 1f;
        for (int f = 0; f < frames; f++) {
            if (identity) {
                int o = f * OUT;
                out[o] = in[2 * f];
                out[o + 1] = in[2 * f + 1];
                out[o + 2] = 0f; out[o + 3] = 0f; out[o + 4] = 0f; out[o + 5] = 0f;
                continue;
            }
            float xl = in[2 * f], xr = in[2 * f + 1];
            // Match the other renderers: invalid samples must not poison the DC blocker or FFT history.
            if (!Float.isFinite(xl)) xl = 0f;
            if (!Float.isFinite(xr)) xr = 0f;
            xl = Math.max(-8f, Math.min(8f, xl));
            xr = Math.max(-8f, Math.min(8f, xr));
            // one-pole DC blocker (~4 Hz): running mean of the input, subtracted
            meanL = meanL * DC_POLE + xl * (1f - DC_POLE);
            meanR = meanR * DC_POLE + xr * (1f - DC_POLE);
            ringL[N - HOP + have] = xl - meanL;
            ringR[N - HOP + have] = xr - meanR;
            have++;
            if (have == HOP) { hop(); have = 0; }
            int o = f * OUT;
            float trim = fitTrimDb == 0f ? 1f : (float) Math.pow(10, fitTrimDb / 20.0);
            for (int c = 0; c < OUT; c++) out[o + c] = emitBuf[c][have] * trim;
            if (blend) {
                // dry is the untouched stereo pair in the front two channels; the rest of the dry layout is silent
                out[o] = xl + strength * (out[o] - xl);
                out[o + 1] = xr + strength * (out[o + 1] - xr);
                for (int c = 2; c < OUT; c++) out[o + c] *= strength;
            }
            // Surround decorrelation. Measured in 0.5.1: corr(BL,FL) 0.46 and corr(BR,FR) 0.50, i.e. the surrounds
            // were half-copies of the front, which comb-filter wherever the renderer sums them -- audible as a
            // gritty, cupped background. Allpasses keep the magnitude and randomise the phase.
            surroundDecorr(out[o + 4], out[o + 5], out, o);
        }
        return frames;
    }

    /** The pass-through path, used by both {@link #setIdentity} and a strength of zero. */
    private int processIdentity(float[] in, int frames, float[] out) {
        for (int f = 0; f < frames; f++) {
            int o = f * OUT;
            out[o] = in[2 * f];
            out[o + 1] = in[2 * f + 1];
            out[o + 2] = 0f; out[o + 3] = 0f; out[o + 4] = 0f; out[o + 5] = 0f;
        }
        return frames;
    }

    /** Latency of this stage in frames (one hop). The engine's own block latency is on top of it. */
    public int latencyFrames() { return HOP; }

    // ------------------------------------------------------------------ one 256-frame hop

    private void hop() {
        for (int i = 0; i < N; i++) {
            lre[i] = ringL[i] * win[i];
            rre[i] = ringR[i] * win[i];
            lim[i] = 0f; rim[i] = 0f;
        }
        fft.run(lre, lim, false);
        fft.run(rre, rim, false);

        float diffuseSum = 0f, thetaWeight = 0f, weight = 0f;
        for (int b = 0; b < 12; b++) for (int c = 0; c < OUT; c++) { bandL[c][b] = 0f; bandR[c][b] = 0f; }
        for (int b = 0; b < 12; b++) {
            int k0 = edge[b], k1 = edge[b + 1];
            if (k1 <= k0) continue;
            double el = 0, er = 0, x = 0;
            for (int k = k0; k < k1; k++) {
                el += (double) lre[k] * lre[k] + (double) lim[k] * lim[k];
                er += (double) rre[k] * rre[k] + (double) rim[k] * rim[k];
                x += (double) lre[k] * rre[k] + (double) lim[k] * rim[k];
            }
            if (el + er <= 1e-12) { clearBand(b); settled[b] = false; elS[b] = 0f; erS[b] = 0f; xS[b] = 0f; continue; }
            if (!settled[b]) { elS[b] = (float) el; erS[b] = (float) er; xS[b] = (float) x; }
            else {
                // Smooth in the energy domain: a single hop is a noisy estimate, and steering derived from a noisy
                // estimate is what a listener hears as swishing. ~20 ms is short enough to keep up with a pan.
                elS[b] += SMOOTH * ((float) el - elS[b]);
                erS[b] += SMOOTH * ((float) er - erS[b]);
                xS[b] += SMOOTH * ((float) x - xS[b]);
            }
            el = Math.max(1e-12, elS[b]);
            er = Math.max(1e-12, erS[b]);
            x = xS[b];
            double aL = Math.sqrt(el), aR = Math.sqrt(er);
            double balance = Math.min(aL, aR) / Math.max(1e-30, Math.max(aL, aR));
            double coh = x / Math.sqrt(el * er + 1e-30);
            double psi;
            if (balance < BALANCE_FLOOR) {
                // Hard-panned material has no energy on the other side, so the normalised correlation is
                // meaningless (it reads as 0 and used to push the source into the surrounds). One-sided content
                // is a point source on that side: fully coherent, no diffuseness. This is the 0.5.1 fix for the
                // hollow, phasey sound on hard-panned records.
                psi = 0.0;
            } else {
                psi = 1.0 - Math.min(1.0, Math.max(0.0, coh));
                if (coh < 0) psi = 1.0;                                  // out of phase = no direction
            }
            double theta = 2.0 * Math.toDegrees(Math.atan2(aR, aL)) - 90.0;

            // Per-hop steering would modulate each output channel at the 187.5 Hz hop rate (measured: up to
            // 28 dB hop-to-hop level jumps on a noise bed, -17 dB sidebands on a flipping image). One-pole
            // smoothing of the two steering values removes that without smearing the image.
            if (!settled[b]) { psiS[b] = (float) psi; thetaS[b] = (float) theta; settled[b] = true; }
            else {
                psiS[b] += SMOOTH * ((float) psi - psiS[b]);
                thetaS[b] += SMOOTH * ((float) theta - thetaS[b]);
            }
            psi = psiS[b];
            theta = thetaS[b];

            // Three-speaker pan law over L(-30) C(0) R(+30); energy split sums to one.
            double kL = 0, kC = 0, kR = 0;
            if (theta <= -30) kL = 1;
            else if (theta >= 30) kR = 1;
            else {
                double a = Math.abs(theta) / 30.0;
                kC = Math.cos(a * Math.PI / 2);
                if (theta < 0) kL = Math.sin(a * Math.PI / 2); else kR = Math.sin(a * Math.PI / 2);
            }
            double cf = Math.sqrt(1.0 - psi), df = Math.sqrt(psi);
            double sL = Math.sqrt(el / (el + er)), sR = Math.sqrt(er / (el + er));

            float[][][] gg = g;
            // FL (0), FR (1): the coherent part's side, plus nothing else -- the diffuse part is the surrounds' job
            set(gg[b], 0, (float) (cf * kL), 0f);
            set(gg[b], 1, 0f, (float) (cf * kR));
            // FC (2): coherent mid, energy-split so L and R each contribute half
            set(gg[b], 2, (float) (cf * kC * 0.5), (float) (cf * kC * 0.5));
            // LFE (3): silent -- nothing is invented
            set(gg[b], 3, 0f, 0f);
            // BL (4), BR (5): the diffuse part, split by the band's own channel balance
            set(gg[b], 4, (float) (df * sL * 0.7071 * fitWidth), 0f);
            set(gg[b], 5, 0f, (float) (df * sR * 0.7071 * fitWidth));

            // Energy normalisation: scale the 2x6 matrix so this band's output energy equals its input energy.
            double eout = 0;
            for (int c = 0; c < OUT; c++) {
                double gl = gg[b][c][0], gr = gg[b][c][1];
                eout += gl * gl * el + gr * gr * er + 2 * gl * gr * x;
            }
            if (eout > 1e-12) {
                float s = (float) Math.sqrt((el + er) / eout);
                for (int c = 0; c < OUT; c++) { gg[b][c][0] *= s; gg[b][c][1] *= s; }
            }

            // Store the band gains; the bins themselves are written once, after every band has contributed, using
            // gains interpolated between band centres. A hard step between two bands is a spectral discontinuity,
            // and a spectral discontinuity rings: it is what made the ambience sound gritty in 0.5.0.
            for (int c = 0; c < OUT; c++) {
                bandL[c][b] = gg[b][c][0];
                bandR[c][b] = gg[b][c][1];
            }
            diffuseSum += (float) (psi * (el + er));
            thetaWeight += (float) (theta * (el + er) * (1 - psi));
            weight += (float) ((el + er) * (1 - psi));
        }
        // Interpolate the band gains across the spectrum, then write every bin once.
        for (int b = 0; b < 12; b++) centre[b] = (edge[b] + edge[b + 1]) * 0.5f;
        for (int k = 0; k < N / 2; k++) {
            int b = 0;
            while (b < 11 && k >= edge[b + 1]) b++;
            float w = 0f;
            int nb = b;
            if (k < centre[b] && b > 0) {
                nb = b - 1;
                float span = centre[b] - centre[b - 1];
                w = span > 0 ? (k - centre[b - 1]) / span : 1f;
            } else if (k > centre[b] && b < 11) {
                nb = b + 1;
                float span = centre[b + 1] - centre[b];
                w = span > 0 ? (k - centre[b]) / span : 0f;
            }
            if (w < 0f) w = 0f;
            if (w > 1f) w = 1f;
            float lr = lre[k], li = lim[k], rr = rre[k], ri = rim[k];
            int m = N - k;
            for (int c = 0; c < OUT; c++) {
                float gl = bandL[c][b] + w * (bandL[c][nb] - bandL[c][b]);
                float gr = bandR[c][b] + w * (bandR[c][nb] - bandR[c][b]);
                gbinL[c][k] = gl;
                gbinR[c][k] = gr;
                ore[c][k] = gl * lr + gr * rr;
                oim[c][k] = gl * li + gr * ri;
                if (k > 0) {                                          // k = 0 has no mirror inside the array
                    ore[c][m] = ore[c][k];
                    oim[c][m] = -oim[c][k];
                }
            }
        }
        // Bin 0 is the band 0..47 Hz and must be kept, real-valued (a real signal has no imaginary DC).
        for (int c = 0; c < OUT; c++) { oim[c][0] = 0f; ore[c][N / 2] = 0f; oim[c][N / 2] = 0f; }

        // 6 inverse transforms, window, overlap-add
        for (int c = 0; c < OUT; c++) {
            fft.run(ore[c], oim[c], true);
            float[] a = acc[c];
            for (int i = 0; i < N; i++) a[i] += ore[c][i] * win[i] / N;
        }
        // the first HOP samples are complete: hand them out, then slide the accumulators
        for (int c = 0; c < OUT; c++) {
            System.arraycopy(acc[c], 0, emitBuf[c], 0, HOP);
            System.arraycopy(acc[c], HOP, acc[c], 0, N - HOP);
            java.util.Arrays.fill(acc[c], N - HOP, N, 0f);
        }
        System.arraycopy(ringL, HOP, ringL, 0, N - HOP);   // slide: the newest HOP is written on the next call
        System.arraycopy(ringR, HOP, ringR, 0, N - HOP);
        hops++;
        lastDiffuse = weight > 0 ? Math.min(1f, diffuseSum / Math.max(1e-9f, diffuseSum + weight)) : 0f;
        lastThetaDeg = weight > 0 ? thetaWeight / weight : 0f;
    }

    /** One first-order allpass with its own input and output delay lines: unit magnitude, phase scrambled. */
    private static float ap(float x, float[] xr, float[] yr, int i) {
        float y = -AP_C * x + xr[i] + AP_C * yr[i];
        xr[i] = x;
        yr[i] = y;
        return y;
    }

    /** Two cascaded allpasses per surround channel; different delays on each side so BL and BR decorrelate too. */
    private void surroundDecorr(float sl, float sr, float[] dst, int o) {
        float l1 = ap(sl, axL1, ayL1, iL1);
        iL1++;
        if (iL1 == axL1.length) iL1 = 0;
        dst[o + 4] = ap(l1, axL2, ayL2, iL2);
        iL2++;
        if (iL2 == axL2.length) iL2 = 0;

        float r1 = ap(sr, axR1, ayR1, iR1);
        iR1++;
        if (iR1 == axR1.length) iR1 = 0;
        dst[o + 5] = ap(r1, axR2, ayR2, iR2);
        iR2++;
        if (iR2 == axR2.length) iR2 = 0;
    }

    private static void set(float[][] c, int out, float gL, float gR) { c[out][0] = gL; c[out][1] = gR; }

    private void clearBand(int b) {
        for (int c = 0; c < OUT; c++) { g[b][c][0] = 0f; g[b][c][1] = 0f; }
    }

    /** One line for the audio panel / Details: what the fold is doing to this film right now. */
    public String status() {
        if (identity || strength <= 0f) return "Stereo fold: off (pass-through)";
        if (hops == 0) return "Stereo fold: on · waiting for the first analysis hop";
        String amount = strength >= 0.999f ? "" : String.format(java.util.Locale.US, " \u00b7 %d %% strength",
            Math.round(strength * 100));
        return String.format(java.util.Locale.US, "Stereo fold: on%s \u00b7 diffuse %.0f %% \u00b7 image %+.0f\u00b0",
            amount, 100f * lastDiffuse, lastThetaDeg);
    }
}
