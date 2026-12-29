// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import java.util.HashMap;
import java.util.Map;

/**
 * 0.2.5 "liquid glass" controls: translucent pills and circles with a light rim, Material icons drawn from path data,
 * and a chapter-segmented seek bar. Everything is built in code (no new resources).
 * 0.3.0 Phoenix Player: the blue glass became the Phoenix gradient #9D51A9 -> #7851A9 (same translucency and rim), and
 * switches get the same gradient (track) with a white glass thumb.
 */
public final class GlassUi {
    private GlassUi() { }

    // palette (ARGB): Phoenix gradient #9D51A9 -> #7851A9, translucent like the 0.2.5 glass; "active" = the same, 30 % lighter
    public static final int BRAND_A = 0xFF9D51A9, BRAND_B = 0xFF7851A9;
    static final int TOP = 0xC09D51A9, BOTTOM = 0xC07851A9, RIM = 0x66FFFFFF, ACTIVE_TOP = 0xE0BA85C3, ACTIVE_BOTTOM = 0xE0A085C3;
    static final int CENTER_TOP = 0xA0C9A2D2, CENTER_BOTTOM = 0xA0866AA6;
    /** Side panel (darker, so its text stays readable over bright video) and its section headers. */
    public static final int PANEL_TOP = 0xE8432550, PANEL_BOTTOM = 0xE82A1A40, PANEL_HEADER = 0xB0F0E0FF, ON_LIGHT = 0xFF3D2350;

    public static float density(Context c) { return c.getResources().getDisplayMetrics().density; }

    /** 0.4.6: colours come from the live {@link UiTheme} (accent gradient, style, opacity, rim). */
    public static Drawable glass(Context c, boolean active, boolean center) {
        UiTheme t = UiTheme.current;
        if (t.ribbon()) // 0.4.7: multi-stop ribbon at 20 degrees with a sheen band
            return new RibbonDrawable(t.glassStops(active, center), t.sheenColor(), t.rimColor(active), Math.max(1, Math.round(density(c))), null);
        GradientDrawable g = new GradientDrawable(t.orientation(), t.glass(active, center));
        g.setCornerRadius(999 * density(c));
        g.setStroke(Math.max(1, Math.round(density(c))), t.rimColor(active));
        return g;
    }

    public static Drawable touchable(Context c, boolean active, boolean center) {
        int ripple = UiTheme.luminance(UiTheme.current.accentA) > 0.6 ? 0x30000000 : 0x50FFFFFF;
        return new RippleDrawable(ColorStateList.valueOf(ripple), glass(c, active, center), null);
    }

    public static void setActive(View v, boolean active) {
        if (v == null || (v.getTag(R_ACTIVE) != null && isActive(v) == active && v.getTag(R_THEME) == UiTheme.current)) return; // keep the ripple state when unchanged
        v.setBackground(touchable(v.getContext(), active, false));
        v.setTag(R_ACTIVE, active);
        v.setTag(R_THEME, UiTheme.current);
        if (v.getTag(R_KIND) == null) v.setTag(R_KIND, KIND_GLASS);
    }

    // ------------------------------------------------------------------ 0.4.6 live re-styling
    public static final int KIND_GLASS = 1, KIND_CENTER = 2, KIND_HEADER = 3, KIND_TITLE = 4, KIND_TEXT = 5;
    static final int R_KIND = 0x7f0f0002 ^ 0x5a5a, R_THEME = 0x7f0f0003 ^ 0x5a5a;

    /** Marks a view so {@link #restyle} recolours it. */
    public static <V extends View> V kind(V v, int kind) { v.setTag(R_KIND, kind); return v; }

