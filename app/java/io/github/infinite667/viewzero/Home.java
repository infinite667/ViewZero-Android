package io.github.infinite667.viewzero;

import android.content.res.Configuration;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.*;

/** The first screen. */
final class Home extends FrameLayout {
    private static final Object[][] LINKS = {
        {"Gmail", "https://mail.google.com/", "M", 0xffea4335}, {"GitHub", "https://github.com/", "G", 0xfff8f7ff}, {"YouTube", "https://www.youtube.com/", "\u25b6\ufe0e", 0xffff3b3b},
        {"Reddit", "https://www.reddit.com/", "r", 0xffff5a1f}, {"Wikipedia", "https://www.wikipedia.org/", "W", 0xfff8f7ff}};
    private static Bitmap picture;
    private final Main main;
    private final TextView clock, day;
    private final LinearLayout column;
    Home(Main m) {
        super(m);
        main = m;
        setBackgroundColor(Ui.BG);
        ImageView back = new ImageView(m);
        back.setScaleType(ImageView.ScaleType.CENTER_CROP);
        addView(back, new LayoutParams(Ui.FULL, Ui.FULL));
        if (m.secret()) back.setBackgroundColor(0xff130f20);
        else if (picture != null) back.setImageBitmap(picture);
        else new Thread(() -> {
            Bitmap b = BitmapFactory.decodeResource(m.getResources(), R.drawable.dusk);
            m.runOnUiThread(() -> { picture = b; back.setImageBitmap(b); back.setAlpha(0f); back.animate().alpha(1).setDuration(180); });
        }).start();
        column = Ui.box(m, true);
        column.setGravity(Gravity.CENTER_HORIZONTAL);
        ScrollView scroll = new ScrollView(m);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(column);
        addView(scroll, new LayoutParams(Ui.FULL, Ui.FULL));
        clock = Ui.text(m, "", 62, Ui.WHITE);
        clock.setTypeface(Ui.BOLD);
        clock.setIncludeFontPadding(false);
        clock.setGravity(Gravity.CENTER);
        day = Ui.text(m, "", 14.5f, Ui.WHITE);
        day.setGravity(Gravity.CENTER);
        day.setLineSpacing(0, 1.2f);
        if (m.secret()) column.addView(Ui.icon(m, R.drawable.i_mask, Ui.ACCENT), Ui.size(Ui.dp(m, 64), Ui.dp(m, 64)));
        else column.addView(clock);
        column.addView(day, Ui.gap(Ui.size(Ui.WRAP, Ui.WRAP), m, 24, 6, 24, 18));
        LinearLayout search = Ui.box(m, false);
        android.graphics.drawable.GradientDrawable g = Ui.round(m, 0xee191821, 18);
        g.setStroke(Ui.dp(m, 1), 0x99af86ff);
        search.setBackground(Ui.press(m, g, 18));
        search.setPadding(Ui.dp(m, 16), 0, Ui.dp(m, 8), 0);
        search.addView(Ui.icon(m, R.drawable.i_search, Ui.MUTED), Ui.size(Ui.dp(m, 22), Ui.dp(m, 22)));
        search.addView(Ui.line(m, "Search or type an address", 16, Ui.MUTED), Ui.gap(Ui.rest(), m, 12, 0, 8, 0));
        ImageView go = Ui.icon(m, R.drawable.i_forward, Ui.WHITE);
        go.setBackground(Ui.round(m, Ui.TONE, 12));
        go.setPadding(Ui.dp(m, 9), Ui.dp(m, 9), Ui.dp(m, 9), Ui.dp(m, 9));
        search.addView(go, Ui.size(Ui.dp(m, 40), Ui.dp(m, 40)));
        search.setContentDescription("Search or type an address");
        search.setOnClickListener(v -> m.edit());
        LinearLayout.LayoutParams p = Ui.gap(Ui.size(Math.min(m.getResources().getDisplayMetrics().widthPixels - Ui.dp(m, 40), Ui.dp(m, 520)), Ui.dp(m, 56)), m, 0, 0, 0, 24);
        column.addView(search, p);
        if (!m.secret()) {
            LinearLayout links = Ui.box(m, false);
            links.setGravity(Gravity.CENTER);
            for (Object[] l : LINKS) {
                LinearLayout one = Ui.box(m, true);
                one.setGravity(Gravity.CENTER_HORIZONTAL);
                TextView t = Ui.text(m, (String) l[2], 22, (int) l[3]);
                t.setTypeface(Typeface.DEFAULT_BOLD);
                t.setGravity(Gravity.CENTER);
                t.setBackground(Ui.press(m, Ui.round(m, 0xdd191821, 15), 15));
                one.addView(t, Ui.size(Ui.dp(m, 50), Ui.dp(m, 50)));
                TextView n = Ui.line(m, (String) l[0], 12, Ui.WHITE);
                n.setTypeface(Ui.BOLD);
                one.addView(n, Ui.gap(Ui.size(Ui.WRAP, Ui.WRAP), m, 0, 6, 0, 0));
                one.setContentDescription((String) l[0]);
                t.setOnClickListener(v -> m.visit((String) l[1]));
                links.addView(one, Ui.size(Ui.dp(m, 68), Ui.WRAP));
            }
            column.addView(links);
        }
        arrange();
        tick();
    }
    void arrange() {
        boolean wide = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        column.setPadding(0, Ui.dp(main, wide ? 24 : 96), 0, Ui.dp(main, 24));
    }
    void tick() {
        if (main.secret()) { day.setText("Private tabs\n\nViewZero keeps no history of them, and deletes their cookies and site data when you close them. Downloads and bookmarks stay. Your network and the sites can still see your visits."); return; }
        Date now = new Date();
        int h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        clock.setText(android.text.format.DateFormat.getTimeFormat(main).format(now));
        clock.setTextSize(clock.length() > 5 ? 46 : 62);
        day.setText((h < 5 ? "Good night" : h < 12 ? "Good morning" : h < 18 ? "Good afternoon" : "Good evening") + "  ·  " + new SimpleDateFormat("EEEE, MMMM d", Locale.ENGLISH).format(now));
    }
    private final Runnable beat = new Runnable() { @Override public void run() { tick(); postDelayed(this, 60_000 - System.currentTimeMillis() % 60_000); } };
    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); beat.run(); }
    @Override protected void onDetachedFromWindow() { super.onDetachedFromWindow(); removeCallbacks(beat); }
}
