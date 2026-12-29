package in.roomstage.player.dsp;

import java.util.Locale;

/**
 * 0.6.0 A1-6: real-speaker calibration. Pure Java, host-tested.
 *
 * <p>For the person running the phone into a receiver over HDMI, the phone stops being a screen and becomes a
 * transport, and a transport that cannot trim a channel or delay a speaker is not credible. Two numbers per channel --
 * trim in dB, distance in metres -- plus a walk that lights one speaker at a time so a person can hear which is which.
 * Nothing here needs a microphone: it needs a pink-noise burst per channel and the user's ears.</p>
 */
public final class AvrCalibration {

    /** Speed of sound, m/s. Delay is computed, not guessed. */
    public static final float SPEED = 343f;
    /** Android CHANNEL_OUT_5POINT1 order: the last pair is back-left/back-right. */
    public static final String[] NAMES = {"FL", "FR", "C", "LFE", "BL", "BR"};
    public static final float WALK_ON_S = 1.2f, WALK_GAP_S = 0.4f;

    /** Per-channel trim in dB and distance in metres, defaults neutral. */
    public final float[] trimDb = new float[6];
    public final float[] metres = new float[6];

    public void setTrim(int ch, float db) {
        if (ch >= 0 && ch < 6) trimDb[ch] = Math.max(-12f, Math.min(6f, db));
    }

    public void setMetres(int ch, float m) {
        if (ch >= 0 && ch < 6) metres[ch] = Math.max(0f, Math.min(12f, m));
    }

    /** Delay for one channel in samples, relative to the nearest speaker (so no delay is ever negative). */
    public int delaySamples(int ch, int sampleRate) {
        if (ch < 0 || ch >= 6) return 0;
        float min = Float.MAX_VALUE;
        for (int i = 0; i < 6; i++) if (i != 3) min = Math.min(min, metres[i]);
        if (!Float.isFinite(min) || min == Float.MAX_VALUE) min = 0;
        float extra = Math.max(0, metres[ch] - min);
        return Math.round(extra / SPEED * sampleRate);
    }

    /** Apply trims in place, and the frame of the walk's schedule: which channel is lit at time t, or -1 for silence. */
    public static int litChannel(double seconds, boolean includeLfe) {
        double cycle = 6 * (WALK_ON_S + WALK_GAP_S);
        double t = seconds % cycle;
        if (t < 0) t += cycle;
        int slot = (int) (t / (WALK_ON_S + WALK_GAP_S));
        double within = t - slot * (WALK_ON_S + WALK_GAP_S);
        if (within >= WALK_ON_S) return -1;
        if (!includeLfe && slot == 3) return -1;
        return Math.min(5, slot);
    }

    /** Trim every channel of an interleaved 6-channel bed in place. */
    public void apply(float[] bed, int frames) {
        for (int f = 0; f < frames; f++) {
            int base = f * 6;
            for (int c = 0; c < 6; c++) {
                if (trimDb[c] != 0f) bed[base + c] *= (float) Math.pow(10, trimDb[c] / 20.0);
            }
        }
    }

    public boolean neutral() {
        for (int i = 0; i < 6; i++) if (trimDb[i] != 0f || metres[i] != 0f) return false;
        return true;
    }

    public String serialize() {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < 6; i++) {
            s.append(String.format(Locale.US, "%s %.1f %.2f", NAMES[i], trimDb[i], metres[i]));
            s.append(i == 5 ? "" : ";");
        }
        return s.toString();
    }

    public void load(String text) {
        if (text == null) return;
        String[] parts = text.split(";");
        for (String p : parts) {
            String[] f = p.trim().split(" ");
            if (f.length < 3) continue;
            int ch = -1;
            for (int i = 0; i < 6; i++) {
                // 0.6.0 saved SL/SR labels; they occupy the same Android back-surround slots.
                if (NAMES[i].equals(f[0]) || (i == 4 && "SL".equals(f[0])) || (i == 5 && "SR".equals(f[0]))) ch = i;
            }
            if (ch < 0) continue;
            try {
                setTrim(ch, Float.parseFloat(f[1]));
                setMetres(ch, Float.parseFloat(f[2]));
            } catch (NumberFormatException ignored) {
                // a corrupt entry is dropped rather than fatal
            }
        }
    }
}
