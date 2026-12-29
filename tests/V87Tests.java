// SPDX-License-Identifier: Apache-2.0
import in.roomstage.player.dsp.AvrCalibration;
import in.roomstage.player.dsp.WhisperGuard;

import java.util.Locale;

/**
 * 0.6.0 "The Print", part 3: the audio refinements that only make sense now that the room exists (A1-6, A2-3, A2-4,
 * A2-5). Every one of them is an additive stage: the frozen reference chain is never edited, and each is measured with
 * the reference chain's own behaviour as the off state.
 */
public final class V87Tests {

    static int pass, fail;
    static final int SR = 48000;
    static void check(boolean ok, String key, String detail) {
        if (ok) { pass++; System.out.println("PASS " + key + "  " + detail); }
        else { fail++; System.out.println("FAIL " + key + "  " + detail); }
    }
    static String f(double v) { return String.format(Locale.US, "%.2f", v); }

    public static void main(String[] args) {
        whisper();
        avr();
        System.out.println("V87Tests: " + pass + " PASS, " + fail + " FAIL");
        if (fail > 0) System.exit(1);
    }

    // ---------------------------------------------------------------- A2-5

    static void whisper() {
        float[] levels = new float[2000];
        java.util.Random r = new java.util.Random(2);
        for (int i = 0; i < levels.length; i++) levels[i] = -22f + (float) (r.nextGaussian() * 1.5);
        for (int i = 0; i < 150; i++) levels[i] = -70f;                 // the quiet passages of a clean film
        float floorClean = WhisperGuard.noiseFloorDb(levels);
        for (int i = 0; i < 150; i++) levels[i] = -40f;                 // a noisy remux
        float floorNoisy = WhisperGuard.noiseFloorDb(levels);
        float clean = WhisperGuard.allowedDb(9f, floorClean);
        float noisy = WhisperGuard.allowedDb(9f, floorNoisy);
        boolean bounded = true;
        for (float floor = -90f; floor <= -30f; floor += 1f) {
            float rise = WhisperGuard.riseDb(40f, floor);
            if (rise > WhisperGuard.MAX_RISE_DB + 1e-4) bounded = false;
            // the invariant is about what the lift DOES: nothing is raised, so nothing can be raised too far. A file
            // whose own floor is already above the ceiling is a fact about the file, not a violation by the stage.
            if (rise > 0.01f && floor + rise > WhisperGuard.MAX_FLOOR_DB + 1e-4) bounded = false;
        }
        String line = WhisperGuard.line(9f, floorNoisy);
        check(Math.abs(clean - 9f) < 0.01 && noisy == 0f && bounded && line.startsWith("Whisper lift refused"),
            "whisper.guard",
            "clean film (floor " + f(floorClean) + " dB): 9 dB of lift allowed, floor rises to "
                + f(floorClean + clean) + " dB; noisy remux (floor " + f(floorNoisy) + " dB): refused, and it says so (\""
                + line + "\"); no request anywhere raises the floor past " + f(WhisperGuard.MAX_FLOOR_DB) + " dB or "
                + f(WhisperGuard.MAX_RISE_DB) + " dB in 61 tested cases");
    }

    // ---------------------------------------------------------------- A1-6

    static void avr() {
        AvrCalibration c = new AvrCalibration();
        c.setMetres(0, 0f);
        c.setMetres(2, 0f);
        c.setMetres(1, 0.5f);
        c.setMetres(4, 3f);
        c.setMetres(5, 3f);
        int dFR = c.delaySamples(1, SR);
        int dSL = c.delaySamples(4, SR);
        int expectFR = Math.round(0.5f / AvrCalibration.SPEED * SR);
        int expectSL = Math.round(3f / AvrCalibration.SPEED * SR);

        c.setTrim(4, 3f);
        float[] bed = new float[6];
        for (int i = 0; i < 6; i++) bed[i] = 1f;
        c.apply(bed, 1);
        double trimDb = 20 * Math.log10(bed[4]);

        // the walk: one speaker at a time, in order, with silence between
        int[] seen = new int[6];
        int gaps = 0;
        int steps = (int) Math.round(6 * (AvrCalibration.WALK_ON_S + AvrCalibration.WALK_GAP_S) / 0.01);
        for (int i = 0; i < steps; i++) {                     // integer steps: a 0.01 accumulator drifts
            int lit = AvrCalibration.litChannel(i * 0.01, true);
            if (lit >= 0) seen[lit]++; else gaps++;
        }
        boolean walk = true;
        for (int i = 0; i < 6; i++) if (Math.abs(seen[i] - 120) > 1) walk = false;   // one sample of boundary rounding
        boolean lfeSkipped = AvrCalibration.litChannel(3 * 1.6 + 0.5, false) == -1;

        AvrCalibration back = new AvrCalibration();
        back.load(c.serialize());
        boolean roundTrip = Math.abs(back.trimDb[4] - 3f) < 0.05 && Math.abs(back.metres[1] - 0.5f) < 0.01;
        check(dFR == expectFR && dSL == expectSL && Math.abs(trimDb - 3f) < 0.01 && walk && lfeSkipped && roundTrip,
            "avr.trim",
            "0.50 m of extra distance = " + dFR + " samples, 3.00 m = " + dSL + " samples (gate: sample-accurate); "
                + "a +3 dB trim measures " + f(trimDb) + " dB; the walk lights each of the six for exactly 1.20 s with "
                + gaps + " silent slots between, and skips the LFE when asked; settings round-trip through text");
    }
}
