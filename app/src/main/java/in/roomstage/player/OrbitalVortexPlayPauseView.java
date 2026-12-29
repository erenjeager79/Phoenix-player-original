// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.Choreographer;
import android.view.MotionEvent;
import android.view.View;

/**
 * 0.4.22 — 3D orbital particle nucleus play/pause control. No play triangle, no pause bars, no chrome: the
 * animated nucleus IS the button, and it is clickable across its whole disc. Pure {@code android.graphics} —
 * procedural bitmaps, {@link Canvas#drawBitmapMesh}, radial gradients, additive ({@code BlendMode.PLUS} ≡
 * {@code PorterDuff.Mode.ADD}) compositing on a transparent canvas over the video. No Rive, no Lottie, no GIF,
 * no sprite frames, no WebP, no pre-rendered video.
 *
 * <p>Three layers:
 * <ol>
 *   <li>a procedurally generated sphere of ~500 Fibonacci-distributed particle dots with Fresnel rim density
 *       and a hollow dark eye, deformed every frame by a 24×24 {@link Canvas#drawBitmapMesh} mesh (radial
 *       breathing, harmonic pinch/expand, rotational shear) so the cloud swells and hollows like a live core;</li>
 *   <li>a pulsing centre singularity ({@code #CCFFFF → #0088FF} radial gradient) plus transient cross-beam
 *       flare slices that fire on state changes and on the playing beat;</li>
 *   <li>four tilted 3D orbital planes driven by Euler rotation matrices, each carrying comet heads (white core,
 *       {@code #00BFFF} halo) with tapered motion-history trails, depth-sorted against the particle sphere so
 *       the comets genuinely pass behind and in front of it.</li>
 * </ol>
 *
 * <p>Choreography: {@link #STATE_PAUSED} slow precession, dim cloud (alpha ≈ 0.65), relaxed breathing;
 * {@link #STATE_TRANSITION_BURST} the 380 ms overdrive impulse (mesh pinch → rebound, starburst flash, diagonal
 * cross-beam slice, comet velocity spike); {@link #STATE_PLAYING} fast opposing plane sweeps, double-halo
 * alignment beats, dark-eye ↔ starburst oscillation, cyan bloom.
 *
 * <p>Performance: every bitmap, Paint, Path, Shader, matrix and float array is created once; the frame loop
 * writes into pre-allocated arrays only, and the Choreographer callback is removed on detach.
 */
public final class OrbitalVortexPlayPauseView extends View {

    public static final int STATE_PAUSED = 0, STATE_PLAYING = 1, STATE_TRANSITION_BURST = 2;

    /** 24×24 cells = 25×25 vertices for the particle-sphere mesh. */
    private static final int GRID = 24;
    private static final int NV = (GRID + 1) * (GRID + 1);
    /** The particle cloud bitmap and the Fibonacci dot count. */
    private static final int TEX = 192, DOTS = 500;
    /** The tap burst: 380 ms of pinch → rebound. */
    private static final float BURST_S = 0.38f;
    private static final float TWO_PI = 6.2831855f;

    /** 3–4 orbital planes, each with its own inclination and 12–14 comet heads. */
    private static final int PLANES = 4, COMETS = 13, TRAIL = 12;
    private static final int MAX_COMETS = PLANES * COMETS;

    // palette
    private static final int C_CORE = 0xFF0044FF;
    private static final int C_MID = 0xFF0099FF;
    private static final int C_EDGE = 0xFF66E0FF;
    private static final int C_WHITE = 0xFFFFFFFF;
    private static final int C_HALO = 0xFF00BFFF;

    // ---- procedural source + mesh ------------------------------------------------------------------
    private Bitmap particleSphere;
    private final float[] verts = new float[NV * 2];
    private final float[] baseRad = new float[NV], baseTh = new float[NV];
    private final Paint meshPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint corePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint beamPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cometPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint trailPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path trailPath = new Path();
    private final ColorMatrix dimMatrix = new ColorMatrix(), hotMatrix = new ColorMatrix();
    private ColorMatrixColorFilter dimFilter, hotFilter;
    private Shader coreShader, haloShader;

