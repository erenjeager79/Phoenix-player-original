// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.cinematic;

/**
 * 0.4.37: the stand-in for a removed effect.
 *
 * <p>0.4.34 deleted Tiger Roar and Angel Wings but kept their <em>slots</em> in the renderer array as {@code null}, so
 * every style index kept its meaning. That was a landmine: {@link CinematicController#setSize} walks the whole array,
 * so the first cinematic style built after that — which is every animation you can pick — dereferenced null and took
 * the app down with it.
 *
 * <p>The slots are now dense: a removed effect occupies its index with this do-nothing renderer, which draws nothing
 * and allocates nothing. No loop over the array can hit a null again, and no guard has to be remembered.
 */
public final class RetiredRenderer implements EffectRenderer {

    /** Nothing to size: this renderer never draws. */
    @Override public void setSize(float cx, float cy, float r) { }

    /** Removed effects are never selected (StyleIndex.resolve and EffectType.forStyle both redirect to Phoenix). */
    @Override public void drawRest(Frame f) { }

    @Override public void drawTransition(Frame f) { }
}
