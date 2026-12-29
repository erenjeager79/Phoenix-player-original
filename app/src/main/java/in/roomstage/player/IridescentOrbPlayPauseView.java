// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.Choreographer;
import android.view.MotionEvent;
import android.view.View;

/**
 * Iridescent liquid-glass play/pause control — a lit sphere, and the whole symbol: no play triangle, no pause
 * bars, no border. The control <em>is</em> the glass ball, clickable across the whole sphere. No Rive, no Lottie,
 * no GIF, no sprite sheet and no pre-rendered video: every pixel comes from Android's Java canvas.
 *
 * <p>0.4.21 — "make it a sphere, not a cube". 0.4.18/0.4.19 warped a <em>square</em> dichroic bitmap through a
 * 30×30 {@code drawBitmapMesh} grid. Because the bands in that texture ran on straight 45° diagonals, the
 * fisheye could never bend them: the result read as a flat, diamond-faced plate (a cube). The warped texture is
 * gone. The orb is now built out of sphere geometry:
 *
 * <ol>
 *   <li>a lit ball: one {@link RadialGradient} centred at the key light (up and to the left), pearlescent white →
 *       cyan → violet → deep teal, so the volume is shaded the way a sphere is;</li>
 *   <li>two families of <em>latitude rings</em> — small circles at constant height along a tilted axis,
 *       {@code P(θ) = A·h + √(1−h²)(cosθ·U + sinθ·V)}, orthographically projected. Their ellipse-like curves crowd
 *       toward the limb exactly as rings on a real sphere do, and the two axes precess at different rates, so the
 *       rings weave and tumble across the surface (the dichroic, liquid-glass read);</li>
 *   <li>limb darkening and a fresnel rim, both radial gradients inside the silhouette, which is what stops a
 *       circle reading as a flat disc;</li>
 *   <li>one tight specular glint off the key light, and a 400 ms jelly on play/pause.</li>
 * </ol>
 *
 * <p>The silhouette is a smooth sphere edge with a ±1.2 % organic wobble, alpha-feathered over the last few
 * percent of the radius (no stroke, no clip edge, no streamers). Every shader is built once in unit-radius
 * space and every Path/Paint/array is pre-allocated: the frame loop allocates nothing, and nothing is rebuilt
 * when the button is resized.
 *
 * <p>States: {@link #STATE_PAUSED} (calm slow tumble), {@link #STATE_PLAYING} (fast roll, vivid dichroic shift)
 * and {@link #STATE_LIQUID_PULSE} (400 ms jelly squish-and-rebound), driven by {@link Choreographer}.
 */
public final class IridescentOrbPlayPauseView extends View {

    public static final int STATE_PAUSED = 0;
    public static final int STATE_PLAYING = 1;
    public static final int STATE_LIQUID_PULSE = 2;

    /** Latitude rings on the primary axis, and the second (weave) family that makes it dichroic. */
    private static final int BANDS = 7, WEAVE = 4;
    /** Points per ring — smooth curves, computed with sin/cos, nothing allocated. */
    private static final int SEG = 48;
    private static final float PULSE_S = 0.4f;
    private static final float TWO_PI = 6.2831855f;

    // dichroic palette (unchanged since 0.4.18)
    private static final int C_CYAN = 0xFF6EE7F9;
    private static final int C_VIOLET = 0xFF9D7BFF;
    private static final int C_ROSE = 0xFFF4A2D8;
    private static final int C_MINT = 0xFF8FF5D8;
    private static final int C_TEAL = 0xFF1D6FA5;
    private static final int C_GLASS = 0xFFE8FAFF;

    // ---- reusable draw state (no allocation in the frame loop) -------------------------------------
    private final Path ringFront = new Path(), ringBack = new Path();
    private final Path mask = new Path();
    private final Paint basePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint limbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint maskPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final android.graphics.PorterDuffXfermode dstIn =
        new android.graphics.PorterDuffXfermode(PorterDuff.Mode.DST_IN);

