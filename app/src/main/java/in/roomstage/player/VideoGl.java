package in.roomstage.player;

import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES30;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 0.2.7 RoomStage GL video pipeline (replaces the 0.2.2 GLES2 ContourRenderer). Used only when something needs it:
 * Enhanced contours, HDR -> SDR tone mapping by the GPU, or deinterlacing of hardware-decoded interlaced video.
 * Otherwise the decoder draws straight into the SurfaceView exactly as before.
 *
 * decoder -> SurfaceTexture (external OES texture) -> [copy -> frame texture -> field deinterlacer -> 2D texture] ->
 * main pass (GlShaders: input, contours, transfer) -> EGL window on the SurfaceView (8-bit, or 10-bit BT.2020 PQ for HDR).
 * The window gets each frame's presentation time (EGL_ANDROID_presentation_time), and the second field of a deinterlaced
 * frame half a frame later, so the compositor shows them on time. Any GL failure -> {@link Listener#onRendererFailed}.
 */
public final class VideoGl implements SurfaceHolder.Callback, SurfaceTexture.OnFrameAvailableListener {
    public interface Listener { void onRendererFailed(String why); }

    /** What the pipeline has to do (fixed per instance; the activity makes a new one when the plan changes). */
    public static final class Plan {
        public boolean contours, toneMap, hdrOut, deint, fullRange, tff = true;
        /** Tone mapping wanted, the decoder's answer is still pending (direct path meanwhile). */
        public boolean waiting;
        public int transfer = GlShaders.TF_SDR;
        public float srcNits = 1000f, tgtNits = 250f;

        public boolean needed() { return contours || toneMap || deint; }

        /** Same GL setup (window format, input handling, passes); only live settings may differ. */
        public boolean sameSetup(Plan o) {
            return o != null && o.hdrOut == hdrOut && o.transfer == transfer && o.toneMap == toneMap && o.fullRange == fullRange && o.deint == deint
                && o.contours == contours && Math.abs(o.srcNits - srcNits) < 1f;
        }

        @Override public String toString() {
            StringBuilder s = new StringBuilder();
            if (contours) s.append("contours ");
            if (deint) s.append("deinterlace ");
            if (toneMap) s.append("tone-map ");
            if (hdrOut) s.append("10-bit PQ ");
            return s.toString().trim();
        }
    }

    // live settings (UI thread writes, GL thread reads)
    public volatile float strength = .5f;
    public volatile boolean compare = false;
    public volatile boolean contoursOn, deintOn;
    /** 0.4.0: Spline36 instead of bilinear when the picture is enlarged (live setting). */
    public volatile boolean splineOn;
    public volatile int videoW = 1920, videoH = 1080;
    // diagnostics
    public volatile long framesDrawn = 0, fieldsDrawn = 0;
    public volatile float avgDrawMs = 0, maxDrawMs = 0;
    public volatile String state = "starting";
    public volatile boolean yuvTarget, presentTime, hdrWindow;
    public volatile boolean splineActive;  // 0.4.0: the last frame went through the Spline36 passes

    public final Plan plan;
    private final SurfaceView view;
    private final Listener listener;
    private final HandlerThread thread = new HandlerThread("Phoenix:VideoGl");
    private final Handler ui = new Handler(Looper.getMainLooper());
    private Handler gl;

    private EGLDisplay dpy = EGL14.EGL_NO_DISPLAY;
    private EGLContext ctx = EGL14.EGL_NO_CONTEXT;
    private EGLConfig cfg;
    private EGLSurface pbuf = EGL14.EGL_NO_SURFACE, win = EGL14.EGL_NO_SURFACE;
    private Surface winSurface;
    private int winW, winH;

    private int oesTex;
    private SurfaceTexture st;
    private Surface input;
    private final float[] texM = new float[16];
    private static final float[] IDENT = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
    private int vbo;
    private Prog main, copy, deintP, splineP;
    // 0.4.0 Spline36: main pass at source size -> horizontal pass (window width x source height) -> vertical pass -> window
    private int scSrcTex, scSrcFbo, scSrcW, scSrcH, scMidTex, scMidFbo, scMidW, scMidH;
    private boolean splineFailed;
    private int mainInput;                 // GlShaders.IN_*
    private boolean pqWindow;              // output is BT.2020 PQ (HDR stays HDR)
    private final int[] frameTex = new int[2], frameFbo = new int[2];
    private int outTex, outFbo, fw, fh, cur;
    private boolean havePrev, haveFrame, failed;
    private volatile boolean released;
    private long lastTs, frameDurNs = 40_000_000L;
    private final Runnable secondField = this::drawSecondField;
    private long secondFieldAt;

    private static final class Prog { int id, aPos, aTex, uTexM, sTex, uStep, uAmount, uSplit, uSrc, uTgt, sCur, sPrev, uField, uSecond, uH, uW, uSrcSize, uDir; }

    private VideoGl(SurfaceView v, Listener l, Plan p) { view = v; listener = l; plan = p; contoursOn = p.contours; deintOn = p.deint; }

    /** Starts the GL thread and waits (max 2 s) for EGL + shader setup. Returns null (reason in why[0]) if anything fails. */
    public static VideoGl create(SurfaceView v, Listener l, Plan p, String[] why) {
        VideoGl r = new VideoGl(v, l, p);
        r.thread.start();
        r.gl = new Handler(r.thread.getLooper());
        final String[] err = {null};
        CountDownLatch done = new CountDownLatch(1);
        r.gl.post(() -> {
            try { r.initGl(); } catch (Throwable t) { err[0] = t.getMessage() == null ? t.toString() : t.getMessage(); }
            done.countDown();
        });
        boolean ok;
        try { ok = done.await(2, TimeUnit.SECONDS); } catch (InterruptedException e) { ok = false; }
        if (!ok || err[0] != null) {
            if (why != null && why.length > 0) why[0] = err[0] == null ? "GL setup timeout" : err[0];
            r.state = "failed: " + (err[0] == null ? "GL setup timeout" : err[0]);
            r.release();
            return null;
        }
        v.getHolder().addCallback(r);
        if (v.getHolder().getSurface() != null && v.getHolder().getSurface().isValid()) {
            android.graphics.Rect f = v.getHolder().getSurfaceFrame();
            r.surfaceChanged(v.getHolder(), 0, f.width(), f.height());
        }
        r.state = "on";
        return r;
    }

    public Surface inputSurface() { return input; }

    /** Stops the pipeline and waits (max 1 s) until the EGL window has let go of the SurfaceView. Call on the UI thread. */
    public void release() {
        released = true;
        view.getHolder().removeCallback(this);
        if (gl == null) { thread.quitSafely(); return; }
        CountDownLatch done = new CountDownLatch(1);
        gl.removeCallbacksAndMessages(null);
        gl.post(() -> { teardown(); done.countDown(); });
        try { done.await(1, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
        thread.quitSafely();
    }

    /** Draws the last picture again (compare / strength changed while paused). */
    public void redraw() { if (gl != null && !released) gl.post(() -> { if (haveFrame) drawToWindow(deintOn, 0); }); }

    // ---------------------------------------------------------------- SurfaceHolder.Callback (UI thread)
    @Override public void surfaceCreated(SurfaceHolder h) { }

    @Override
    public void surfaceChanged(SurfaceHolder h, int format, int w, int hgt) {
        if (released || gl == null) return;
        final Surface s = h.getSurface();
        CountDownLatch done = new CountDownLatch(1);
        gl.post(() -> {
            try { attachWindow(s, w, hgt); } catch (Throwable t) { fail("window: " + t.getMessage()); }
            done.countDown();
        });
        try { done.await(1, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder h) {
        if (gl == null) return;
        CountDownLatch done = new CountDownLatch(1);
        gl.post(() -> { detachWindow(); done.countDown(); });
        try { done.await(1, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
    }

    // ---------------------------------------------------------------- GL thread
    private void initGl() {
        dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] ver = new int[2];
        if (dpy == EGL14.EGL_NO_DISPLAY || !EGL14.eglInitialize(dpy, ver, 0, ver, 1)) throw new IllegalStateException("no EGL display");
        String eglExt = EGL14.eglQueryString(dpy, EGL14.EGL_EXTENSIONS);
        presentTime = eglExt != null && eglExt.contains("EGL_ANDROID_presentation_time");
        pqWindow = plan.transfer != GlShaders.TF_SDR && !plan.toneMap;
        if (pqWindow && (eglExt == null || !eglExt.contains("EGL_EXT_gl_colorspace_bt2020_pq")))
            throw new IllegalStateException("no 10-bit HDR window (EGL_EXT_gl_colorspace_bt2020_pq missing)");
        int bits = pqWindow ? 10 : 8, alpha = pqWindow ? 2 : 0;
        cfg = chooseConfig(bits, alpha);
        if (cfg == null && !pqWindow) cfg = chooseConfig(8, 8);
        if (cfg == null) throw new IllegalStateException(pqWindow ? "no RGBA 10-10-10-2 GLES3 config" : "no GLES3 config");
        hdrWindow = pqWindow;
        ctx = EGL14.eglCreateContext(dpy, cfg, EGL14.EGL_NO_CONTEXT, new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE}, 0);
        if (ctx == null || ctx == EGL14.EGL_NO_CONTEXT) throw new IllegalStateException("no GLES 3 context (" + Integer.toHexString(EGL14.eglGetError()) + ")");
        pbuf = EGL14.eglCreatePbufferSurface(dpy, cfg, new int[]{EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE}, 0);
        if (pbuf == null) pbuf = EGL14.EGL_NO_SURFACE;
        if (!EGL14.eglMakeCurrent(dpy, pbuf, pbuf, ctx)) throw new IllegalStateException("eglMakeCurrent failed (" + Integer.toHexString(EGL14.eglGetError()) + ")");
        String glExt = GLES30.glGetString(GLES30.GL_EXTENSIONS);
        yuvTarget = glExt != null && glExt.contains("GL_EXT_YUV_target");

        String vs = GlShaders.vertex();
        int out = pqWindow ? GlShaders.OUT_PQ : GlShaders.OUT_SDR;
        if (plan.deint) {
            copy = build(vs, GlShaders.main(GlShaders.IN_OES, GlShaders.TF_SDR, GlShaders.OUT_SDR, false, false));
            deintP = build(vs, GlShaders.deint());
            mainInput = GlShaders.IN_2D;
            main = build(vs, GlShaders.main(GlShaders.IN_2D, plan.transfer, out, plan.contours, false));
        } else {
            main = null;
            if (plan.transfer != GlShaders.TF_SDR && yuvTarget) { // HDR: raw 10-bit YUV, the shader does the matrix
                try {
                    main = build(vs, GlShaders.main(GlShaders.IN_Y2Y, plan.transfer, out, plan.contours, plan.fullRange));
                    mainInput = GlShaders.IN_Y2Y;
                } catch (RuntimeException e) { main = null; }
            }
            if (main == null) {
                main = build(vs, GlShaders.main(GlShaders.IN_OES, plan.transfer, out, plan.contours, false));
                mainInput = GlShaders.IN_OES;
            }
        }
        try { splineP = build(vs, GlShaders.spline()); } catch (RuntimeException e) { splineP = null; } // optional: never fails the pipeline
        int[] t = new int[1];
        GLES30.glGenTextures(1, t, 0);
        oesTex = t[0];
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex);
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR);
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR);
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE);
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE);
        float[] quad = {-1, -1, 0, 1, 0, 0, 0, 1, 1, -1, 0, 1, 1, 0, 0, 1, -1, 1, 0, 1, 0, 1, 0, 1, 1, 1, 0, 1, 1, 1, 0, 1};
        FloatBuffer fb = ByteBuffer.allocateDirect(quad.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        fb.put(quad).position(0);
        GLES30.glGenBuffers(1, t, 0);
        vbo = t[0];
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo);
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, quad.length * 4, fb, GLES30.GL_STATIC_DRAW);
        checkGl("setup");
        st = new SurfaceTexture(oesTex);
        st.setOnFrameAvailableListener(this, gl);
        input = new Surface(st);
    }

    private EGLConfig chooseConfig(int bits, int alpha) {
        int[] a = {EGL14.EGL_RED_SIZE, bits, EGL14.EGL_GREEN_SIZE, bits, EGL14.EGL_BLUE_SIZE, bits, EGL14.EGL_ALPHA_SIZE, alpha,
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT | EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE};
        EGLConfig[] c = new EGLConfig[8];
        int[] n = new int[1];
        if (!EGL14.eglChooseConfig(dpy, a, 0, c, 0, c.length, n, 0)) return null;
        for (int i = 0; i < n[0]; i++) { // exact channel sizes (EGL returns larger ones first otherwise)
            int[] v = new int[1];
            EGL14.eglGetConfigAttrib(dpy, c[i], EGL14.EGL_RED_SIZE, v, 0);
            int r = v[0];
            EGL14.eglGetConfigAttrib(dpy, c[i], EGL14.EGL_ALPHA_SIZE, v, 0);
            if (r == bits && v[0] == alpha) return c[i];
        }
        return null;
    }

    private Prog build(String vs, String fs) {
        Prog p = new Prog();
        int v = shader(GLES30.GL_VERTEX_SHADER, vs), f = shader(GLES30.GL_FRAGMENT_SHADER, fs);
        p.id = GLES30.glCreateProgram();
        GLES30.glAttachShader(p.id, v);
        GLES30.glAttachShader(p.id, f);
        GLES30.glLinkProgram(p.id);
        int[] ok = new int[1];
        GLES30.glGetProgramiv(p.id, GLES30.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) { String log = GLES30.glGetProgramInfoLog(p.id); GLES30.glDeleteProgram(p.id); throw new IllegalStateException("shader link: " + log); }
        GLES30.glDeleteShader(v);
        GLES30.glDeleteShader(f);
        p.aPos = GLES30.glGetAttribLocation(p.id, "aPos");
        p.aTex = GLES30.glGetAttribLocation(p.id, "aTex");
        p.uTexM = GLES30.glGetUniformLocation(p.id, "uTexM");
        p.sTex = GLES30.glGetUniformLocation(p.id, "sTex");
        p.uStep = GLES30.glGetUniformLocation(p.id, "uStep");
        p.uAmount = GLES30.glGetUniformLocation(p.id, "uAmount");
        p.uSplit = GLES30.glGetUniformLocation(p.id, "uSplit");
        p.uSrc = GLES30.glGetUniformLocation(p.id, "uSrcNits");
        p.uTgt = GLES30.glGetUniformLocation(p.id, "uTgtNits");
        p.sCur = GLES30.glGetUniformLocation(p.id, "sCur");
        p.sPrev = GLES30.glGetUniformLocation(p.id, "sPrev");
        p.uField = GLES30.glGetUniformLocation(p.id, "uField");
        p.uSecond = GLES30.glGetUniformLocation(p.id, "uSecond");
        p.uH = GLES30.glGetUniformLocation(p.id, "uH");
        p.uW = GLES30.glGetUniformLocation(p.id, "uW");
        p.uSrcSize = GLES30.glGetUniformLocation(p.id, "uSrcSize");
        p.uDir = GLES30.glGetUniformLocation(p.id, "uDir");
        return p;
    }

    private static int shader(int type, String src) {
        int s = GLES30.glCreateShader(type);
        GLES30.glShaderSource(s, src);
        GLES30.glCompileShader(s);
        int[] ok = new int[1];
        GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) { String log = GLES30.glGetShaderInfoLog(s); GLES30.glDeleteShader(s); throw new IllegalStateException("shader compile: " + log); }
        return s;
    }

    private void attachWindow(Surface s, int w, int h) {
        if (released || s == null || !s.isValid()) return;
        if (win != EGL14.EGL_NO_SURFACE && s == winSurface) { winW = w; winH = h; if (haveFrame) drawToWindow(deintOn, 0); return; }
        detachWindow();
        int[] attrs = pqWindow ? new int[]{0x309D /* EGL_GL_COLORSPACE_KHR */, 0x3340 /* EGL_GL_COLORSPACE_BT2020_PQ_EXT */, EGL14.EGL_NONE} : new int[]{EGL14.EGL_NONE};
        win = EGL14.eglCreateWindowSurface(dpy, cfg, s, attrs, 0);
        if (win == null || win == EGL14.EGL_NO_SURFACE) {
            win = EGL14.EGL_NO_SURFACE;
            throw new IllegalStateException("eglCreateWindowSurface failed (" + Integer.toHexString(EGL14.eglGetError()) + ")");
        }
        winSurface = s;
        winW = w;
        winH = h;
        if (haveFrame) drawToWindow(deintOn, 0);
    }

    private void detachWindow() {
        if (win == EGL14.EGL_NO_SURFACE) return;
        EGL14.eglMakeCurrent(dpy, pbuf, pbuf, ctx);
        EGL14.eglDestroySurface(dpy, win);
        win = EGL14.EGL_NO_SURFACE;
        winSurface = null;
    }

    private void teardown() {
        gl.removeCallbacks(secondField);
        try {
            if (st != null) { st.setOnFrameAvailableListener(null); st.release(); st = null; }
            if (input != null) { input.release(); input = null; }
            if (dpy != EGL14.EGL_NO_DISPLAY) {
                detachWindow();
                if (ctx != EGL14.EGL_NO_CONTEXT) {
                    EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                    EGL14.eglDestroyContext(dpy, ctx); // frees textures, programs and buffers with it
                    ctx = EGL14.EGL_NO_CONTEXT;
                }
                if (pbuf != EGL14.EGL_NO_SURFACE) { EGL14.eglDestroySurface(dpy, pbuf); pbuf = EGL14.EGL_NO_SURFACE; }
                EGL14.eglReleaseThread();
            }
        } catch (RuntimeException ignored) { }
        state = failed ? state : "off";
    }

    @Override
    public void onFrameAvailable(SurfaceTexture s) {
        if (released || st == null) return;
        try {
            EGL14.eglMakeCurrent(dpy, win != EGL14.EGL_NO_SURFACE ? win : pbuf, win != EGL14.EGL_NO_SURFACE ? win : pbuf, ctx);
            if (secondFieldAt != 0) drawSecondField(); // a new frame came before the pending second field
            st.updateTexImage();                        // always consume, so the decoder never waits for us
            st.getTransformMatrix(texM);
            long ts = st.getTimestamp();
            if (lastTs > 0 && ts > lastTs) {
                long d = ts - lastTs;
                if (d >= 8_000_000L && d <= 100_000_000L) frameDurNs = d;
            }
            lastTs = ts;
            if (win == EGL14.EGL_NO_SURFACE) return;
            long t0 = SystemClock.elapsedRealtimeNanos();
            if (plan.deint) {
                copyFrame();
                fieldPass(plan.tff ? 0 : 1, 0);
                drawToWindow(true, ts);
                fieldsDrawn++;
                secondFieldAt = ts + frameDurNs / 2;
                long delayMs = Math.max(0, (secondFieldAt - System.nanoTime()) / 1_000_000L - 8);
                gl.postDelayed(secondField, delayMs);
            } else {
                drawToWindow(false, ts);
            }
            haveFrame = true;
            framesDrawn++;
            float ms = (SystemClock.elapsedRealtimeNanos() - t0) / 1e6f;
            avgDrawMs = framesDrawn == 1 ? ms : avgDrawMs * .95f + ms * .05f;
            if (ms > maxDrawMs && framesDrawn > 5) maxDrawMs = ms;
        } catch (RuntimeException e) {
            fail(e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    private void drawSecondField() {
        gl.removeCallbacks(secondField);
        long at = secondFieldAt;
        secondFieldAt = 0;
        if (at == 0 || released || win == EGL14.EGL_NO_SURFACE || !haveFrame) return;
        try {
            EGL14.eglMakeCurrent(dpy, win, win, ctx);
            fieldPass(plan.tff ? 1 : 0, 1);
            drawToWindow(true, at);
            fieldsDrawn++;
            cur ^= 1; // this frame becomes the previous one
            havePrev = true;
        } catch (RuntimeException e) {
            fail(e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    /** (Re)creates the frame / output textures for the current video size (10-bit, colour-renderable in GLES 3.0). */
    private void ensureTargets() {
        int w = Math.max(16, videoW), h = Math.max(16, videoH);
        if (w == fw && h == fh && outTex != 0) return;
        int[] t = new int[1];
        for (int i = 0; i < 3; i++) {
            GLES30.glGenTextures(1, t, 0);
            int tex = t[0];
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex);
            GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGB10_A2, w, h);
            int filter = i < 2 ? GLES30.GL_NEAREST : GLES30.GL_LINEAR;
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, filter);
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, filter);
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE);
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE);
            GLES30.glGenFramebuffers(1, t, 0);
            int fbo = t[0];
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo);
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tex, 0);
            if (GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) != GLES30.GL_FRAMEBUFFER_COMPLETE) throw new IllegalStateException("10-bit frame buffer incomplete");
            if (i < 2) { frameTex[i] = tex; frameFbo[i] = fbo; } else { outTex = tex; outFbo = fbo; }
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0);
        fw = w;
        fh = h;
        havePrev = false;
    }

    private void copyFrame() {
        ensureTargets();
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, frameFbo[cur]);
        GLES30.glViewport(0, 0, fw, fh);
        GLES30.glUseProgram(copy.id);
        bindExternal(copy, 0);
        GLES30.glUniformMatrix4fv(copy.uTexM, 1, false, texM, 0);
        quad(copy);
    }

    private void fieldPass(int field, int second) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, outFbo);
        GLES30.glViewport(0, 0, fw, fh);
        GLES30.glUseProgram(deintP.id);
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, frameTex[cur]);
        GLES30.glUniform1i(deintP.sCur, 0);
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, frameTex[havePrev ? cur ^ 1 : cur]);
        GLES30.glUniform1i(deintP.sPrev, 1);
        GLES30.glUniform1i(deintP.uField, field);
        GLES30.glUniform1i(deintP.uSecond, second);
        GLES30.glUniform1f(deintP.uH, fh);
        GLES30.glUniform1f(deintP.uW, fw);
        GLES30.glUniformMatrix4fv(deintP.uTexM, 1, false, IDENT, 0);
        quad(deintP);
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
    }

    /** Main pass into the window. fromOut: the deinterlaced 2D texture, else the decoder's external texture. */
    private void drawToWindow(boolean fromOut, long presentNs) {
        if (win == EGL14.EGL_NO_SURFACE) return;
        EGL14.eglMakeCurrent(dpy, win, win, ctx);
        int srcW = fromOut ? fw : Math.max(16, videoW), srcH = fromOut ? fh : Math.max(16, videoH);
        boolean sp = splineOn && splineP != null && !splineFailed && upscales(srcW, srcH, winW, winH) && ensureScaleTargets(srcW, srcH);
        splineActive = sp;
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, sp ? scSrcFbo : 0);
        GLES30.glViewport(0, 0, sp ? srcW : winW, sp ? srcH : winH);
        GLES30.glUseProgram(main.id);
        if (fromOut) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, outTex);
            GLES30.glUniform1i(main.sTex, 0);
            GLES30.glUniformMatrix4fv(main.uTexM, 1, false, IDENT, 0);
            GLES30.glUniform2f(main.uStep, 1f / fw, 1f / fh);
        } else {
            bindExternal(main, 0);
            GLES30.glUniformMatrix4fv(main.uTexM, 1, false, texM, 0);
            GLES30.glUniform2f(main.uStep, 1f / Math.max(16, videoW), 1f / Math.max(16, videoH));
        }
        GLES30.glUniform1f(main.uAmount, contoursOn ? strength * 1.5f : 0f);
        GLES30.glUniform1f(main.uSplit, compare ? .5f : -1f);
        GLES30.glUniform1f(main.uSrc, plan.srcNits);
        GLES30.glUniform1f(main.uTgt, plan.tgtNits);
        quad(main);
        if (sp) splinePasses(srcW, srcH);
        if (presentTime && presentNs > 0) EGLExt.eglPresentationTimeANDROID(dpy, win, presentNs);
        if (!EGL14.eglSwapBuffers(dpy, win)) {
            int e = EGL14.eglGetError();
            if (e == EGL14.EGL_BAD_SURFACE || e == EGL14.EGL_BAD_NATIVE_WINDOW || e == 0x300E /* EGL_CONTEXT_LOST */) { detachWindow(); return; }
            throw new IllegalStateException("eglSwapBuffers " + Integer.toHexString(e));
        }
    }

    /** 0.4.0: Spline36 is used when the picture is enlarged (one side larger, the other not smaller). Pure. */
    public static boolean upscales(int srcW, int srcH, int outW, int outH) {
        return srcW > 0 && srcH > 0 && ((outW > srcW && outH >= srcH) || (outH > srcH && outW >= srcW));
    }

    /** 0.4.0: 10-bit targets for the Spline36 passes; false (and Spline36 off for this pipeline) if the GPU refuses them. */
    private boolean ensureScaleTargets(int srcW, int srcH) {
        try {
            if (scSrcTex == 0 || scSrcW != srcW || scSrcH != srcH) {
                int[] r = scaleTarget(scSrcTex, scSrcFbo, srcW, srcH);
                scSrcTex = r[0]; scSrcFbo = r[1]; scSrcW = srcW; scSrcH = srcH;
            }
            if (scMidTex == 0 || scMidW != winW || scMidH != srcH) {
                int[] r = scaleTarget(scMidTex, scMidFbo, winW, srcH);
                scMidTex = r[0]; scMidFbo = r[1]; scMidW = winW; scMidH = srcH;
            }
            return true;
        } catch (RuntimeException e) {
            splineFailed = true;
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0);
            while (GLES30.glGetError() != GLES30.GL_NO_ERROR) { } // leave no error behind for the normal path
            return false;
        }
    }

    private static int[] scaleTarget(int oldTex, int oldFbo, int w, int h) {
        if (oldFbo != 0) GLES30.glDeleteFramebuffers(1, new int[]{oldFbo}, 0);
        if (oldTex != 0) GLES30.glDeleteTextures(1, new int[]{oldTex}, 0);
        int[] t = new int[1];
        GLES30.glGenTextures(1, t, 0);
        int tex = t[0];
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex);
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGB10_A2, Math.max(1, w), Math.max(1, h));
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE);
        GLES30.glGenFramebuffers(1, t, 0);
        int fbo = t[0];
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo);
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tex, 0);
        int st = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER);
        int err = GLES30.glGetError();
        if (st != GLES30.GL_FRAMEBUFFER_COMPLETE || err != GLES30.GL_NO_ERROR) {
            GLES30.glDeleteFramebuffers(1, new int[]{fbo}, 0);
            GLES30.glDeleteTextures(1, new int[]{tex}, 0);
            throw new IllegalStateException("Spline36 target incomplete");
        }
        return new int[]{tex, fbo};
    }

    /** 0.4.0: source-size picture (scSrcTex) -> horizontal Spline36 (scMidTex) -> vertical Spline36 into the window. */
    private void splinePasses(int srcW, int srcH) {
        GLES30.glUseProgram(splineP.id);
        GLES30.glUniformMatrix4fv(splineP.uTexM, 1, false, IDENT, 0);
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
        GLES30.glUniform1i(splineP.sTex, 0);
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, scMidFbo);
        GLES30.glViewport(0, 0, winW, srcH);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, scSrcTex);
        GLES30.glUniform2f(splineP.uSrcSize, srcW, srcH);
        GLES30.glUniform2f(splineP.uDir, 1f, 0f);
        quad(splineP);
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0);
        GLES30.glViewport(0, 0, winW, winH);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, scMidTex);
        GLES30.glUniform2f(splineP.uSrcSize, winW, srcH);
        GLES30.glUniform2f(splineP.uDir, 0f, 1f);
        quad(splineP);
    }

    private void bindExternal(Prog p, int unit) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit);
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex);
        GLES30.glUniform1i(p.sTex, unit);
    }

    private void quad(Prog p) {
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo);
        GLES30.glEnableVertexAttribArray(p.aPos);
        GLES30.glVertexAttribPointer(p.aPos, 4, GLES30.GL_FLOAT, false, 32, 0);
        GLES30.glEnableVertexAttribArray(p.aTex);
        GLES30.glVertexAttribPointer(p.aTex, 4, GLES30.GL_FLOAT, false, 32, 16);
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4);
    }

    private static void checkGl(String where) {
        int e = GLES30.glGetError();
        if (e != GLES30.GL_NO_ERROR) throw new IllegalStateException("GL error 0x" + Integer.toHexString(e) + " in " + where);
    }

    private void fail(String why) {
        if (failed || released) return;
        failed = true;
        state = "failed: " + why;
        ui.post(() -> { if (!released) listener.onRendererFailed(why); });
    }

    /** One line for the info panel / Picture dialog. */
    public String status() {
        StringBuilder s = new StringBuilder("GL video: ");
        s.append(plan.toString().isEmpty() ? "passthrough" : plan.toString());
        if (plan.toneMap) s.append(String.format(Locale.US, " (%s %.0f \u2192 %.0f nits)", plan.transfer == GlShaders.TF_HLG ? "HLG" : "PQ", plan.srcNits, plan.tgtNits));
        s.append(" \u00b7 input ").append(mainInput == GlShaders.IN_Y2Y ? "YUV 10-bit" : "OES");
        s.append(" \u00b7 window ").append(hdrWindow ? "10-bit BT.2020 PQ" : "8-bit");
        // 0.4.54: the overlay says whether the picture is enlarged, not which filter did it (the filter is named in Picture)
        if (splineOn) s.append(splineActive ? " \u00b7 enlarged" : splineFailed ? " \u00b7 enlarged (sharp filter refused)" : " \u00b7 not enlarged");
        s.append(String.format(Locale.US, " \u00b7 %d frames", framesDrawn));
        if (plan.deint) s.append(String.format(Locale.US, " (%d fields)", fieldsDrawn));
        s.append(String.format(Locale.US, " \u00b7 GPU pass avg %.1f ms / max %.1f ms \u00b7 %s", avgDrawMs, maxDrawMs, state));
        return s.toString();
    }
}
