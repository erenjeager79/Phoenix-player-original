// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.cinematic;

import android.graphics.Bitmap;
import android.graphics.Canvas;

/**
 * One frame's worth of context handed to the active {@link EffectRenderer} — a single reused instance, so no
 * per-frame allocation. `progress` is only meaningful while a transition runs; rest draws read `playing`.
 */
public final class Frame {
    public Canvas c;
    public float cx, cy, r;          // button centre + body radius (px)
    public float t, dt;              // effect clock (s) and this frame's delta (s)
    public float progress;           // 0 → 1 across the transition
    public boolean animating;        // a transition is running (rest draws read this as "settling")
    public boolean playing;          // real playback state (rest liveliness)
    public boolean toPlaying;        // transition direction: true = toward playing
    public boolean reduced;
    public float intensity;          // 0 → 1
    public Bitmap logo;              // keyed phoenix logo (ascension reveal)
    public Bitmap img;               // keyed subject image for the image-based effects (eagle, tiger, ...)
    public ParticlePool pool;
}
