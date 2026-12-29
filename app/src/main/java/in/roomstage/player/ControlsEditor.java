// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import android.animation.LayoutTransition;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.DragEvent;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.util.List;

/**
 * 0.4.7 "Customise controls" (like PLAYit / MX Player), shown over the playing video: the zones laid out like the screen
 * (top bar left / right, centre row, bottom bar left / right) with the buttons of the layout being edited, a tray with the
 * buttons not on screen, drag and drop between them (drop targets highlight, the other buttons slide aside, a short
 * vibration on pick-up and drop), a "\u2212" badge to send a button to More and "+" to bring it back, zone sizes, spacing,
 * bottom-bar alignment, separate portrait / landscape layouts, undo (10 steps), reset and copy / paste of the layout code.
 * Every change is applied to the real controls at once; buttons that would not fit at that orientation's width are shown
 * dimmed with "\u2192 More", exactly as the bars will do it.
 */
final class ControlsEditor {
    interface Host {
        void apply(ControlsLayout.Config c);
        ControlsLayout.Fit fitFor(ControlsLayout.Layout l, boolean portrait);
        void closed();
    }

    private final Context c;
    private final Host host;
    private ControlsLayout.Config cfg;
    private boolean editPortrait;
    private final ControlsLayout.Undo undo = new ControlsLayout.Undo();
    private final FrameLayout root;
    private final LinearLayout[] zoneRows = new LinearLayout[ControlsLayout.ZONES];
    private final View[] zoneBoxes = new View[ControlsLayout.ZONES];
    private LinearLayout tray;
    private View trayBox;
    private TextView orientLand, orientPort, undoBtn;
    private Switch same, sameSize;
    private SeekBar sTop, sBottom, sCenter, sPlay;
    private TextView lTop, lBottom, lCenter, lPlay;
    private RadioGroup spacing, align;
    private boolean updating;
    private final float d;
    private String dragId;
    private View placeholder;
    /** 0.4.8: the pending long-press pickup of the chip currently under the finger (cancelled on move / release). */
    private Runnable pendingPickup;
    private View pickupView;
    /** 0.4.8: when a drag last started — a stray UP right after it must not count as a tray tap. */
    private long lastDragMs;

    ControlsEditor(Context c, ControlsLayout.Config cfg, boolean portraitNow, Host host) {
        this.c = c; this.cfg = cfg; this.host = host;
        this.editPortrait = portraitNow && !cfg.samePortrait;
        d = c.getResources().getDisplayMetrics().density;
        root = new FrameLayout(c);
        root.setBackgroundColor(0x80000000);
        root.setClickable(true); // the video keeps playing behind; touches stay here
        root.addView(build(), new FrameLayout.LayoutParams(Math.min(px(900), c.getResources().getDisplayMetrics().widthPixels - px(16)), -1, Gravity.CENTER_HORIZONTAL));
        refresh();
    }

    View view() { return root; }

    private int px(float dp) { return Math.round(dp * d); }

    private ControlsLayout.Layout layout() { return editPortrait && !cfg.samePortrait ? cfg.portrait : cfg.landscape; }

    /** Called by the activity after the real bars were rebuilt. */
    void layoutApplied(ControlsLayout.Fit f) { if (!updating) refreshZones(); }

    // ------------------------------------------------------------------ changes
    private void change(Runnable r) {
        undo.push(cfg.encode());
        r.run();
        commit();
    }

    private void commit() {
        updating = true;
        host.apply(cfg.copy());
        updating = false;
        refresh();
    }

    private void close() {
        ViewGroup p = (ViewGroup) root.getParent();
        if (p != null) p.removeView(root);
        host.closed();
    }