    /** Unit-radius shaders, built once: they scale with the canvas, never with the button size. */
    private Shader baseSh, limbSh, rimSh, glintSh, featherSh;
    private final int[] bandCol = new int[BANDS];
    private final float[] bandH = new float[BANDS];
    private float bandW, weaveW;

    // per-frame sphere basis (no allocation)
    private float ax, ay, az, ux, uy, uz, wx, wy, wz;

    // ---- animation clock ---------------------------------------------------------------------------
    private boolean frameScheduled, visible = true, attached;
    private long lastFrameNanos;
    private float time;                 // seconds, accumulated from Choreographer deltas
    private float pulse = -1f;          // 0..1 through the 400 ms jelly, <0 = idle
    private int state = STATE_PAUSED;
    private int pulseTarget = STATE_PAUSED;
    private float pressScale = 1f;

    private boolean playingForExternal, live;
    private OnPlayPauseToggleListener listener;

    /** Reports the new playback truth after a tap or a call to {@link #setPlaying(boolean)}. */
    public interface OnPlayPauseToggleListener {
        void onPlayPauseToggle(boolean playing);
    }

    private final Choreographer.FrameCallback frameCallback = new Choreographer.FrameCallback() {
        @Override public void doFrame(long frameTimeNanos) {
            frameScheduled = false;
            if (!attached || !visible || !isShown()) { lastFrameNanos = 0; return; }
            float dt = lastFrameNanos == 0 ? 0f : (frameTimeNanos - lastFrameNanos) / 1e9f;
            lastFrameNanos = frameTimeNanos;
            if (dt > 0.1f) dt = 0.1f;                 // never jump after a stall
            step(dt);
            invalidate();
            scheduleFrame();
        }
    };

    public IridescentOrbPlayPauseView(Context c) { this(c, null); }

    public IridescentOrbPlayPauseView(Context c, AttributeSet a) {
        super(c, a);
        setClickable(true);
        setFocusable(true);
        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeCap(Paint.Cap.ROUND);
        limbPaint.setStyle(Paint.Style.FILL);
        rimPaint.setStyle(Paint.Style.FILL);
        basePaint.setStyle(Paint.Style.FILL);
        glintPaint.setStyle(Paint.Style.FILL);
        maskPaint.setStyle(Paint.Style.FILL);
        buildShaders();
        buildBands();
    }

    // ---- public control surface --------------------------------------------------------------------

    public void setOnPlayPauseToggleListener(OnPlayPauseToggleListener l) { listener = l; }

    public int getOrbState() { return state; }

    public boolean isPlayingForExternal() { return playingForExternal; }

    /** Adopt playback truth from outside (player callback, media session, ...) without a tap animation. */
    public void setPlaying(boolean playing, boolean animate) {
        if (playingForExternal == playing && (state != STATE_LIQUID_PULSE || pulseTarget == targetOf(playing))) return;
        playingForExternal = playing;
        if (animate) firePulse(playing); else { state = targetOf(playing); pulse = -1f; }
        if (live) scheduleFrame();
        invalidate();
    }

    /** Sets the state and notifies the listener — this is what a tap does internally. */
    public void toggle() {
        setPlayingFromUser(!playingForExternal);
    }

    public void setPlayingFromUser(boolean playing) {
        playingForExternal = playing;
        firePulse(playing);
        if (listener != null) listener.onPlayPauseToggle(playing);
        if (live) scheduleFrame();
        invalidate();
    }

    private void firePulse(boolean playing) {
        pulseTarget = targetOf(playing);
        state = STATE_LIQUID_PULSE;
        pulse = 0f;
    }

    private static int targetOf(boolean playing) { return playing ? STATE_PLAYING : STATE_PAUSED; }

