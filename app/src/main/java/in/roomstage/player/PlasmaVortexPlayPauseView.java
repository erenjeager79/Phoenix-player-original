// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.Choreographer;
import android.view.MotionEvent;
import android.view.View;

/**
 * 0.4.22 — turbulent plasma vortex play/pause control. The effect IS the control: no play triangle, no pause
 * bars, no border, no background. Everything is pure {@code android.graphics}: two procedurally synthesised
 * bitmaps (multi-octave value noise + radial flame striations + inward tendrils for the plasma ring, a sharp
 * spoke-ribbed corona for the shockwave), deformed every frame through {@link Canvas#drawBitmapMesh} on a 32×32
 * polar grid and stacked additively ({@code BlendMode.PLUS} ≡ the requested {@code PorterDuff.Mode.ADD}, on the
 * hardware canvas) straight over the video frame. No Rive, no Lottie, no GIF, no sprite frames, no WebP, no
 * pre-rendered video.
 *
 * <p>States: {@link #STATE_PAUSED} (smouldering sapphire ring, heavy slow curl drift), {@link #STATE_PLAYING}
 * (overdrive: turbulent flares cycling into crisp shockwave pulses and hollow-core vapour) and
 * {@link #STATE_SHOCKWAVE} (the 350 ms tap: mesh snaps inward into a razor-sharp {@code #B8F5FF} halo, a
 * dual-ring implosion with spokes, then an outward overdrive bloom).
 *
 * <p>Performance: the bitmaps are generated once per instance at low resolution (they are warped and filtered,
 * so resolution costs nothing visually), the mesh is a pre-allocated {@code float[]} pair, every Paint, Path,
 * Shader, ColorMatrix and ColorFilter is built in the constructor, and the frame loop allocates nothing. The
 * clock is a single {@link Choreographer} callback that is removed on detach and stops while hidden.
 */
public final class PlasmaVortexPlayPauseView extends View {

    public static final int STATE_PAUSED = 0, STATE_PLAYING = 1, STATE_SHOCKWAVE = 2;

    /** 32×32 cells = 33×33 vertices, as specified. */
    private static final int GRID = 32;
    private static final int NV = (GRID + 1) * (GRID + 1);
    /** Texture resolutions — small on purpose: the mesh warp + bilinear filter do the resolution for us. */
    private static final int TEX_A = 224, TEX_B = 160, TEX_S = 96;
    /** The tap burst: 350 ms of compression → implosion → bloom. */
    private static final float BURST_S = 0.35f;
    private static final float TWO_PI = 6.2831855f;

    // plasma palette (spec: #002288 vapour → #0077FF plasma → #00CCFF ridge → #C8F7FF white-hot crest)
    private static final int P_VAPOUR = 0xFF002288;
    private static final int P_PLASMA = 0xFF0077FF;
    private static final int P_RIDGE = 0xFF00CCFF;
    private static final int P_CREST = 0xFFC8F7FF;

    // ---- procedural sources (generated once) ------------------------------------------------------
    private Bitmap texA, texB, texSmoke;

    // ---- pre-allocated mesh + draw state ----------------------------------------------------------
    private final float[] vertsA = new float[NV * 2];
    private final float[] vertsB = new float[NV * 2];
    /** Unit-disc position of every mesh vertex (identical for both layers; corners sit outside the disc). */
    private final float[] baseU = new float[NV], baseV = new float[NV];
    private final float[] baseRad = new float[NV], baseTh = new float[NV];
    private final Paint meshPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    /** The counter-rotating copy SCREENs instead of ADDing — additive + additive was clipping to white. */
    private final Paint meshPaint2 = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint smokePaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint corePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final android.graphics.RectF smokeRect = new android.graphics.RectF();
    private final android.graphics.ColorMatrix calmMatrix = new android.graphics.ColorMatrix();
    private final android.graphics.ColorMatrix hotMatrix = new android.graphics.ColorMatrix();
    private final android.graphics.ColorMatrix dimMatrix = new android.graphics.ColorMatrix();
    private final android.graphics.ColorMatrix liftMatrix = new android.graphics.ColorMatrix();
    private android.graphics.ColorFilter calmFilter, hotFilter;
    private Shader coreShader;

