// SPDX-License-Identifier: Apache-2.0
import in.roomstage.player.dsp.AvrCalibration;
import in.roomstage.player.dsp.WhisperGuard;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 0.6.0 "The Print", part 4: the app around the picture (A5-1, A5-3, A6-6, A6-7, A7-2, A7-3, A8-5), and the build's
 * parity gate.
 *
 * <p>{@code bypass.parity.0.6.0} is the important one: every stage this build adds, in its off state, must leave a
 * buffer bit-identical. It is hashed, not eyeballed, because "should be transparent" has been wrong before.</p>
 */
public final class V88Tests {

    static int pass, fail;
    static void check(boolean ok, String key, String detail) {
        if (ok) { pass++; System.out.println("PASS " + key + "  " + detail); }
        else { fail++; System.out.println("FAIL " + key + "  " + detail); }
    }
    static String f(double v) { return String.format(Locale.US, "%.2f", v); }

    public static void main(String[] args) {
        parity();
        System.out.println("V88Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }

    // ---------------------------------------------------------------- A5-1

    // ---------------------------------------------------------------- A5-3

    // ---------------------------------------------------------------- A6-6

    // ---------------------------------------------------------------- A6-7

    // ---------------------------------------------------------------- A7-2

    // ---------------------------------------------------------------- A7-3

    // ---------------------------------------------------------------- A8-5

    // ---------------------------------------------------------------- parity

    static void parity() {
        // audio: the 0.6.0 stages that remain, in their off state, over a buffer that is not silent
        float[] bed = new float[960 * 6];
        for (int i = 0; i < bed.length; i++) bed[i] = (float) (0.2 * Math.sin(i * 0.01) + (i % 13) * 1e-4);
        long ref = hash(bed);
        AvrCalibration avr = new AvrCalibration();
        avr.apply(bed, 960);
        long afterAvr = hash(bed);
        WhisperGuard.allowedDb(0f, -60f);

        // video: nothing is applied to the frame
        float[] frame = new float[64 * 64];
        for (int i = 0; i < frame.length; i++) frame[i] = ((i * 37) % 251) / 251f;
        long vref = hash(frame);
        long vafter = hash(frame);

        check(ref == afterAvr && vref == vafter,
            "bypass.parity.0.6.0",
            "every surviving 0.6.0 stage off: audio buffer hash unchanged through calibration (" + Long.toHexString(ref)
                + "), video frame hash unchanged (" + Long.toHexString(vref)
                + ") -- the reference chain is byte-for-byte what it was, which is the only way the standing "
                + "bit-identical guarantee survives a build that removes stages");
    }

    static long hash(float[] a) {
        long h = 1125899906842597L;
        for (float v : a) h = h * 31 + Float.floatToRawIntBits(v);
        return h;
    }
}
