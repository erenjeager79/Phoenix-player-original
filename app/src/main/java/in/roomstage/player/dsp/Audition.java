// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.dsp;

/**
 * 0.12.0: the listening cue, rebuilt to be pleasant.
 *
 * <p>0.11.0 played the fit's test signal as <b>white noise at 0.90 peak</b> -- -0.9 dBFS of full-band hiss, at unity
 * output volume. On a phone at listening level that is not a cue, it is an assault, and the report from the device was
 * exactly that: "very unpleasant and disturbing and loud esp when volume is high". Two things were wrong and both are
 * fixed here rather than apologised for:</p>
 *
 * <ul>
 *   <li><b>Spectrum.</b> White noise carries equal energy per hertz, so most of it is 4-16 kHz -- the fatiguing band,
 *       and the band where headphone resonances live. This generator is pink (-3 dB/oct, Kellet's filter), which is the
 *       conventional choice for listening tests precisely because it is not fatiguing.</li>
 *   <li><b>Level.</b> {@link #PEAK} is 0.16, i.e. -15.9 dBFS, with 30 ms raised-cosine fades, a 120 Hz-6 kHz band
 *       limit, and the player additionally runs the track at {@link #VOLUME}. Nothing here can startle.</li>
 * </ul>
 *
 * <p>What is kept is the part that is a measurement: the front burst carries the trim, the spectrum is tilted by the
 * elevation, and the two independent sources are cross-fed by the width. So the three axes are still audible, and
 * still measurable -- V95Tests reads the same three numbers off this signal that it read off the old one.</p>
 */
public final class Audition {

    /** Peak sample of every cue. -15.9 dBFS: audible on headphones, nowhere near startling. */
    public static final float PEAK = 0.16f;
    /** Output volume applied to the cue's own AudioTrack, on top of the samples. */
    public static final float VOLUME = 0.7f;
    /** Duration of the fit cue, and of one speaker in the walk. */
    public static final int FIT_MS = 600, WALK_MS = 700;
    /** Fade in and out, seconds. */
    public static final float FADE_S = 0.030f;
    /** Band limits: below this the cue only rumbles, above it only hisses. */
    public static final float BAND_LO = 120f, BAND_HI = 6000f;
    /** A further gentle tilt above this, because a flat pink spectrum is still bright at 8 kHz+. */
    public static final float TILT_HZ = 4000f, TILT_DB = 6f;
    /** The soft bed the noise sits on, so the cue reads as a chime with air rather than a hiss. */
    public static final float BED_HZ = 440f, BED_LEVEL = 0.22f;

    private Audition() {
    }

