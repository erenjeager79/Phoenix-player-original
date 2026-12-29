// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.widget.ImageView;

/**
 * Centre play / pause button. {@link #STYLE_ORB}: the water orb (drawn at runtime, see {@link WaterOrb}): glow and water
 * tail behind, the rotating water surface with 0.4.8 caustic veins, then the static limb shading, highlight, splashing foam
 * rim with droplets, and the icon (white at {@link OrbTheme#iconAlpha} with a soft dark shadow). {@link #STYLE_GLASS}: the
 * 0.4.6 glass circle, unchanged.
 *
 * <p>0.4.8 effects (OrbTheme toggles, all cheap): caustics in the surface render, rising bubbles clipped to the disc, a
 * gentle squash/stretch wobble, an orbiting glint that follows the spin, a pulsing glow halo, a shimmer arc sweeping the foam
 * rim, and two expanding rings on every tap / play-pause toggle. The theme's colours rebuild the static layers
 * ({@link #themeChanged()}).
 *
 * <p>Animation: only while the button is really visible (controls shown, window visible: not hidden, not in PiP / the
 * background / screen off) — one {@code postInvalidateOnAnimation} per frame, no timers. The static layers are cached
 * bitmaps built once per size; a frame is one table lookup per surface pixel + a handful of canvas ops.
 */
public final class WaterOrbView extends ImageView {
    /** 0.4.19: the animated styles, contiguous: 0 orb, 1 glass, 2 Phoenix (front), 3..21 the twenty cinematic
     *  effects in picker order, 22 the Rive Plasma Shockwave ring, 23 the iridescent liquid-glass orb.
     *  Abyssal Globe and Droplet Swarm were removed, so every index after them moved down one or two. */
    public static final int STYLE_ORB = 0, STYLE_GLASS = 1, STYLE_PHX_FRONT = 2, STYLE_PLASMA = 22,
        STYLE_IRIDESCENT = 23,
        /** 0.4.22: turbulent plasma vortex (mesh-warped procedural plasma ring + shockwave corona). */
        STYLE_PLASMA_VORTEX = 24,
        /** 0.4.22: 3D orbital particle nucleus (mesh-warped particle sphere + orbital comet planes). */
        STYLE_ORBITAL_VORTEX = 25,
        /** 0.4.26: the user's own imported clip as the button ("My animation 1"). */
        STYLE_MY_CLIP = 26,
        /** 0.4.30: eight imported clips live in the list side by side — styles 26…33. */
        STYLE_MY_CLIP_LAST = 26 + ClipFrames.SLOTS - 1;
    public static final String[] STYLE_NAMES = {"Water orb", "Classic glass", "Phoenix (front)",
        "Celestial Dragon", "Supernova Portal", "Arcane Summoning", "Cyber Samurai", "Mechanical Titan",
        "Prismatic Crystal", "Liquid Galaxy", "Storm God", "Koi Spirit", "Eagle Strike", "" /* 13 retired 0.4.34 */,
        "Butterfly Bloom", "" /* 15 retired 0.4.34 */, "Howling Wolf", "Fireworks", "Lightning Storm", "Aurora Waves",
        "Stardust Vortex", "Mandala Spin", "Plasma Shockwave", "Iridescent orb", "Plasma Vortex",
        "Orbital Vortex", "My animation 1", "My animation 2", "My animation 3", "My animation 4",
        "My animation 5", "My animation 6", "My animation 7", "My animation 8"};

    /** Styles ≥ 2: animated button styles whose symbol IS the animation (no play/pause glyph on them). */
    public static boolean isFx(int s) { return s >= STYLE_PHX_FRONT; }

    /** Styles 2..21: the cinematic controller's effects (the two 0.4.22 vortexes and the orb render themselves). */
    /** Styles 2..22: Phoenix (front) + the twenty cinematic effects, the last of which is Plasma Shockwave (22).
     *  0.4.25: this used to stop at 21, so style 22 fell through to the plain water orb — the shockwave never ran. */
    public static boolean isCine(int s) { return s >= STYLE_PHX_FRONT && s <= 22; }

    /** 0.4.22: the two self-rendering vortex styles (each owns a View render core, like the iridescent orb). */
    public static boolean isVortex(int s) { return s == STYLE_PLASMA_VORTEX || s == STYLE_ORBITAL_VORTEX; }

    /** 0.4.26: the user's own clips (styles 26…33) — self-rendering like the vortexes, drawn from baked frames. */
    public static boolean isClip(int s) { return s >= STYLE_MY_CLIP && s <= STYLE_MY_CLIP_LAST; }

