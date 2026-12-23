package io.github.infinite667.viewzero;

import android.content.Context;
import android.os.SystemClock;
import android.view.*;
import android.widget.*;

/** A panel that comes up from the bottom, for menus and questions. */
final class Sheet {
    final Main main;
    final LinearLayout body;
    private final FrameLayout cover;
    private Runnable dismissed;
    private boolean gone, careful;
    private long since;

    Sheet(Main main, String title, String text) {
        this.main = main;
        cover = new FrameLayout(main);
        cover.setBackgroundColor(0x99000000);
        cover.setOnClickListener(v -> { if (!early()) close(); });
        body = Ui.box(main, true);
        body.setBackground(Ui.round(main, Ui.PANEL, 22));
        body.setPadding(0, Ui.dp(main, 14), 0, Ui.dp(main, 14));
        body.setClickable(true);
        ScrollView scroll = new ScrollView(main);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(body);
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(Math.min(main.getResources().getDisplayMetrics().widthPixels - Ui.dp(main, 16), Ui.dp(main, 460)), Ui.WRAP, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        p.setMargins(0, Ui.dp(main, 40), 0, Ui.dp(main, 8));
        cover.addView(scroll, p);
        if (title != null) {
            TextView t = Ui.text(main, title, 18, Ui.WHITE);
            t.setTypeface(Ui.BOLD);
            t.setPadding(Ui.dp(main, 20), Ui.dp(main, 6), Ui.dp(main, 20), Ui.dp(main, 4));
            body.addView(t);
        }
        if (text != null) {
            TextView t = Ui.text(main, text, 14, Ui.MUTED);
            t.setPadding(Ui.dp(main, 20), Ui.dp(main, 2), Ui.dp(main, 20), Ui.dp(main, 8));
            t.setLineSpacing(0, 1.15f);
            body.addView(t);
        }
    }
    Sheet item(int icon, String name, String detail, Runnable act) {
        LinearLayout r = Ui.row(main, icon == 0 ? null : Ui.icon(main, icon, Ui.ACCENT), name, detail, null);
        r.setMinimumHeight(Ui.dp(main, 50));
        r.setOnClickListener(v -> { finish(); act.run(); });
        body.addView(r);
        return this;
    }
    private LinearLayout quick;
    /** A small button in a line of its own kind, for what is used most. */
    Sheet quick(int icon, String name, Runnable act) {
        if (quick == null) { quick = Ui.box(main, false); quick.setPadding(Ui.dp(main, 8), 0, Ui.dp(main, 8), Ui.dp(main, 6)); body.addView(quick); }
        LinearLayout b = Ui.box(main, true);
        b.setGravity(Gravity.CENTER_HORIZONTAL);
        b.setPadding(0, Ui.dp(main, 10), 0, Ui.dp(main, 8));
        b.setBackground(Ui.press(main, null, 14));
        b.addView(Ui.icon(main, icon, Ui.ACCENT), Ui.size(Ui.dp(main, 23), Ui.dp(main, 23)));
        TextView t = Ui.text(main, name, 11.5f, Ui.WHITE);
        t.setSingleLine(true);
        t.setPadding(0, Ui.dp(main, 6), 0, 0);
        t.setGravity(Gravity.CENTER);
        b.addView(t);
        b.setOnClickListener(v -> { finish(); act.run(); });
        quick.addView(b, Ui.rest());
        return this;
    }
    Sheet choice(String name, boolean primary, Runnable act) {
        body.addView(Ui.action(main, name, primary, () -> { if (early()) return; finish(); act.run(); }), Ui.gap(Ui.size(Ui.FULL, Ui.WRAP), main, 18, 8, 18, 0));
        return this;
    }
    /** For questions that a page causes: a tap in the first moment was meant for the page. */
    Sheet careful() { careful = true; return this; }
    private boolean early() { return careful && SystemClock.elapsedRealtime() - since < 600; }
    /** Runs when the person leaves without choosing. */
    Sheet otherwise(Runnable r) { dismissed = r; return this; }
    Sheet show() {
        since = SystemClock.elapsedRealtime();
        main.sheet(this);
        main.root.addView(cover, new FrameLayout.LayoutParams(Ui.FULL, Ui.FULL));
        cover.setAlpha(0);
        cover.animate().alpha(1).setDuration(120);
        View panel = cover.getChildAt(0);
        panel.setTranslationY(Ui.dp(main, 60));
        panel.animate().translationY(0).setDuration(160);
        return this;
    }
    void done() { finish(); }
    private void finish() {
        if (gone) return;
        gone = true;
        if (cover.findFocus() instanceof EditText) main.getSystemService(android.view.inputmethod.InputMethodManager.class).hideSoftInputFromWindow(cover.getWindowToken(), 0);
        main.root.removeView(cover);
        main.sheetGone(this);
    }
    void close() {
        if (gone) return;
        finish();
        if (dismissed != null) dismissed.run();
    }
}
