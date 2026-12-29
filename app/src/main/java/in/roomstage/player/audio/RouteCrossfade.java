// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.audio;

/**
 * A1-5 Route-change crossfade: 200 ms, equal power, no click, no dropped block.
 *
 * When the audio route changes (headphones in or out) the renderer's whole tail changes. Instead of cutting,
 * the old path and the new path are both kept alive for 200 ms and mixed with sin/cos gains, so total power is
 * constant across the fade. The old path's tail is the caller's job (it keeps rendering into a scratch buffer);
 * this class owns only the law and the bookkeeping, which is what the acceptance number measures.
 */
public final class RouteCrossfade {

    public static final int FADE_MS = 200;

    private int lengthFrames;
    private int doneFrames;
    private boolean active;

    public RouteCrossfade(int sampleRate) {
        setSampleRate(sampleRate);
    }

    public void setSampleRate(int sampleRate) {
        int sr = sampleRate > 0 ? sampleRate : 48000;
        lengthFrames = Math.max(1, Math.round(sr * (FADE_MS / 1000f)));
        doneFrames = lengthFrames;
        active = false;
    }

    public int lengthFrames() {
        return lengthFrames;
    }

    public boolean active() {
        return active;
    }

    /**
     * Begins a fade. A second call while a fade is in flight is ignored, not restarted: restarting would jump the
     * outgoing gain back to 1 and that jump is exactly the click this class exists to remove. The fade already
     * running is the correct response to a second route change.
     */
    public void start() {
        if (active) return;
        doneFrames = 0;
        active = true;
    }

    /** Cancels immediately: used when the route change was spurious. Gains snap to the new path. */
    public void finish() {
        doneFrames = lengthFrames;
        active = false;
    }

    /** Equal-power gain of the outgoing (old) path, 1 -> 0. */
    public float gainOld() {
        if (!active) return 0f;
        double t = Math.min(1.0, doneFrames / (double) lengthFrames);
        return (float) Math.cos(t * Math.PI * 0.5);
    }

    /** Equal-power gain of the incoming (new) path, 0 -> 1. gainOld^2 + gainNew^2 == 1. */
    public float gainNew() {
        if (!active) return 1f;
        double t = Math.min(1.0, doneFrames / (double) lengthFrames);
        return (float) Math.sin(t * Math.PI * 0.5);
    }

    /** Mixes {@code frames} stereo frames from old and new into out, then advances the law. */
    public void mix(float[] oldPath, float[] newPath, float[] out, int frames, int channels) {
        int n = frames * channels;
        if (!active) {
            System.arraycopy(newPath, 0, out, 0, n);
            return;
        }
        float go = gainOld(), gn = gainNew();
        for (int i = 0; i < n; i++) out[i] = oldPath[i] * go + newPath[i] * gn;
        advance(frames);
    }

    /** Advances the law by the frames actually produced. Never drops a block: every frame gets a gain. */
    public void advance(int frames) {
        if (!active) return;
        doneFrames += Math.max(0, frames);
        if (doneFrames >= lengthFrames) {
            doneFrames = lengthFrames;
            active = false;
        }
    }

    public String status() {
        return active ? "Route change: fading " + Math.round(100f * doneFrames / lengthFrames) + " %"
                : "Route change: settled";
    }
}
