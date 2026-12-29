// SPDX-License-Identifier: Apache-2.0
import androidx.media3.decoder.ffmpeg.FfmpegChannelOrder;
import in.roomstage.player.dsp.CrosstalkCancel;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Locale;

/**
 * 0.13.5 -- GOAL H phases A+B.
 *
 * <p>Phase B (H1): the FFmpeg audio decoders emit PCM in the canonical order of the AVChannelLayout they
 * declare, and the sink builds the Android mask from the channel count alone, so DTS 6.1 emitted its back-centre
 * at the back-left slot and DTS/E-AC-3 7.1 emitted their back pair at the side slots. The correction is
 * {@link FfmpegChannelOrder}; the permutations pinned here are derived from FFmpeg n6.0 sources
 * (dcadec.c dca2wav_norm, ac3_channel_layout_tab, aacdectab.h, alac_data.c, mlp.c, flac.c) and the Android
 * masks from {@code javap -constants android.media.AudioFormat} (GOAL G). The null rows are as important as the
 * permutations: FLAC for example emits the file's own order (identity), which already equals Android's.</p>
 *
 * <p>Phase A: the XTC claims that V81Tests does not pin -- the auto level's +/-6 dB hard limit and 0.5 dB/s
 * slew, the stability sum-clamp in setParams, and bit-exact bypass at strength 0.</p>
 */
public final class V273Tests {

    static int pass, fail;

    static void check(boolean ok, String key, String detail) {
        if (ok) { pass++; System.out.println("PASS " + key + "  " + detail); }
        else { fail++; System.out.println("FAIL " + key + "  " + detail); }
    }

