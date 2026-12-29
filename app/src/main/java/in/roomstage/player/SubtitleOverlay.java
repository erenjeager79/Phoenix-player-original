// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.view.View;
import androidx.media3.common.text.Cue;
import java.util.ArrayList;
import java.util.List;

/**
 * Own subtitle renderer (SRT/ASS/VTT text and PGS bitmaps), drawn over the video rectangle with mpv-style size, position
 * and (0.2.4) style controls: colour, outline width/colour, shadow, bold, font; PGS size and height separately.
 * Defaults reproduce the 0.1.0-0.2.3 look (white bold sans, black outline). PGS: bitmaps at their authored position
 * within the video rectangle.
 */
public final class SubtitleOverlay extends View {
    private final List<Cue> cues = new ArrayList<>();
    private final TextPaint fill = new TextPaint(Paint.ANTI_ALIAS_FLAG), stroke = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bmp = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF video = new RectF();
    private final Rect src = new Rect();
    private final RectF dst = new RectF();
    public float scale = 1f;    // user text size multiplier
    public float margin = .06f; // text bottom above the reference bottom, fraction of reference height (0 .. 1; 0.4.0: was 0.9). textTop() keeps it on screen
    public boolean screenRef = false; // reference = visible video area (default) or whole screen (lets text sit in black bars)
    public float bgAlpha = 0f;        // 0.2.2: opacity of a black box behind text subtitles (0 = none, as before)
    private final Paint box = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF boxRect = new RectF();
    // 0.2.4 style (defaults = the fixed 0.1.0-0.2.3 look). Call applyStyle() after changing.
    public int textColor = Color.WHITE, outlineColor = Color.BLACK, fontIndex = 0;
    public float outline = SubtitleStyle.DEFAULT_OUTLINE;
    public boolean bold = true, shadow = false;
    /** PGS: 0 = same multiplier as text (as before); pgsFollow = lifted by the text height setting (as before). */
    public float pgsScale = 0f;
    public boolean pgsFollow = true;
    // layouts are rebuilt only when the cues, the width, the size or the style change (not on every frame / relayout)
    private StaticLayout cachedFill, cachedStroke;
    private int cachedWidth = -1, styleVersion = 0, cachedStyle = -1;
    private float cachedSize = -1;
    private CharSequence cachedText, cachedTopText;
    private StaticLayout cachedTopFill, cachedTopStroke;

    public SubtitleOverlay(Context c) {
        super(c);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        applyStyle();
    }

    public void applyStyle() {
        Typeface tf = Typeface.create(SubtitleStyle.font(fontIndex), bold ? Typeface.BOLD : Typeface.NORMAL);
        fill.setTypeface(tf);
        stroke.setTypeface(tf);
        fill.setColor(textColor);
        stroke.setColor(outlineColor);
        styleVersion++;
        invalidate();
    }

    public void setCues(List<Cue> c) {
        cues.clear();
        if (c != null) cues.addAll(c);
        cachedText = null;
        invalidate();
    }

    /** Video rectangle inside this view (set by the video frame layout). */
    public void setVideoRect(float l, float t, float r, float b) {
        video.set(l, t, r, b);
        invalidate();
    }

    /** 0.2.6.1: while the controls show, text is kept below the glass top row (px from the top; 0 = no limit). */
    public float topInset;

    public void setTopInset(float px) { if (px != topInset) { topInset = px; invalidate(); } }

    /** 0.2.6.3: while the controls show, bottom text sits above the glass bottom bar (px from the bottom; 0 = no limit). */
    public float bottomInset;

    public void setBottomInset(float px) { if (px != bottomInset) { bottomInset = px; invalidate(); } }

