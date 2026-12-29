// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.cinematic;

/**
 * Pure-Java state machine behind the cinematic play/pause animations (host-tested: V51Tests). Holds the truth —
 * {@link #isPlaying()} always mirrors the player — while a transition (progress 0 → 1) is only decoration on top.
 *
 * <p>Rules from the spec: the animation never delays playback (state flips immediately); rapid taps retarget by
 * restarting the transition toward the new state; intensity 0 switches instantly; reduced mode shortens durations;
 * the final visual always matches the real state because progress completes into it.
 */
public final class CinematicState {
    /** Durations (ms): normal per spec 650–900, phoenix 1000–1200, reduced = short + calm. */
    public static final int NORMAL_MS = 780, PHOENIX_MS = 1100, REDUCED_MS = 320;

    private EffectType effect = EffectType.PHOENIX_ASCENSION;
    private boolean playing;
    private boolean animating;
    private float progress = 1f;
    private int direction = 1; // +1 → toward playing, -1 → toward paused
    private float intensity = 1f;
    private boolean reduced;

    public void setEffect(EffectType e) { if (e != null) effect = e; }
    public EffectType effect() { return effect; }

    public void setIntensity(float v) { intensity = v < 0f ? 0f : v > 1f ? 1f : v; }
    public float intensity() { return intensity; }

    public void setReduced(boolean r) { reduced = r; }
    public boolean reduced() { return reduced; }

    /** The player's state — set immediately, animate = decorate with a transition if allowed. */
    public void setPlaying(boolean p, boolean animate) {
        boolean changed = p != playing;
        playing = p;
        if (!animate || !changed || intensity <= 0f) {
            if (changed || !animating) { animating = false; progress = 1f; }
            return;
        }
        direction = p ? 1 : -1;
        progress = 0f; // retarget: restart toward the new state (rapid taps stay truthful)
        animating = true;
    }

    /** Convenience for the button's own tap: flips and animates. Returns the new state. */
    public boolean toggle() {
        setPlaying(!playing, true);
        return playing;
    }

    public boolean isPlaying() { return playing; }
    public boolean isAnimating() { return animating; }
    public float progress() { return progress; }
    public int direction() { return direction; }
    public boolean toPlaying() { return direction > 0; }

    public int durationMs() {
        if (reduced) return REDUCED_MS;
        // the globe's choreography has its own timing: pause 800 ms, play 850 ms (spec 750–850 / 800–900)
        return effect == EffectType.PHOENIX_ASCENSION ? PHOENIX_MS : NORMAL_MS;
    }

    /** Advance the transition; returns true while an animation is still running (keep invalidating). */
    public boolean step(float dtSeconds) {
        if (!animating) return false;
        progress += dtSeconds * 1000f / durationMs();
        if (progress >= 1f) { progress = 1f; animating = false; }
        return animating;
    }

    /** Jump straight to the settled end state (detach / instant). */
    public void settle() { animating = false; progress = 1f; }
}
