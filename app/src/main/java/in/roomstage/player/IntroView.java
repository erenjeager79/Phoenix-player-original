// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;

/**
 * 0.4.41 — the intro, rebuilt as <b>Ember Drift</b>.
 *
 * <h3>What the user asked for</h3>
 * "C" (raking light upper-left, embers rising, deep shadow), the dark brushed-metal wordmark, a new
 * phoenix that carries a <em>video-player</em> symbol, 3.2 s, and a soundtrack in the language of a
 * Dolby sting rather than a cartoon. Every one of those is a decision recorded in this file:
 * the look is the five-layer stack below, the wordmark is {@code intro_title_metal.png}, the subject is
 * {@code intro_emblem_round.png} — 0.4.42: the user's final emblem, the dark bronze medallion with the
 * silver phoenix and the gold play triangle, the same artwork that is now the launcher icon — and the
 * sound is one 3.20 s mix whose single hit is written at 1.52 s, the frame the title resolves on.
 *
 * <p><b>Why the emblem does not flap.</b> 0.4.41's subject was a perched bird, so it ran through the
 * 28×14 wing warp. A struck medallion has no wings to move, and the same warp that reads as breathing on
 * a bird reads as a wobbling coin on a disc, so the mesh is kept flat for this artwork (amp and bob 0)
 * and the motion budget is spent where it belongs: the materialise, the single camera push, the pool of
 * light behind the metal and the raking highlight on the wordmark.
 *
 * <h3>The five layers, back to front</h3>
 * <ol>
 *   <li><b>atmosphere</b> — black, a raking warm light from the upper left, a pool of fire under the
 *       bird. This is what gives the frame a direction; the old intro was lit from everywhere, which is
 *       why it read as flat;</li>
 *   <li><b>light</b> — the ember pool behind the subject;</li>
 *   <li><b>subject</b> — the phoenix, drawn as a 28×14 warped mesh of its own pixels, under one slow
 *       eased camera push;</li>
 *   <li><b>foreground</b> — embers in front of the bird, plus a cool haze at the top;</li>
 *   <li><b>grain + vignette</b> — 5 % grain and a heavy corner vignette, which is most of the
 *       difference between "a picture on a phone" and "footage".</li>
 * </ol>
 *
 * <p>No allocation while running: mesh, embers, sprites, the scratch surface for the title, the grain
 * tile and every paint and shader are built in {@link #onSizeChanged}. Layout comes from
 * {@link IntroLayout}, so portrait, landscape, phone and tablet all get a composition that fits rather
 * than a stretched one.
 */
public final class IntroView extends View {

    /* ---------------------------------------------------------------- timeline (ms from the first frame) */
    static final long T_APPEAR0 = 160, T_APPEAR1 = 760;      // materialise out of the dark
    static final long FLAP_T0 = 620, FLAP_LEN = 1520;        // two slow wingbeats inside here
    static final int FLAPS = 2;
    /** The sound's one hit. The title resolves on this frame; picture and mix are nailed together. */
    static final long T_HIT = 1520;
    static final long T_TITLE0 = 1500, T_TITLE1 = 1870;      // the wordmark lands
    static final long SWEEP0 = 1760, SWEEP1 = 2260;          // light rakes across the metal
    static final long T_OUT0 = 2760, T_OUT1 = 3200;          // dissolve into the player
    static final long TOTAL = T_OUT1;

    /** Peak wing travel at the tips, as a fraction of the bird's height. Half the 0.4.40 figure: this pose is perched. */
    static final float FLAP_AMP = 0.022f;
    /** How far the bird rises while it materialises, as a fraction of its own height. */
    static final float RISE_K = 0.035f;
    /** Starting scale of the bird, easing to 1. */
    static final float START_SCALE = 0.975f;
    /** The single camera move: a slow push of 5.5 % across the whole intro. */
    static final float PUSH = 0.055f;
    /** Starting scale of the title. */
    static final float TITLE_START_SCALE = 1.030f;

    private static final int MW = 28, MH = 14;
    private static final int EMBERS = 72;
    private static final int GRAIN = 256;

    /** 0.4.42: the user's emblem — a round medallion, so it is subject to a flat mesh, not the wing warp. */
    static final String EMBLEM = "intro_emblem_round.png";

    private Bitmap bird, title;
    private boolean roundEmblem;
    private float birdAspect = 0.87f, titleAspect = 9f;

    /* layout results, rebuilt on every size change */
    private final float[] box = new float[8];

