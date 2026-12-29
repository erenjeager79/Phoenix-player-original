// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import java.io.File;

/**
 * 0.4.32 — the hand-painted background fix-up ("Fix the background by hand…").
 *
 * <p>No colour key can separate a subject that matches its own background. This is the escape hatch: the clip's first
 * frame is shown at full size and the user paints two things with a finger —
 *
 * <ul>
 *   <li><b>Keep</b> (white): this is the subject, erase nothing here;</li>
 *   <li><b>Erase</b> (black): this is background, no matter what colour it is.</li>
 * </ul>
 *
 * <p>Unpainted area stays a soft grey, which means "let the matte decide". The result is stored as
 * {@code mask.png} next to the frames and applied on every re-bake, so it survives erase-strength changes and
 * re-imports of the same video.
 */
final class ClipMaskEditor extends View {

    private final Paint imagePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint keepPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint erasePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint brushRing = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF frameRect = new RectF();

    private Bitmap frame;
    /** 0..1 per pixel: 1 keep, 0 erase, 0.5 untouched. */
    private float[] mask;
    private int size = ClipFrames.SIZE;
    private boolean erasing;
    private float brushRadius = 16f;      // in mask pixels
    private float lastX = -1, lastY = -1;
    private boolean dirty;
    /** 0.4.33: pinch-zoom and two-finger pan, so a small subject can be painted accurately. */
    private float zoom = 1f, panX, panY;
    private float lastFocusX, lastFocusY;
    private final ScaleGestureDetector zoomDetector;
    private static final float ZOOM_MAX = 8f;