    /** Bottom edge for the bottom text block: the user's position, lifted above the bottom bar while it shows. Pure. */
    public static float liftedBottom(float textBottom, float viewH, float bottomInset) {
        return bottomInset > 0 ? Math.min(textBottom, viewH - bottomInset) : textBottom;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (cues.isEmpty()) return;
        RectF v = video.isEmpty() ? new RectF(0, 0, getWidth(), getHeight()) : video;
        // Text goes into the visible part of the video (cropping modes can push the video rect off-screen), or the whole screen.
        float vl = Math.max(0, v.left), vr = Math.min(getWidth(), v.right), vt = Math.max(0, v.top), vb = Math.min(getHeight(), v.bottom);
        if (screenRef) { vl = 0; vr = getWidth(); vt = 0; vb = getHeight(); }
        float refH = Math.max(1, vb - vt);
        float textBottom = liftedBottom(vb - refH * margin, getHeight(), bottomInset);
        // Size follows the visible video height (as in 0.1.0) so changing the reference does not change the size.
        float sizeRef = Math.max(1, Math.min(getHeight(), v.bottom) - Math.max(0, v.top));
        float size = Math.max(12, sizeRef * 0.053f * scale);
        for (Cue cue : cues) {
            if (cue.bitmap != null) drawBitmap(canvas, cue, v, pgsFollow ? (margin - .06f) * refH : 0f);
        }
        if (cachedText == null) {
            // 0.2.4: keep the cue's own spans (SRT/ASS italics, bold, colours) instead of flattening to plain text.
            // 0.2.6.1: cues placed in the top half (ASS \\an7-9 / \\pos, SRT {\\an8}) form their own block at the top, the rest stays at
            // the bottom as before; identical lines shown at once (fansub top/bottom copies) are drawn once.
            SpannableStringBuilder bottom = new SpannableStringBuilder(), topText = new SpannableStringBuilder();
            List<String> seen = new ArrayList<>();
            for (Cue cue : cues) {
                if (cue.bitmap != null || cue.text == null || cue.text.length() == 0) continue;
                String plain = cue.text.toString().trim();
                if (plain.isEmpty() || seen.contains(plain)) continue;
                seen.add(plain);
                SpannableStringBuilder t = isTop(cue.line, cue.lineType, cue.lineAnchor) ? topText : bottom;
                if (t.length() > 0) t.append('\n');
                t.append(cue.text);
            }
            cachedText = bottom;
            cachedTopText = topText;
            cachedFill = null;
        }
        int width = (int) Math.max(1, (vr - vl) * 0.9f);
        if (cachedFill == null || width != cachedWidth || size != cachedSize || cachedStyle != styleVersion) {
            fill.setTextSize(size);
            stroke.setTextSize(size);
            float ow = SubtitleStyle.outline(outline);
            stroke.setStrokeWidth(size * ow);
            float sh = size * .07f;
            if (shadow) (ow > 0 ? stroke : fill).setShadowLayer(sh, sh * .6f, sh * .6f, 0xC0000000);
            if (!shadow || ow > 0) fill.clearShadowLayer();
            if (!shadow || ow <= 0) stroke.clearShadowLayer();
            cachedFill = layout(cachedText, fill, width);
            cachedStroke = ow > 0 ? layout(strokeText(cachedText), stroke, width) : null;
            cachedTopFill = layout(cachedTopText, fill, width);
            cachedTopStroke = ow > 0 ? layout(strokeText(cachedTopText), stroke, width) : null;
            cachedWidth = width;
            cachedSize = size;
            cachedStyle = styleVersion;
        }
        float x = vl + (vr - vl - width) / 2f;
        if (cachedTopFill != null) { // below the top edge of the visible video (same margin as the bottom), never under the glass top row
            float top = textTop(vt + refH * Math.min(margin, .06f), cachedTopFill.getHeight(), getHeight(), topInset, true);
            drawBlock(canvas, cachedTopStroke, cachedTopFill, x, top, size);
        }
        if (cachedFill != null) {
            float top = textTop(textBottom - cachedFill.getHeight(), cachedFill.getHeight(), getHeight(), topInset, false);
            drawBlock(canvas, cachedStroke, cachedFill, x, top, size);
        }
    }

    /** 0.2.6.1: a text cue belongs to the top block if its line position is in the top half of the picture. Pure. */
    public static boolean isTop(float line, int lineType, int lineAnchor) {
        if (line == Cue.DIMEN_UNSET || lineType != Cue.LINE_TYPE_FRACTION) return false;
        return line < .4f || (line < .5f && lineAnchor != Cue.ANCHOR_TYPE_END);
    }