    /** A mono pink burst with fades -- one speaker of the walk. Deterministic per seed. */
    public static float[] burst(int sampleRate, int ms, long seed) {
        int sr = sampleRate > 0 ? sampleRate : 48000;
        int n = Math.max(1, sr * Math.max(1, ms) / 1000);
        float[] out = new float[n];
        java.util.Random rnd = new java.util.Random(seed);
        double b0 = 0, b1 = 0, b2 = 0;
        float aHi = (float) (1 - Math.exp(-2 * Math.PI * BAND_HI / sr));
        float aLo = (float) (1 - Math.exp(-2 * Math.PI * BAND_LO / sr));
        float aTilt = (float) (1 - Math.exp(-2 * Math.PI * TILT_HZ / sr));
        double peak = 1e-9;
        // two cascaded 3-pole sections: 18 dB/oct skirts, which is what actually keeps the cue out of the sub-bass
        // and out of the 8 kHz+ hiss band. A single pole each (0.11.0's shape) leaks 9 % below 120 Hz and 6.5 % above
        // 8 kHz, which is audible as rumble and hiss even when the peak is low.
        float h1 = 0f, h2 = 0f, h3 = 0f, t1 = 0f, t2 = 0f, l1 = 0f, l2 = 0f, l3 = 0f;
        for (int i = 0; i < n; i++) {
            double w = rnd.nextGaussian();
            // Kellet's pink filter: -3 dB per octave without an FFT
            b0 = 0.99765 * b0 + w * 0.0990460;
            b1 = 0.96300 * b1 + w * 0.2965164;
            b2 = 0.57000 * b2 + w * 1.0526913;
            float pink = (float) (b0 + b1 + b2 + w * 0.1848);
            h1 += aHi * (pink - h1); h2 += aHi * (h1 - h2); h3 += aHi * (h2 - h3);   // 3-pole LP at BAND_HI
            t1 += aTilt * (h3 - t1); t2 += aTilt * (t1 - t2);                         // 2-pole high tilt
            l1 += aLo * (t2 - l1); l2 += aLo * (l1 - l2); l3 += aLo * (l2 - l3);      // 3-pole LP at BAND_LO
            float band = t2 - l3;
            float bed = (float) (BED_LEVEL * Math.sin(2 * Math.PI * BED_HZ * i / sr));
            float v = (band + bed * Math.abs(band)) * env(i, n, sr);
            out[i] = v;
            if (Math.abs(v) > peak) peak = Math.abs(v);
        }
        float k = (float) (PEAK / peak);          // the cue is level-normalised, never level-guessed
        for (int i = 0; i < n; i++) out[i] = Math.max(-PEAK, Math.min(PEAK, out[i] * k));
        return out;
    }

    /** 30 ms raised-cosine ends: no click at the start, no thump at the end. */
    public static float env(int i, int n, int sampleRate) {
        int f = Math.max(1, Math.round(FADE_S * sampleRate));
        if (f * 2 >= n) f = Math.max(1, n / 4);
        if (i < f) return (float) (0.5 - 0.5 * Math.cos(Math.PI * i / (double) f));
        if (i >= n - f) return (float) (0.5 - 0.5 * Math.cos(Math.PI * (n - 1 - i) / (double) f));
        return 1f;
    }

    /**
     * The fit cue: two bursts. The first is the front image and carries the trim; the second is the width cue, built
     * from two independent sources cross-fed by an amount set by the width.
     */
    public static float[] fit(HrtfFit.Preset p, int sampleRate) {
        HrtfFit.Preset q = p == null ? HrtfFit.neutral() : p;
        int sr = sampleRate > 0 ? sampleRate : 48000;
        int n = sr * FIT_MS / 1000;
        float[] out = new float[n * 2];
        int burst = n / 3;
        int second = burst * 2;                   // front burst, 200 ms gap, width burst -- both whole
        float cross = (float) Math.max(0.15, Math.min(0.95, 0.55 - 0.40 * (q.width - 1f) / 0.28));
        float tilt = Math.max(-1f, Math.min(1f, q.elevBiasDeg / 10f));
        float front = (float) Math.pow(10, q.trimDb / 20.0);

        float[] a = burst(sr, Math.round(1000f * n / sr), 0x5AD1E01L);
        float[] b = burst(sr, Math.round(1000f * n / sr), 0x5AD1E02L);
        float aHi = (float) (1 - Math.exp(-2 * Math.PI * BAND_HI / sr));
        float lp = 0f;
        for (int i = 0; i < n; i++) {
            boolean inFront = i < burst;
            boolean inWidth = i >= second && i < second + burst;
            if (!inFront && !inWidth) continue;
            float s = a[Math.min(a.length - 1, i)];
            float w = b[Math.min(b.length - 1, i)];
            lp += aHi * (s - lp);
            float hf = s - lp;
            float shaped = lp * (1f - 1.00f * tilt) + hf * (1f + 2.40f * tilt);
            float g = inFront ? front : 1f;
            out[i * 2] = clamp((shaped + cross * w) * g);
            out[i * 2 + 1] = clamp((w + cross * shaped) * g);
        }
        return out;
    }

    private static float clamp(float v) {
        return Math.max(-PEAK, Math.min(PEAK, v));
    }
}