    // ---- clock / state ---------------------------------------------------------------------------
    private boolean frameScheduled, visible = true, attached;
    private long lastFrameNanos;
    private float time;
    private float burst = -1f;          // 0..1 through the 350 ms tap, <0 = idle
    private int state = STATE_PAUSED, burstTarget = STATE_PAUSED;
    private float pressScale = 1f;
    private boolean playingForExternal, live;
    private OnToggleListener listener;

    /** Reports the new playback truth after a tap or a programmatic change. */
    public interface OnToggleListener { void onToggle(boolean playing); }

    private final Choreographer.FrameCallback frameCallback = new Choreographer.FrameCallback() {
        @Override public void doFrame(long frameTimeNanos) {
            frameScheduled = false;
            if (!attached || !visible || !isShown()) { lastFrameNanos = 0; return; }
            float dt = lastFrameNanos == 0 ? 0f : (frameTimeNanos - lastFrameNanos) / 1e9f;
            lastFrameNanos = frameTimeNanos;
            if (dt > 0.1f) dt = 0.1f;
            step(dt);
            invalidate();
            scheduleFrame();
        }
    };

    public PlasmaVortexPlayPauseView(Context c) { this(c, null); }

    public PlasmaVortexPlayPauseView(Context c, AttributeSet a) {
        super(c, a);
        setClickable(true);
        setFocusable(true);
        meshPaint.setFilterBitmap(true);
        meshPaint.setAntiAlias(true);
        // additive glow: BlendMode.PLUS is exactly PorterDuff.Mode.ADD, and it is hardware accelerated
        meshPaint.setBlendMode(android.graphics.BlendMode.PLUS);
        meshPaint2.setBlendMode(android.graphics.BlendMode.SCREEN);
        smokePaint.setBlendMode(android.graphics.BlendMode.PLUS);
        glowPaint.setBlendMode(android.graphics.BlendMode.PLUS);
        corePaint.setBlendMode(android.graphics.BlendMode.PLUS);
        glowPaint.setStyle(Paint.Style.FILL);
        corePaint.setStyle(Paint.Style.FILL);
        buildBasis();
        buildFilters();
        buildSources();
    }

    // ---- public control surface --------------------------------------------------------------------

    public void setOnToggleListener(OnToggleListener l) { listener = l; }

    public int getVortexState() { return state; }

    public boolean isPlayingForExternal() { return playingForExternal; }

    /** Adopt playback truth from outside (the player's own state machine). */
    public void setPlaying(boolean playing, boolean animate) {
        playingForExternal = playing;
        if (animate) fireBurst(playing); else { state = playing ? STATE_PLAYING : STATE_PAUSED; burst = -1f; }
        if (live) scheduleFrame();
        invalidate();
    }

    public void setPlayingFromUser(boolean playing) {
        playingForExternal = playing;
        fireBurst(playing);
        if (listener != null) listener.onToggle(playing);
        if (live) scheduleFrame();
        invalidate();
    }

    public void toggle() { setPlayingFromUser(!playingForExternal); }

    private void fireBurst(boolean playing) {
        burstTarget = playing ? STATE_PLAYING : STATE_PAUSED;
        state = STATE_SHOCKWAVE;
        burst = 0f;
        pressScale = playing ? 1.06f : 0.94f;
    }