    // ---- orbital planes (all pre-allocated) -------------------------------------------------------
    /** Per plane: inclination X/Y/Z (radians) and angular speed. */
    private final float[] planeRx = new float[PLANES], planeRy = new float[PLANES], planeRz = new float[PLANES];
    private final float[] planeSpeed = new float[PLANES], planeRadius = new float[PLANES];
    /** Comet phase offsets, per comet. */
    private final float[] cometPhase = new float[MAX_COMETS];
    /** Scratch: projected comet position, screen x/y, depth z, size. */
    private final float[] cometX = new float[MAX_COMETS], cometY = new float[MAX_COMETS];
    private final float[] cometZ = new float[MAX_COMETS];
    private final float[] trailX = new float[TRAIL], trailY = new float[TRAIL];
    /** Draw order: back-to-front indices (computed with a tiny insertion sort over ≤ 52 items). */
    private final int[] order = new int[MAX_COMETS];

    // ---- clock / state -----------------------------------------------------------------------------
    private boolean frameScheduled, visible = true, attached;
    private long lastFrameNanos;
    private float time;
    private float burst = -1f;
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

    public OrbitalVortexPlayPauseView(Context c) { this(c, null); }

    public OrbitalVortexPlayPauseView(Context c, AttributeSet a) {
        super(c, a);
        setClickable(true);
        setFocusable(true);
        meshPaint.setBlendMode(android.graphics.BlendMode.PLUS);
        corePaint.setBlendMode(android.graphics.BlendMode.PLUS);
        beamPaint.setBlendMode(android.graphics.BlendMode.PLUS);
        cometPaint.setBlendMode(android.graphics.BlendMode.PLUS);
        trailPaint.setBlendMode(android.graphics.BlendMode.PLUS);
        corePaint.setStyle(Paint.Style.FILL);
        beamPaint.setStyle(Paint.Style.STROKE);
        beamPaint.setStrokeCap(Paint.Cap.ROUND);
        cometPaint.setStyle(Paint.Style.FILL);
        trailPaint.setStyle(Paint.Style.STROKE);
        trailPaint.setStrokeCap(Paint.Cap.ROUND);
        buildBasis();
        buildFilters();
        buildPlanes();
        particleSphere = buildParticleSphere(TEX);
    }

    // ---- public control surface --------------------------------------------------------------------

    public void setOnToggleListener(OnToggleListener l) { listener = l; }

    public int getVortexState() { return state; }