    // ------------------------------------------------------------------ building
    private View build() {
        UiTheme t = UiTheme.current;
        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(GlassUi.panelFill(c, px(20), px(20), 0));
        card.setPadding(px(14), px(10), px(14), px(10));
        card.setClickable(true);

        // header
        LinearLayout head = new LinearLayout(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("Customise controls", 18, t.text);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        orientLand = chip("Landscape", v -> { editPortrait = false; refresh(); });
        orientPort = chip("Portrait", v -> { if (cfg.samePortrait) { toast("Turn off \u201cUse the same layout in portrait\u201d to edit portrait on its own."); return; } editPortrait = true; refresh(); });
        head.addView(orientLand);
        head.addView(orientPort);
        card.addView(head);

        ScrollView sv = new ScrollView(c);
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        sv.addView(col);

        same = new Switch(c);
        same.setText("Use the same layout in portrait");
        same.setTextColor(t.text);
        GlassUi.styleSwitch(same);
        same.setOnCheckedChangeListener((b, v) -> { if (updating) return; change(() -> { cfg.setSamePortrait(v); if (v) editPortrait = false; }); });
        col.addView(same);
        col.addView(hint("Drag a button to move it (also into another zone). \u2212 sends it to More; + brings it back. Back, Play, More stay."));

        // zones laid out like the screen
        LinearLayout r1 = new LinearLayout(c), r3 = new LinearLayout(c);
        r1.addView(zoneBox(ControlsLayout.TOP_LEFT), new LinearLayout.LayoutParams(0, -2, 1));
        r1.addView(zoneBox(ControlsLayout.TOP_RIGHT), new LinearLayout.LayoutParams(0, -2, 1.6f));
        col.addView(r1);
        col.addView(zoneBox(ControlsLayout.CENTER), new LinearLayout.LayoutParams(-1, -2));
        r3.addView(zoneBox(ControlsLayout.BOTTOM_LEFT), new LinearLayout.LayoutParams(0, -2, 1));
        r3.addView(zoneBox(ControlsLayout.BOTTOM_RIGHT), new LinearLayout.LayoutParams(0, -2, 1));
        col.addView(r3);

        // tray
        col.addView(header("Not on screen (in More)"));
        tray = new LinearLayout(c);
        tray.setGravity(Gravity.CENTER_VERTICAL);
        tray.setLayoutTransition(new LayoutTransition());
        HorizontalScrollView th = new HorizontalScrollView(c);
        th.setHorizontalScrollBarEnabled(false);
        th.addView(tray);
        th.setMinimumHeight(px(64));
        trayBox = th;
        styleBox(th, false);
        th.setOnDragListener((v, e) -> onDrag(-1, tray, e));
        col.addView(th, new LinearLayout.LayoutParams(-1, -2));

        // sizes
        col.addView(header("Size"));
        sameSize = new Switch(c);
        sameSize.setText("Same size for all");
        sameSize.setTextColor(t.text);
        GlassUi.styleSwitch(sameSize);
        sameSize.setOnCheckedChangeListener((b, v) -> { if (updating) return; change(() -> layout().sameSize = v); });
        col.addView(sameSize);
        lTop = text("", 13, t.text); sTop = slider(col, lTop, 16, p -> layout().scaleTop = ControlsLayout.SCALE_MIN + p * ControlsLayout.SCALE_STEP);
        lBottom = text("", 13, t.text); sBottom = slider(col, lBottom, 16, p -> layout().scaleBottom = ControlsLayout.SCALE_MIN + p * ControlsLayout.SCALE_STEP);
        lCenter = text("", 13, t.text); sCenter = slider(col, lCenter, 16, p -> layout().scaleCenter = ControlsLayout.SCALE_MIN + p * ControlsLayout.SCALE_STEP);
        lPlay = text("", 13, t.text); sPlay = slider(col, lPlay, ControlsLayout.PLAY_MAX - ControlsLayout.PLAY_MIN, p -> layout().playDp = ControlsLayout.PLAY_MIN + p);
        col.addView(hint("Small buttons keep a touch area of at least 44 dp."));

        col.addView(header("Spacing"));
        spacing = radios(col, ControlsLayout.SPACING_NAMES, i -> layout().spacing = i);
        col.addView(header("Bottom bar"));
        align = radios(col, new String[]{"Split (left + right group)", "Centred"}, i -> layout().centred = i == 1);

        card.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));

