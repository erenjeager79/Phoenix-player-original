// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/**
 * 0.4.6 Details: a calm, card-based screen with everything about what is playing (File, Video, HDR, Audio, Subtitles,
 * Reading) and, on a second tab, what this device can play (Device codecs: video and audio decoders with hardware/software,
 * maximum size, 4K60/4K120 and HDR formats; Display; Audio outputs). Label/value rows, section cards in the interface
 * colours, Copy and Share of the whole text. Built in code (no resources), like the rest of the glass UI.
 */
public final class DetailsView {
    private DetailsView() { }

    /** One card: a title and label/value rows (value may contain line breaks); a row with an empty label is a full-width note. */
    public static final class Section {
        public final String title;
        public final List<String[]> rows = new ArrayList<>();
        public Section(String title) { this.title = title; }
        public Section row(String label, String value) { if (value != null && !value.trim().isEmpty()) rows.add(new String[]{label, value.trim()}); return this; }
        public Section note(String text) { if (text != null && !text.trim().isEmpty()) rows.add(new String[]{"", text.trim()}); return this; }
        public boolean isEmpty() { return rows.isEmpty(); }
    }

    public static final class Tab {
        public final String name;
        public final List<Section> sections = new ArrayList<>();
        public Tab(String name) { this.name = name; }
        public Tab add(Section s) { if (s != null && !s.isEmpty()) sections.add(s); return this; }
    }

    /** Plain text of all tabs (Copy / Share; also host-tested). */
    public static String text(String heading, List<Tab> tabs) {
        StringBuilder sb = new StringBuilder(heading).append('\n');
        for (Tab t : tabs) {
            sb.append("\n=== ").append(t.name).append(" ===\n");
            for (Section s : t.sections) {
                sb.append("\n").append(s.title).append('\n');
                for (String[] r : s.rows) {
                    if (r[0].isEmpty()) sb.append("  ").append(r[1].replace("\n", "\n  ")).append('\n');
                    else sb.append("  ").append(r[0]).append(": ").append(r[1].replace("\n", "\n    ")).append('\n');
                }
            }
        }
        return sb.toString();
    }

    /** Shows the Details screen. {@code extra} (may be null) is called with a label for an optional footer button. */
    public static Dialog show(Context c, String heading, String subtitle, List<Tab> tabs, String extraLabel, Runnable extra) {
        return show(c, heading, subtitle, tabs, new String[]{extraLabel}, new Runnable[]{extra});
    }

    /** 0.4.7: several footer buttons (e.g. "Try Dolby Vision again" next to "Full report"); null entries are skipped. */
    public static Dialog show(Context c, String heading, String subtitle, List<Tab> tabs, String[] extraLabels, Runnable[] extras) {
        UiTheme th = UiTheme.current;
        float d = c.getResources().getDisplayMetrics().density;
        Dialog dlg = new Dialog(c);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            new int[]{UiTheme.withAlpha(UiTheme.darken(th.panelA, .25f), 0xF6), UiTheme.withAlpha(UiTheme.darken(th.panelB, .35f), 0xF8)});
        bg.setCornerRadius(22 * d);
        bg.setStroke(Math.max(1, Math.round(d)), UiTheme.withAlpha(th.rim, 0x40));
        root.setBackground(bg);
        root.setPadding(px(d, 18), px(d, 14), px(d, 18), px(d, 12));

        // header: title + subtitle + close
        LinearLayout head = new LinearLayout(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titles = new LinearLayout(c);
        titles.setOrientation(LinearLayout.VERTICAL);
        TextView ht = new TextView(c);
        ht.setText(heading);
        ht.setTextSize(20);
        ht.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        ht.setTextColor(th.text);
        titles.addView(ht);
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView st = new TextView(c);
            st.setText(subtitle);
            st.setTextSize(12.5f);
            st.setTextColor(UiTheme.withAlpha(th.text, 0xA8));
            st.setSingleLine(true);
            st.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            titles.addView(st);
        }
        head.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
        ImageView close = GlassUi.circle(c, GlassIcons.CLOSE, 40, false, v -> dlg.dismiss());
        head.addView(close, new LinearLayout.LayoutParams(px(d, 40), px(d, 40)));
        root.addView(head);