    private int style = -1;
    /** 0.4.21: the button's own long press (water orb → orb settings, animated styles → Effect tuning). */
    private Runnable settingsAction;
    private final WaterOrb.Spin spin = new WaterOrb.Spin();
    private WaterOrb body;
    private Bitmap bodyBmp, back, front, bubbleBmp, glintBmp;
    private FireFx fx;
    private in.roomstage.player.cinematic.CinematicController cine;
    /** 0.4.18: render core of the iridescent orb (texture + mesh warp + wave rim), reused, never attached. */
    private IridescentOrbPlayPauseView irid;
    private float iridT;
    /** 0.4.22: the two vortex render cores and their own clocks. */
    private PlasmaVortexPlayPauseView pvortex;
    private OrbitalVortexPlayPauseView ovortex;
    /** 0.4.26: "My animation" — the user's imported clip, drawn from baked frames. */
    private ClipPlayPauseView clipView;
    private float vortexT;
    /** 0.4.26: "My animation" clock. */
    private float clipT;
    /** 0.4.19: Button effects ON → the front phoenix also flies over whatever style is chosen. */
    private FireFx fxOverlay;
    private boolean effectsOn = true;
    private String builtFxTheme;
    /** The logo, decoded once for every front-phoenix button (FireFx only keys / recolours a copy). */
    private static Bitmap phoenixLogo;
    /** 0.4.15: keyed subject images for the image-based effects, decoded once per resource name. */
    private final java.util.HashMap<String, Bitmap> fxImgCache = new java.util.HashMap<>();

    private Bitmap fxImage(String name) {
        Bitmap b = fxImgCache.get(name);
        if (b == null) {
            int id = getResources().getIdentifier(name, "drawable", getContext().getPackageName());
            if (id != 0) b = android.graphics.BitmapFactory.decodeResource(getResources(), id);
            if (b != null) fxImgCache.put(name, b);
        }
        return b;
    }
    private final Paint bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint backPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint bubblePaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint glintPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint ripplePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shimmerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF bodyRect = new RectF(), rimRect = new RectF();
    private long lastFrameNs;
    private boolean visibleNow;
    private float press = 1f;
    /** 0.4.8 effect clock (seconds, advances only while drawing) and the last tap / toggle, for the ripple rings. */
    private float effectT;
    private long rippleStartMs;
    /** 0.4.8 bubbles: {x0, y0, speed, sizePx, phase} in disc-normalised coordinates. */
    private float[][] bubbles;
    private float cx, cy, bodyR;
    private String builtTheme;
    /** Average cost of drawing the surface (render + upload + draw), µs, for the Look screen ("measured"). */
    public static volatile float avgCostUs;

    public WaterOrbView(Context c, int style) {
        super(c);
        setScaleType(ScaleType.FIT_CENTER);
        setClickable(true);
        setFocusable(true);
        setStyle(style);
    }

    public int style() { return style; }

    /**
     * 0.4.21: what a long press on this button opens. Handled inside the view (see {@link #onTouchEvent}) so
     * the gesture can never be swallowed by another listener — before this, a long press on an animated style
     * could end up opening the Play button list instead of the animation's settings.
     */
    public void setOnSettingsLongPress(Runnable r) { settingsAction = r; }

    /** Water orb, classic glass, or one of the 0.5.0 fire effects (live switch from Look). */
    public void setStyle(int s) {
        if (s == style) return;
        style = s >= 0 && s < STYLE_NAMES.length ? s : STYLE_ORB;
        if (style == STYLE_GLASS) {
            setBackground(GlassUi.touchable(getContext(), false, true));
            GlassUi.kind(this, GlassUi.KIND_CENTER);
        } else {
            setBackground(null);
            GlassUi.kind(this, 0); // not re-styled as glass
        }
        if (!isClip(style) && clipView != null) { clipView.recycleFrames(); clipView = null; } // free the clip's RAM
        if (getWidth() > 0) buildLayers(getWidth(), getHeight()); // the layers belong to the style (glass has none)
        if (style >= 2 && cine != null) cine.syncPlaying(spin.playing); // adopt truth with no animation
        applyIconStyle();
        requestLayout();
        invalidate();
    }

    /** Icon colour: theme icon colour on glass, white at OrbTheme.iconAlpha with a soft dark shadow on orb / fire. */
    public void applyIconStyle() {
        boolean orbLike = style != STYLE_GLASS;
        if (getDrawable() instanceof GlassUi.IconDrawable) {
            GlassUi.IconDrawable d = (GlassUi.IconDrawable) getDrawable();
            d.fixedColor = orbLike ? 0xFFFFFFFF : 0;
            d.shadow = orbLike;
            d.setAlpha(orbLike ? Math.round(OrbTheme.current.iconAlpha * 255 / 100f) : 255);
            d.invalidateSelf();
        }
        int size = Math.max(getWidth(), getHeight());
        // 0.4.21: the water orb and every animated style draw no glyph at all, so they need no icon padding;
        // only the classic glass button still paints its centred icon.
        if (size > 0) { int pad = orbLike ? 0 : Math.round(size * 0.28f); setPadding(pad, pad, pad, pad); }
    }

    /** 0.4.19: Button effects ON = the front phoenix also animates over whatever style is chosen. */
    public void setEffectsEnabled(boolean on) {
        if (effectsOn == on) return;
        effectsOn = on;
        if (getWidth() > 0 && getHeight() > 0) buildLayers(getWidth(), getHeight());
        kick();
        invalidate();
    }

    /** 0.4.8: the OrbTheme changed (dialog or paste); rebuild the static layers and restyle the icon. */
    public void themeChanged() {
        if (getWidth() > 0 && getHeight() > 0) buildLayers(getWidth(), getHeight());
        applyIconStyle();
        invalidate();
    }

