package in.roomstage.player.dsp;

import java.util.Locale;

/**
 * 0.6.0 A2-5: Whisper Lift v2's missing half -- the part that refuses. Pure Java, host-tested.
 *
 * <p>{@link WhisperLift} has raised quiet dialogue since 0.4.6, and it has always been able to make a noisy film
 * worse: lift a quiet scene by 9 dB and you lift its hiss by 9 dB with it. The fix is not a smaller lift, it is a
 * measurement: estimate the noise floor of the material, work out how far the lift would raise it, and refuse when that
 * crosses the line -- then <b>say the number</b> so the user knows why the slider stopped where it did.</p>
 */
public final class WhisperGuard {

    /** The lift is refused when it would bring the noise floor above this. */
    public static final float MAX_FLOOR_DB = -45f;
    /** Nothing is lifted past this many dB above the floor. */
    public static final float MAX_RISE_DB = 12f;

    private WhisperGuard() {
    }

    /**
     * Noise floor estimate: the 5th percentile of frame level, which is the quietest the film ever gets and therefore
     * the noise it carries. Robust to a loud trailer at the head of the file, unlike a minimum or a mean, and low
     * enough to find quiet passages that only occupy a few percent of the running time.
     */
    public static float noiseFloorDb(float[] frameLevelsDb) {
        if (frameLevelsDb == null || frameLevelsDb.length == 0) return -120f;
        float[] c = frameLevelsDb.clone();
        java.util.Arrays.sort(c);
        // the 5th percentile: the quiet passages of a real film are a few percent of it, and a decile lands above them.
        int at = Math.max(0, Math.min(c.length - 1, c.length / 20));
        return c[at];
    }

    /** What the lift would actually do to the floor, in dB: the honest number to show. */
    public static float riseDb(float requestedDb, float floorDb) {
        float room = MAX_FLOOR_DB - floorDb;
        if (room <= 0) return 0f;
        return Math.min(Math.min(requestedDb, MAX_RISE_DB), room);
    }

    /** The level to use: the request, capped by what the material can carry. */
    public static float allowedDb(float requestedDb, float floorDb) {
        if (requestedDb <= 0) return 0f;
        float rise = riseDb(requestedDb, floorDb);
        return rise <= 0.01f ? 0f : rise;
    }

    public static String line(float requestedDb, float floorDb) {
        float allowed = allowedDb(requestedDb, floorDb);
        if (allowed <= 0.01f && requestedDb > 0) {
            return String.format(Locale.US,
                "Whisper lift refused: the noise floor is %.0f dB, and any lift would bring it above %.0f dB",
                floorDb, MAX_FLOOR_DB);
        }
        if (requestedDb <= 0) return "Whisper lift: off";
        return String.format(Locale.US, "Whisper lift: %.1f dB (noise floor %.0f dB, raised to %.0f dB)",
            allowed, floorDb, floorDb + allowed);
    }
}
