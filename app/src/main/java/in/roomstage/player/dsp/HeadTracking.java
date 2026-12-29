// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.dsp;

/**
 * A1-2 Head-anchored binaural: turns rotation-vector samples into a stable azimuth offset for the renderer.
 *
 * The screen is the anchor: when the head turns, the whole scene must stay where it was in the room. The
 * frozen Binaural maths already adds {@code Scene.facing} to every source azimuth, so this class only has to
 * produce one number, in degrees, and the engine feeds it in as a scene parameter. No frozen file is edited.
 *
 * Anti-nausea rules from the build prompt, all implemented here:
 *   1. two-pole 8 Hz low-pass on the offset (jitter never reaches the image),
 *   2. hard clamp on the per-step displacement (max 200 deg/s),
 *   3. freeze while the device is being handled (accelerometer magnitude away from 1 g),
 *   4. recentre to zero in 300 ms, ramped, never a jump,
 *   5. an instant off switch (setEnabled(false) zeroes the offset and the state).
 *
 * No allocation anywhere: process() is safe on the audio thread.
 */
public final class HeadTracking {

    /** Jitter filter corner. */
    public static final float SMOOTH_HZ = 8f;
    /** Per-step displacement limit, degrees per second. */
    public static final float MAX_STEP_DEG_PER_S = 200f;
    /** Recentre ramp length. */
    public static final float RECENTRE_MS = 300f;
    /** How far the accelerometer magnitude may sit from 1 g before tracking is frozen, m/s^2. */
    public static final float FREEZE_BAND = 1.2f;
    public static final float G = 9.80665f;
    /** A turn larger than this between two samples is treated as a tracking glitch, not a head movement. */
    public static final float GLITCH_DEG = 120f;

    private final float[] lp = new float[2];
    private boolean primed;
    private float yawRef;          // head yaw that counts as straight ahead, degrees
    private float smoothed;        // low-passed offset, degrees
    private float outDeg;          // emitted offset, degrees
    private long lastNanos;
    private boolean frozen;
    private boolean enabled = true;
    private float rampFrom;
    private float rampLeftMs;
    private float prevYaw;
    private int glitches;

    public void setEnabled(boolean on) {
        enabled = on;
        if (!on) reset();
    }

    public boolean enabled() {
        return enabled;
    }

    public void reset() {
        lp[0] = 0f;
        lp[1] = 0f;
        primed = false;
        yawRef = 0f;
        smoothed = 0f;
        outDeg = 0f;
        lastNanos = 0L;
        frozen = false;
        rampFrom = 0f;
        rampLeftMs = 0f;
        prevYaw = 0f;
        glitches = 0;
    }

    /** The offset the renderer should add as Scene.facing, degrees. Zero means "no head anchoring". */
    public float facingDeg() {
        return enabled ? -outDeg : 0f;
    }

    /** Absolute anchored offset, degrees (0 = scene where it was, 45 = scene 45 deg to the left). */
    public float offsetDeg() {
        return enabled ? outDeg : 0f;
    }

    public boolean frozen() {
        return frozen;
    }

    public int glitches() {
        return glitches;
    }

    /**
     * One sensor sample.
     *
     * @param quat            normalised rotation vector quaternion in (w, x, y, z) order, as
     *                        SensorManager.getQuaternionFromVector produces
     * @param accelMagnitude  magnitude of the accelerometer vector, m/s^2 (use 9.80665 to mean "still")
     * @param nanos           System.nanoTime() of the sample
     */
    public void update(float[] quat, float accelMagnitude, long nanos) {
        if (!enabled || quat == null || quat.length < 4) return;
        float yaw = yawDeg(quat);
        if (!primed) {
            primed = true;
            yawRef = yaw;
            prevYaw = yaw;
            lastNanos = nanos;
            smoothed = 0f;
            outDeg = 0f;
            return;
        }
        float dt = (nanos - lastNanos) / 1e9f;
        lastNanos = nanos;
        if (!(dt > 0f)) return;
        if (dt > 0.05f) dt = 0.05f;         // a stalled sensor is not a fast head turn

        float step = wrap(yaw - prevYaw);
        prevYaw = yaw;
        if (Math.abs(step) > GLITCH_DEG) {   // glitch: re-anchor instead of snapping the image
            glitches++;
            yawRef = wrap(yawRef + step);
            return;
        }

        frozen = Math.abs(accelMagnitude - G) > FREEZE_BAND;
        if (frozen) return;                  // hand-held: hold the image exactly where it is

        if (rampLeftMs > 0f) {               // recentring: linear decay, provably done at RECENTRE_MS
            rampLeftMs -= dt * 1000f;
            float k = rampLeftMs / RECENTRE_MS;
            if (k < 0f) k = 0f;
            outDeg = rampFrom * k;
            if (rampLeftMs <= 0f) {
                rampLeftMs = 0f;
                outDeg = 0f;
                smoothed = 0f;
                lp[0] = 0f;
                lp[1] = 0f;
            }
            return;
        }

        float raw = wrap(yaw - yawRef);
        float a = 1f - (float) Math.exp(-2.0 * Math.PI * SMOOTH_HZ * dt);
        lp[0] += a * (raw - lp[0]);
        lp[1] += a * (lp[0] - lp[1]);
        smoothed = lp[1];

        float maxStep = MAX_STEP_DEG_PER_S * dt;
        float delta = smoothed - outDeg;
        if (delta > maxStep) delta = maxStep;
        else if (delta < -maxStep) delta = -maxStep;
        outDeg += delta;
    }

    /** Called on pause, on route change, or from the UI: the head position now becomes straight ahead. */
    public void recentre() {
        // The anchor moves to the head position at the moment recentre was asked for, not to whatever the head is
        // doing 300 ms later: turning during the ramp must not be swallowed by it. The ramp only smooths the
        // displayed correction back to zero.
        if (primed) yawRef = prevYaw;
        rampFrom = outDeg;
        rampLeftMs = RECENTRE_MS;
    }

    /** Yaw about the vertical axis from a (w, x, y, z) quaternion, degrees. */
    public static float yawDeg(float[] q) {
        float w = q[0], x = q[1], y = q[2], z = q[3];
        float siny = 2f * (w * y + x * z);
        float cosy = 1f - 2f * (y * y + z * z);
        return (float) Math.toDegrees(Math.atan2(siny, cosy));
    }

    /** Wrap to (-180, 180]. */
    public static float wrap(float deg) {
        if (!Float.isFinite(deg)) return 0f;
        float d = deg % 360f;
        if (d > 180f) d -= 360f;
        if (d <= -180f) d += 360f;
        return d;
    }

    /** Quaternion for a pure yaw, for tests and for the on-device calibration screen. */
    public static float[] yawQuaternion(float deg) {
        double half = Math.toRadians(deg) * 0.5;
        return new float[]{(float) Math.cos(half), 0f, (float) Math.sin(half), 0f};
    }

    public String status() {
        if (!enabled) return "Head anchoring: off";
        return "Head anchoring: " + Math.round(outDeg) + " deg" + (frozen ? " (held, frozen)" : "");
    }
}