    public boolean isPlayingForExternal() { return playingForExternal; }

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
        state = STATE_TRANSITION_BURST;
        burst = 0f;
        pressScale = playing ? 1.07f : 0.93f;
    }

    // ---- lifecycle ----------------------------------------------------------------------------------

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
     * The whole nucleus, drawn into any canvas at (cx, cy) with radius r.
     *
     * @param t       effect seconds
     * @param playing active / high-energy versus calm / suspended
     * @param burst01 0..1 through the 380 ms impulse, 0 = idle
     * @param press   1 = at rest
     */
    public void paintVortex(Canvas c, float cx, float cy, float r, float t, boolean playing,
                            float burst01, float press) {
        if (r < 4f || particleSphere == null) return;
        float bright = FxTuning.brightness, power = FxTuning.intensity, particles = FxTuning.particles;
        float R = r * press * (1f + 0.012f * (float) Math.sin(t * (playing ? 2.4f : 1.1f)));

        // the impulse: 0..0.45 pinch (mesh snaps inward), 0.45..1 rebound past rest and settle
        float pinch = 0f, flash = 0f;
        if (burst01 > 0f) {
            pinch = burst01 < 0.45f ? ease(burst01 / 0.45f) : 1f - ease((burst01 - 0.45f) / 0.55f);
            flash = burst01 < 0.55f ? 1f - burst01 / 0.55f * 0.35f : (1f - burst01) / 0.45f * 0.65f;
        }
        // playing beat: a 2.2 s cadence drives the dark-eye ↔ starburst oscillation
        float beat = playing ? (t % 2.2f) / 2.2f : 0f;
        float osc = playing ? 0.5f + 0.5f * (float) Math.sin(beat * TWO_PI) : 0.18f;
        float align = playing ? (float) Math.pow(0.5f + 0.5f * (float) Math.cos(beat * TWO_PI), 12) : 0f;

        // ---- layer 3 (back half): the orbit paths, then the comets behind the sphere
        projectComets(cx, cy, R, t, playing, pinch, particles, align);
        drawOrbitPaths(c, cx, cy, R, t, playing, pinch, bright);
        drawComets(c, cx, cy, false, R, playing, flash, align);

        // ---- layer 1: the mesh-warped particle sphere
        warpSphere(R, t, playing, pinch, osc);
        meshPaint.setColorFilter(playing ? hotFilter : dimFilter);
        meshPaint.setAlpha(Math.round(clamp01((playing ? 0.80f : 0.60f) * bright + 0.18f * flash) * 255));
        c.save();
        c.translate(cx, cy);
        c.drawBitmapMesh(particleSphere, GRID, GRID, verts, 0, null, 0, meshPaint);
        c.restore();
        meshPaint.setColorFilter(null);

        // ---- layer 2: the singularity + cross-beam flares
        float coreR = R * (0.13f + 0.07f * osc + 0.14f * flash);
        corePaint.setShader(coreShader);
        corePaint.setAlpha(Math.round(clamp01((playing ? 0.28f + 0.18f * osc : 0.20f) + 0.20f * flash) * bright * 255));
        c.save();
        c.translate(cx, cy);
        c.scale(coreR, coreR);
        c.drawCircle(0f, 0f, 1f, corePaint);
        c.restore();
        corePaint.setShader(null);
        // the beat flash is a thin halo ring around the singularity
        float halo = Math.max(flash, align * 0.8f);
        if (halo > 0.02f) {
            corePaint.setShader(haloShader);
            corePaint.setAlpha(Math.round(clamp01(halo * 0.62f * bright) * 255));
            float hr = R * (0.30f + 0.28f * halo);
            c.save();
            c.translate(cx, cy);
            c.scale(hr, hr);
            c.drawCircle(0f, 0f, 1f, corePaint);
            c.restore();
            corePaint.setShader(null);
        }
        // cross beams: a diagonal slice on every state change, and a quick double slice on the beat
        float beam = Math.max(flash, align * 0.9f);
        if (beam > 0.05f) {
            beamPaint.setStrokeWidth(Math.max(1f, R * 0.018f));
            float len = R * (0.85f + 0.55f * beam);
            float a = 0.62f + t * 0.35f;                       // slow rotation keeps it alive
            float ca = (float) Math.cos(a), sa = (float) Math.sin(a);
            beamPaint.setColor(0xFF00AAFF);
            beamPaint.setAlpha(Math.round(clamp01(beam * 0.40f * bright) * 255));
            beamPaint.setStrokeWidth(Math.max(2f, R * 0.052f));
            c.drawLine(cx - ca * len, cy - sa * len, cx + ca * len, cy + sa * len, beamPaint);
            c.drawLine(cx - sa * len, cy - ca * len, cx + sa * len, cy + ca * len, beamPaint);
            beamPaint.setColor(C_WHITE);
            beamPaint.setAlpha(Math.round(clamp01(beam * 0.62f * bright) * 255));
            beamPaint.setStrokeWidth(Math.max(1f, R * 0.016f));
            c.drawLine(cx - ca * len, cy - sa * len, cx + ca * len, cy + sa * len, beamPaint);
            c.drawLine(cx - sa * len, cy - ca * len, cx + sa * len, cy + ca * len, beamPaint);
        }
        beamPaint.setAlpha(255);

        // ---- layer 3 (front half): comets in front of the sphere
        drawComets(c, cx, cy, true, R, playing, flash, align);
        meshPaint.setAlpha(255);
    }

    // ---- layer 1: particle sphere mesh ---------------------------------------------------------------

    /**
     * 24×24 mesh deformation: radial breathing, a harmonic pinch/expand wave (the impulse snaps it inward and
     * lets it rebound) and a subtle rotational shear, so the cloud swells and hollows like a live energy core.
     */
    private void warpSphere(float R, float t, boolean playing, float pinch, float osc) {
        float breathe = 1f + 0.03f * (float) Math.sin(t * (playing ? 3.4f : 1.4f));
        float snap = 1f - 0.34f * pinch;
        // 0.4.25 — bounded: a uniform spin (safe, it is just a rotation) plus a *small oscillating* differential,
        // instead of a differential that grows with the clock and winds the cloud into a bright smear.
        float spin = t * (playing ? 0.55f : 0.16f);
        float shear = 0.30f * (float) Math.sin(t * (playing ? 1.15f : 0.45f));
        float amp = (0.035f + 0.02f * FxTuning.intensity) * (playing ? 1f : 0.5f) + 0.05f * pinch;
        float hollow = 0.10f * osc;                       // the dark eye widening as the core dims
        for (int k = 0; k < NV; k++) {
            float rad = baseRad[k], th = baseTh[k];
            float wave = amp * (float) Math.sin(rad * 5.2f - t * (playing ? 3.1f : 1.2f));
            float r2 = (rad * breathe * snap + wave * rad) * (rad > hollow ? 1f : 0.72f);
            float th2 = th + spin + shear * rad + 0.25f * pinch * rad;
            verts[k * 2] = (float) Math.cos(th2) * r2 * R;
            verts[k * 2 + 1] = (float) Math.sin(th2) * r2 * R;
        }
    }

    private void buildBasis() {
        int i = 0;
        for (int gy = 0; gy <= GRID; gy++) {
            for (int gx = 0; gx <= GRID; gx++) {
                float u = gx / (float) GRID * 2f - 1f;
                float v = gy / (float) GRID * 2f - 1f;
                baseRad[i] = (float) Math.sqrt(u * u + v * v);
                baseTh[i] = (float) Math.atan2(v, u);
                i++;
            }
        }
    }

    // ---- layer 3: 3D orbital planes with comet heads --------------------------------------------------

    private void buildPlanes() {
        float[] rx = {0.62f, -0.48f, 1.18f, -1.05f};
        float[] ry = {0.35f, 1.02f, -0.62f, 0.18f};
        float[] rz = {0f, 0.85f, -1.15f, 2.1f};
        float[] sp = {1.05f, -1.45f, 1.75f, -0.85f};
        float[] rrad = {0.94f, 0.80f, 0.88f, 0.72f};
        for (int p = 0; p < PLANES; p++) {
            planeRx[p] = rx[p];
            planeRy[p] = ry[p];
            planeRz[p] = rz[p];
            planeSpeed[p] = sp[p];
            planeRadius[p] = rrad[p];
        }
        for (int i = 0; i < MAX_COMETS; i++) {
            int plane = i / COMETS, k = i % COMETS;
            cometPhase[i] = k * (TWO_PI / COMETS) + plane * 0.7f;   // evenly spaced heads, offset per plane
        }
    }

    /**
     * Projects every comet head. Euler rotation around Z, then Y, then X (the plane's own tilt), carried round
     * the plane by its own angular speed. Results land in cometX/cometY/cometZ (unit radius), then sorted by z.
     */
    private void projectComets(float cx, float cy, float R, float t, boolean playing, float pinch,
                               float particles, float align) {
        float speedK = (playing ? 1.5f : 0.42f) * (1f + 0.55f * align) * (1f + 0.35f * pinch);
        float cruise = (0.88f + 0.12f * particles) * (1f - 0.16f * pinch);   // the impulse pulls them inward
        int used = 0;
        for (int p = 0; p < PLANES; p++) {
            float ang = t * planeSpeed[p] * speedK;
            float rx = planeRx[p], ry = planeRy[p], rz = planeRz[p];
            float crx = (float) Math.cos(rx), srx = (float) Math.sin(rx);
            float cry = (float) Math.cos(ry), sry = (float) Math.sin(ry);
            float crz = (float) Math.cos(rz), srz = (float) Math.sin(rz);
            for (int i = 0; i < COMETS; i++) {
                float a = ang + cometPhase[p * COMETS + i];
                // local orbit point in the plane (unit radius)
                float lx = (float) Math.cos(a), ly = (float) Math.sin(a), lz = 0f;
                // Z → Y → X
                float x1 = lx * crz - ly * srz, y1 = lx * srz + ly * crz;
                float x2 = x1 * cry + lz * sry, z2 = -x1 * sry + lz * cry;
                float y3 = y1 * crx - z2 * srx, z3 = y1 * srx + z2 * crx;
                float rr = planeRadius[p] * cruise;
                cometX[used] = x2 * rr;
                cometY[used] = y3 * rr;
                cometZ[used] = z3 * rr;
                used++;
            }
        }
        // depth sort (back to front) — a few dozen items, insertion sort into a pre-allocated index array
        for (int i = 0; i < used; i++) order[i] = i;
        for (int i = 1; i < used; i++) {
            int k = order[i];
            float z = cometZ[k];
            int j = i - 1;
            while (j >= 0 && cometZ[order[j]] > z) { order[j + 1] = order[j]; j--; }
            order[j + 1] = k;
        }
        // store the on-screen positions (composable with the scale the caller uses)
        for (int i = 0; i < used; i++) {
            int k = order[i];
            cometX[k] = cx + cometX[k] * R;
            cometY[k] = cy + cometY[k] * R;
        }
        sortedCount = used;
    }

    private int sortedCount;

    /**
     * The four orbital planes as very faint tilted ellipses: the path each comet family travels. Sampled from
     * the same Euler rotation as the comets, so it is genuinely the plane they are on (no faked ellipse), and
     * drawn additively at low alpha so it reads as depth, not as UI chrome.
     */
    private void drawOrbitPaths(Canvas c, float cx, float cy, float R, float t, boolean playing,
                                float pinch, float bright) {
        trailPaint.setStrokeWidth(Math.max(1f, R * 0.010f));
        trailPaint.setColor(C_MID);
        trailPaint.setAlpha(Math.round(clamp01((playing ? 0.20f : 0.14f) * bright) * 255));
        float cruise = 1f - 0.16f * pinch;
        for (int p = 0; p < PLANES; p++) {
            float rx = planeRx[p], ry = planeRy[p], rz = planeRz[p];
            float crx = (float) Math.cos(rx), srx = (float) Math.sin(rx);
            float cry = (float) Math.cos(ry), sry = (float) Math.sin(ry);
            float crz = (float) Math.cos(rz), srz = (float) Math.sin(rz);
            float rr = planeRadius[p] * cruise;
            trailPath.reset();
            for (int i = 0; i <= 44; i++) {
                float a = i * TWO_PI / 44;
                float lx = (float) Math.cos(a), ly = (float) Math.sin(a);
                float x1 = lx * crz - ly * srz, y1 = lx * srz + ly * crz;
                float x2 = x1 * cry, z2 = -x1 * sry;
                float y3 = y1 * crx - z2 * srx;
                float px = cx + x2 * rr * R, py = cy + y3 * rr * R;
                if (i == 0) trailPath.moveTo(px, py); else trailPath.lineTo(px, py);
            }
            c.drawPath(trailPath, trailPaint);
        }
        trailPaint.setAlpha(255);
    }

    /** Draws the comets of one half (z &lt; 0 = behind the sphere, z ≥ 0 = in front) with their trails. */
    private void drawComets(Canvas c, float cx, float cy, boolean front, float R, boolean playing,
                            float flash, float align) {
        float alphaK = clamp01((playing ? 0.88f : 0.58f) * FxTuning.brightness + 0.35f * flash);
        for (int s = 0; s < sortedCount; s++) {
            int k = order[s];
            boolean isFront = cometZ[k] >= 0f;
            if (isFront != front) continue;
            float depth = 0.35f + 0.65f * (cometZ[k] * 0.5f + 0.5f);   // far comets are dimmer and smaller
            float headR = Math.max(1.6f, R * (0.024f + 0.026f * depth) * (1f + 0.5f * align));
            // halo
            cometPaint.setColor(C_HALO);
            cometPaint.setAlpha(Math.round(clamp01(0.42f * depth * alphaK) * 255));
            c.drawCircle(cometX[k], cometY[k], headR * 3.1f, cometPaint);
            // head
            cometPaint.setColor(C_WHITE);
            cometPaint.setAlpha(Math.round(clamp01(depth * alphaK * 0.86f) * 255));
            c.drawCircle(cometX[k], cometY[k], headR, cometPaint);

            // tapered motion-history trail, built into the one reused Path (no allocation)
            int plane = k / COMETS;
            float ang = time * planeSpeed[plane] * ((playing ? 1.5f : 0.42f) * (1f + 0.55f * align));
            float rx = planeRx[plane], ry = planeRy[plane], rz = planeRz[plane];
            float crx = (float) Math.cos(rx), srx = (float) Math.sin(rx);
            float cry = (float) Math.cos(ry), sry = (float) Math.sin(ry);
            float crz = (float) Math.cos(rz), srz = (float) Math.sin(rz);
            float rr = planeRadius[plane] * 0.9f;
            float dir = planeSpeed[plane] >= 0f ? 1f : -1f;
            trailPath.reset();
            trailPath.moveTo(cometX[k], cometY[k]);
            for (int j = 1; j < TRAIL; j++) {
                float a = ang + cometPhase[k] - j * 0.055f * dir;
                float lx = (float) Math.cos(a), ly = (float) Math.sin(a);
                float x1 = lx * crz - ly * srz, y1 = lx * srz + ly * crz;
                float x2 = x1 * cry, z2 = -x1 * sry;
                float y3 = y1 * crx - z2 * srx;
                trailX[j] = cx + x2 * rr * R;
                trailY[j] = cy + y3 * rr * R;
                trailPath.lineTo(trailX[j], trailY[j]);
            }
            trailPaint.setStrokeWidth(Math.max(1.4f, headR * 1.6f));
            trailPaint.setColor(C_HALO);
            trailPaint.setAlpha(Math.round(clamp01(0.34f * depth * alphaK) * 255));
            c.drawPath(trailPath, trailPaint);
            trailPaint.setStrokeWidth(Math.max(1f, headR * 0.65f));
            trailPaint.setColor(C_WHITE);
            trailPaint.setAlpha(Math.round(clamp01(0.58f * depth * alphaK) * 255));
            c.drawPath(trailPath, trailPaint);
        }
        cometPaint.setAlpha(255);
        trailPaint.setAlpha(255);
    }

    // ---- procedural particle sphere -------------------------------------------------------------------

    /** ~500 Fibonacci-sphere dots, Fresnel rim density, dark inner eye — generated once. */
    private static Bitmap buildParticleSphere(int n) {
        Bitmap b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setBlendMode(android.graphics.BlendMode.PLUS);
        float cx = n * 0.5f, cy = n * 0.5f, R = n * 0.5f - 2f;
        float golden = 2.39996323f;
        for (int i = 0; i < DOTS; i++) {
            float z = 1f - 2f * (i + 0.5f) / DOTS;            // −1..1
            float rxz = (float) Math.sqrt(Math.max(0f, 1f - z * z));
            float phi = i * golden;
            float x = (float) Math.cos(phi) * rxz, y = (float) Math.sin(phi) * rxz;
            float sx = cx + x * R, sy = cy + y * R;
            float d2 = (float) Math.sqrt(x * x + y * y);      // 0 centre .. 1 rim
            // dark inner eye: nothing in the middle third; Fresnel density toward the rim
            float eye = smooth(0.06f, 0.52f, d2);
            float fres = 0.45f + 0.55f * d2 * d2;
            float depth = 0.55f + 0.45f * (z * 0.5f + 0.5f);  // front dots brighter
            float a = clamp01(eye * fres * depth);
            if (a <= 0.02f) continue;
            int col = d2 > 0.72f ? C_EDGE : d2 > 0.36f ? C_MID : C_CORE;
            p.setColor(col);
            p.setAlpha(Math.round(a * 255f));
            float rad = R * (0.010f + 0.007f * depth);
            c.drawCircle(sx, sy, rad, p);
            // faint halo on the biggest (nearest) dots
            if (depth > 0.92f) {
                p.setAlpha(Math.round(a * 55f));
                c.drawCircle(sx, sy, rad * 2.8f, p);
            }
        }
        p.setAlpha(255);
        return b;
    }

    private void buildFilters() {
        dimMatrix.setSaturation(0.55f);
        ColorMatrix dim2 = new ColorMatrix();
        dim2.setScale(0.62f, 0.78f, 1.05f, 1f);
        dimMatrix.postConcat(dim2);
        hotMatrix.setSaturation(1.10f);
        ColorMatrix lift = new ColorMatrix();
        lift.setScale(0.96f, 0.98f, 1.00f, 1f);
        hotMatrix.postConcat(lift);
        dimFilter = new ColorMatrixColorFilter(dimMatrix);
        hotFilter = new ColorMatrixColorFilter(hotMatrix);
        coreShader = new RadialGradient(0f, 0f, 1f,
            new int[]{0xFFCCFFFF, 0xAA00CCFF, 0x330088FF, 0x000088FF},
            new float[]{0f, 0.30f, 0.62f, 1f}, Shader.TileMode.CLAMP);
        haloShader = new RadialGradient(0f, 0f, 1f,
            new int[]{0x0066E0FF, 0x8800BFFF, 0x0066E0FF},
            new float[]{0f, 0.72f, 1f}, Shader.TileMode.CLAMP);
    }

    // ---- maths helpers --------------------------------------------------------------------------------

    private static float smooth(float a, float b, float x) {
        if (b <= a) return x >= b ? 1f : 0f;
        float t = (x - a) / (b - a);
        if (t < 0f) t = 0f; else if (t > 1f) t = 1f;
        return t * t * (3f - 2f * t);
    }

    private static float ease(float v) { return v * v * (3f - 2f * v); }

    private static float clamp01(float v) { return v < 0f ? 0f : v > 1f ? 1f : v; }

    private static int mix(int a, int b, float f) {
        if (f < 0f) f = 0f; else if (f > 1f) f = 1f;
        int ar = Color.red(a), ag = Color.green(a), ab = Color.blue(a);
        int br = Color.red(b), bg = Color.green(b), bb = Color.blue(b);
        return 0xFF000000 | (Math.round(ar + (br - ar) * f) << 16)
            | (Math.round(ag + (bg - ag) * f) << 8) | Math.round(ab + (bb - ab) * f);
    }
}