    /** Playing: it spins; paused: it eases to a stop over 0.6 s. Either way the tap fires a ripple. The
     *  animated styles (≥ 2) route through the cinematic controller — state flips now, decoration follows. */
    public void setPlaying(boolean playing) {
        if (spin.playing == playing) return;
        spin.playing = playing;
        playingNow = playing;
        toggleStartMs = SystemClock.uptimeMillis();     // 0.4.32: the play↔pause wave starts here
        if (style >= 2 && cine != null) cine.setPlaying(playing);
        rippleStartMs = SystemClock.uptimeMillis();
        kick();
    }

    private void kick() { if (style != STYLE_GLASS && visibleNow) { lastFrameNs = 0; postInvalidateOnAnimation(); } }

    @Override public void onVisibilityAggregated(boolean isVisible) {
        super.onVisibilityAggregated(isVisible);
        visibleNow = isVisible;
        if (isVisible) kick();
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        buildLayers(w, h);
        applyIconStyle();
    }

    private void buildLayers(int w, int h) {
        if (w <= 0 || h <= 0) return;
        float size = Math.min(w, h);
        cx = w / 2f; cy = h / 2f; bodyR = size * 0.37f;
        if (style == STYLE_GLASS) { fx = null; cine = null; return; } // glass paints itself; no layers
        if (style == STYLE_IRIDESCENT) { // 0.4.18: the orb paints itself and owns no layers
            fx = null;
            cine = null;
            if (irid == null) irid = new IridescentOrbPlayPauseView(getContext());
            return;
        }
        if (isClip(style)) { // 0.4.26+: the user's clip paints itself and owns no layers
            fx = null;
            cine = null;
            fxOverlay = null;
            if (clipView == null) clipView = new ClipPlayPauseView(getContext());
            clipView.setSlot(ClipFrames.slotOfStyle(style));   // 0.4.30: one view, eight slots
            clipView.reload();                                 // a fresh import (or a layout change) reloads
            return;
        }
        if (isVortex(style)) { // 0.4.22: the vortexes paint themselves and own no layers
            fx = null;
            cine = null;
            fxOverlay = null;
            if (style == STYLE_PLASMA_VORTEX) {
                if (pvortex == null) pvortex = new PlasmaVortexPlayPauseView(getContext());
            } else if (ovortex == null) {
                ovortex = new OrbitalVortexPlayPauseView(getContext());
            }
            return;
        }
        if (isCine(style)) { // 0.4.10 animated styles: front rest (FireFx) + the shared cinematic controller
            FxTheme fth = FxTheme.live[0]; // only the front-phoenix palette remains
            builtFxTheme = fth.encode();
            builtTheme = null;
            if (phoenixLogo == null) {
                int id = getResources().getIdentifier("ic_phoenix_fg", "drawable", getContext().getPackageName());
                if (id != 0) phoenixLogo = android.graphics.BitmapFactory.decodeResource(getResources(), id);
            }
            if (cine == null) cine = new in.roomstage.player.cinematic.CinematicController();
            if (style == STYLE_PHX_FRONT) {
                fx = new FireFx(style, w, h, bodyR, fth, phoenixLogo);
                cine.setLogo(fx.bird()); // ascension reveals this same keyed logo
                cine.setImage(null);
            } else {
                fx = null;
                in.roomstage.player.cinematic.EffectType eff = in.roomstage.player.cinematic.EffectType.forStyle(style);
                cine.setEffect(eff);
                cine.setImage(eff.imageRes != null ? fxImage(eff.imageRes) : null);
            }
            if (style != STYLE_PHX_FRONT && effectsOn) { // 0.4.19: both animations, one depth pass
                if (phoenixLogo == null) {
                    int id = getResources().getIdentifier("ic_phoenix_fg", "drawable", getContext().getPackageName());
                    if (id != 0) phoenixLogo = android.graphics.BitmapFactory.decodeResource(getResources(), id);
                }
                fxOverlay = new FireFx(STYLE_PHX_FRONT, w, h, bodyR, fth, phoenixLogo);
            } else {
                fxOverlay = null;
            }
            cine.setSize(cx, cy, bodyR);
            cine.syncPlaying(spin.playing);
            return;
        }
        fx = null;
        cine = null;
        OrbTheme th = OrbTheme.current;
        builtTheme = th.encode();
        float r = bodyR;
        int n = Math.max(32, Math.min(192, Math.round(2 * r)));
        body = new WaterOrb(n);
        bodyBmp = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        bodyRect.set(cx - r, cy - r, cx + r, cy + r);
        rimRect.set(cx - r * 1.06f, cy - r * 1.06f, cx + r * 1.06f, cy + r * 1.06f);
        back = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        front = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        drawBack(new Canvas(back), cx, cy, r, w, th);
        drawFront(new Canvas(front), cx, cy, r, th);
        buildEffects(r);
    }