    ClipMaskEditor(Context c) {
        super(c);
        imagePaint.setAlpha(255);
        keepPaint.setColor(0xCCFFFFFF);
        erasePaint.setColor(0xCC101018);
        gridPaint.setColor(0x3300FFE0);
        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setStrokeWidth(1.5f);
        brushRing.setColor(0xFF66E0FF);
        brushRing.setStyle(Paint.Style.STROKE);
        brushRing.setStrokeWidth(2.5f);
        setLayerType(LAYER_TYPE_HARDWARE, null);
        zoomDetector = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector d) {
                float next = zoom * d.getScaleFactor();
                zoom = Math.max(1f, Math.min(ZOOM_MAX, next));
                if (zoom == 1f) { panX = 0; panY = 0; }
                clampPan();
                invalidate();
                return true;
            }
        });
        zoomDetector.setQuickScaleEnabled(false);
    }

    /** @param existing the stored mask, or null to start from "let the matte decide" */
    void load(Context c, int slot, float[] existing) {
        File f = new File(ClipFrames.dir(c, slot), ClipFrames.name(0));
        frame = BitmapFactory.decodeFile(f.getAbsolutePath());
        size = frame != null ? frame.getWidth() : ClipFrames.SIZE;
        mask = new float[size * size];
        java.util.Arrays.fill(mask, 0.5f);
        if (existing != null) {
            for (int i = 0; i < Math.min(existing.length, mask.length); i++) {
                float m = existing[i];
                if (m >= 0.9f) mask[i] = 1f;
                else if (m <= 0.1f && m >= 0f) mask[i] = 0f;
            }
        }
        invalidate();
    }

    void setErasing(boolean e) { erasing = e; invalidate(); }

    boolean erasing() { return erasing; }

    void setBrushRadius(float r) { brushRadius = Math.max(4f, r); invalidate(); }

    /** Reset the view (a small "fit" gesture): back to 1× and centred. */
    void resetZoom() {
        zoom = 1f;
        panX = 0;
        panY = 0;
        invalidate();
    }

    /** Keep the picture from being dragged out of the window. */
    private void clampPan() {
        squareRect();
        float maxX = frameRect.width() * (zoom - 1f) / 2f + frameRect.width() * 0.25f;
        float maxY = frameRect.height() * (zoom - 1f) / 2f + frameRect.height() * 0.25f;
        panX = Math.max(-maxX, Math.min(maxX, panX));
        panY = Math.max(-maxY, Math.min(maxY, panY));
    }

    /** Screen point → mask pixel, through the current zoom and pan. */
    private float toMaskX(float sx) {
        float c = frameRect.centerX();
        return ((sx - panX - c) / zoom + c - frameRect.left) / Math.max(1f, frameRect.width()) * size;
    }

    private float toMaskY(float sy) {
        float c = frameRect.centerY();
        return ((sy - panY - c) / zoom + c - frameRect.top) / Math.max(1f, frameRect.height()) * size;
    }

    void clearMask() {
        java.util.Arrays.fill(mask, 0.5f);
        dirty = true;
        invalidate();
    }

    boolean painted() { return dirty; }

    private void squareRect() {
        float side = Math.min(getWidth(), getHeight());
        float left = (getWidth() - side) / 2f, top = (getHeight() - side) / 2f;
        frameRect.set(left, top, left + side, top + side);
    }

    @Override
    protected void onDraw(Canvas c) {
        squareRect();
        c.drawColor(0xFF101014);
        c.save();
        c.translate(panX, panY);
        c.scale(zoom, zoom, frameRect.centerX(), frameRect.centerY());
        if (frame != null) c.drawBitmap(frame, null, frameRect, imagePaint);

        // the painted areas, so the user sees exactly what is decided and what is not
        float cell = frameRect.width() / size;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                float m = mask[y * size + x];
                if (m == 0.5f) continue;
                float l = frameRect.left + x * cell, t = frameRect.top + y * cell;
                c.drawRect(l, t, l + cell + 0.6f, t + cell + 0.6f, m >= 0.9f ? keepPaint : erasePaint);
            }
        }
        c.drawRect(frameRect, gridPaint);
        c.restore();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (mask == null) return false;
        squareRect();
        zoomDetector.onTouchEvent(e);

        // two fingers = look closer / move the picture; one finger = paint
        if (e.getPointerCount() > 1) {
            lastX = -1;
            lastY = -1;
            float fx = (e.getX(0) + e.getX(1)) / 2f, fy = (e.getY(0) + e.getY(1)) / 2f;
            if (lastFocusX != 0f || lastFocusY != 0f) {
                panX += fx - lastFocusX;
                panY += fy - lastFocusY;
                clampPan();
            }
            lastFocusX = fx;
            lastFocusY = fy;
            invalidate();
            return true;
        }
        lastFocusX = 0f;
        lastFocusY = 0f;

        float px = toMaskX(e.getX());
        float py = toMaskY(e.getY());
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_MOVE:
                if (lastX >= 0) paintStroke(lastX, lastY, px, py);
                else paintDot(px, py);
                lastX = px;
                lastY = py;
                dirty = true;
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                lastX = -1;
                lastY = -1;
                return true;
            default:
                return super.onTouchEvent(e);
        }
    }

    private void paintStroke(float x0, float y0, float x1, float y1) {
        float dx = x1 - x0, dy = y1 - y0;
        float len = (float) Math.sqrt(dx * dx + dy * dy);
        int steps = Math.max(1, (int) (len / Math.max(1f, brushRadius * 0.5f)));
        for (int i = 1; i <= steps; i++) paintDot(x0 + dx * i / steps, y0 + dy * i / steps);
    }

    private void paintDot(float cx, float cy) {
        int r = Math.round(brushRadius);
        float value = erasing ? 0f : 1f;
        for (int y = Math.max(0, (int) cy - r); y < Math.min(size, (int) cy + r + 1); y++) {
            for (int x = Math.max(0, (int) cx - r); x < Math.min(size, (int) cx + r + 1); x++) {
                float dx = x - cx, dy = y - cy;
                if (dx * dx + dy * dy <= brushRadius * brushRadius) mask[y * size + x] = value;
            }
        }
    }

    /** Write {@code mask.png}: white keep, black erase, mid-grey "let the matte decide". */
    boolean save(Context c, int slot) {
        Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        int[] px = new int[size * size];
        for (int i = 0; i < size * size; i++) {
            int v = Math.round(mask[i] * 255f);
            px[i] = Color.argb(255, v, v, v);
        }
        out.setPixels(px, 0, size, 0, 0, size, size);
        boolean ok = false;
        try {
            java.io.FileOutputStream o = new java.io.FileOutputStream(ClipFrames.maskFile(c, slot));
            ok = out.compress(Bitmap.CompressFormat.PNG, 100, o);
            o.close();
        } catch (Exception ignored) { }
        out.recycle();
        dirty = false;
        return ok;
    }
}
