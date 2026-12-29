// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.cinematic;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;

/**
 * Central animation controller (spec: normalized progress 0→1, one renderer per effect, shared particle pool).
 * Owns the pure {@link CinematicState} truth-machine, the reused {@link Frame} and the pool; WaterOrbView calls
 * {@link #draw} once per visible frame and nothing else — no timers, no per-frame allocation.
 */
public final class CinematicController {
    public final CinematicState state = new CinematicState();
    private final ParticlePool pool = new ParticlePool();
    private final Frame frame = new Frame();
    private final Paint poolPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    /** 0.4.37: removed effects keep their slot with a no-op renderer instead of null — see {@link RetiredRenderer}. */
    private static final EffectRenderer RETIRED = new RetiredRenderer();

    private final EffectRenderer[] all = {
        new PhoenixAscensionRenderer(), new CelestialDragonRenderer(), new SupernovaPortalRenderer(),
        new ArcaneSummoningRenderer(), new CyberSamuraiRenderer(), new MechanicalTitanRenderer(),
        new PrismaticCrystalRenderer(), new LiquidGalaxyRenderer(), new StormGodRenderer(), new KoiSpiritRenderer(),
        new EagleStrikeRenderer(), RETIRED, new ButterflyBloomRenderer(),   // 0.4.34: Tiger Roar removed (slot kept)
        RETIRED, new HowlingWolfRenderer(),                                  // 0.4.34: Angel Wings removed (slot kept)
        new FireworksRenderer(), new LightningStormRenderer(), new AuroraWavesRenderer(),
        new StardustVortexRenderer(), new MandalaSpinRenderer(), new PlasmaShockwaveRenderer()
    };
    private EffectRenderer cur = all[0];
    private float cx, cy, r;
    private Bitmap logo;
    private Bitmap image;

    public void setSize(float cx, float cy, float r) {
        this.cx = cx; this.cy = cy; this.r = r;
        for (EffectRenderer e : all) if (e != null) e.setSize(cx, cy, r);   // belt and braces: never null-deref
        pool.clear();
    }

    /** The keyed phoenix logo the ascension reveal uses (WaterOrbView re-sets it whenever the palette re-keys). */
    public void setLogo(Bitmap b) { logo = b; }

    /** The keyed subject image for the image-based effects (null for canvas effects / phoenix). */
    public void setImage(Bitmap b) { image = b; }

    public void setEffect(EffectType e) {
        if (e == null || e.retired() || all[e.ordinal()] == null) e = EffectType.PHOENIX_ASCENSION; // 0.4.34/0.4.37
        state.setEffect(e);
        cur = all[e.ordinal()];
    }

    /** Player state flipped (from a tap or an external callback): state updates instantly, decoration follows. */
    public void setPlaying(boolean playing) { state.setPlaying(playing, true); }

    /** Style switch / startup: adopt the truth with no animation. */
    public void syncPlaying(boolean playing) { state.setPlaying(playing, false); }

    /** The brief's button-side convenience: flip and animate; returns the new playback state. */
    public boolean togglePlayback() { return state.toggle(); }

    public boolean isPlaying() { return state.isPlaying(); }

    /** 0 = instant switch, 1 = full-intensity transitions. */
    public void setAnimationIntensity(float v) { state.setIntensity(v); }

    /** Reduced motion: the same machine, fixed short 320 ms transitions, no flash layers. */
    public void setReducedEffects(boolean r) { state.setReduced(r); }

    public boolean active() { return state.isAnimating(); }

    /**
     * One frame: advance clocks, run the active renderer (transition or rest), then the shared pool so embers
     * left over from a finished transition keep fading. Called for every fire/cinematic style each visible frame.
     */
    public void draw(Canvas c, float t, float dt, boolean playing) {
        drawBack(c, t, dt, playing);
        drawFront(c);
    }

    /**
     * Everything that belongs <em>under</em> the subject: the frame state, the depth haze and the contact shadow,
     * then the effect itself. Split from {@link #drawFront} so a host can paint its own subject (the front
     * phoenix) between the two and never end up with the shadow on top of it.
     */
    public void drawBack(Canvas c, float t, float dt, boolean playing) {
        state.step(dt);
        pool.step(dt);
        frame.c = c;
        frame.cx = cx; frame.cy = cy; frame.r = r;
        frame.t = t; frame.dt = dt;
        frame.progress = state.progress();
        frame.animating = state.isAnimating();
        frame.playing = state.isPlaying() && playing;
        frame.toPlaying = state.toPlaying();
        frame.reduced = state.reduced();
        frame.intensity = state.intensity();
        frame.logo = logo;
        frame.img = image;
        frame.pool = pool;
        // depth + ripple pass, both hand-tuned per effect (see EffectLook): haze and contact shadow behind
        // the subject, the centre-out ripple and the near parallax motes in front of it.
        EffectLook look = EffectLook.of(state.effect());
        Depth.back(frame, look);
        if (state.isAnimating()) cur.drawTransition(frame);
        else cur.drawRest(frame);
    }

    /** Everything that belongs <em>over</em> the subject: the centre-out ripple, the near motes, the embers. */
    public void drawFront(Canvas c) {
        EffectLook look = EffectLook.of(state.effect());
        Ripple.draw(frame, look);
        Depth.front(frame, look);
        pool.draw(c, poolPaint);
    }
}