    @Override public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        setAlpha(enabled ? 1f : 0.55f);
    }

    // ---- lifecycle / clock -------------------------------------------------------------------------

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        attached = true;
        scheduleFrame();
    }

    @Override protected void onDetachedFromWindow() {
        attached = false;
        if (frameScheduled) { Choreographer.getInstance().removeFrameCallback(frameCallback); frameScheduled = false; }
        lastFrameNanos = 0;
        super.onDetachedFromWindow();
    }

    @Override public void onVisibilityAggregated(boolean isVisible) {
        super.onVisibilityAggregated(isVisible);
        visible = isVisible;
        if (isVisible) scheduleFrame(); else { lastFrameNanos = 0; if (!isShown()) live = false; }
    }

    private void scheduleFrame() {
        live = attached && visible;
        if (frameScheduled || !live) return;
        frameScheduled = true;
        Choreographer.getInstance().postFrameCallback(frameCallback);
    }

    /** Public so an embedding view (the player's own centre control) can drive the same clock. */
    public void step(float dt) {
        time += dt;
        if (pulse >= 0f) {
            pulse += dt / PULSE_S;
            if (pulse >= 1f) { pulse = -1f; state = pulseTarget; }
        }
        if (pressScale < 1f) pressScale = Math.min(1f, pressScale + dt * 5.5f);
    }

    // ---- touch --------------------------------------------------------------------------------------

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (!isEnabled()) return false;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pressScale = 0.93f;
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
                pressScale = 1f;
                if (hitsOrb(e.getX(), e.getY())) performClick();
                invalidate();
                return true;
            case MotionEvent.ACTION_CANCEL:
                pressScale = 1f;
                invalidate();
                return true;
            default:
                return true;
        }
    }

    @Override public boolean performClick() {
        setPlayingFromUser(!playingForExternal);
        return true;
    }

    /** True when (x,y) is inside the sphere — an alpha-transparent perimeter still hit-tests as a sphere. */
    private boolean hitsOrb(float x, float y) {
        float cx = getWidth() * 0.5f, cy = getHeight() * 0.5f;
        float r = Math.min(getWidth(), getHeight()) * 0.5f * 0.98f;
        float dx = x - cx, dy = y - cy;
        return dx * dx + dy * dy <= r * r;
    }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec), h = MeasureSpec.getSize(hSpec);
        int def = Math.round(56f * getResources().getDisplayMetrics().density);
        int size = Math.min(w == 0 ? def : w, h == 0 ? def : h);
        setMeasuredDimension(resolveSize(size, wSpec), resolveSize(size, hSpec));
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        invalidate();   // nothing to rebuild: every shader lives in unit-radius space
    }

    // ---- the frame ---------------------------------------------------------------------------------

    @Override protected void onDraw(Canvas c) {
        float cx = getWidth() * 0.5f, cy = getHeight() * 0.5f;
        float r = Math.min(getWidth(), getHeight()) * 0.5f * 0.98f;
        paintOrb(c, cx, cy, r, time, state == STATE_PLAYING || pulseTarget == STATE_PLAYING,
            pulse < 0f ? 0f : pulse, pressScale);
    }

    /**
     * The whole sphere, drawn into any canvas at (cx, cy) with radius r. Exposed so the player's existing
     * centre control can borrow the render core instead of hosting a second View.
     *
     * @param t        seconds of effect time
     * @param playing  liveliness (fast tumble, vivid weave versus the calm pearl)
     * @param pulse01  0..1 through the 400 ms jelly, 0 = idle
     * @param press    1 = at rest, below 1 = pressed
     */
    public void paintOrb(Canvas c, float cx, float cy, float r, float t, boolean playing,
                         float pulse01, float press) {
        if (r < 4f) return;
        // jelly envelope: squish out, elastic rebound through zero, settle
        float jelly = pulse01 > 0f ? easePulse(pulse01) : 0f;
        float breathe = 1f + 0.012f * (float) Math.sin(t * (playing ? 2.1f : 1.15f));
        float scale = breathe * press * (1f + 0.10f * jelly);
        float squash = 1f + 0.115f * jelly;   // tall & thin through the pulse, then rebound

        int save = c.saveLayer(cx - r * 1.35f * scale, cy - r * 1.35f * scale,
            cx + r * 1.35f * scale, cy + r * 1.35f * scale, null);
        // everything below happens in unit-radius space: one translate + scale, so no shader ever has to be
        // rebuilt when the button changes size, and every stroke stays proportional.
        c.save();
        c.translate(cx, cy);
        c.scale(r * scale * squash, r * scale / squash);   // the jelly squashes the whole ball
        drawSphere(c, t, playing, jelly);

        // the silhouette: a clean sphere edge, alpha-feathered so the perimeter never ends on a hard line
        buildMaskPath(0f, 0f, 1f, t, playing);
        maskPaint.setShader(featherSh);
        maskPaint.setStyle(Paint.Style.FILL);
        maskPaint.setXfermode(dstIn);
        c.drawPath(mask, maskPaint);
        maskPaint.setXfermode(null);
        maskPaint.setShader(null);
        c.restore();
        c.restoreToCount(save);
    }

    // ---- the sphere --------------------------------------------------------------------------------

    /** Lit ball, two ring families, limb darkening, fresnel rim and the glint — all in unit-radius space. */
    private void drawSphere(Canvas c, float t, boolean playing, float jelly) {
        // 1 ─ the lit ball itself (key light up and to the left)
        basePaint.setShader(baseSh);
        basePaint.setAlpha(255);
        c.drawCircle(0f, 0f, 1f, basePaint);

        // 2 ─ the rings: primary family (9) + the dichroic weave (5) on a second axis
        float spin = t * (playing ? 0.62f : 0.24f);
        ringFamily(c, spin, 1.02f + 0.20f * (float) Math.sin(t * 0.31f), BANDS, bandH, bandCol, bandW,
            playing ? 1f : 0.82f, jelly, t);
        float spin2 = -t * (playing ? 0.44f : 0.17f) + 1.9f;
        ringFamily(c, spin2, 0.62f + 0.16f * (float) Math.sin(t * 0.23f + 1.1f), WEAVE, null, null, weaveW,
            playing ? 0.62f : 0.46f, jelly, t);

        // 3 ─ limb darkening: the surface turns away from the light toward the edge
        limbPaint.setShader(limbSh);
        c.drawCircle(0f, 0f, 1f, limbPaint);

        // 4 ─ fresnel: a thin glass brightening just inside the rim (this is what reads as a round edge)
        rimPaint.setShader(rimSh);
        c.drawCircle(0f, 0f, 1f, rimPaint);

        // 5 ─ the specular glint off the key light, plus a tiny sheen surge through the pulse
        glintPaint.setShader(glintSh);
        glintPaint.setAlpha(Math.round(200 + 55 * Math.min(1f, Math.abs(jelly))));
        c.save();
        c.translate(-0.36f, -0.42f);
        c.scale(1f, 0.72f);                                  // an ellipse reads rounder than a dot
        c.drawCircle(0f, 0f, 0.16f + 0.05f * Math.abs(jelly), glintPaint);
        c.restore();
        glintPaint.setAlpha(255);

    }

    /**
     * One family of latitude rings about a tilted axis that precesses at {@code yaw}.
     *
     * <p>Rings are small circles {@code P(θ) = A·h + √(1−h²)(cosθ·U + sinθ·V)} projected orthographically, so they
     * compress toward the limb exactly like rings on a real sphere. Each ring is split where it crosses the rim
     * (z = 0): the half you look at is drawn bright, the half curving round the back is drawn at 30 % — that
     * inside/outside read is what makes the ball solid glass instead of a wireframe cage. {@code hs}/{@code cols}
     * null = the weave family (its own evenly spaced heights and a hue-shifted palette).
     */
    private void ringFamily(Canvas c, float yaw, float tilt, int n, float[] hs, int[] cols, float width,
                            float gain, float jelly, float t) {
        setAxis(yaw, tilt);
        for (int b = 0; b < n; b++) {
            float h = hs != null ? hs[b] : (-0.90f + 1.80f * b / (n - 1f));
            float rad = (float) Math.sqrt(Math.max(0f, 1f - h * h));
            ringFront.reset();
            ringBack.reset();
            int sign = 0;
            for (int i = 0; i <= SEG; i++) {
                float th = i * TWO_PI / SEG;
                float ct = (float) Math.cos(th), st = (float) Math.sin(th);
                // liquid: the ring breathes in three lobes, and the tap squashes it outward
                float jr = rad * (1f + 0.06f * jelly * (float) Math.sin(3f * th + t * 6f)
                    + 0.012f * (float) Math.sin(3f * th + t * 1.4f));
                float px = ax * h + (ux * ct + wx * st) * jr;
                float py = ay * h + (uy * ct + wy * st) * jr;
                float pz = az * h + (uz * ct + wz * st) * jr;   // > 0 = the half facing the viewer
                int s2 = pz >= 0f ? 1 : -1;
                Path dst = s2 > 0 ? ringFront : ringBack;
                if (s2 != sign) { dst.moveTo(px, py); sign = s2; } else dst.lineTo(px, py);
            }
            int col = cols != null ? cols[b] : hue(h, 0.55f, 1.35f);
            // rings near the equator (h≈0) are seen face-on and read strongest; the poles fade into the rim
            float depth = 0.40f + 0.60f * rad;
            float w = Math.max(0.012f, width * (0.60f + 0.40f * rad));
            ringPaint.setStrokeWidth(w);
            ringPaint.setColor(col);
            ringPaint.setAlpha(Math.round(46f * gain * depth));      // the part round the back
            c.drawPath(ringBack, ringPaint);
            ringPaint.setAlpha(Math.round(170f * gain * depth));     // the part facing you
            c.drawPath(ringFront, ringPaint);
            // a white crest riding the front of each ring: the liquid-glass gloss, not a static streak
            if (hs != null) {
                ringPaint.setStrokeWidth(Math.max(0.008f, w * 0.26f));
                ringPaint.setColor(C_GLASS);
                ringPaint.setAlpha(Math.round(70f * gain * depth));
                c.drawPath(ringFront, ringPaint);
            }
        }
        ringPaint.setAlpha(255);
    }

    /** Orthonormal basis from the sphere's band axis A = (sin t cos y, sin t sin y, cos t). */
    private void setAxis(float yaw, float tilt) {
        float s = (float) Math.sin(tilt), co = (float) Math.cos(tilt);
        ax = s * (float) Math.cos(yaw);
        ay = s * (float) Math.sin(yaw);
        az = co;
        // U = normalize(Z × A)  (Z = view axis); degenerate only when A is parallel to Z, which tilt avoids
        float lx = -ay, ly = ax, lz = 0f;
        float len = (float) Math.sqrt(lx * lx + ly * ly + lz * lz);
        if (len < 0.0001f) { ux = 1f; uy = 0f; uz = 0f; } else { ux = lx / len; uy = ly / len; uz = lz / len; }
        // W = A × U
        wx = ay * uz - az * uy;
        wy = az * ux - ax * uz;
        wz = ax * uy - ay * ux;
    }

    // ---- silhouette ---------------------------------------------------------------------------------

    /**
     * The sphere edge: near-perfect circle (radius R) with a ±1.2 % organic wobble, so the rim still breathes
     * like liquid while the shape stays unmistakably a ball. No lobes leaving the surface, no streamers.
     */
    private void buildMaskPath(float cx, float cy, float R, float t, boolean playing) {
        mask.reset();
        int N = 72;
        float a1 = R * (playing ? 0.012f : 0.008f);
        float a2 = R * (playing ? 0.008f : 0.005f);
        float s1 = playing ? 1.35f : 0.6f, s2 = playing ? -0.95f : -0.45f;
        for (int i = 0; i < N; i++) {
            float th = i * TWO_PI / N;
            float rr = R
                + a1 * (float) Math.sin(3f * th + t * s1)
                + a2 * (float) Math.sin(5f * th - t * s2 + 1.1f);
            float x = cx + (float) Math.cos(th) * rr;
            float y = cy + (float) Math.sin(th) * rr;
            if (i == 0) mask.moveTo(x, y); else mask.lineTo(x, y);
        }
        mask.close();
    }

    // ---- shaders / palette --------------------------------------------------------------------------

    /** Unit-radius shaders: the ball's shading, its limb, the fresnel rim, the glint and the rim feather. */
    private void buildShaders() {
        // lit ball: hot key light up-left, pearlescent through cyan/violet to deep teal on the far side
        baseSh = new RadialGradient(-0.34f, -0.40f, 1.42f,
            new int[]{0xFFF6FEFF, 0xFFB6EEFB, C_CYAN, C_VIOLET, 0xFF3F3C9E, 0xFF10224A},
            new float[]{0f, 0.20f, 0.42f, 0.66f, 0.86f, 1f}, Shader.TileMode.CLAMP);
        // limb: transparent through the middle, deep shadow at the very edge (the surface turning away)
        limbSh = new RadialGradient(0f, 0f, 1f,
            new int[]{0x00000000, 0x00000000, 0x40051226, 0x99051226},
            new float[]{0f, 0.72f, 0.92f, 1f}, Shader.TileMode.CLAMP);
        // fresnel: a cool glass brightening just inside the silhouette
        rimSh = new RadialGradient(0f, 0f, 1f,
            new int[]{0x00000000, 0x00FFFFFF, 0x4DFFFFFF, 0x1FFFFFFF, 0x00FFFFFF},
            new float[]{0f, 0.80f, 0.93f, 0.98f, 1f}, Shader.TileMode.CLAMP);
        // the specular glint
        glintSh = new RadialGradient(0f, 0f, 1f,
            new int[]{0xFFFFFFFF, 0x99E8FAFF, 0x00E8FAFF}, new float[]{0f, 0.42f, 1f},
            Shader.TileMode.CLAMP);
        // the alpha feather of the silhouette (a sphere edge, not a line)
        featherSh = new RadialGradient(0f, 0f, 1f,
            new int[]{0xFF000000, 0xE6000000, 0x66000000, 0x00000000},
            new float[]{0f, 0.90f, 0.97f, 1f}, Shader.TileMode.CLAMP);
    }

    /** The primary rings: heights evenly spaced along the axis, colours walking the dichroic cycle. */
    private void buildBands() {
        for (int b = 0; b < BANDS; b++) {
            bandH[b] = -0.92f + 1.84f * b / (BANDS - 1f);
            bandCol[b] = hue(bandH[b], 0f, 1f);
        }
        bandW = 0.075f;
        weaveW = 0.042f;
    }

    /** h ∈ −1..1 → a position on the dichroic cycle (cyan → mint → violet → rose → cyan). */
    private int hue(float h, float shift, float span) {
        float f = (h * 0.5f + 0.5f) * span + shift;
        return ramp(f - (float) Math.floor(f));
    }

    /** Five-stop cyclic dichroic ramp: cyan → mint → violet → rose → cyan. */
    private static int ramp(float t) {
        float x = t < 0f ? 0f : t > 1f ? 1f : t;
        int[] stops = {C_CYAN, C_MINT, C_VIOLET, C_ROSE, C_CYAN};
        float f = x * (stops.length - 1);
        int i = (int) f;
        if (i >= stops.length - 1) i = stops.length - 2;
        return mix(stops[i], stops[i + 1], f - i);
    }

    private static int mix(int a, int b, float f) {
        int ar = (a >> 16) & 255, ag = (a >> 8) & 255, ab = a & 255;
        int br = (b >> 16) & 255, bg = (b >> 8) & 255, bb = b & 255;
        return 0xFF000000
            | (Math.round(ar + (br - ar) * f) << 16)
            | (Math.round(ag + (bg - ag) * f) << 8)
            | Math.round(ab + (bb - ab) * f);
    }

    /** Jelly envelope: fast squish, elastic rebound, settling to rest by the end of the 400 ms. */
    private static float easePulse(float p) {
        float x = Math.min(1f, p);
        return (float) (Math.exp(-3.1f * x) * Math.sin(x * Math.PI * 3.4f));
    }
}