        // footer
        LinearLayout foot = new LinearLayout(c);
        foot.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        foot.setPadding(0, px(8), 0, 0);
        undoBtn = footer(foot, "Undo", v -> {
            String prev = undo.undo();
            if (prev == null) return;
            cfg = ControlsLayout.decode(prev);
            commit();
        });
        footer(foot, "Reset", v -> change(() -> { cfg = new ControlsLayout.Config(); editPortrait = false; }));
        footer(foot, "Copy code", v -> {
            ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("Phoenix Player controls", cfg.encode()));
            toast("Layout code copied");
        });
        footer(foot, "Paste code", v -> {
            ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
            CharSequence s = cm != null && cm.getPrimaryClip() != null && cm.getPrimaryClip().getItemCount() > 0 ? cm.getPrimaryClip().getItemAt(0).coerceToText(c) : null;
            if (s == null || !ControlsLayout.isCode(s.toString())) { toast("No layout code on the clipboard"); return; }
            change(() -> cfg = ControlsLayout.decode(s.toString()));
            toast("Layout pasted");
        });
        View sp = new View(c);
        foot.addView(sp, new LinearLayout.LayoutParams(0, 1, 1));
        footer(foot, "Done", v -> close());
        card.addView(foot);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -1);
        lp.setMargins(0, px(10), 0, px(10));
        card.setLayoutParams(lp);
        return card;
    }

    private View zoneBox(int zone) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(px(8), px(4), px(8), px(6));
        TextView name = text(ControlsLayout.ZONE_NAMES[zone], 11, UiTheme.withAlpha(UiTheme.current.text, 0xB0));
        box.addView(name);
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL | (zone == ControlsLayout.CENTER ? Gravity.CENTER_HORIZONTAL : Gravity.START));
        row.setMinimumHeight(px(54));
        row.setLayoutTransition(new LayoutTransition()); // the other buttons slide aside
        HorizontalScrollView hs = new HorizontalScrollView(c);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setFillViewport(true);
        hs.addView(row);
        box.addView(hs);
        zoneRows[zone] = row;
        zoneBoxes[zone] = box;
        styleBox(box, false);
        box.setOnDragListener((v, e) -> onDrag(zone, row, e));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(px(3), px(3), px(3), px(3));
        box.setLayoutParams(lp);
        return box;
    }

    private void styleBox(View v, boolean hot) {
        UiTheme t = UiTheme.current;
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(px(12));
        g.setColor(UiTheme.withAlpha(hot ? t.accentA : t.text, hot ? 0x60 : 0x12));
        g.setStroke(px(hot ? 2 : 1), UiTheme.withAlpha(hot ? t.seek : t.rim, hot ? 0xE0 : 0x50));
        v.setBackground(g);
    }

    // ------------------------------------------------------------------ chips
    private static final int ICON_ID = 0x5a4701;

    private View buttonChip(String id, boolean onScreen, boolean overflow) {
        ControlsLayout.Button b = ControlsLayout.button(id);
        FrameLayout f = new FrameLayout(c);
        View face;
        if (b.kind == ControlsLayout.KIND_CIRCLE || b.kind == ControlsLayout.KIND_PLAY) {
            ImageView iv = GlassUi.circle(c, icon(id), 40, b.kind == ControlsLayout.KIND_PLAY, null);
            if ("ab".equals(id)) iv.setImageDrawable(new GlassUi.AbDrawable());
            iv.setClickable(false);
            face = iv;
            f.addView(iv, new FrameLayout.LayoutParams(px(40), px(40), Gravity.CENTER));
            f.setMinimumWidth(px(48));
        } else {
            TextView p = GlassUi.pill(c, b.kind == ControlsLayout.KIND_TITLE ? "Title" : "chapter".equals(id) ? "12:00" : "60 Hz", null);
            p.setTextSize(12);
            p.setGravity(Gravity.CENTER);
            face = p;
            f.addView(p, new FrameLayout.LayoutParams(-2, px(36), Gravity.CENTER));
            f.setPadding(px(4), 0, px(4), 0);
        }
        f.setMinimumHeight(px(52));
        if (overflow) { face.setAlpha(0.4f); TextView o = text("\u2192 More", 9, UiTheme.current.text); f.addView(o, new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL)); }
        boolean removable = !b.mustKeep;
        if (!onScreen || removable) { // "\u2212" badge on screen (not for must-keep buttons), "+" in the tray
            TextView badge = new TextView(c);
            badge.setText(onScreen ? "\u2212" : "+");
            badge.setTextColor(Color.WHITE);
            badge.setTextSize(13);
            badge.setTypeface(Typeface.DEFAULT_BOLD);
            badge.setGravity(Gravity.CENTER);
            GradientDrawable g = new GradientDrawable();
            g.setShape(GradientDrawable.OVAL);
            g.setColor(onScreen ? 0xFFD2384A : 0xFF2FA866);
            g.setStroke(px(1), 0xFFFFFFFF);
            badge.setBackground(g);
            badge.setOnClickListener(v -> change(() -> { if (onScreen) layout().remove(id); else layout().add(id); }));
            badge.setContentDescription((onScreen ? "Remove " : "Add ") + b.label);
            f.addView(badge, new FrameLayout.LayoutParams(px(20), px(20), Gravity.TOP | Gravity.END));
        }
        f.setContentDescription(b.label);
        f.setTag(id);
        // 0.4.8 drag: the parents (ScrollView / HorizontalScrollView) used to steal the gesture at 1x slop before the
        // chip's own 1.5x threshold, so a drag never started. On DOWN we pin the parent chain (the flag resets with the
        // next gesture), then start on move-past-slop or on a 450 ms long press; a quick tap still adds a tray button.
        final float slop = ViewConfiguration.get(c).getScaledTouchSlop();
        final float[] down = new float[2];
        f.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    down[0] = e.getRawX(); down[1] = e.getRawY();
                    if (v.getParent() != null) v.getParent().requestDisallowInterceptTouchEvent(true);
                    cancelPickup();
                    pendingPickup = () -> { pendingPickup = null; startDrag(v, id); };
                    pickupView = v;
                    v.postDelayed(pendingPickup, 450);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (Math.hypot(e.getRawX() - down[0], e.getRawY() - down[1]) > slop * 1.5f) { cancelPickup(); startDrag(v, id); }
                    return true;
                case MotionEvent.ACTION_UP:
                    cancelPickup();
                    if (!onScreen && dragId == null && android.os.SystemClock.uptimeMillis() - lastDragMs > 700) change(() -> layout().add(id));
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    cancelPickup();
                    return true;
                default: return true;
            }
        });
        return f;
    }

    private void cancelPickup() {
        if (pendingPickup != null && pickupView != null) pickupView.removeCallbacks(pendingPickup);
        pendingPickup = null;
        pickupView = null;
    }

    private void startDrag(View v, String id) {
        if (dragId != null) return;
        dragId = id;
        lastDragMs = android.os.SystemClock.uptimeMillis();
        v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        if (!v.startDragAndDrop(ClipData.newPlainText("button", id), new View.DragShadowBuilder(v), id, 0)) {
            dragId = null; // refused: the chip stays as it was
            return;
        }
        v.setAlpha(0.3f);
    }

    /** zone -1 = tray. */
    private boolean onDrag(int zone, LinearLayout row, DragEvent e) {
        String id = e.getLocalState() instanceof String ? (String) e.getLocalState() : null;
        if (id == null) return false;
        View box = zone < 0 ? trayBox : zoneBoxes[zone];
        boolean ok = zone < 0 ? !ControlsLayout.mustKeep(id) : ControlsLayout.allowedIn(id, zone);
        switch (e.getAction()) {
            case DragEvent.ACTION_DRAG_STARTED: return true;
            case DragEvent.ACTION_DRAG_ENTERED: if (ok) styleBox(box, true); return true;
            case DragEvent.ACTION_DRAG_LOCATION:
                if (ok && zone >= 0) { // 0.4.8: via screen locations — correct even when the zone row is scrolled
                    int[] boxLoc = new int[2], rowLoc = new int[2];
                    box.getLocationOnScreen(boxLoc);
                    row.getLocationOnScreen(rowLoc);
                    movePlaceholder(row, insertIndex(row, e.getX() + boxLoc[0] - rowLoc[0]));
                }
                return true;
            case DragEvent.ACTION_DRAG_EXITED: styleBox(box, false); removePlaceholder(); return true;
            case DragEvent.ACTION_DROP: {
                styleBox(box, false);
                if (!ok) { toast(ControlsLayout.button(id).label + " can't go there"); removePlaceholder(); return false; }
                int idx = zone < 0 ? -1 : placeholderIndex(row);
                removePlaceholder();
                box.performHapticFeedback(HapticFeedbackConstants.CONFIRM);
                change(() -> { if (zone < 0) layout().remove(id); else layout().place(id, zone, idx); });
                return true;
            }
            case DragEvent.ACTION_DRAG_ENDED:
                styleBox(box, false);
                removePlaceholder();
                if (dragId != null) { dragId = null; refreshZones(); }
                return true;
            default: return true;
        }
    }

    /** Index among the layout's buttons (chips carry their id as tag; the placeholder is skipped) for a drop at x. */
    private static int insertIndex(LinearLayout row, float x) {
        int idx = 0;
        for (int i = 0; i < row.getChildCount(); i++) {
            View ch = row.getChildAt(i);
            if (!(ch.getTag() instanceof String)) continue;
            if (x > ch.getLeft() + ch.getWidth() / 2f) idx++;
        }
        return idx;
    }

    private void movePlaceholder(LinearLayout row, int idx) {
        if (placeholder == null) {
            placeholder = new View(c);
            GradientDrawable g = new GradientDrawable();
            g.setCornerRadius(px(10));
            g.setStroke(px(2), UiTheme.withAlpha(UiTheme.current.seek, 0xC0), px(4), px(3));
            placeholder.setBackground(g);
        }
        int at = 0, seen = 0;
        for (int i = 0; i < row.getChildCount() && seen < idx; i++) { if (row.getChildAt(i).getTag() instanceof String) seen++; at = i + 1; }
        if (placeholder.getParent() == row && row.indexOfChild(placeholder) == at) return;
        detachPlaceholder();
        row.addView(placeholder, Math.min(at, row.getChildCount()), new LinearLayout.LayoutParams(px(44), px(44)));
    }

    private int placeholderIndex(LinearLayout row) {
        if (placeholder == null || placeholder.getParent() != row) return -1;
        int idx = 0;
        for (int i = 0; i < row.getChildCount(); i++) {
            View ch = row.getChildAt(i);
            if (ch == placeholder) return idx;
            if (ch.getTag() instanceof String) idx++;
        }
        return -1;
    }

    private void removePlaceholder() { detachPlaceholder(); }

    /**
     * 0.4.9 cross-zone drag crash fix: while the row's LayoutTransition plays the removal fade, AOSP keeps the removed
     * view's parent pointer set (removeFromArray skips mParent = null for views in mTransitioningViews), and the next
     * addView on ANOTHER row then throws "The specified child already has a parent" — which exited the app on the
     * iQOO Z9 whenever a button was dragged between the top and bottom bars. endViewTransition is the platform's own
     * API for ending that ghost state; removeView alone is a silent no-op once the child has left the child array.
     */
    private void detachPlaceholder() {
        if (placeholder == null || placeholder.getParent() == null) return;
        ViewGroup p = (ViewGroup) placeholder.getParent();
        p.removeView(placeholder);
        if (placeholder.getParent() == p) p.endViewTransition(placeholder);
    }

    // ------------------------------------------------------------------ refresh
    private void refresh() {
        updating = true;
        ControlsLayout.Layout l = layout();
        same.setChecked(cfg.samePortrait);
        sameSize.setChecked(l.sameSize);
        styleChip(orientLand, !editPortrait);
        styleChip(orientPort, editPortrait);
        sTop.setProgress((l.scaleTop - ControlsLayout.SCALE_MIN) / ControlsLayout.SCALE_STEP);
        sBottom.setProgress((l.scaleBottom - ControlsLayout.SCALE_MIN) / ControlsLayout.SCALE_STEP);
        sCenter.setProgress((l.scaleCenter - ControlsLayout.SCALE_MIN) / ControlsLayout.SCALE_STEP);
        sPlay.setProgress(l.playDp - ControlsLayout.PLAY_MIN);
        lTop.setText((l.sameSize ? "All buttons: " : "Top bar: ") + l.scaleTop + " %");
        lBottom.setText("Bottom bar: " + l.scaleBottom + " %");
        lCenter.setText("Centre: " + l.scaleCenter + " %");
        sBottom.setEnabled(!l.sameSize); sCenter.setEnabled(!l.sameSize);
        lBottom.setAlpha(l.sameSize ? 0.4f : 1f); lCenter.setAlpha(l.sameSize ? 0.4f : 1f);
        lPlay.setText("Play button: " + l.playDp + " dp");
        spacing.check(9100 + l.spacing);
        align.check(9100 + (l.centred ? 1 : 0));
        undoBtn.setAlpha(undo.size() > 0 ? 1f : 0.4f);
        updating = false;
        refreshZones();
    }

    private void refreshZones() {
        cancelPickup(); // 0.4.8: the chips are rebuilt; no pickup may fire on a removed view
        ControlsLayout.Layout l = layout();
        ControlsLayout.Fit fit = host.fitFor(l, editPortrait);
        for (int z = 0; z < ControlsLayout.ZONES; z++) {
            LinearLayout row = zoneRows[z];
            row.removeAllViews();
            for (String id : l.zones.get(z)) row.addView(buttonChip(id, true, fit.overflow.contains(id)));
            if (l.zones.get(z).isEmpty()) { TextView e = text("(empty \u2014 drop a button here)", 11, UiTheme.withAlpha(UiTheme.current.text, 0x80)); row.addView(e); }
        }
        tray.removeAllViews();
        List<String> rem = l.removed();
        for (String id : rem) tray.addView(buttonChip(id, false, false));
        if (rem.isEmpty()) tray.addView(text("Every button is on screen", 12, UiTheme.withAlpha(UiTheme.current.text, 0x90)));
    }

    // ------------------------------------------------------------------ small widgets
    private interface IntSet { void set(int v); }

    private SeekBar slider(LinearLayout col, TextView label, int max, IntSet set) {
        col.addView(label);
        SeekBar s = new SeekBar(c);
        s.setMax(max);
        s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            private String before;
            @Override public void onProgressChanged(SeekBar b, int p, boolean user) {
                if (!user || updating) return;
                set.set(p);
                if (layout().sameSize) { ControlsLayout.Layout l = layout(); l.scaleBottom = l.scaleCenter = l.scaleTop; }
                commit();
            }
            @Override public void onStartTrackingTouch(SeekBar b) { before = cfg.encode(); }
            @Override public void onStopTrackingTouch(SeekBar b) { if (before != null && !before.equals(cfg.encode())) { undo.push(before); refresh(); } before = null; }
        });
        col.addView(s, new LinearLayout.LayoutParams(-1, px(36)));
        return s;
    }

    private RadioGroup radios(LinearLayout col, String[] names, IntSet set) {
        RadioGroup g = new RadioGroup(c);
        g.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < names.length; i++) {
            RadioButton rb = new RadioButton(c);
            rb.setText(names[i]);
            rb.setTextColor(UiTheme.current.text);
            rb.setId(9100 + i);
            g.addView(rb);
        }
        g.setOnCheckedChangeListener((gr, id) -> { if (updating) return; change(() -> set.set(id - 9100)); });
        col.addView(g);
        return g;
    }

    private TextView text(String s, float size, int color) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        return t;
    }

    private TextView hint(String s) {
        TextView t = text(s, 12, UiTheme.withAlpha(UiTheme.current.text, 0xA0));
        t.setPadding(0, px(2), 0, px(6));
        return t;
    }

    private TextView header(String s) {
        TextView t = text(s, 12, UiTheme.current.header);
        t.setAllCaps(true);
        t.setPadding(px(4), px(12), 0, px(4));
        return t;
    }

    private TextView chip(String s, View.OnClickListener l) {
        TextView t = text(s, 13, UiTheme.current.text);
        t.setGravity(Gravity.CENTER);
        t.setPadding(px(12), 0, px(12), 0);
        t.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, px(34));
        lp.setMargins(px(4), 0, 0, 0);
        t.setLayoutParams(lp);
        return t;
    }

    private void styleChip(TextView t, boolean on) {
        UiTheme th = UiTheme.current;
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, on ? new int[]{th.accentA, th.accentB} : new int[]{UiTheme.withAlpha(th.text, 0x14), UiTheme.withAlpha(th.text, 0x14)});
        g.setCornerRadius(999 * d);
        g.setStroke(px(1), UiTheme.withAlpha(th.rim, on ? 0x80 : 0x30));
        t.setBackground(g);
        t.setTextColor(on ? UiTheme.readableOn(th.accentA) : th.text);
    }

    private TextView footer(LinearLayout foot, String label, View.OnClickListener l) {
        TextView b = GlassUi.pill(c, label, l);
        b.setTextSize(14);
        b.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, px(40));
        lp.setMargins(px(4), 0, px(4), 0);
        foot.addView(b, lp);
        return b;
    }

    private void toast(String s) { Toast.makeText(c, s, Toast.LENGTH_SHORT).show(); }

    /** Icon of a button for the editor chips (the same icons as the bars). */
    static String icon(String id) {
        switch (id) {
            case "back": return GlassIcons.BACK;
            case "sound": return GlassIcons.EQUALIZER;
            case "audio": return GlassIcons.AUDIO;
            case "subs": return GlassIcons.SUBS;
            case "details": return GlassIcons.DETAILS;
            case "more": return GlassIcons.MORE;
            case "rew": return GlassIcons.REPLAY10;
            case "play": return GlassIcons.PLAY;
            case "fwd": return GlassIcons.FORWARD10;
            case "mode": return GlassIcons.HEADPHONES;
            case "lock": return GlassIcons.LOCK_OPEN;
            case "rotate": return GlassIcons.ROTATE_AUTO;
            case "speed": return GlassIcons.SPEED;
            case "repeat": case "ab": return GlassIcons.REPEAT;
            case "camera": return GlassIcons.CAMERA;
            case "sync": return GlassIcons.SYNC_DELAY;
            case "zoom": return GlassIcons.ZOOM;
            case "pip": return GlassIcons.PIP;
            case "fit": return GlassIcons.FIT;
            case "sparkle": return GlassIcons.SPARKLE;
            default: return GlassIcons.MORE;
        }
    }
}