    /** 0.4.8: one soft bubble dot and one soft glint blob, plus the fixed bubble seeds. */
    private void buildEffects(float r) {
        int bs = Math.max(8, Math.round(r * 0.14f));
        bubbleBmp = Bitmap.createBitmap(bs, bs, Bitmap.Config.ARGB_8888);
        Canvas bc = new Canvas(bubbleBmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new RadialGradient(bs / 2f, bs / 2f, bs / 2f, 0xE0FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        bc.drawCircle(bs / 2f, bs / 2f, bs / 2f, p);
        int gs = Math.max(12, Math.round(r * 0.55f));
        glintBmp = Bitmap.createBitmap(gs, gs, Bitmap.Config.ARGB_8888);
        Canvas gc = new Canvas(glintBmp);
        Paint g = new Paint(Paint.ANTI_ALIAS_FLAG);
        g.setShader(new RadialGradient(gs / 2f, gs / 2f, gs / 2f,
            new int[]{0x9CFFFFFF, 0x38FFFFFF, 0x00FFFFFF}, new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        gc.drawCircle(gs / 2f, gs / 2f, gs / 2f, g);
        java.util.Random rnd = new java.util.Random(48);
        bubbles = new float[8][5];
        for (int i = 0; i < bubbles.length; i++) {
            float a = rnd.nextFloat() * (float) Math.PI * 2, d = rnd.nextFloat() * 0.72f;
            bubbles[i][0] = (float) Math.cos(a) * d;                  // x0
            bubbles[i][1] = rnd.nextFloat();                          // rise offset
            bubbles[i][2] = 0.05f + rnd.nextFloat() * 0.07f;          // rise speed (disc units / s)
            bubbles[i][3] = r * (0.035f + rnd.nextFloat() * 0.045f);  // radius px
            bubbles[i][4] = rnd.nextFloat() * 6.28f;                  // wobble phase
        }
        ripplePaint.setStyle(Paint.Style.STROKE);
        ripplePaint.setStrokeWidth(Math.max(1.5f, r * 0.045f));
        shimmerPaint.setStyle(Paint.Style.STROKE);
        shimmerPaint.setStrokeWidth(Math.max(1.5f, r * 0.055f));
        shimmerPaint.setStrokeCap(Paint.Cap.ROUND);
        shimmerPaint.setColor(0xFFFFFFFF);
        ripplePaint.setColor(0xFFFFFFFF);
    }

    /** Glow (soft halo just outside the rim, pulsing at draw time) and the water tail (0.4.8: toggle + theme colours). */
    private static void drawBack(Canvas c, float cx, float cy, float r, int w, OrbTheme th) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float gr = r * 1.24f;
        int glow = th.glow;
        float gs = OrbTheme.clamp(th.glowStrength, 0, 100) / 50f; // 50 = the 0.4.7 look
        int peak = Math.min(0xD0, Math.round(0x70 * gs));
        p.setShader(new RadialGradient(cx, cy, gr,
            new int[]{UiTheme.withAlpha(glow, 0), UiTheme.withAlpha(glow, 0), UiTheme.withAlpha(glow, peak), UiTheme.withAlpha(glow, 0)},
            new float[]{0f, 0.78f, 0.84f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, gr, p);
        if (!th.tail) return;
        // tail: a tapered stream from the right rim, curving slightly down, fading out
        Path t = new Path();
        float tip = Math.min(w - 1f, cx + r * 1.40f);
        t.moveTo(cx + r * 0.80f, cy - r * 0.30f);
        t.cubicTo(cx + r * 1.05f, cy - r * 0.28f, tip - r * 0.12f, cy - r * 0.02f, tip, cy + r * 0.10f);
        t.cubicTo(tip - r * 0.16f, cy + r * 0.16f, cx + r * 1.02f, cy + r * 0.26f, cx + r * 0.84f, cy + r * 0.30f);
        t.close();
        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        tp.setShader(new LinearGradient(cx + r * 0.8f, cy, tip, cy,
            new int[]{UiTheme.withAlpha(th.bands[2], 0xF0), UiTheme.withAlpha(th.bands[0], 0xC0), UiTheme.withAlpha(th.foam, 0x10)},
            new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        c.drawPath(t, tp);
        Paint te = new Paint(Paint.ANTI_ALIAS_FLAG);
        te.setStyle(Paint.Style.STROKE);
        te.setStrokeWidth(Math.max(1f, r * 0.035f));
        te.setShader(new LinearGradient(cx + r * 0.8f, cy, tip, cy, 0xE0FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        Path edge = new Path();
        edge.moveTo(cx + r * 0.86f, cy - r * 0.29f);
        edge.cubicTo(cx + r * 1.05f, cy - r * 0.27f, tip - r * 0.12f, cy - r * 0.02f, tip, cy + r * 0.10f);
        c.drawPath(edge, te);
        Paint dp = new Paint(Paint.ANTI_ALIAS_FLAG);
        dp.setColor(UiTheme.withAlpha(th.foam, 0xB0));
        c.drawCircle(Math.min(w - r * 0.05f, tip + r * 0.04f), cy + r * 0.20f, r * 0.030f, dp);
        c.drawCircle(tip - r * 0.10f, cy + r * 0.28f, r * 0.020f, dp);
    }

    /** Static front layers: limb shading, highlights, the splashing foam rim and droplets (0.4.8: theme foam colour). */
    private static void drawFront(Canvas c, float cx, float cy, float r, OrbTheme th) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        // limb darkening (makes the surface read as a sphere) and a cool bottom-right shadow
        p.setShader(new RadialGradient(cx - r * 0.18f, cy - r * 0.22f, r * 1.22f, new int[]{0x00000000, 0x00000000, 0x6A1E2A4E}, new float[]{0f, 0.62f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, r, p);
        // big soft highlight upper-left (static)
        p.setShader(new RadialGradient(cx - r * 0.34f, cy - r * 0.44f, r * 0.62f, new int[]{0x9CFFFFFF, 0x30FFFFFF, 0x00FFFFFF}, new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        c.save();
        c.rotate(-28, cx - r * 0.34f, cy - r * 0.44f);
        c.scale(1.35f, 0.72f, cx - r * 0.34f, cy - r * 0.44f);
        c.drawCircle(cx - r * 0.34f, cy - r * 0.44f, r * 0.62f, p);
        c.restore();
        p.setShader(null);
        p.setColor(0xD8FFFFFF); // small sharp highlight
        c.drawOval(new RectF(cx - r * 0.52f, cy - r * 0.62f, cx - r * 0.30f, cy - r * 0.50f), p);
        // reflected light along the lower-right inside the rim
        Paint arc = new Paint(Paint.ANTI_ALIAS_FLAG);
        arc.setStyle(Paint.Style.STROKE);
        arc.setStrokeWidth(r * 0.06f);
        arc.setStrokeCap(Paint.Cap.ROUND);
        arc.setColor(0x50FFFFFF);
        c.drawArc(new RectF(cx - r * 0.84f, cy - r * 0.84f, cx + r * 0.84f, cy + r * 0.84f), 15, 70, false, arc);
        // foam rim: uneven ring between two noisy radii, theme foam to white
        int foam = th.foam;
        Path ring = new Path();
        ring.setFillType(Path.FillType.EVEN_ODD);
        int steps = 180;
        for (int k = 0; k <= steps; k++) {
            double a = 2 * Math.PI * k / steps;
            float ro = (float) (r * (1.035 + 0.020 * Math.sin(5 * a + 0.7) + 0.014 * Math.sin(11 * a + 2.1) + 0.010 * Math.sin(23 * a)));
            float x = cx + (float) Math.cos(a) * ro, y = cy + (float) Math.sin(a) * ro;
            if (k == 0) ring.moveTo(x, y); else ring.lineTo(x, y);
        }
        ring.close();
        for (int k = 0; k <= steps; k++) {
            double a = -2 * Math.PI * k / steps;
            float ri = (float) (r * (0.975 + 0.010 * Math.sin(7 * a + 1.1) + 0.006 * Math.sin(17 * a + 0.3)));
            float x = cx + (float) Math.cos(a) * ri, y = cy + (float) Math.sin(a) * ri;
            if (k == 0) ring.moveTo(x, y); else ring.lineTo(x, y);
        }
        ring.close();
        Paint foamP = new Paint(Paint.ANTI_ALIAS_FLAG);
        foamP.setShader(new android.graphics.SweepGradient(cx, cy, new int[]{0xF2FFFFFF, UiTheme.withAlpha(foam, 0xE6), 0xF8FFFFFF, UiTheme.withAlpha(foam, 0xE0), 0xF2FFFFFF}, null));
        c.drawPath(ring, foamP);
        // splash blobs on the rim and droplets breaking off (fixed pattern)
        Paint drop = new Paint(Paint.ANTI_ALIAS_FLAG);
        java.util.Random rnd = new java.util.Random(47);
        for (int k = 0; k < 26; k++) {
            double a = 2 * Math.PI * (k + rnd.nextFloat() * 0.6) / 26;
            float d = r * (1.0f + rnd.nextFloat() * 0.05f), s = r * (0.018f + rnd.nextFloat() * 0.035f);
            drop.setColor(rnd.nextBoolean() ? 0xF0FFFFFF : UiTheme.withAlpha(foam, 0xE0));
            c.drawCircle(cx + (float) Math.cos(a) * d, cy + (float) Math.sin(a) * d, s, drop);
        }
        float[][] drops = {{-50, 1.12f, 0.030f}, {-38, 1.18f, 0.018f}, {-62, 1.20f, 0.014f}, {130, 1.12f, 0.026f}, {142, 1.19f, 0.016f}, {118, 1.17f, 0.012f},
            {200, 1.10f, 0.020f}, {-115, 1.13f, 0.016f}, {60, 1.12f, 0.014f}};
        for (float[] dd : drops) {
            double a = Math.toRadians(dd[0]);
            drop.setColor(0xD8FFFFFF);
            c.drawCircle(cx + (float) Math.cos(a) * r * dd[1], cy + (float) Math.sin(a) * r * dd[1], r * dd[2], drop);
        }
    }

    @Override protected void onDraw(Canvas c) {
        if (style == STYLE_IRIDESCENT) { // 0.4.18: no glyph, no chrome — the liquid sphere IS the control
            long now = SystemClock.elapsedRealtimeNanos();
            float dt = lastFrameNs == 0 ? 0f : (now - lastFrameNs) / 1e9f;
            lastFrameNs = now;
            if (dt > 0.1f) dt = 0.1f;
            pressAnimating();
            float pulse = 0f;                       // 0..1 through the 400 ms jelly, 0 once it has landed
            if (rippleStartMs != 0) {
                long since = now / 1000000L - rippleStartMs;
                if (since >= 0 && since < 400L) pulse = since / 400f;
            }
            iridT += dt * (spin.playing ? 1.35f : 0.75f);
            if (irid == null) irid = new IridescentOrbPlayPauseView(getContext());
            irid.paintOrb(c, cx, cy, bodyR * 0.98f, iridT, spin.playing, pulse, press);
            // No super.onDraw(c): the sphere is the whole symbol, so the play/pause glyph never appears.
            notePlayState();
            drawToggleWave(c, cx, cy, bodyR);
            if (visibleNow && isShown()) postInvalidateOnAnimation(); else lastFrameNs = 0;
            return;
        }
        if (isClip(style)) { // 0.4.26+: the user's own animation IS the button
            long now = SystemClock.elapsedRealtimeNanos();
            float dt = lastFrameNs == 0 ? 0f : (now - lastFrameNs) / 1e9f;
            lastFrameNs = now;
            if (dt > 0.1f) dt = 0.1f;
            pressAnimating();
            float burst = 0f;
            if (rippleStartMs != 0) {
                long since = now / 1000000L - rippleStartMs;
                if (since >= 0 && since < 350L) burst = since / 350f;
            }
            clipT += dt;
            if (clipView == null) clipView = new ClipPlayPauseView(getContext());
            clipView.setSlot(ClipFrames.slotOfStyle(style));
            clipView.paint(c, cx, cy, bodyR * 1.25f, clipT, spin.playing, burst, press, getContext());
            // No super.onDraw(c): no glyph, no chrome — the clip is the whole symbol.
            notePlayState();
            drawToggleWave(c, cx, cy, bodyR);
            if (visibleNow && isShown()) postInvalidateOnAnimation(); else lastFrameNs = 0;
            return;
        }
        if (isVortex(style)) { // 0.4.22: plasma vortex / orbital vortex — the effect IS the button
            long now = SystemClock.elapsedRealtimeNanos();
            float dt = lastFrameNs == 0 ? 0f : (now - lastFrameNs) / 1e9f;
            lastFrameNs = now;
            if (dt > 0.1f) dt = 0.1f;
            pressAnimating();
            // the tap burst: 350 ms for the plasma ring, 380 ms for the orbital impulse
            float burstMs = style == STYLE_PLASMA_VORTEX ? 350f : 380f;
            float burst = 0f;
            if (rippleStartMs != 0) {
                long since = now / 1000000L - rippleStartMs;
                if (since >= 0 && since < (long) burstMs) burst = since / burstMs;
            }
            vortexT += dt * (spin.playing ? 1f : 0.55f);
            if (style == STYLE_PLASMA_VORTEX) {
                if (pvortex == null) pvortex = new PlasmaVortexPlayPauseView(getContext());
                pvortex.paintVortex(c, cx, cy, bodyR * 1.25f, vortexT, spin.playing, burst, press);
            } else {
                if (ovortex == null) ovortex = new OrbitalVortexPlayPauseView(getContext());
                ovortex.paintVortex(c, cx, cy, bodyR * 1.15f, vortexT, spin.playing, burst, press);
            }
            // No super.onDraw(c): there is no play/pause glyph, no chrome — only the effect is visible.
            notePlayState();
            drawToggleWave(c, cx, cy, bodyR);
            if (visibleNow && isShown()) postInvalidateOnAnimation(); else lastFrameNs = 0;
            return;
        }
        if (isCine(style)) { // 0.4.10: animated styles share the orb's clock / visibility / ripple contract
            long now = SystemClock.elapsedRealtimeNanos();
            float dt = lastFrameNs == 0 ? 0f : (now - lastFrameNs) / 1e9f;
            lastFrameNs = now;
            if (dt > 0.1f) dt = 0.1f; // after a pause in drawing: no jump
            pressAnimating(); // the squeeze actually runs for the animated styles too
            effectT += dt * (spin.playing ? 1.55f : 0.65f); // calm while paused, alive while playing
            FxTheme fth = FxTheme.live[0];
            if (builtFxTheme == null || !builtFxTheme.equals(fth.encode())) buildLayers(getWidth(), getHeight()); // live palette edits
            c.save();
            if (press != 1f) c.scale(press, press, cx, cy);
            boolean phoenixAlone = style == STYLE_PHX_FRONT;
            if (phoenixAlone && fx != null && cine != null && !cine.active()) {
                cine.drawBack(c, effectT, dt, spin.playing);              // haze + shadow UNDER the bird
                fx.draw(c, effectT, dt, spin.playing, now, rippleStartMs); // the resting bird
                cine.drawFront(c);
            } else {
                if (cine != null) cine.drawBack(c, effectT, dt, spin.playing);
                // 0.4.19: Button effects ON → the front phoenix flies along with the chosen style
                if (fxOverlay != null) fxOverlay.draw(c, effectT, dt, spin.playing, now, rippleStartMs);
                if (cine != null) cine.drawFront(c);
            }
            // No super.onDraw(c) here: on the animated styles the animation IS the symbol — the
            // play/pause glyph is never drawn (paused = calm, playing = alive).
            c.restore();
            notePlayState();
            drawToggleWave(c, cx, cy, bodyR);
            if (visibleNow && isShown()) postInvalidateOnAnimation(); else lastFrameNs = 0;
            return;
        }
        if (style == STYLE_ORB && body != null) {
            long now = SystemClock.elapsedRealtimeNanos();
            float dt = lastFrameNs == 0 ? 0f : (now - lastFrameNs) / 1e9f;
            lastFrameNs = now;
            if (dt > 0.1f) dt = 0.1f; // after a pause in drawing: no jump
            spin.step(dt);
            effectT += dt;
            OrbTheme th = OrbTheme.current;
            if (builtTheme == null || !builtTheme.equals(th.encode())) buildLayers(getWidth(), getHeight()); // live theme edits
            // wobble: a gentle squash & stretch (press squeeze multiplies in)
            float ps = press;
            float wx = th.wobble ? 0.012f * (float) Math.sin(effectT * 3) : 0f;
            boolean scaled = ps != 1f || wx != 0f;
            if (scaled) { c.save(); c.scale(ps * (1 + wx), ps * (1 - wx), cx, cy); }
            // glow halo: back layer with a slow ±20 % pulse (0.4.8 light effects ride the caustics toggle)
            backPaint.setAlpha(th.caustics ? Math.round(255 * (0.8f + 0.1f * (1 + (float) Math.sin(effectT * 1.5)))) : 255);
            c.drawBitmap(back, 0, 0, backPaint);
            long t0 = System.nanoTime();
            body.render(spin.phase, effectT, th);
            bodyBmp.setPixels(body.pixels, 0, body.n, 0, 0, body.n, body.n);
            c.drawBitmap(bodyBmp, null, bodyRect, bmpPaint);
            long cost = System.nanoTime() - t0;
            avgCostUs = avgCostUs == 0 ? cost / 1000f : avgCostUs * 0.95f + cost / 1000f * 0.05f;
            if (th.bubbles) drawBubbles(c, th);
            if (th.caustics) drawGlint(c);
            c.drawBitmap(front, 0, 0, null);
            if (th.foamShimmer) drawShimmer(c);
            drawRipple(c, now);
            // 0.4.21: no super.onDraw(c) — the water orb shows its animation only, never the play/pause glyph.
            if (scaled) c.restore();
            notePlayState();
            drawToggleWave(c, cx, cy, bodyR);
            if (visibleNow && isShown()) postInvalidateOnAnimation(); else lastFrameNs = 0;
            return;
        }
        super.onDraw(c);
    }

    /** 0.4.8: bubbles rising inside the disc (clipped), fixed seeds, fade in / out over their life. */
    private void drawBubbles(Canvas c, OrbTheme th) {
        if (bubbles == null || bubbleBmp == null) return;
        int save = c.save();
        c.clipRect(bodyRect);
        for (float[] b : bubbles) {
            float phase = (b[1] + effectT * b[2]) % 1f;
            float y = 0.95f - 1.9f * phase;
            float x = b[0] + 0.06f * (float) Math.sin(effectT * 1.3 + b[4]);
            if (x * x + y * y > 0.9f) continue; // keep inside the sphere
            int a = Math.round((float) (Math.sin(Math.PI * phase) * 150));
            if (a <= 0) continue;
            bubblePaint.setAlpha(a);
            float px = cx + x * bodyR, py = cy + y * bodyR;
            c.drawBitmap(bubbleBmp, px - b[3], py - b[3], bubblePaint);
        }
        c.restoreToCount(save);
    }

    /** 0.4.8: a soft specular blob orbiting with the spin (a second, slower glint over the water). */
    private void drawGlint(Canvas c) {
        if (glintBmp == null) return;
        double a = spin.phase * 2 * Math.PI * 0.35 + 2.2;
        float gx = cx + (float) Math.cos(a) * bodyR * 0.52f, gy = cy + (float) Math.sin(a) * bodyR * 0.44f;
        glintPaint.setAlpha((int) Math.round(70 + 40 * (0.5 + 0.5 * Math.sin(effectT * 0.9))));
        float gs = glintBmp.getWidth() / 2f;
        c.drawBitmap(glintBmp, gx - gs, gy - gs, glintPaint);
    }

    /** 0.4.8: a thin highlight arc sweeping around the foam rim. */
    private void drawShimmer(Canvas c) {
        c.save();
        c.rotate((float) (effectT * 40), cx, cy);
        shimmerPaint.setAlpha((int) Math.round(55 + 45 * (0.5 + 0.5 * Math.sin(effectT * 2.1))));
        c.drawArc(rimRect, -35, 75, false, shimmerPaint);
        c.restore();
    }

    /** 0.4.8: two expanding rings from the centre after every tap / play-pause toggle (0.7 s, fading out). */
    private void drawRipple(Canvas c, long now) {
        if (!OrbTheme.current.tapRipples || rippleStartMs == 0) return;
        float age = (now - rippleStartMs) / 700f;
        if (age >= 1f) { rippleStartMs = 0; return; }
        for (int i = 0; i < 2; i++) {
            float a = age - i * 0.18f;
            if (a < 0f || a > 1f) continue;
            ripplePaint.setAlpha(Math.round(140 * (1 - a)));
            c.drawCircle(cx, cy, bodyR * (0.55f + 0.55f * a), ripplePaint);
        }
    }

    // ---- 0.4.32: the play↔pause transition — a wave that leaves the button when the state changes
    /** When the last play/pause change happened (ms), 0 when none is running. */
    private long toggleStartMs;
    /** What the state was on the previous frame; a change starts the wave. */
    private boolean lastPlayingSeen;
    private boolean toggleSeenValid;
    /** The travelling wave is built in a reused path — no allocation per frame. */
    private final android.graphics.Path wavePath = new android.graphics.Path();
    private final Paint wavePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    /** 0.4.32: how long the transition wave lives, and how many crests it has. */
    private static final float TOGGLE_WAVE_S = 0.62f;
    private static final int WAVE_LOBES = 7;

    /**
     * Draw the play/pause wave: two rings that expand out of the button with a rippling edge, fading as they travel.
     * It runs for every style — orb, glass, every effect, the vortices and the imported clips — so the tap always
     * answers, and it stops on its own so nothing keeps animating when the button is idle.
     */
    private void drawToggleWave(Canvas c, float cx, float cy, float bodyR) {
        if (toggleStartMs == 0) return;
        long now = SystemClock.uptimeMillis();
        float age = (now - toggleStartMs) / (TOGGLE_WAVE_S * 1000f);
        if (age >= 1f) { toggleStartMs = 0; return; }
        for (int ring = 0; ring < 2; ring++) {
            float a = age - ring * 0.16f;
            if (a < 0f || a > 1f) continue;
            float grow = 0.72f + 0.62f * a;
            float wobble = 0.055f * (1f - a);
            wavePath.reset();
            for (int i = 0; i <= 48; i++) {
                double th = 2 * Math.PI * i / 48.0;
                float mod = 1f + wobble * (float) Math.sin(th * WAVE_LOBES + a * 6.0);
                float x = cx + (float) Math.cos(th) * bodyR * grow * mod;
                float y = cy + (float) Math.sin(th) * bodyR * grow * mod;
                if (i == 0) wavePath.moveTo(x, y); else wavePath.lineTo(x, y);
            }
            wavePath.close();
            wavePaint.setStyle(Paint.Style.STROKE);
            wavePaint.setStrokeWidth(Math.max(1.2f, bodyR * 0.035f * (1f - a)));
            wavePaint.setColor(playingNow ? 0xFF7FE6FF : 0xFFB58CFF);
            wavePaint.setAlpha(Math.round(Math.max(0f, Math.min(1f, 0.55f * (1f - a))) * 255));
            c.drawPath(wavePath, wavePaint);
        }
    }

    /** The play state the wave should react to (set by the activity through {@link #setPlaying(boolean)}). */
    private boolean playingNow;

    /** Called once per frame by every style branch: notices a state change and starts the wave. */
    private void notePlayState() {
        boolean now = spin.playing;
        if (!toggleSeenValid) { toggleSeenValid = true; lastPlayingSeen = now; playingNow = now; return; }
        if (now != lastPlayingSeen) {
            lastPlayingSeen = now;
            playingNow = now;
            toggleStartMs = SystemClock.uptimeMillis();
        }
    }

    // ---- tap feedback: a short squeeze + a ripple ring
    private long pressStart;
    private boolean pressed;

    private boolean pressAnimating() {
        if (pressStart == 0) return false;
        float t = (SystemClock.uptimeMillis() - pressStart) / 1000f;
        if (pressed) press = Math.max(0.90f, 1f - t / 0.08f * 0.10f);
        else { press = Math.min(1f, 0.90f + t / 0.16f * 0.10f); if (press >= 1f) { pressStart = 0; return false; } }
        return true;
    }

    // ---- gesture: squeeze + ripple on tap, settings on long press (0.4.21) ----
    private boolean longFired;
    private float downX, downY;
    /** Long press = 480 ms held, guarded by the platform touch slop so a drag never opens a dialog. */
    private final Runnable longPressCheck = new Runnable() {
        @Override public void run() {
            if (!pressed || longFired) return;
            longFired = true;
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
            if (settingsAction != null) settingsAction.run(); else performLongClick();
        }
    };

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (style == STYLE_GLASS) return super.onTouchEvent(e); // glass keeps the plain ImageView behaviour
        // orb + every animated style: squeeze on press, ripple on release, settings on a long hold
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) {
            pressed = true; longFired = false;
            pressStart = SystemClock.uptimeMillis();
            downX = e.getX(); downY = e.getY();
            removeCallbacks(longPressCheck);
            postDelayed(longPressCheck, 480);
            invalidate();
        } else if (a == MotionEvent.ACTION_MOVE) {
            if (!longFired) {
                float slop = android.view.ViewConfiguration.get(getContext()).getScaledTouchSlop();
                float dx = e.getX() - downX, dy = e.getY() - downY;
                if (dx * dx + dy * dy > slop * slop) removeCallbacks(longPressCheck);
            }
        } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
            removeCallbacks(longPressCheck);
            pressed = false; pressStart = SystemClock.uptimeMillis();
            if (a == MotionEvent.ACTION_UP) {
                rippleStartMs = SystemClock.uptimeMillis();
                if (!longFired) performClick(); // a long press already opened the settings: no play/pause flip
            }
            invalidate();
        }
        return true;
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(longPressCheck);
        super.onDetachedFromWindow();
    }

    @Override public void setImageDrawable(android.graphics.drawable.Drawable d) {
        super.setImageDrawable(d);
        applyIconStyle();
    }
}