        // tabs
        LinearLayout tabRow = new LinearLayout(c);
        tabRow.setPadding(0, px(d, 12), 0, px(d, 8));
        final List<TextView> chips = new ArrayList<>();
        final FrameLayout body = new FrameLayout(c);
        final List<View> pages = new ArrayList<>();
        for (int i = 0; i < tabs.size(); i++) {
            final int idx = i;
            TextView chip = new TextView(c);
            chip.setText(tabs.get(i).name);
            chip.setTextSize(14);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(px(d, 16), 0, px(d, 16), 0);
            chip.setOnClickListener(v -> select(c, chips, pages, idx));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, px(d, 36));
            lp.setMargins(0, 0, px(d, 8), 0);
            tabRow.addView(chip, lp);
            chips.add(chip);
            View page = page(c, d, tabs.get(i));
            page.setVisibility(i == 0 ? View.VISIBLE : View.GONE);
            body.addView(page, new FrameLayout.LayoutParams(-1, -1));
            pages.add(page);
        }
        HorizontalScrollView tabScroll = new HorizontalScrollView(c);
        tabScroll.setHorizontalScrollBarEnabled(false);
        tabScroll.addView(tabRow);
        if (tabs.size() > 1) root.addView(tabScroll);
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));

        // footer
        LinearLayout foot = new LinearLayout(c);
        foot.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        foot.setPadding(0, px(d, 10), 0, 0);
        final String all = text(heading + (subtitle == null ? "" : "\n" + subtitle), tabs);
        for (int i = 0; extras != null && i < extras.length; i++) {
            final Runnable extra = extras[i];
            String extraLabel = extraLabels != null && i < extraLabels.length ? extraLabels[i] : null;
            if (extra != null && extraLabel != null) foot.addView(footButton(c, d, extraLabel, v -> extra.run()));
        }
        View spacer = new View(c);
        foot.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1));
        foot.addView(footButton(c, d, "Copy", v -> {
            android.content.ClipboardManager cm = (android.content.ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("Phoenix Player details", all));
            android.widget.Toast.makeText(c, "Details copied", android.widget.Toast.LENGTH_SHORT).show();
        }));
        foot.addView(footButton(c, d, "Share", v -> {
            Intent s = new Intent(Intent.ACTION_SEND);
            s.setType("text/plain");
            s.putExtra(Intent.EXTRA_SUBJECT, "Phoenix Player details");
            s.putExtra(Intent.EXTRA_TEXT, all);
            try { c.startActivity(Intent.createChooser(s, "Share details")); } catch (Exception ignored) { }
        }));
        root.addView(foot);

        select(c, chips, pages, 0);
        dlg.setContentView(root);
        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
            int sw = c.getResources().getDisplayMetrics().widthPixels, sh = c.getResources().getDisplayMetrics().heightPixels;
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.width = Math.min(px(d, 820), (int) (sw * (sw > sh ? 0.86f : 0.96f)));
            lp.height = (int) (sh * (sw > sh ? 0.90f : 0.88f));
            lp.dimAmount = 0.55f;
            w.setAttributes(lp);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }
        dlg.show();
        return dlg;
    }

    private static void select(Context c, List<TextView> chips, List<View> pages, int idx) {
        UiTheme th = UiTheme.current;
        float d = c.getResources().getDisplayMetrics().density;
        for (int i = 0; i < chips.size(); i++) {
            boolean on = i == idx;
            GradientDrawable g = new GradientDrawable(th.orientation(), on ? new int[]{th.accentA, th.accentB} : new int[]{UiTheme.withAlpha(th.text, 0x14), UiTheme.withAlpha(th.text, 0x14)});
            g.setCornerRadius(999 * d);
            g.setStroke(Math.max(1, Math.round(d)), UiTheme.withAlpha(th.rim, on ? 0x80 : 0x30));
            chips.get(i).setBackground(g);
            chips.get(i).setTextColor(on ? UiTheme.readableOn(th.accentA) : UiTheme.withAlpha(th.text, 0xC0));
            pages.get(i).setVisibility(on ? View.VISIBLE : View.GONE);
        }
    }

    private static View page(Context c, float d, Tab tab) {
        UiTheme th = UiTheme.current;
        ScrollView sv = new ScrollView(c);
        sv.setVerticalScrollBarEnabled(true);
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        for (Section s : tab.sections) {
            LinearLayout card = new LinearLayout(c);
            card.setOrientation(LinearLayout.VERTICAL);
            GradientDrawable cb = new GradientDrawable();
            cb.setColor(UiTheme.withAlpha(UiTheme.mix(th.panelA, th.text, .06f), 0xC8));
            cb.setCornerRadius(16 * d);
            cb.setStroke(Math.max(1, Math.round(d)), UiTheme.withAlpha(th.rim, 0x22));
            card.setBackground(cb);
            card.setPadding(px(d, 16), px(d, 12), px(d, 16), px(d, 12));
            TextView t = new TextView(c);
            t.setText(s.title.toUpperCase(java.util.Locale.ROOT));
            t.setTextSize(12);
            t.setLetterSpacing(.08f);
            t.setTypeface(Typeface.DEFAULT_BOLD);
            t.setTextColor(th.title);
            t.setPadding(0, 0, 0, px(d, 6));
            card.addView(t);
            boolean first = true;
            for (String[] r : s.rows) {
                if (!first) {
                    View line = new View(c);
                    line.setBackgroundColor(UiTheme.withAlpha(th.text, 0x16));
                    card.addView(line, new LinearLayout.LayoutParams(-1, Math.max(1, Math.round(d * .7f))));
                }
                first = false;
                card.addView(r[0].isEmpty() ? noteRow(c, d, r[1]) : kvRow(c, d, r[0], r[1]));
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.setMargins(0, 0, 0, px(d, 10));
            col.addView(card, lp);
        }
        if (tab.sections.isEmpty()) col.addView(noteRow(c, d, "Nothing to show yet."));
        sv.addView(col);
        return sv;
    }

    private static View kvRow(Context c, float d, String label, String value) {
        UiTheme th = UiTheme.current;
        LinearLayout row = new LinearLayout(c);
        row.setPadding(0, px(d, 7), 0, px(d, 7));
        TextView l = new TextView(c);
        l.setText(label);
        l.setTextSize(13);
        l.setTextColor(UiTheme.withAlpha(th.text, 0x99));
        row.addView(l, new LinearLayout.LayoutParams(px(d, 128), -2));
        TextView v = new TextView(c);
        v.setText(value);
        v.setTextSize(13.5f);
        v.setTextColor(th.text);
        v.setTextIsSelectable(true);
        v.setLineSpacing(px(d, 2), 1f);
        row.addView(v, new LinearLayout.LayoutParams(0, -2, 1));
        return row;
    }

    private static View noteRow(Context c, float d, String text) {
        TextView v = new TextView(c);
        v.setText(text);
        v.setTextSize(12.5f);
        v.setTextColor(UiTheme.withAlpha(UiTheme.current.text, 0xC0));
        v.setTextIsSelectable(true);
        v.setLineSpacing(px(d, 2), 1f);
        v.setPadding(0, px(d, 7), 0, px(d, 7));
        return v;
    }

    private static View footButton(Context c, float d, String label, View.OnClickListener l) {
        TextView b = GlassUi.pill(c, label, l);
        b.setGravity(Gravity.CENTER);
        b.setTextSize(14);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(d, 40));
        lp.setMargins(px(d, 8), 0, 0, 0);
        b.setLayoutParams(lp);
        return b;
    }

    static int px(float d, float dp) { return Math.round(dp * d); }
}