    /* mesh + paints */
    private final float[] verts = new float[(MW + 1) * (MH + 1) * 2];
    private final float[] pw = new float[MW + 1];
    private final Paint meshPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Paint rakePaint = new Paint();
    private final Paint poolPaint = new Paint();
    private final Paint veilPaint = new Paint();
    private final Paint vignettePaint = new Paint();
    private final Paint grainPaint = new Paint();
    private final Paint titlePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint titleLightPaint = new Paint();
    private final Paint sweepPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sweepClear = new Paint();
    private final Paint srcIn = new Paint();
    private final Rect srcRect = new Rect();
    private final RectF dstRect = new RectF();
    private final RectF fullRect = new RectF();

    private RadialGradient pool, vignette;
    private LinearGradient rake, topVeil;
    private float poolCx, poolCy, poolR;

    /* the title is composited through a scratch bitmap so the light sweep can be clipped to the letters */
    private Bitmap titleScratch;
    private Canvas scratchCanvas;
    private int scratchW, scratchH;

    /* grain: one tiling shader, jittered by a preallocated matrix, so a full-screen texture costs one draw */
    private Bitmap grainTile;
    private final Matrix grainMatrix = new Matrix();

    /* embers: depth decides size, speed, brightness and whether they pass in front of the bird */
    private final float[] emX = new float[EMBERS], emY = new float[EMBERS], emSpd = new float[EMBERS];
    private final float[] emSize = new float[EMBERS], emDrift = new float[EMBERS], emPhase = new float[EMBERS];
    private final float[] emDepth = new float[EMBERS];
    private final Paint emberPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private Bitmap[] emberSprites;

    private long t0 = -1;
    private boolean finished;
    private Runnable onFinished;
    private final float density;

