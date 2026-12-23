package io.github.infinite667.viewzero;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;

/** Small pieces that every screen uses. */
final class Ui {
    static final int BG = 0xff0e0d13, PANEL = 0xff1a1921, CARD = 0xff24212f, FIELD = 0xff191821, LINE = 0xff34303f;
    static final int WHITE = 0xfff8f7ff, MUTED = 0xffa39eaf, ACCENT = 0xffaf86ff, TONE = 0xff8052ef, RED = 0xffff8b8b;
    static final Typeface BOLD = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    static final int FULL = ViewGroup.LayoutParams.MATCH_PARENT, WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    static int dp(Context c, float n) { return Math.round(n * c.getResources().getDisplayMetrics().density); }
    static GradientDrawable round(Context c, int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(c, radius));
        return d;
    }
    static Drawable press(Context c, Drawable under, float radius) {
        return new RippleDrawable(ColorStateList.valueOf(0x33af86ff), under, round(c, 0xffffffff, radius));
    }
    static TextView text(Context c, String s, float size, int color) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        return t;
    }
    static TextView line(Context c, String s, float size, int color) {
        TextView t = text(c, s, size, color);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }
    static ImageView icon(Context c, int id, int color) {
        ImageView v = new ImageView(c);
        v.setImageResource(id);
        v.setColorFilter(color);
        v.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        return v;
    }
    static ImageView button(Context c, int id, String name, View.OnClickListener act) {
        ImageView v = icon(c, id, WHITE);
        v.setContentDescription(name);
        v.setTooltipText(name);
        v.setBackground(press(c, null, 14));
        int p = dp(c, 11);
        v.setPadding(p, p, p, p);
        v.setFocusable(true);
        v.setOnClickListener(act);
        return v;
    }
    static TextView action(Context c, String s, boolean main, Runnable act) {
        TextView t = text(c, s, 15, WHITE);
        t.setTypeface(BOLD);
        t.setGravity(Gravity.CENTER);
        t.setBackground(press(c, round(c, main ? TONE : CARD, 14), 14));
        t.setPadding(dp(c, 16), dp(c, 13), dp(c, 16), dp(c, 13));
        t.setFocusable(true);
        t.setOnClickListener(v -> act.run());
        return t;
    }
    static LinearLayout box(Context c, boolean column) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(column ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        if (!column) l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }
    static LinearLayout.LayoutParams size(int w, int h) { return new LinearLayout.LayoutParams(w, h); }
    static LinearLayout.LayoutParams rest() { return new LinearLayout.LayoutParams(0, WRAP, 1); }
    static LinearLayout.LayoutParams gap(LinearLayout.LayoutParams p, Context c, int l, int t, int r, int b) {
        p.setMargins(dp(c, l), dp(c, t), dp(c, r), dp(c, b));
        return p;
    }
    /** A line with a picture, two texts and maybe something at its end. */
    static LinearLayout row(Context c, View picture, String title, String detail, View end) {
        LinearLayout l = box(c, false);
        l.setMinimumHeight(dp(c, 56));
        l.setPadding(dp(c, 18), dp(c, 8), dp(c, end == null ? 18 : 8), dp(c, 8));
        l.setBackground(press(c, null, 0));
        if (picture != null) l.addView(picture, gap(size(dp(c, 24), dp(c, 24)), c, 0, 0, 16, 0));
        LinearLayout words = box(c, true);
        TextView t = text(c, title, 15.5f, WHITE);
        t.setMaxLines(2);
        t.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(t);
        if (detail != null && !detail.isEmpty()) {
            TextView d = text(c, detail, 12.5f, MUTED);
            d.setMaxLines(4);
            d.setEllipsize(TextUtils.TruncateAt.END);
            words.addView(d);
        }
        l.addView(words, rest());
        if (end != null) l.addView(end);
        return l;
    }
    static String plain(String url) {
        if (url == null) return "";
        int i = url.indexOf("://");
        String s = i < 0 ? url : url.substring(i + 3);
        if (s.startsWith("www.")) s = s.substring(4);
        return s.endsWith("/") && s.indexOf('/') == s.length() - 1 ? s.substring(0, s.length() - 1) : s;
    }
}