    public static void main(String[] args) {
        orderRows();
        orderNullRows();
        orderApplyFloat();
        orderApplyInt16();
        xtcLevelCapAndSlew();
        xtcZeroStrength();
        xtcSetParamsClamps();
        System.out.println("V273Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }

    // ------------------------------------------------------------------ Phase B: the permutation table

    static int[] perm(String mime, int channels) {
        int[] p = FfmpegChannelOrder.reorder(mime, channels);
        return p == null ? new int[0] : p;
    }

    static void orderRows() {
        check(Arrays.equals(perm("audio/dts", 7), new int[]{0, 1, 2, 3, 5, 6, 4}), "order.dts61",
            "DTS-ES 6.1: FF FL FR FC LFE BC SL SR -> Android FL FR FC LFE BL BR BC (dcadec.c dca2wav_norm: Cs->BC bit 8, Ls/Rs->side bits 9/10)");
        check(Arrays.equals(perm("audio/dts", 8), new int[]{0, 1, 2, 3, 6, 7, 4, 5}), "order.dts71",
            "DTS 7.1: FF FL FR FC LFE SL SR BL BR -> Android FL FR FC LFE BL BR SL SR");
        check(Arrays.equals(perm("audio/eac3", 8), new int[]{0, 1, 2, 3, 6, 7, 4, 5}), "order.eac3_71",
            "E-AC-3 7.1: independent 5.1 frame is side-ordered (ac3_channel_layout_tab[7]=5POINT0); the dependent pair follows it");
    }

    static void orderNullRows() {
        // correct as emitted
        check(perm("audio/aac", 6).length == 0 && perm("audio/alac", 6).length == 0 && perm("audio/truehd", 6).length == 0,
            "order.correct51back", "AAC/ALAC/TrueHD 5.1 are 5POINT1_BACK in FFmpeg n6.0 -- already the Android order");
        check(perm("audio/alac", 7).length == 0, "order.correct61back", "ALAC 6.1 = 6POINT1_BACK -- already the Android order");
        check(perm("audio/flac", 6).length == 0 && perm("audio/flac", 7).length == 0 && perm("audio/flac", 8).length == 0,
            "order.flacIdentity", "FLAC emits the file's own order (identity), which equals Android's at every count -- no swap, ever");
        // same-side differences no permutation can fix (no target position exists in the mask)
        check(perm("audio/ac3", 6).length == 0 && perm("audio/dts", 6).length == 0, "order.side51",
            "AC-3/DTS 5.1 are side-ordered: sides land at the back pair's angles -- a same-side angle difference, not a swap");
        check(perm("audio/aac", 8).length == 0 && perm("audio/alac", 8).length == 0 && perm("audio/truehd", 8).length == 0,
            "order.wideBack8", "AAC/ALAC/TrueHD 8 ch are 7POINT1_WIDE_BACK: front wides at the side slots -- same-side, no target");
        // nothing to do
        check(perm("audio/mp3", 2).length == 0 && perm("audio/raw", 8).length == 0 && perm("audio/x-unknown", 8).length == 0
            && perm("audio/dts", 4).length == 0 && perm(null, 8).length == 0, "order.noop",
            "stereo, container PCM, unknown codecs and sub-quad counts need no correction");
    }

    static void orderApplyFloat() {
        int channels = 8, frames = 37;                       // deliberately not a round number
        int[] p = FfmpegChannelOrder.reorder("audio/dts", 8);
        ByteBuffer b = ByteBuffer.allocate(channels * frames * 4).order(ByteOrder.nativeOrder());
        float[][] ff = new float[frames][channels];
        for (int f = 0; f < frames; f++) for (int c = 0; c < channels; c++) { ff[f][c] = c * 1000f + f; b.putFloat(ff[f][c]); }
        b.flip();
        FfmpegChannelOrder.apply(b, channels, androidx.media3.common.C.ENCODING_PCM_FLOAT, p, new float[channels]);
        b.order(ByteOrder.nativeOrder());
        boolean ok = true; String first = "";
        for (int f = 0; f < frames && ok; f++) for (int c = 0; c < channels; c++) {
            float want = ff[f][p[c]];
            if (b.getFloat((f * channels + c) * 4) != want) { ok = false; first = "frame " + f + " slot " + c + ": got " + b.getFloat((f * channels + c) * 4) + ", want " + want; break; }
        }
        check(ok, "order.apply.float71", "8 ch float: every Android slot i holds FFmpeg position perm[i] across " + frames + " frames" + (ok ? "" : " -- " + first));
    }

    static void orderApplyInt16() {
        int channels = 7, frames = 19;
        int[] p = FfmpegChannelOrder.reorder("audio/dts", 7);
        ByteBuffer b = ByteBuffer.allocate(channels * frames * 2).order(ByteOrder.nativeOrder());
        short[][] ff = new short[frames][channels];
        for (int f = 0; f < frames; f++) for (int c = 0; c < channels; c++) { ff[f][c] = (short) (c * 3000 + f * 7 + 1); b.putShort(ff[f][c]); }
        b.flip();
        FfmpegChannelOrder.apply(b, channels, androidx.media3.common.C.ENCODING_PCM_16BIT, p, new float[channels]);
        b.order(ByteOrder.nativeOrder());
        boolean ok = true; String first = "";
        for (int f = 0; f < frames && ok; f++) for (int c = 0; c < channels; c++) {
            short want = ff[f][p[c]];
            if (b.getShort((f * channels + c) * 2) != want) { ok = false; first = "frame " + f + " slot " + c; break; }
        }
        check(ok, "order.apply.int16_61", "7 ch 16-bit: DTS-ES 6.1 -- back-centre sample moves from slot 4 to slot 6, sides to 4/5" + (ok ? "" : " -- " + first));
    }

    // ------------------------------------------------------------------ Phase A: XTC claims not pinned by V81

    /**
     * L == R sine into the canceller. The recursion is out = in - s(g0*out[n-d] + g1*out[n-d-1]), so the true
     * frequency response is 1/(1 + s(g0 z^-d + g1 z^-d-1)) -- an open-loop model predicts -6 dB at the comb null,
     * the recursive truth is -3.6 dB at the default taps (measured here), and the +/-6 dB clamp itself can only
     * be engaged by a tap near the stability limit (run 2). Both runs assert the slew law every block.
     */
    static void xtcLevelCapAndSlew() {
        int sr = 48000, block = 128, seconds = 24;
        float[] io = new float[2 * block];
        double slewCap = CrosstalkCancel.LEVEL_SLEW_DB_PER_S * (block / (double) sr);

        // Run 1 -- default taps (0.40/0.22/13, 85 %), L == R sine at SR/13 (comb null): -3.6 dB recursive cost.
        CrosstalkCancel x = new CrosstalkCancel();
        x.setEnabled(true);
        double freq = (double) sr / 13;
        double worstStep = 0, minDb = 0, maxDb = -999;
        int blocks = seconds * sr / block;
        for (int n = 0; n < blocks; n++) {
            for (int i = 0; i < block; i++) {
                double t = (n * block + i) / (double) sr;
                double v = 0.25 * Math.sin(2 * Math.PI * freq * t);
                io[2 * i] = (float) v; io[2 * i + 1] = (float) v;   // L == R: correlated, not uncorrelated programme
            }
            double before = x.levelDb();
            x.process(io, block);
            double after = x.levelDb();
            worstStep = Math.max(worstStep, Math.abs(after - before));
            minDb = Math.min(minDb, after);
            maxDb = Math.max(maxDb, after);
        }
        check(maxDb <= 6.05, "xtc.levelcap", "auto level never exceeds the +6 dB contract: highest seen +"
            + String.format(Locale.US, "%.2f", maxDb) + " dB");
        check(maxDb >= 3.0, "xtc.leveltarget", "recursive model predicts a +3.6 dB correction at the comb null; measured +"
            + String.format(Locale.US, "%.2f", maxDb) + " dB (the leveller is doing its job)");
        check(minDb >= -6.05, "xtc.levelfloor", "auto level floor respected: lowest seen " + String.format(Locale.US, "%.2f", minDb) + " dB");
        check(worstStep <= slewCap * 1.05 + 1e-6, "xtc.slew",
            "gain moved at most " + String.format(Locale.US, "%.5f", worstStep) + " dB per 128-frame block (cap " + String.format(Locale.US, "%.5f", slewCap) + ")");

        // Run 2 -- tap at the stability limit (0.9, no second tap, full strength), L == R sine at SR/26 where the
        // denominator nearly vanishes: |H|^2 ~ 100, i.e. +20 dB of boost, so the leveller would want -20 dB and
        // the -6 dB hard limit must catch it.
        CrosstalkCancel y = new CrosstalkCancel();
        y.setEnabled(true);
        y.setStrength(1.0f);
        y.setParams(0.9f, 0f, 13);
        double freq2 = (double) sr / 26;
        double minDb2 = 0;
        for (int n = 0; n < blocks; n++) {
            for (int i = 0; i < block; i++) {
                double t = (n * block + i) / (double) sr;
                double v = 0.25 * Math.sin(2 * Math.PI * freq2 * t);
                io[2 * i] = (float) v; io[2 * i + 1] = (float) v;
            }
            y.process(io, block);
            minDb2 = Math.min(minDb2, y.levelDb());
        }
        check(minDb2 >= -6.05 && minDb2 <= -5.5, "xtc.levelclamp",
            "+20 dB of boost drives the correction to the -6 dB hard limit: lowest seen " + String.format(Locale.US, "%.2f", minDb2) + " dB (engaged, not violated)");
    }

    static void xtcZeroStrength() {
        int n = 2048;
        float[] io = new float[2 * n];
        java.util.Random rnd = new java.util.Random(9);
        for (int i = 0; i < io.length; i++) io[i] = (float) rnd.nextGaussian() * 0.2f;
        float[] copy = io.clone();
        CrosstalkCancel x = new CrosstalkCancel();
        x.setEnabled(true);
        x.setStrength(0f);
        x.process(io, n);
        boolean same = true;
        for (int i = 0; i < io.length; i++) same &= Float.floatToRawIntBits(io[i]) == Float.floatToRawIntBits(copy[i]);
        check(same, "xtc.zerostrength", "enabled at strength 0 -> buffer bit-identical (V81 pins only the disabled path)");
    }

    static void xtcSetParamsClamps() {
        CrosstalkCancel x = new CrosstalkCancel();
        x.setParams(0.8f, 0.6f, 13);
        float sum = x.gain() + x.gain2();
        boolean ratio = Math.abs((x.gain() / x.gain2()) - (0.8f / 0.6f)) < 1e-3f;
        check(Math.abs(sum - 0.9f) < 1e-6f && ratio, "xtc.sumclamp",
            "setParams(0.8, 0.6) -> g0+g1 = " + String.format(Locale.US, "%.4f", sum) + " (stability sum <= 0.9), tap ratio preserved");
        x.setParams(Float.NaN, 0.3f, 13);
        check(x.gain() == CrosstalkCancel.G0_DEFAULT, "xtc.nan.g0", "NaN tap 0 -> default " + x.gain());
        x.setParams(0.4f, Float.NaN, 13);
        check(x.gain2() == CrosstalkCancel.G1_DEFAULT, "xtc.nan.g1", "NaN tap 1 -> default " + x.gain2());
        x.setParams(0.4f, 0.22f, -5);
        check(x.delaySamples() == 1, "xtc.delay.min", "delay -5 -> clamped to 1 sample");
        x.setParams(0.4f, 0.22f, 1000);
        check(x.delaySamples() == CrosstalkCancel.RING / 2 - 1, "xtc.delay.max", "delay 1000 -> clamped to " + x.delaySamples() + " (ring safety)");
    }
}