    public IntroView(Context c) {
        super(c);
        density = getResources().getDisplayMetrics().density;
        setBackgroundColor(0xFF000000);
        setClickable(true);
        sweepClear.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
        srcIn.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP));
        bird = decode(EMBLEM);
        roundEmblem = bird != null && bird.getWidth() == bird.getHeight();
        title = decode("intro_title_metal.png");
        if (bird != null) birdAspect = bird.getWidth() / (float) bird.getHeight();
        if (title != null) titleAspect = title.getWidth() / (float) title.getHeight();
        buildEmbers();
    }

    private Bitmap decode(String name) {
        try (java.io.InputStream in = getContext().getAssets().open(name)) {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inPreferredConfig = Bitmap.Config.ARGB_8888;
            return BitmapFactory.decodeStream(in, null, o);
        } catch (Exception e) {
            return null;
        }
    }

    public void start(Runnable done) {
        onFinished = done;
        t0 = -1;
        postInvalidateOnAnimation();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) { finish(); return true; }
        return super.onTouchEvent(e);
    }

    private void finish() {
        if (finished) return;
        finished = true;
        if (onFinished != null) post(onFinished);
    }

    /* ------------------------------------------------------------------ layout */
    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        for (int i = 0; i <= MW; i++) pw[i] = IntroMath.tipWeight((i / (float) MW - 0.5f) * 2f);
        System.arraycopy(IntroLayout.compose(w, h, 0, 0, 0, 0, birdAspect, titleAspect), 0, box, 0, 8);

        // the fire under the bird: centred on the plate it perches on, not on the middle of the bitmap.
        // 0.4.42: a medallion has no perch, so its light sits behind the whole disc instead (a lit coin).
        poolCx = box[0] + box[2] * (roundEmblem ? 0.50f : 0.56f);
        poolCy = box[1] + box[3] * (roundEmblem ? 0.52f : 0.82f);
        poolR = Math.max(box[2], box[3]) * (roundEmblem ? 0.86f : 0.72f);
        pool = new RadialGradient(poolCx, poolCy, poolR, new int[]{
            0x42FF8A2E, 0x1CFF6A18, 0x00000000}, new float[]{0f, 0.42f, 1f}, Shader.TileMode.CLAMP);
        poolPaint.setShader(pool);

        // one raking light, from the upper left, warm
        rake = new LinearGradient(0, 0, w * 0.92f, h * 0.78f,
            new int[]{0x24FFC68C, 0x0CFF9E50, 0x00000000}, new float[]{0f, 0.50f, 0.88f}, Shader.TileMode.CLAMP);
        rakePaint.setShader(rake);

        // the foreground veil is cool, so the warm subject separates from it
        topVeil = new LinearGradient(0, 0, 0, h * 0.46f,
            new int[]{0x14A9C6E8, 0x00000000}, new float[]{0f, 1f}, Shader.TileMode.CLAMP);
        veilPaint.setShader(topVeil);

        float vr = Math.max(w, h) * 0.80f;
        vignette = new RadialGradient(w / 2f, h * 0.46f, vr, new int[]{
            0x00000000, 0x00000000, 0x8C000000, 0xD8000000}, new float[]{0f, 0.52f, 0.82f, 1f},
            Shader.TileMode.CLAMP);
        vignettePaint.setShader(vignette);

        fullRect.set(0, 0, w, h);

        buildGrain();
        buildEmberSprites();
        buildScratch();
    }

    /** Scratch surface for the title + top light + sweep composite; rebuilt only when the size really changes. */
    private void buildScratch() {
        int w = Math.max(1, (int) Math.ceil(box[6]));
        int h = Math.max(1, (int) Math.ceil(box[7]));
        if (titleScratch != null && w <= scratchW && h <= scratchH) return;
        if (titleScratch != null) titleScratch.recycle();
        titleScratch = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        scratchCanvas = new Canvas(titleScratch);
        scratchW = w;
        scratchH = h;

        // a soft top light inside the letters: dark metal only reads as embossed if it is lit from above
        titleLightPaint.setShader(new LinearGradient(0, 0, 0, h,
            new int[]{0x8CFFE2C0, 0x2EFFFFFF, 0x00000000}, new float[]{0f, 0.34f, 1f},
            Shader.TileMode.CLAMP));

        // the raking highlight that travels across the metal
        float band = Math.max(56f, w * 0.24f);
        sweepPaint.setShader(new LinearGradient(-band, 0, 0, h * 0.30f, new int[]{
            0x00FFFFFF, 0x66FFF2DC, 0x9CFFC98A, 0x33FFFFFF, 0x00FFFFFF},
            new float[]{0f, 0.30f, 0.55f, 0.78f, 1f}, Shader.TileMode.CLAMP));
    }

    /** A 256 px grain tile. Repeat-tiled by a shader, so the whole screen costs one filled rect per frame. */
    private void buildGrain() {
        if (grainTile != null) return;
        Bitmap b = Bitmap.createBitmap(GRAIN, GRAIN, Bitmap.Config.ARGB_8888);
        int[] px = new int[GRAIN * GRAIN];
        long seed = 0x2545F4914F6CDD1DL;
        for (int i = 0; i < px.length; i++) {
            seed = seed * 6364136223846793005L + 1442695040888963407L;
            int v = (int) ((seed >>> 33) & 0xFF);
            int a = (int) (v * 0.55f);
            px[i] = (v < 128) ? ((a << 24) | 0x00FFFFFF) : ((a << 24) | 0x00000000);
        }
        b.setPixels(px, 0, GRAIN, 0, 0, GRAIN, GRAIN);
        grainTile = b;
        grainPaint.setShader(new BitmapShader(b, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT));
    }

    private void buildEmberSprites() {
        if (emberSprites != null) return;
        int[] cols = {0xFFFFC24A, 0xFFFF8A2E, 0xFFFFE9B0};
        emberSprites = new Bitmap[3];
        int n = Math.max(9, Math.round(6 * density));
        for (int k = 0; k < 3; k++) {
            int s = n + k * Math.max(3, n / 2);
            Bitmap b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(b);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            int core = cols[k] & 0x00FFFFFF;
            p.setShader(new RadialGradient(s / 2f, s / 2f, s / 2f,
                new int[]{0xFF000000 | core, 0xB0000000 | core, 0x00000000 | core},
                new float[]{0f, 0.40f, 1f}, Shader.TileMode.CLAMP));
            c.drawCircle(s / 2f, s / 2f, s / 2f, p);
            emberSprites[k] = b;
        }
    }

    private void buildEmbers() {
        long seed = 0x9e3779b97f4a7c15L;
        float[] r = new float[5];
        for (int i = 0; i < EMBERS; i++) {
            for (int k = 0; k < 5; k++) {
                seed = seed * 6364136223846793005L + 1442695040888963407L;
                r[k] = ((seed >>> 40) & 0xFFFF) / 65535f;
            }
            emX[i] = 0.5f + (r[0] - 0.5f) * 1.10f;
            emY[i] = r[1];
            emDepth[i] = r[2];                              // 0 = far (small, slow, dim), 1 = near
            emSpd[i] = 0.09f + emDepth[i] * 0.30f;
            emSize[i] = emDepth[i] > 0.72f ? 2 : (emDepth[i] > 0.38f ? 1 : 0);
            emDrift[i] = (r[3] - 0.5f) * (0.02f + emDepth[i] * 0.05f);
            emPhase[i] = r[4] * 6.283f;
        }
    }

    /* ------------------------------------------------------------------ drawing */
    @Override
    protected void onDraw(Canvas c) {
        long now = SystemClock.uptimeMillis();
        if (t0 < 0) t0 = now;
        long el = now - t0;

        c.drawColor(0xFF000000);
        if (finished) return;

        float appear = IntroMath.smooth(T_APPEAR0, T_APPEAR1, el);
        float titleIn = IntroMath.smooth(T_TITLE0, T_TITLE1, el);
        float out = IntroMath.smooth(T_OUT0, T_OUT1, el);
        float alpha = 1f - out;
        float sweep = IntroMath.smooth(SWEEP0, SWEEP1, el);

        // the one camera move: a slow eased push, plus a drift upwards of 0.8 % of the height
        float pushT = IntroMath.smooth(0, T_OUT1, el);
        float push = 1f + PUSH * pushT;
        float w = getWidth(), h = getHeight();

        c.save();
        c.translate(w / 2f, h * 0.44f);
        c.scale(push, push);
        c.translate(-w / 2f, -h * 0.44f - h * 0.008f * pushT);

        drawAtmosphere(c, appear, alpha);
        drawEmbers(c, el, appear, alpha, false);        // the far ones sit behind the subject
        drawBird(c, el, appear, alpha);
        drawEmbers(c, el, appear, alpha, true);         // and the near ones pass in front of it
        drawTitle(c, titleIn, alpha, sweep);
        c.restore();

        drawFinish(c, alpha, el);
        drawGrain(c, el, alpha);

        if (el >= TOTAL) { finish(); return; }
        postInvalidateOnAnimation();
    }

    /** Layer 1 + 2: black, the raking light from the upper left, and the pool of fire under the bird. */
    private void drawAtmosphere(Canvas c, float appear, float alpha) {
        float a = appear * alpha;
        if (a <= 0.01f) return;
        rakePaint.setAlpha((int) (255f * a));
        c.drawRect(fullRect, rakePaint);
        if (pool != null) {
            poolPaint.setAlpha((int) (255f * a * 0.92f));
            c.drawCircle(poolCx, poolCy, poolR, poolPaint);
        }
    }

    private void drawBird(Canvas c, long el, float appear, float alpha) {
        if (bird == null) return;
        float phase = IntroMath.flapPhase(el, FLAP_T0, FLAP_LEN, FLAPS);
        float env = IntroMath.flapEnvelope(phase, FLAPS);
        float amp = roundEmblem ? 0f : FLAP_AMP * box[3] * env * appear;   // 0.4.42: a coin does not breathe
        float bob = roundEmblem ? 0f : IntroMath.bob(box[3], phase) * env;
        float rise = (1f - appear) * box[3] * RISE_K;
        IntroMath.mesh(verts, MW, MH, pw, box[0], box[1] + rise, box[2], box[3], amp, amp * 0.12f, bob, phase);

        int a = (int) (255f * appear * alpha);
        if (a <= 0) return;
        meshPaint.setAlpha(a);

        float s = START_SCALE + (1f - START_SCALE) * appear;
        if (s < 0.999f) {
            c.save();
            c.translate(box[0] + box[2] / 2f, box[1] + box[3] / 2f);
            c.scale(s, s);
            c.translate(-(box[0] + box[2] / 2f), -(box[1] + box[3] / 2f));
            c.drawBitmapMesh(bird, MW, MH, verts, 0, null, 0, meshPaint);
            c.restore();
        } else {
            c.drawBitmapMesh(bird, MW, MH, verts, 0, null, 0, meshPaint);
        }
    }

    /** Layer 4a: the embers, split into a far pass and a near pass so the field has real depth. */
    private void drawEmbers(Canvas c, long el, float appear, float alpha, boolean nearPass) {
        if (emberSprites == null) return;
        float sec = el / 1000f;
        float w = getWidth(), h = getHeight();
        for (int i = 0; i < EMBERS; i++) {
            boolean isNear = emDepth[i] >= 0.55f;
            if (isNear != nearPass) continue;
            float p = (emY[i] + sec * emSpd[i]) % 1f;
            float y = h * (0.94f - p * 0.84f);
            float x = w * emX[i] + (float) Math.sin(emPhase[i] + sec * 1.15f) * w * emDrift[i];
            float fade = nearPass ? (1f - p * 0.85f) : (1f - p) * (1f - p);
            float depthK = nearPass ? 1f : 0.42f;
            int a = (int) (215f * fade * depthK * appear * alpha);
            if (a <= 3) continue;
            Bitmap sp = emberSprites[(int) emSize[i]];
            emberPaint.setAlpha(a);
            c.drawBitmap(sp, x - sp.getWidth() / 2f, y - sp.getHeight() / 2f, emberPaint);
        }
    }

    /**
     * Layer 3b: the dark brushed-metal wordmark.
     *
     * <p>Three passes on one scratch surface, in this order, then the strip is drawn once:
     * the letters themselves; a warm top light {@code SRC_ATOP}, clipped to their own alpha, which is
     * what makes dark metal read as <em>embossed</em>; and the raking highlight, also {@code SRC_ATOP},
     * travelling across them. Doing it on a scratch bitmap is what stops the band streaking across the
     * black frame — the canvas underneath is opaque, so {@code SRC_ATOP} against it would paint a
     * visible bar.
     */
    private void drawTitle(Canvas c, float t, float alpha, float sweep) {
        if (title == null || titleScratch == null || t <= 0f) return;
        int w = (int) Math.ceil(box[6]), h = (int) Math.ceil(box[7]);
        if (w <= 0 || h <= 0) return;

        scratchCanvas.drawRect(0, 0, w, h, sweepClear);                 // clear only the part we use
        dstRect.set(0, 0, w, h);
        titlePaint.setAlpha(255);
        srcRect.set(0, 0, title.getWidth(), title.getHeight());
        scratchCanvas.drawBitmap(title, srcRect, dstRect, titlePaint);

        titleLightPaint.setAlpha((int) (150f * t));
        scratchCanvas.drawRect(0, 0, w, h, titleLightPaint);

        if (sweep > 0f && sweep < 1f) {
            float band = Math.max(56f, w * 0.24f);
            float x = -band + sweep * (w + band * 2f);
            scratchCanvas.save();
            scratchCanvas.translate(x + band, 0);
            scratchCanvas.drawRect(-band, 0, band, h, sweepPaint);       // gradient is local, so this moves it
            scratchCanvas.restore();
        }

        float s = TITLE_START_SCALE + (1f - TITLE_START_SCALE) * t;
        titlePaint.setAlpha((int) (255f * t * alpha));
        c.save();
        float cx = box[4] + box[6] / 2f, cy = box[5] + box[7] / 2f;
        c.translate(cx, cy);
        c.scale(s, s);
        c.translate(-cx, -cy);
        dstRect.set(box[4], box[5], box[4] + w, box[5] + h);
        c.drawBitmap(titleScratch, null, dstRect, titlePaint);
        c.restore();
    }

    /** Layer 4b + 5: the cool veil in front, then the corner vignette that puts the subject in a dark room. */
    private void drawFinish(Canvas c, float alpha, long el) {
        if (alpha <= 0.01f) return;
        veilPaint.setAlpha((int) (255f * alpha));
        c.drawRect(fullRect, veilPaint);
        vignettePaint.setAlpha((int) (255f * alpha));
        c.drawRect(fullRect, vignettePaint);
    }

    /** Layer 5b: 5 % grain, crawling a pixel or two per frame so it never looks like a printed texture. */
    private void drawGrain(Canvas c, long el, float alpha) {
        if (grainTile == null) return;
        int a = (int) (12f * alpha);
        if (a <= 0) return;
        long f = el / 16L;
        float jx = ((f * 37L) % GRAIN), jy = ((f * 61L) % GRAIN);
        grainMatrix.setTranslate(jx, jy);
        grainPaint.getShader().setLocalMatrix(grainMatrix);
        grainPaint.setAlpha(a);
        c.drawRect(fullRect, grainPaint);
    }

    /** Frees the bitmaps; call after the view is removed. */
    public void release() {
        if (bird != null && !bird.isRecycled()) bird.recycle();
        if (title != null && !title.isRecycled()) title.recycle();
        if (titleScratch != null && !titleScratch.isRecycled()) titleScratch.recycle();
        if (grainTile != null && !grainTile.isRecycled()) grainTile.recycle();
        if (emberSprites != null) for (Bitmap b : emberSprites) if (b != null && !b.isRecycled()) b.recycle();
    }
}
