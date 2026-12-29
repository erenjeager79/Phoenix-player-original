// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.cinematic;

/**
 * One cinematic effect: its settled resting look (alive when playing, calm when paused) plus the play/pause
 * transition. Implementations own their Paints/shaders, rebuild them in {@link #setSize}, and must not allocate
 * per frame.
 */
public interface EffectRenderer {
    void setSize(float cx, float cy, float r);

    /** Settled look — drawn when no transition runs. `f.playing` drives liveliness. */
    void drawRest(Frame f);

    /** Transition — drawn while the state machine's progress runs 0 → 1; `f.toPlaying` picks the story. */
    void drawTransition(Frame f);
}