    // ---- lifecycle ---------------------------------------------------------------------------------

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); attached = true; scheduleFrame(); }

    @Override protected void onDetachedFromWindow() {
        attached = false;
        if (frameScheduled) { Choreographer.getInstance().removeFrameCallback(frameCallback); frameScheduled = false; }
        lastFrameNanos = 0;
        super.onDetachedFromWindow();
    }

    @Override public void onVisibilityAggregated(boolean isVisible) {
        super.onVisibilityAggregated(isVisible);
        visible = isVisible;
        if (isVisible) scheduleFrame(); else lastFrameNanos = 0;
    }

    private void scheduleFrame() {
        live = attached && visible;
        if (frameScheduled || !live) return;
        frameScheduled = true;
        Choreographer.getInstance().postFrameCallback(frameCallback);
    }

    /** Advance the clock and the tap burst (public so an embedding view can drive the same clock). */
    public void step(float dt) {
        time += dt;
        if (burst >= 0f) {
            burst += dt / BURST_S;
            if (burst >= 1f) { burst = -1f; state = burstTarget; }
        }
        if (pressScale < 1f) pressScale = Math.min(1f, pressScale + dt * 6f);
        else if (pressScale > 1f) pressScale = Math.max(1f, pressScale - dt * 6f);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (!isEnabled()) return false;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: pressScale = 0.94f; invalidate(); return true;
            case MotionEvent.ACTION_UP:
                pressScale = 1f;
                if (hits(e.getX(), e.getY())) performClick();
                invalidate();
                return true;
            case MotionEvent.ACTION_CANCEL: pressScale = 1f; invalidate(); return true;
            default: return true;
        }
    }

    @Override public boolean performClick() { setPlayingFromUser(!playingForExternal); return true; }

    /** The whole ring plus its glow is clickable, not just the drawn plasma. */
    private boolean hits(float x, float y) {
        float cx = getWidth() * 0.5f, cy = getHeight() * 0.5f;
        float r = Math.min(getWidth(), getHeight()) * 0.5f;
        float dx = x - cx, dy = y - cy;
        return dx * dx + dy * dy <= r * r;
    }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec), h = MeasureSpec.getSize(hSpec);
        int def = Math.round(56f * getResources().getDisplayMetrics().density);
        int size = Math.min(w == 0 ? def : w, h == 0 ? def : h);
        setMeasuredDimension(resolveSize(size, wSpec), resolveSize(size, hSpec));
    }

    @Override protected void onDraw(Canvas c) {
        float cx = getWidth() * 0.5f, cy = getHeight() * 0.5f;
        float r = Math.min(getWidth(), getHeight()) * 0.5f;
        paintVortex(c, cx, cy, r, time, state == STATE_PLAYING || burstTarget == STATE_PLAYING,
            burst < 0f ? 0f : burst, pressScale);
    }

    // ---- the effect ---------------------------------------------------------------------------------

    /**
     * The whole plasma vortex, drawn into any canvas at (cx, cy) with radius r (transparent elsewhere).
     *
     * @param t       effect seconds
     * @param playing liveliness (overdrive versus the smouldering ring)
     * @param burst01 0..1 through the 350 ms tap shockwave, 0 = idle
     * @param press   1 = at rest
     */
    public void paintVortex(Canvas c, float cx, float cy, float r, float t, boolean playing,
                            float burst01, float press) {
        if (r < 4f || texA == null) return;
        float bright = FxTuning.brightness;                 // Effect tuning knobs are real
        float power = FxTuning.intensity;
        float scale = press * (1f + 0.02f * (float) Math.sin(t * (playing ? 3.1f : 1.2f)));
        float R = r * scale;

        // ---- the tap: 0..0.42 compression, 0.42..0.72 implosion, 0.72..1 bloom
        float compress = 0f, implode = 0f, bloom = 0f, sharp = 0f;
        if (burst01 > 0f) {
            compress = ease(ph(burst01, 0f, 0.42f));
            implode = ph(burst01, 0.42f, 0.72f);
            bloom = ease(ph(burst01, 0.72f, 1f));
            sharp = burst01 < 0.72f ? Math.min(1f, burst01 / 0.42f) : 1f - ph(burst01, 0.72f, 1f) * 0.7f;
            compress = compress * (1f - bloom);
        }
        // the playing cadence: a shockwave pulse every 2.6 s
        float beat = playing ? ((t % 2.6f) / 2.6f) : 0f;
        float pulse = playing ? pulseWindow(beat) : 0f;

        // inner wispy smoke: a soft additive core that fills the hollow ring
        float smokeA = (playing ? 0.18f : 0.12f) + 0.10f * pulse + 0.10f * sharp;
        smokePaint.setAlpha(Math.round(clamp01(smokeA * bright) * 255));
        smokeRect.set(cx - R * 0.95f, cy - R * 0.95f, cx + R * 0.95f, cy + R * 0.95f);
        c.drawBitmap(texSmoke, null, smokeRect, smokePaint);

        // ---- layer A twice, counter-rotating, additively stacked (the turbulent ring itself)
        // 0.4.25 — the curl AMPLITUDE must stay bounded. It used to be `t * 0.85`, and through the mesh that grows
        // into a per-radius scramble: every quad averages its own texture, the gaps between the tongues fill in and
        // the disc saturates to white after ~10 s. Time belongs inside the sine (speed), never in the amplitude.
        float twist = playing ? 0.55f : 0.30f;
        float amp = (0.032f + 0.024f * power) * (playing ? 1f : 0.6f) + 0.07f * sharp;
        float freq = playing ? 7.5f : 4.5f;
        float speed = t * (playing ? 2.6f : 0.9f);
        float pinch = 1f - 0.46f * compress;
        warp(vertsA, R, twist, amp, freq, speed, pinch, +1f, bloom);
        meshPaint.setColorFilter(playing || sharp > 0.05f ? hotFilter : calmFilter);
        meshPaint.setAlpha(Math.round(clamp01((playing ? 0.78f : 0.60f) * bright + 0.14f * sharp) * 255));
        c.save();
        c.translate(cx, cy);
        c.drawBitmapMesh(texA, GRID, GRID, vertsA, 0, null, 0, meshPaint);
        meshPaint2.setColorFilter(meshPaint.getColorFilter());
        meshPaint2.setAlpha(Math.round(clamp01((playing ? 0.34f : 0.26f) * bright) * 255));
        warp(vertsA, R * 0.97f, -twist * 0.8f + 1.7f, amp * 0.8f, freq * 1.25f, speed * 1.35f, pinch, -1f, bloom);
        c.drawBitmapMesh(texA, GRID, GRID, vertsA, 0, null, 0, meshPaint2);
        meshPaint2.setColorFilter(null);
        meshPaint.setColorFilter(null);
        c.restore();

        // ---- layer B: the razor-sharp shockwave corona (idle pulse, tap compression, dual-ring implosion)
        float bA = clamp01(0.22f * pulse + 0.42f * sharp) * bright;
        if (bA > 0.02f) {
            // ring 1 — the main corona
            float rScale = 1f - 0.30f * compress + 0.22f * bloom;
            warp(vertsB, R * rScale, twist * 1.4f, 0.02f * sharp, 9f, speed * 1.8f, 1f, +1f, bloom);
            meshPaint.setAlpha(Math.round(bA * 255));
            c.save();
            c.translate(cx, cy);
            c.drawBitmapMesh(texB, GRID, GRID, vertsB, 0, null, 0, meshPaint);
            // ring 2 — the implosion ripple, mirrored inward (dual ring), only while it runs
            if (implode > 0f && implode < 1f) {
                float inner = 1f - 0.62f * ease(implode);
                float a2 = (1f - implode) * (1f - implode) * 0.34f * bright;
                warp(vertsB, R * inner, -twist * 1.9f + 2.4f, 0.035f, 11f, speed * 2.1f, 1f, -1f, 0f);
                meshPaint.setAlpha(Math.round(clamp01(a2) * 255));
                c.drawBitmapMesh(texB, GRID, GRID, vertsB, 0, null, 0, meshPaint);
            }
            c.restore();
            // radial spokes slashing across the compression (a path, not a sprite)
            if (sharp > 0.08f) drawSpokes(c, cx, cy, R, t, sharp, bright);
        }

        // ---- the singular core: a hot #CCFFFF→#0088FF radial bloom (ADD)
        // a small hot singularity, not a white disc over the ring
        float coreR = R * (0.13f + 0.05f * pulse + 0.09f * sharp
            + 0.03f * (float) Math.sin(t * (playing ? 4.2f : 1.7f)));
        corePaint.setShader(coreShader);
        corePaint.setAlpha(Math.round(clamp01((playing ? 0.16f : 0.11f) + 0.18f * sharp) * bright * 255));
        c.save();
        c.translate(cx, cy);
        c.scale(coreR, coreR);
        c.drawCircle(0f, 0f, 1f, corePaint);
        c.restore();
        corePaint.setShader(null);
        meshPaint.setAlpha(255);
    }

    /** 24 radial spokes, thin and fast — the compression phase reads as a pressure front, not a circle. */
    private void drawSpokes(Canvas c, float cx, float cy, float R, float t, float sharp, float bright) {
        int n = 24;
        float len = R * (0.55f + 0.55f * sharp);
        glowPaint.setStyle(Paint.Style.STROKE);
        glowPaint.setStrokeCap(Paint.Cap.ROUND);
        for (int i = 0; i < n; i++) {
            float a = i * TWO_PI / n + t * 0.5f;
            float ca = (float) Math.cos(a), sa = (float) Math.sin(a);
            float r0 = R * (0.30f + 0.12f * (i & 1));
            glowPaint.setStrokeWidth(Math.max(1f, R * 0.02f));
            glowPaint.setColor(0xFF00AAFF);
            glowPaint.setAlpha(Math.round(clamp01(0.22f * sharp * bright) * 255));
            c.drawLine(cx + ca * r0, cy + sa * r0, cx + ca * len, cy + sa * len, glowPaint);
            glowPaint.setStrokeWidth(Math.max(0.8f, R * 0.008f));
            glowPaint.setColor(0xFFFFFFFF);
            glowPaint.setAlpha(Math.round(clamp01(0.42f * sharp * bright) * 255));
            c.drawLine(cx + ca * r0, cy + sa * r0, cx + ca * len, cy + sa * len, glowPaint);
        }
        glowPaint.setAlpha(255);
        glowPaint.setStyle(Paint.Style.FILL);
    }

    /**
     * The polar-aware mesh deformation, in one pass, allocation-free.
     *
     * <p>θ' = θ + twist·sin(r·k − t·speed) — the curl-noise angular twist that makes the plasma billow like
     * fluid fire; r' = r·pinch + amp·sin(r·freq − t) — the radial shockwave pinch/expansion, plus the bloom
     * term that pushes the whole ring outward at the end of a tap.
     */
    private void warp(float[] verts, float R, float twist, float amp, float freq, float speed, float pinch,
                      float dir, float bloom) {
        float grow = 1f + 0.10f * bloom;
        for (int k = 0; k < NV; k++) {
            float rad = baseRad[k], th = baseTh[k];
            float curl = twist * (float) Math.sin(rad * 2.7f - speed)
                + 0.18f * twist * (float) Math.sin(rad * 5.1f - speed * 0.6f);   // second harmonic: alive, bounded
            float th2 = th + curl + 0.35f * rad * dir;
            float r2 = rad * pinch * grow + amp * (float) Math.sin(rad * freq - speed * 0.8f) * rad;
            float x = (float) Math.cos(th2) * r2 * R;
            float y = (float) Math.sin(th2) * r2 * R;
            verts[k * 2] = x;
            verts[k * 2 + 1] = y;
        }
    }

    // ---- procedural sources -------------------------------------------------------------------------

    /** Unit-disc basis for the mesh: every vertex keeps its polar coordinates, so the warp is pure maths. */
    private void buildBasis() {
        int i = 0;
        for (int gy = 0; gy <= GRID; gy++) {
            for (int gx = 0; gx <= GRID; gx++) {
                float u = gx / (float) GRID * 2f - 1f;
                float v = gy / (float) GRID * 2f - 1f;
                baseU[i] = u;
                baseV[i] = v;
                baseRad[i] = (float) Math.sqrt(u * u + v * v);
                baseTh[i] = (float) Math.atan2(v, u);
                i++;
            }
        }
    }

    /** Two colour filters (calm sapphire ↔ overdrive) and the core shader, built once. */
    private void buildFilters() {
        dimMatrix.setScale(0.66f, 0.78f, 1.02f, 1f);   // dim, leaning the palette toward sapphire
        liftMatrix.setScale(0.94f, 0.97f, 1.00f, 1f);  // overdrive: riper cyan, not more white
        calmMatrix.setSaturation(0.72f);
        calmMatrix.postConcat(dimMatrix);
        hotMatrix.setSaturation(1.18f);
        hotMatrix.postConcat(liftMatrix);
        calmFilter = new android.graphics.ColorMatrixColorFilter(calmMatrix);
        hotFilter = new android.graphics.ColorMatrixColorFilter(hotMatrix);
        coreShader = new RadialGradient(0f, 0f, 1f,
            new int[]{0xFFCCFFFF, 0x9900CCFF, 0x330088FF, 0x000088FF},
            new float[]{0f, 0.32f, 0.66f, 1f}, Shader.TileMode.CLAMP);
    }

    /** Bitmap A (turbulent ring), bitmap B (sharp corona) and the small smoke wisp — generated once. */
    private void buildSources() {
        texA = ringTexture(TEX_A);
        texB = coronaTexture(TEX_B);
        texSmoke = smokeTexture(TEX_S);
    }

    /**
     * Bitmap A — the plasma torus, rebuilt in 0.4.24 from the reference photographs. What they show is a ragged
     * annulus, not a glow: a band whose radius wobbles with the noise, 34 radial tongues inside it (cubed, so
     * they are thin ridges with wide dark gaps), swirl filaments crossing the opening, a dark hole dead centre,
     * a wispy plume outside, and a pale cyan-white line only along the ring itself. The texture fades out
     * before its own rim so it can never show a hard disc boundary, and alpha follows the intensity, so the
     * gaps between the tongues stay genuinely transparent instead of piling up in the additive stack.
     */
    private static Bitmap ringTexture(int n) {
        Bitmap b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        int[] px = new int[n * n];
        float inv = 2f / n;
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                float u = (x + 0.5f) * inv - 1f, v = (y + 0.5f) * inv - 1f;
                float rad = (float) Math.sqrt(u * u + v * v);
                if (rad > 1f) { px[y * n + x] = 0; continue; }
                float th = (float) Math.atan2(v, u);
                float ct = (float) Math.cos(th), st = (float) Math.sin(th);
                // 0.4.24 — modelled on the reference torus photos: a ragged band, radial tongues in the band,
                // swirl filaments across the opening, a wispy outer plume, and nothing that can reach white
                // except the thin hot line along the ring.
                float nz = fbm(ct * 2.2f + 3.1f, st * 2.2f + rad * 1.6f, 5, 7);
                float grain = vnoise(ct * 9f + 11f, st * 9f + rad * 6f, 13);
                // 34 radial tongues, cubed: thin bright ridges with wide dark gaps between them
                float stri = 0.5f + 0.5f * (float) Math.sin(th * 34f + nz * 9f + rad * 2f + grain * 2f);
                stri = stri * stri * stri;
                // the swirl filaments that cross the opening
                float fil = 0.5f + 0.5f * (float) Math.sin(th * 11f + rad * 13f + nz * 7f);
                fil *= fil;
                // the torus: a gaussian band whose radius wobbles with the noise, exactly like the photos
                float ragged = 0.66f + 0.075f * (nz - 0.5f) + 0.035f * (grain - 0.5f);
                float d = (rad - ragged) / 0.24f;
                float ring = (float) Math.exp(-d * d);
                float hd = (rad - ragged) / 0.40f;
                float halo = (float) Math.exp(-hd * hd);          // soft bloom hugging the torus
                float td = (rad - ragged) / 0.045f;
                float hot = (float) Math.exp(-td * td);           // the pale-hot line on the ring
                float inner = 1f - smooth(0.16f, 0.62f, rad);     // the opening
                float od = (rad - 0.95f) / 0.11f;
                float outer = (float) Math.exp(-od * od);         // wispy plume outside the ring

                float inten = ring * (0.40f + 0.60f * stri) * (0.70f + 0.30f * fil) * (0.70f + 0.30f * nz);
                inten += hot * 0.92f * (0.50f + 0.50f * stri);
                inten += halo * 0.18f * (0.60f + 0.40f * nz);
                inten += inner * 0.22f * (0.30f + 0.70f * fil) * (0.50f + 0.50f * nz);
                inten += outer * 0.20f * (0.50f + 0.50f * nz);
                inten = (float) Math.pow(clamp01(inten), 1.12f);
                inten *= 1f - smooth(0.93f, 1f, rad);             // no hard texture edge (that was the jagged rim)
                if (inten <= 0.012f) { px[y * n + x] = 0; continue; }
                int col = plasmaColor(inten, grain);
                int a = Math.round(clamp01(inten * 1.05f) * 236f);
                px[y * n + x] = (a << 24) | (col & 0xFFFFFF);
            }
        }
        b.setPixels(px, 0, n, 0, 0, n, n);
        return b;
    }

    /**
     * Bitmap B — the sharp corona that carries the tap: the bloom ring, its hairline highlight and the 24 radial
     * spoke ribs that read as a pressure front during the 350 ms compression. Generated once, in software, so
     * BlurMaskFilter is available.
     */
    private static Bitmap coronaTexture(int n) {
        Bitmap b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        float h = n / 2f, R = h * 0.92f;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        // the bloom behind the ring
        p.setMaskFilter(new BlurMaskFilter(R * 0.16f, BlurMaskFilter.Blur.NORMAL));
        p.setStrokeWidth(R * 0.13f);
        p.setColor(0xFF0099FF);
        p.setAlpha(190);
        c.drawCircle(h, h, R * 0.73f, p);
        p.setMaskFilter(null);
        // the ring itself, then a hairline highlight riding on it
        p.setStrokeWidth(R * 0.030f);
        p.setColor(0xFF8FE8FF);
        p.setAlpha(230);
        c.drawCircle(h, h, R * 0.73f, p);
        p.setStrokeWidth(R * 0.009f);
        p.setColor(0xFFFFFFFF);
        p.setAlpha(140);
        c.drawCircle(h, h, R * 0.73f, p);
        // 24 radial spoke ribs for the implosion phase
        for (int i = 0; i < 24; i++) {
            float a = i * TWO_PI / 24f;
            float ca = (float) Math.cos(a), sa = (float) Math.sin(a);
            float r0 = R * (0.36f + 0.09f * (i & 1));
            float r1 = R * (0.86f + 0.06f * (i % 3));
            p.setStrokeWidth(R * 0.011f);
            p.setColor(0xFF66E0FF);
            p.setAlpha(175);
            c.drawLine(h + ca * r0, h + sa * r0, h + ca * r1, h + sa * r1, p);
        }
        p.setMaskFilter(null);
        return b;
    }

    /**
     * The smoke wisp — 0.4.24: hollow. It used to be a filled radial blob brightest dead centre, which is one of
     * the things that painted the middle of the button white. Now it is a thin veil around the opening only.
     */
    private static Bitmap smokeTexture(int n) {
        Bitmap b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        int[] px = new int[n * n];
        float inv = 2f / n;
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                float u = (x + 0.5f) * inv - 1f, v = (y + 0.5f) * inv - 1f;
                float rad = (float) Math.sqrt(u * u + v * v);
                if (rad > 1f) { px[y * n + x] = 0; continue; }
                float th = (float) Math.atan2(v, u);
                float nz = fbm((float) Math.cos(th) * 1.6f + 9f, (float) Math.sin(th) * 1.6f + rad * 2.4f, 3, 21);
                float veil = (1f - rad) * (1f - rad) * (0.30f + 0.70f * nz) * smooth(0.10f, 0.55f, rad);
                if (veil <= 0.004f) { px[y * n + x] = 0; continue; }
                int a = Math.round(clamp01(veil) * 88f);
                px[y * n + x] = (a << 24) | (mix(P_VAPOUR, P_RIDGE, 0.55f + 0.45f * nz) & 0xFFFFFF);
            }
        }
        b.setPixels(px, 0, n, 0, 0, n, n);
        return b;
    }

    /** The palette ramp: sapphire vapour → blue plasma → cyan ridge, pale crest only at the very top. */
    private static int plasmaColor(float inten, float noise) {
        if (inten < 0.20f) return mix(P_VAPOUR, P_PLASMA, inten / 0.20f);
        if (inten < 0.68f) return mix(P_PLASMA, P_RIDGE, (inten - 0.20f) / 0.48f);
        // pale crest: only the hottest line along the ring, and even that leans on the cyan
        return mix(P_RIDGE, P_CREST, Math.min(1f, (inten - 0.68f) / 0.32f) * (0.45f + 0.35f * noise));
    }

    // ---- noise / maths helpers (value noise; deterministic, no allocation) --------------------------

    private static float hash(int x, int y, int seed) {
        int h = x * 374761393 + y * 668265263 + seed * 1442695040;
        h = (h ^ (h >> 13)) * 1274126177;
        return ((h ^ (h >> 16)) & 0xFFFFFF) / (float) 0xFFFFFF;
    }

    private static float vnoise(float x, float y, int seed) {
        int xi = (int) Math.floor(x), yi = (int) Math.floor(y);
        float fx = x - xi, fy = y - yi;
        float sx = fx * fx * (3f - 2f * fx), sy = fy * fy * (3f - 2f * fy);
        float a = hash(xi, yi, seed), b = hash(xi + 1, yi, seed);
        float c = hash(xi, yi + 1, seed), d = hash(xi + 1, yi + 1, seed);
        return (a + (b - a) * sx) + ((c + (d - c) * sx) - (a + (b - a) * sx)) * sy;
    }

    /** Multi-octave value noise: 4 octaves, 0.5 gain, 2.03 lacunarity (avoid lattice harmonics). */
    private static float fbm(float x, float y, int octaves, int seed) {
        float sum = 0f, amp = 0.5f, norm = 0f;
        for (int o = 0; o < octaves; o++) {
            sum += vnoise(x, y, seed + o * 31) * amp;
            norm += amp;
            x *= 2.03f;
            y *= 2.03f;
            amp *= 0.5f;
        }
        return norm > 0f ? sum / norm : 0f;
    }

    private static float smooth(float a, float b, float x) {
        if (b <= a) return x >= b ? 1f : 0f;
        float t = (x - a) / (b - a);
        if (t < 0f) t = 0f; else if (t > 1f) t = 1f;
        return t * t * (3f - 2f * t);
    }

    private static float clamp01(float v) { return v < 0f ? 0f : v > 1f ? 1f : v; }

    private static float ph(float p, float a, float b) {
        if (b <= a) return p >= b ? 1f : 0f;
        float v = (p - a) / (b - a);
        return v < 0f ? 0f : v > 1f ? 1f : v;
    }

    private static float ease(float v) { return v * v * (3f - 2f * v); }

    /** The shockwave window inside one playing cadence: a fast rise, a slower fall. */
    private static float pulseWindow(float beat) {
        if (beat < 0.45f) return 0f;
        if (beat < 0.55f) return (beat - 0.45f) / 0.10f;
        if (beat < 0.85f) return 1f - (beat - 0.55f) / 0.30f;
        return 0f;
    }

    private static int mix(int a, int b, float f) {
        if (f < 0f) f = 0f; else if (f > 1f) f = 1f;
        int ar = Color.red(a), ag = Color.green(a), ab = Color.blue(a);
        int br = Color.red(b), bg = Color.green(b), bb = Color.blue(b);
        return 0xFF000000 | (Math.round(ar + (br - ar) * f) << 16)
            | (Math.round(ag + (bg - ag) * f) << 8) | Math.round(ab + (bb - ab) * f);
    }
}