    /**
     * 0.2.6.1: top y of a text block. Bottom blocks keep the 0.2.x rule (wanted position, never pushed off the screen);
     * either block is then kept below {@code topInset} (glass top row while controls show) when the screen has room. Pure.
     */
    public static float textTop(float wanted, float blockH, float viewH, float topInset, boolean topBlock) {
        float top = topBlock ? wanted : Math.max(0, Math.min(viewH - blockH, wanted));
        if (top < topInset) top = Math.min(topInset, Math.max(0, viewH - blockH));
        return Math.max(0, top);
    }

    private static StaticLayout layout(CharSequence t, TextPaint p, int width) {
        if (t == null || t.length() == 0) return null;
        return StaticLayout.Builder.obtain(t, 0, t.length(), p, width).setAlignment(Layout.Alignment.ALIGN_CENTER).build();
    }

    private void drawBlock(Canvas canvas, StaticLayout sl, StaticLayout fl, float x, float top, float size) {
        canvas.save();
        canvas.translate(x, top);
        if (bgAlpha > 0) {
            box.setColor(Color.argb(Math.round(Math.min(1f, bgAlpha) * 255), 0, 0, 0));
            float pad = size * 0.25f;
            for (int i = 0; i < fl.getLineCount(); i++) {
                if (fl.getLineRight(i) - fl.getLineLeft(i) < 1) continue;
                boxRect.set(fl.getLineLeft(i) - pad, fl.getLineTop(i), fl.getLineRight(i) + pad, fl.getLineBottom(i));
                canvas.drawRoundRect(boxRect, pad * .5f, pad * .5f, box);
            }
        }
        if (sl != null) sl.draw(canvas);
        fl.draw(canvas);
        canvas.restore();
    }

    /** The outline layer keeps the same layout (italic/bold spans) but not text/background colours, so it stays outline-coloured. */
    private static CharSequence strokeText(CharSequence t) {
        if (!(t instanceof Spanned)) return t;
        SpannableStringBuilder s = new SpannableStringBuilder(t);
        for (Object o : s.getSpans(0, s.length(), Object.class)) if (o instanceof ForegroundColorSpan || o instanceof BackgroundColorSpan) s.removeSpan(o);
        return s;
    }

    private void drawBitmap(Canvas canvas, Cue cue, RectF v, float liftPx) {
        Bitmap b = cue.bitmap;
        float w = v.width(), h = v.height();
        float cw = cue.size != Cue.DIMEN_UNSET ? cue.size * w : b.getWidth();
        float ch = cue.bitmapHeight != Cue.DIMEN_UNSET ? cue.bitmapHeight * h : cw * b.getHeight() / Math.max(1, b.getWidth());
        float x = cue.position != Cue.DIMEN_UNSET ? cue.position * w : (w - cw) / 2;
        if (cue.positionAnchor == Cue.ANCHOR_TYPE_MIDDLE) x -= cw / 2; else if (cue.positionAnchor == Cue.ANCHOR_TYPE_END) x -= cw;
        float y = cue.line != Cue.DIMEN_UNSET && cue.lineType == Cue.LINE_TYPE_FRACTION ? cue.line * h : h - ch;
        if (cue.lineAnchor == Cue.ANCHOR_TYPE_MIDDLE) y -= ch / 2; else if (cue.lineAnchor == Cue.ANCHOR_TYPE_END) y -= ch;
        // User scale about the bitmap's bottom centre; the margin change (vs the 6 % default) lifts it by the same pixels as text.
        float cx = x + cw / 2, by = y + ch - liftPx;
        float ps = pgsScale > 0 ? pgsScale : scale;
        cw *= ps;
        ch *= ps;
        src.set(0, 0, b.getWidth(), b.getHeight());
        float topY = Math.max(0, v.top + by - ch); // never lifted off the top of the screen
        if (liftPx > 0 && topY < topInset) topY = Math.max(topY, Math.min(topInset, Math.max(0, v.top + by + liftPx - ch))); // 0.2.6.1: lift stops below the top row
        dst.set(v.left + cx - cw / 2, topY, v.left + cx + cw / 2, topY + ch);
        canvas.drawBitmap(b, src, dst, bmp);
    }
}