    /** Re-applies {@link UiTheme#current} to every marked view below root (glass backgrounds, text, icons, seek bar). */
    public static void restyle(View v) {
        if (v == null) return;
        Object k = v.getTag(R_KIND);
        UiTheme t = UiTheme.current;
        if (k instanceof Integer) {
            int kind = (Integer) k;
            if (kind == KIND_GLASS || kind == KIND_CENTER) {
                boolean active = isActive(v);
                v.setBackground(touchable(v.getContext(), active, kind == KIND_CENTER));
                v.setTag(R_THEME, t);
                if (v instanceof TextView) { ((TextView) v).setTextColor(t.text); textShadow((TextView) v); }
            } else if (kind == KIND_HEADER && v instanceof TextView) ((TextView) v).setTextColor(t.header);
            else if (kind == KIND_TITLE && v instanceof TextView) ((TextView) v).setTextColor(t.title);
            else if (kind == KIND_TEXT && v instanceof TextView) ((TextView) v).setTextColor(t.text);
        }
        if (v instanceof ImageView) v.invalidate(); // IconDrawable reads the icon colour when drawn
        if (v instanceof SeekBar) ((SeekBar) v).themeChanged();
        if (v instanceof android.widget.Switch) styleSwitch((android.widget.Switch) v);
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) restyle(g.getChildAt(i));
        }
    }

    /** Side panel background (gradient, rounded on the left). */
    public static Drawable panelBackground(Context c) {
        float r = 26 * density(c);
        return panelFill(c, r, 0, -1);
    }

    /**
     * 0.4.7: panel fill with the left corners rounded by {@code left} px and the right ones by {@code right} px; the ribbon themes
     * get their multi-stop panel gradient. {@code rimAlphaDelta} &lt; 0 = the side panel rim, else the theme rim alpha.
     */
    public static Drawable panelFill(Context c, float left, float right, int rimAlphaDelta) {
        UiTheme t = UiTheme.current;
        int stroke = Math.max(1, Math.round(density(c)));
        int rimC = rimAlphaDelta < 0 ? UiTheme.withAlpha(t.rim, Math.max(0x20, t.rimAlpha - 0x10)) : 0;
        float[] radii = {left, left, right, right, right, right, left, left};
        if (t.gradient == UiTheme.GRADIENT_RIBBON && t.panelStops != null)
            return new RibbonDrawable(t.panelColors(), t.sheenAlpha > 0 ? UiTheme.withAlpha(t.sheen, t.sheenAlpha / 2) : 0, rimC, rimC == 0 ? 0 : stroke, radii);
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, t.panel());
        bg.setCornerRadii(radii);
        if (rimC != 0) bg.setStroke(stroke, rimC);
        return bg;
    }

    /**
     * 0.4.7 liquid-glass ribbon: a multi-stop gradient at {@link UiTheme#RIBBON_ANGLE} (rising to the right) across the shape,
     * a soft sheen band running along it in the upper part, and the rim. Shape: a pill (radii null) or a rounded rectangle.
     */
    public static final class RibbonDrawable extends Drawable {
        final int[] colors;
        final int sheen, rim;
        final float stroke;
        final float[] radii;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), gloss = new Paint(Paint.ANTI_ALIAS_FLAG), rimP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF rf = new RectF();
        private int alpha = 255;

        public RibbonDrawable(int[] colors, int sheen, int rim, float stroke, float[] radii) {
            this.colors = colors; this.sheen = sheen; this.rim = rim; this.stroke = stroke; this.radii = radii;
            rimP.setStyle(Paint.Style.STROKE);
            rimP.setStrokeWidth(stroke);
            rimP.setColor(rim);
        }

        @Override protected void onBoundsChange(android.graphics.Rect b) {
            float w = b.width(), h = b.height();
            if (w <= 0 || h <= 0) return;
            float in = stroke / 2f;
            rf.set(b.left + in, b.top + in, b.right - in, b.bottom - in);
            path.reset();
            if (radii == null) { float r = Math.min(rf.width(), rf.height()) / 2f; path.addRoundRect(rf, r, r, Path.Direction.CW); }
            else path.addRoundRect(rf, radii, Path.Direction.CW);
            double a = Math.toRadians(UiTheme.RIBBON_ANGLE);
            float dx = (float) Math.cos(a), dy = (float) -Math.sin(a); // along the ribbon, rising to the right
            float cx = b.exactCenterX(), cy = b.exactCenterY();
            float len = (float) (w * Math.cos(a) + h * Math.sin(a)) / 2f;
            fill.setShader(new LinearGradient(cx - dx * len, cy - dy * len, cx + dx * len, cy + dy * len, colors, UiTheme.positions(colors.length), Shader.TileMode.CLAMP));
            if (sheen != 0) { // across the ribbon (perpendicular), so the bright band runs along it
                float nx = (float) Math.sin(a), ny = (float) Math.cos(a);
                float nl = (float) (w * Math.sin(a) + h * Math.cos(a)) / 2f;
                gloss.setShader(new LinearGradient(cx - nx * nl, cy - ny * nl, cx + nx * nl, cy + ny * nl,
                    new int[]{sheen & 0x00FFFFFF, sheen, sheen & 0x00FFFFFF, sheen & 0x00FFFFFF}, new float[]{0.10f, 0.30f, 0.50f, 1f}, Shader.TileMode.CLAMP));
            }
        }

        @Override public void draw(Canvas c) {
            fill.setAlpha(alpha);
            c.drawPath(path, fill);
            if (sheen != 0) { gloss.setAlpha(alpha); c.drawPath(path, gloss); }
            if (rim != 0 && stroke > 0) c.drawPath(path, rimP);
        }

        @Override public void getOutline(android.graphics.Outline o) {
            android.graphics.Rect b = getBounds();
            if (radii == null) o.setRoundRect(b, Math.min(b.width(), b.height()) / 2f);
            else o.setRoundRect(b, radii[0]);
        }

        @Override public void setAlpha(int a) { alpha = a; invalidateSelf(); }
        @Override public void setColorFilter(ColorFilter f) { fill.setColorFilter(f); gloss.setColorFilter(f); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /**
     * 0.3.0: a Switch in the Phoenix style on any phone theme: gradient track when on, translucent grey when off, white thumb
     * with a fine rim. Size like the platform switch (track 44 x 24 dp, thumb 24 dp).
     */
    public static void styleSwitch(android.widget.Switch s) {
        Context c = s.getContext();
        float d = density(c);
        GradientDrawable on = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{UiTheme.current.accentA, UiTheme.current.accentB});
        on.setCornerRadius(999 * d);
        on.setStroke(Math.max(1, Math.round(d)), 0x66FFFFFF);
        on.setSize(Math.round(44 * d), Math.round(24 * d));
        GradientDrawable off = new GradientDrawable();
        off.setColor(0x669E99A8);
        off.setCornerRadius(999 * d);
        off.setStroke(Math.max(1, Math.round(d)), 0x33FFFFFF);
        off.setSize(Math.round(44 * d), Math.round(24 * d));
        android.graphics.drawable.StateListDrawable track = new android.graphics.drawable.StateListDrawable();
        track.addState(new int[]{android.R.attr.state_checked}, on);
        track.addState(new int[]{}, off);
        GradientDrawable knob = new GradientDrawable();
        knob.setShape(GradientDrawable.OVAL);
        knob.setColor(0xFFFFFFFF);
        knob.setStroke(Math.max(1, Math.round(d)), 0x40000000);
        knob.setSize(Math.round(18 * d), Math.round(18 * d));
        Drawable thumb = new android.graphics.drawable.InsetDrawable(knob, Math.round(3 * d));
        s.setTrackDrawable(track);
        s.setThumbDrawable(thumb);
        s.setTrackTintList(null);
        s.setThumbTintList(null);
    }

    public static boolean isActive(View v) { return Boolean.TRUE.equals(v.getTag(R_ACTIVE)); }

    private static final int R_ACTIVE = 0x7f0f0001 ^ 0x5a5a; // private view-tag key (not a resource id lookup)

    /** Round glass icon button. */
    public static ImageView circle(Context c, String path, float sizeDp, boolean center, View.OnClickListener l) {
        ImageView v = new ImageView(c);
        v.setImageDrawable(new IconDrawable(path));
        int pad = Math.round(sizeDp * density(c) * (center ? 0.28f : 0.24f));
        v.setPadding(pad, pad, pad, pad);
        v.setScaleType(ImageView.ScaleType.FIT_CENTER);
        v.setBackground(touchable(c, false, center));
        v.setTag(R_KIND, center ? KIND_CENTER : KIND_GLASS);
        v.setClickable(true);
        v.setFocusable(true);
        v.setOnClickListener(l);
        return v;
    }

    public static void setIcon(ImageView v, String path) {
        Drawable d = v.getDrawable();
        if (d instanceof IconDrawable && ((IconDrawable) d).data.equals(path)) return;
        IconDrawable n = new IconDrawable(path);
        if (d instanceof IconDrawable) { n.fixedColor = ((IconDrawable) d).fixedColor; n.shadow = ((IconDrawable) d).shadow; n.setAlpha(((IconDrawable) d).getAlpha()); } // 0.4.7 / 0.4.8
        v.setImageDrawable(n);
    }

    /** 0.4.7: soft dark text shadow on glass for themes whose light text crosses a light streak (Aqua Deep). */
    public static void textShadow(TextView t) {
        if (UiTheme.current.textShadow()) t.setShadowLayer(3 * density(t.getContext()), 0, density(t.getContext()), 0xA0000000);
        else t.setShadowLayer(0, 0, 0, 0);
    }

    /** Glass pill with text. */
    public static TextView pill(Context c, String text, View.OnClickListener l) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextColor(UiTheme.current.text);
        t.setTextSize(15);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        int p = Math.round(18 * density(c));
        t.setPadding(p, 0, p, 0);
        t.setBackground(touchable(c, false, false));
        t.setTag(R_KIND, KIND_GLASS);
        textShadow(t);
        if (l != null) { t.setClickable(true); t.setFocusable(true); t.setOnClickListener(l); }
        return t;
    }

    // ------------------------------------------------------------------ icons
    private static final Map<String, Path> CACHE = new HashMap<>();

    static Path path(String data) {
        Path p = CACHE.get(data);
        if (p == null) {
            try { p = androidx.core.graphics.PathParser.createPathFromPathData(data); } catch (RuntimeException e) { p = null; }
            if (p == null) p = new Path();
            CACHE.put(data, p);
        }
        return p;
    }

    /** White icon from 24x24 path data, scaled into the bounds (keeps proportions). */
    public static final class IconDrawable extends Drawable {
        final String data;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Matrix m = new android.graphics.Matrix();
        private final Path tmp = new Path();

        public IconDrawable(String data) { this.data = data; paint.setColor(Color.WHITE); paint.setStyle(Paint.Style.FILL); }

        /** 0.4.6: fixed colour (e.g. a coloured swatch) instead of the theme's icon colour; 0 = theme. */
        public int fixedColor;
        /** 0.4.7: soft dark shadow under the icon (water orb; themes whose light icons sit on a light streak). */
        public boolean shadow;
        /** 0.4.8: icon opacity (the orb's play/pause icon at OrbTheme.iconAlpha). Re-applied after setColor in draw(). */
        private int alpha = 255;

        @Override public void draw(Canvas c) {
            android.graphics.Rect b = getBounds();
            paint.setColor(fixedColor != 0 ? fixedColor : UiTheme.current.icon);
            paint.setAlpha(alpha); // setColor would otherwise reset it
            float s = Math.min(b.width(), b.height()) / 24f;
            if (shadow || (fixedColor == 0 && UiTheme.current.textShadow())) paint.setShadowLayer(1.4f * s, 0, 0.5f * s, 0xA0000000);
            else paint.clearShadowLayer();
            m.setScale(s, s);
            m.postTranslate(b.left + (b.width() - 24 * s) / 2f, b.top + (b.height() - 24 * s) / 2f);
            path(data).transform(m, tmp);
            c.drawPath(tmp, paint);
        }
        @Override public int getIntrinsicWidth() { return 96; }
        @Override public int getIntrinsicHeight() { return 96; }
        @Override public void setAlpha(int a) { alpha = a; invalidateSelf(); }
        @Override public int getAlpha() { return alpha; }
        @Override public void setColorFilter(ColorFilter f) { paint.setColorFilter(f); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** A-B repeat icon: two overlapping rings with "A" and "B"; filled letters show which points are set. */
    public static final class AbDrawable extends Drawable {
        int state; // 0 off, 1 A set, 2 A-B
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG), text = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG);

        public AbDrawable() {
            ring.setStyle(Paint.Style.STROKE); ring.setColor(Color.WHITE);
            fill.setStyle(Paint.Style.FILL); fill.setColor(0xB0FFFFFF);
            text.setColor(Color.WHITE); text.setTextAlign(Paint.Align.CENTER); text.setTypeface(Typeface.DEFAULT_BOLD);
        }

        public void setState(int s) { state = s; invalidateSelf(); }

        @Override public void draw(Canvas c) {
            android.graphics.Rect b = getBounds();
            float s = Math.min(b.width(), b.height()) / 24f, cx = b.exactCenterX(), cy = b.exactCenterY(), r = 6.2f * s;
            int ic = UiTheme.current.icon;
            ring.setColor(ic);
            ring.setStrokeWidth(1.6f * s);
            text.setTextSize(7.5f * s);
            float ax = cx - 4.4f * s, bx = cx + 4.4f * s, ty = cy + 2.7f * s;
            if (state >= 1) c.drawCircle(ax, cy, r, fill);
            if (state >= 2) c.drawCircle(bx, cy, r, fill);
            c.drawCircle(ax, cy, r, ring);
            c.drawCircle(bx, cy, r, ring);
            text.setColor(state >= 1 ? UiTheme.current.onLight() : ic);
            c.drawText("A", ax, ty, text);
            text.setColor(state >= 2 ? UiTheme.current.onLight() : ic);
            c.drawText("B", bx, ty, text);
        }
        @Override public int getIntrinsicWidth() { return 96; }
        @Override public int getIntrinsicHeight() { return 96; }
        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(ColorFilter f) { }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    // ------------------------------------------------------------------ seek bar
    /** Seek bar drawn as glass capsules, one per chapter (one capsule without chapters), with A-B markers. */
    public static final class SeekBar extends View {
        public interface Listener { void onStart(); void onMove(long posMs); void onStop(long posMs); }

        private long durationMs, positionMs, bufferedMs, dragMs = -1;
        private float[] seg = {0f, 1f};
        private long abA = -1, abB = -1;
        private Listener listener;
        private final Paint filled = new Paint(Paint.ANTI_ALIAS_FLAG), empty = new Paint(Paint.ANTI_ALIAS_FLAG), rim = new Paint(Paint.ANTI_ALIAS_FLAG),
            buffered = new Paint(Paint.ANTI_ALIAS_FLAG), thumb = new Paint(Paint.ANTI_ALIAS_FLAG), mark = new Paint(Paint.ANTI_ALIAS_FLAG), loop = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private final float d;

        public SeekBar(Context c) {
            super(c);
            d = density(c);
            empty.setColor(0x38FFFFFF);
            buffered.setColor(0x24FFFFFF);
            rim.setStyle(Paint.Style.STROKE); rim.setStrokeWidth(Math.max(1, d)); rim.setColor(0x55FFFFFF);
            thumb.setColor(0xFF2A1C33);
            mark.setColor(0xFFFFD25A);
            loop.setColor(0x40FFD25A);
            setClickable(true);
        }

        public void setListener(Listener l) { listener = l; }

        public void setChapters(float[] boundaries) { seg = boundaries == null || boundaries.length < 2 ? new float[]{0f, 1f} : boundaries; invalidate(); }

        public void setAb(long a, long b) { if (a == abA && b == abB) return; abA = a; abB = b; invalidate(); } // 0.4.0: no redraw when unchanged

        public void setProgress(long pos, long buf, long dur) {
            if (pos == positionMs && buf == bufferedMs && dur == durationMs) return;
            positionMs = pos; bufferedMs = buf; durationMs = dur;
            invalidate();
        }

        public boolean dragging() { return dragMs >= 0; }

        private UiTheme themed;

        /** 0.4.6: progress, rim, marker and thumb colours from the live theme. */
        public void themeChanged() {
            UiTheme t = UiTheme.current;
            themed = t;
            int h = Math.max(1, getHeight());
            filled.setShader(new LinearGradient(0, 0, 0, h, UiTheme.withAlpha(t.seek, 0xF8), UiTheme.withAlpha(UiTheme.mix(t.seek, t.accentA, .18f), 0xE0), Shader.TileMode.CLAMP));
            boolean lightSeek = UiTheme.luminance(t.seek) > 0.5;
            empty.setColor(UiTheme.withAlpha(t.text, 0x38));
            buffered.setColor(UiTheme.withAlpha(t.text, 0x24));
            rim.setColor(UiTheme.withAlpha(t.rim, Math.min(255, t.rimAlpha + 0x10)));
            thumb.setColor(lightSeek ? t.onLight() : 0xFFFFFFFF);
            mark.setColor(t.seekMark);
            loop.setColor(UiTheme.withAlpha(t.seekMark, 0x40));
            invalidate();
        }

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) { themeChanged(); }

        private float x0() { return getPaddingLeft() + 2 * d; }
        private float x1() { return getWidth() - getPaddingRight() - 2 * d; }

        @Override protected void onDraw(Canvas c) {
            if (themed != UiTheme.current) themeChanged();
            float a = x0(), b = x1(), w = b - a;
            if (w <= 0) return;
            float h = Math.min(getHeight() - 4 * d, 22 * d), top = (getHeight() - h) / 2f, rad = h * 0.32f;
            int n = seg.length - 1;
            float gap = w / n > 10 * d ? 3 * d : (w / n > 4 * d ? 1.5f * d : 0);
            float frac = durationMs > 0 ? Math.max(0, Math.min(1, (dragMs >= 0 ? dragMs : positionMs) / (float) durationMs)) : 0;
            float bfrac = durationMs > 0 ? Math.max(0, Math.min(1, bufferedMs / (float) durationMs)) : 0;
            if (durationMs > 0 && abA >= 0) { // loop range under the capsules
                float la = a + w * Math.min(1, abA / (float) durationMs), lb = abB >= 0 ? a + w * Math.min(1, abB / (float) durationMs) : la + 2 * d;
                r.set(la, top - 3 * d, lb, top + h + 3 * d);
                c.drawRoundRect(r, 3 * d, 3 * d, loop);
            }
            for (int i = 0; i < n; i++) {
                float sa = a + w * seg[i] + (i > 0 ? gap / 2 : 0), sb = a + w * seg[i + 1] - (i < n - 1 ? gap / 2 : 0);
                if (sb - sa < 1) sb = sa + 1;
                r.set(sa, top, sb, top + h);
                c.drawRoundRect(r, rad, rad, empty);
                float bx = Math.min(sb, a + w * bfrac);
                if (bx > sa) { c.save(); c.clipRect(sa, top, bx, top + h); c.drawRoundRect(r, rad, rad, buffered); c.restore(); }
                float fx = Math.min(sb, a + w * frac);
                if (fx > sa) { c.save(); c.clipRect(sa, top, fx, top + h); c.drawRoundRect(r, rad, rad, filled); c.restore(); }
                c.drawRoundRect(r, rad, rad, rim);
            }
            if (durationMs > 0) {
                if (abA >= 0) markAt(c, a + w * Math.min(1, abA / (float) durationMs), top, h);
                if (abB >= 0) markAt(c, a + w * Math.min(1, abB / (float) durationMs), top, h);
                float tx = a + w * frac, tw = 4 * d, th = h + 6 * d;
                r.set(tx - tw / 2, (getHeight() - th) / 2f, tx + tw / 2, (getHeight() + th) / 2f);
                c.drawRoundRect(r, tw / 2, tw / 2, thumb);
            }
        }

        private void markAt(Canvas c, float x, float top, float h) {
            r.set(x - 1.5f * d, top - 4 * d, x + 1.5f * d, top + h + 4 * d);
            c.drawRoundRect(r, d, d, mark);
        }

        private long posAt(float x) {
            float f = (x - x0()) / Math.max(1, x1() - x0());
            return (long) (Math.max(0, Math.min(1, f)) * durationMs);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (durationMs <= 0 || !isEnabled()) return false;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    getParent().requestDisallowInterceptTouchEvent(true);
                    dragMs = posAt(e.getX());
                    if (listener != null) { listener.onStart(); listener.onMove(dragMs); }
                    invalidate();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (dragMs < 0) return false;
                    dragMs = posAt(e.getX());
                    if (listener != null) listener.onMove(dragMs);
                    invalidate();
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (dragMs < 0) return false;
                    long p = posAt(e.getX());
                    dragMs = -1;
                    positionMs = p;
                    if (listener != null) listener.onStop(p);
                    if (e.getActionMasked() == MotionEvent.ACTION_UP) performClick();
                    invalidate();
                    return true;
                default:
                    return true;
            }
        }

        @Override public boolean performClick() { return super.performClick(); }
    }
}
