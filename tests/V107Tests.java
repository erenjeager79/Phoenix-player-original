// SPDX-License-Identifier: Apache-2.0
import in.roomstage.player.dsp.DiscreteRenderer;
import in.roomstage.player.dsp.RoomStageEngine;
import in.roomstage.player.dsp.SpeakerDownmix;
import in.roomstage.cinema.MasterDynamics;

/**
 * 0.13.1 — the corrected speaker fold, and the 0.13 fold kept intact behind the switch.
 *
 * <p>Every check here answers a measurement in AUDIT-A-signal.md: the 4.65 dB headroom error, the full-band LFE, and
 * the promise that "original behaviour" really is original.</p>
 */
public final class V107Tests {

    static int pass = 0, fail = 0;
    static final int B = RoomStageEngine.B;

    static void check(boolean ok, String key, String detail) {
        if (ok) { pass++; System.out.println("PASS " + key + "  " + detail); }
        else { fail++; System.out.println("FAIL " + key + "  " + detail); }
    }

    static SpeakerDownmix fold(int count, boolean lfe, boolean protection) {
        return new SpeakerDownmix(count, lfe, new MasterDynamics.Settings(protection, false, 0));
    }

    public static void main(String[] a) {
        estimateTellsTheTruth();
        lfeIsLowPassed();
        classicIsOriginal();
        contentAware();
        protectionHolds();
        System.out.println(fail == 0 ? "RESULT: PASSED" : "RESULT: FAILED");
    }

    /** The measured fault: a power-sum estimate is 4.65 dB optimistic on coherent content. */
    static void estimateTellsTheTruth() {
        SpeakerDownmix.corrected = true;
        SpeakerDownmix d = fold(6, false, true);
        float[] in = new float[B * 6], out = new float[2 * B];
        float peak = 0;
        for (int blk = 0; blk < 20; blk++) {
            for (int n = 0; n < B; n++) for (int c = 0; c < 6; c++) in[n * 6 + c] = 0.1f;
            d.process(in, out);
            for (int n = 0; n < B; n++) peak = Math.max(peak, Math.max(Math.abs(out[2 * n]), Math.abs(out[2 * n + 1])));
        }
        float told = d.lastEstimate, real = d.lastRealGain;
        check(told >= real - 1e-6f, "fold.estimate_truth",
            String.format("the dynamics stage was told gain %.3f while the fold really applied %.3f \u2014 never less than the truth", told, real));
        check(Math.abs(real - 2.4142f) < 0.02f && d.estimate() == 1.4142135f, "fold.estimate_error_named",
            String.format("coherent 5.1 is really multiplied by %.3f (sum of the matrix), the old power-sum estimate says %.3f \u2014 the 4.65 dB", real, d.estimate()));
    }

    /** LFE at 1 kHz must be far below LFE at 50 Hz once the low-pass is in. */
    static void lfeIsLowPassed() {
        SpeakerDownmix.corrected = true;
        double low = lfeRms(50), high = lfeRms(1000);
        double drop = 20 * Math.log10(low / Math.max(1e-9, high));
        check(drop >= 25, "fold.lfe_low_pass",
            String.format("LFE 1 kHz sits %.1f dB below 50 Hz (0.13 folded both flat: 0.0 dB)", drop));

        SpeakerDownmix.corrected = false;
        double cdrop = 20 * Math.log10(lfeRms(50) / Math.max(1e-9, lfeRms(1000)));
        check(Math.abs(cdrop) < 0.5, "fold.lfe_classic_flat",
            String.format("with the switch off the LFE is flat again (%.2f dB between 50 Hz and 1 kHz)", cdrop));
        SpeakerDownmix.corrected = true;
    }

    static double lfeRms(double hz) {
        SpeakerDownmix d = fold(6, true, false);
        float[] in = new float[B * 6], out = new float[2 * B];
        double acc = 0; int n = 0;
        for (int blk = 0; blk < 40; blk++) {
            java.util.Arrays.fill(in, 0f);
            for (int k = 0; k < B; k++) in[k * 6 + 3] = (float) (0.2 * Math.sin(2 * Math.PI * hz * (blk * B + k) / 48000.0));
            d.process(in, out);
            if (blk >= 4) for (int k = 0; k < B; k++) { acc += out[2 * k] * (double) out[2 * k]; n++; }
        }
        return n == 0 ? 0 : Math.sqrt(acc / n);
    }

    /** The correction must follow the content: independent channels are not punished for the coherent worst case. */
    static void contentAware() {
        SpeakerDownmix.corrected = true;
        SpeakerDownmix d = fold(6, false, true);
        float[] in = new float[B * 6], out = new float[2 * B];
        java.util.Random r = new java.util.Random(7);
        for (int blk = 0; blk < 40; blk++) {
            for (int n = 0; n < B; n++) for (int c = 0; c < 6; c++) in[n * 6 + c] = (float) (0.2 * (r.nextDouble() * 2 - 1));
            d.process(in, out);
        }
        check(Math.abs(d.lastRealGain - 1.4142f) < 0.05f, "fold.content_aware",
            String.format("six independent channels: the fold's real gain is %.3f, the same as the power sum, so nothing is punished; only coherent content (2.414) is", d.lastRealGain));
    }

    /** With the switch off nothing new may run: no filter, no envelope, the old estimate exactly. */
    static void classicIsOriginal() {
        SpeakerDownmix.corrected = false;
        SpeakerDownmix d = fold(6, false, false);
        float[] in = new float[B * 6], out = new float[2 * B];
        for (int n = 0; n < B; n++) for (int c = 0; c < 6; c++) in[n * 6 + c] = 0.1f;
        d.process(in, out);
        check(d.lastRealGain == 0f && Math.abs(d.lastEstimate - d.estimate()) < 1e-6f, "fold.classic_untouched",
            String.format("switch off: no envelope (peak %.1f), estimate exactly the matrix power sum (%.6f)", d.lastRealGain, d.lastEstimate));
        SpeakerDownmix.corrected = true;
    }

    /** The correction must not cost protection: the .944 ceiling still holds on an overloaded coherent mix. */
    static void protectionHolds() {
        SpeakerDownmix.corrected = true;
        SpeakerDownmix d = fold(6, false, true);
        float[] in = new float[B * 6], out = new float[2 * B];
        float worst = 0;
        for (int blk = 0; blk < 200; blk++) {
            for (int n = 0; n < B; n++)
                for (int c = 0; c < 6; c++) in[n * 6 + c] = (float) (2.0 * Math.sin(2 * Math.PI * 220 * (blk * B + n) / 48000.0));
            d.process(in, out);
            for (int n = 0; n < B; n++) worst = Math.max(worst, Math.max(Math.abs(out[2 * n]), Math.abs(out[2 * n + 1])));
        }
        check(worst <= 0.9445f && !Float.isNaN(worst), "fold.protection_holds",
            String.format("+6 dBFS coherent on every channel: ceiling %.4f, never above the .944 limiter", worst));
    }
}
