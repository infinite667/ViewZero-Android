package io.github.infinite667.viewzero;

import android.app.DownloadManager;
import android.content.*;
import android.database.Cursor;
import android.graphics.*;
import android.graphics.drawable.*;
import android.net.Uri;
import android.text.format.*;
import android.view.*;
import android.webkit.WebView;
import android.widget.*;
import java.util.*;

/** The screens over the page: tabs, bookmarks, history, downloads, settings. */
final class Pages extends LinearLayout {
    private final Main main;
    private final String name;
    private final LinearLayout head, foot;
    private final View list;
    private final LinearLayout column;
    private final List<View> fixed = new ArrayList<>();
    private List<Store.Entry> entries = new ArrayList<>();
    private String find = "";
    private final BaseAdapter rows;
    private boolean ticking;
    private EditText search;
    void updateChanged() { if (name.equals("settings")) refresh(); }
    void tabsChanged() { if (name.equals("tabs")) refresh(); }

    Pages(Main m, String name) {
        super(m);
        main = m;
        this.name = name;
        setOrientation(VERTICAL);
        setBackgroundColor(Ui.BG);
        setClickable(true);
        head = Ui.box(m, false);
        head.setPadding(Ui.dp(m, 8), Ui.dp(m, 6), Ui.dp(m, 8), Ui.dp(m, 6));
        int h = Ui.dp(m, 44);
        head.addView(Ui.button(m, R.drawable.i_back, "Back", v -> { if (!back()) m.leave(); }), Ui.size(h, h));
        TextView t = Ui.line(m, title(), 19, Ui.WHITE);
        t.setTypeface(Ui.BOLD);
        head.addView(t, Ui.gap(Ui.rest(), m, 8, 0, 8, 0));
        addView(head);
        boolean stored = name.equals("history") || name.equals("bookmarks");
        if (stored || vault()) {
            EditText e = search = new EditText(m);
            e.setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_NO);
            e.setBackground(Ui.round(m, Ui.FIELD, 14));
            e.setHint("Search");
            e.setSingleLine(true);
            e.setTextSize(15);
            e.setTextColor(Ui.WHITE);
            e.setHintTextColor(Ui.MUTED);
            e.setPadding(Ui.dp(m, 16), Ui.dp(m, 11), Ui.dp(m, 16), Ui.dp(m, 11));
            e.addTextChangedListener(new Main.Typed(s -> { find = s; refresh(); }));
            addView(e, Ui.gap(Ui.size(Ui.FULL, Ui.WRAP), m, 14, 2, 14, 8));
            if (name.equals("history")) head.addView(Ui.button(m, R.drawable.i_trash, "Clear browsing data", v -> m.page("clear")), Ui.size(h, h));
        }
        column = Ui.box(m, true);
        rows = new BaseAdapter() {
            @Override public int getCount() { return entries.size(); }
            @Override public Object getItem(int i) { return i; }
            @Override public long getItemId(int i) { return i; }
            @Override public int getViewTypeCount() { return 2; }
            @Override public int getItemViewType(int i) { return IGNORE_ITEM_VIEW_TYPE; }
            @Override public View getView(int i, View old, ViewGroup p) { return entry(entries.get(i), i); }
        };
        if (stored) {
            ListView l = new ListView(m);
            l.setDivider(null);
            l.setSelector(new ColorDrawable(0));
            l.setItemsCanFocus(true);
            l.setAdapter(rows);
            list = l;
        } else {
            ScrollView s = new ScrollView(m);
            s.addView(column);
            list = s;
        }
        LayoutParams lp = Ui.size(Ui.FULL, 0);
        lp.weight = 1;
        addView(list, lp);
        foot = Ui.box(m, false);
        foot.setPadding(Ui.dp(m, 14), Ui.dp(m, 8), Ui.dp(m, 14), Ui.dp(m, 10));
        addView(foot);
        if (name.equals("tabs")) {
            foot.addView(Ui.action(m, "New tab", true, () -> { m.leave(); m.fresh(null, true); }), Ui.rest());
            LinearLayout both = Ui.box(m, false);
            both.setBackground(Ui.round(m, Ui.FIELD, 14));
            for (boolean secret : new boolean[]{false, true}) {
                TextView b = Ui.text(m, secret ? "Private" : "Tabs", 14.5f, secret == m.secret() ? Ui.WHITE : Ui.MUTED);
                b.setTypeface(Ui.BOLD);
                b.setGravity(Gravity.CENTER);
                b.setPadding(0, Ui.dp(m, 10), 0, Ui.dp(m, 10));
                b.setBackground(Ui.press(m, secret == m.secret() ? Ui.round(m, 0xff3a3154, 14) : null, 14));
                if (secret != m.secret()) b.setOnClickListener(v -> { if (secret) m.hidden(null, "tabs"); else m.normal(); });
                both.addView(b, Ui.rest());
            }
            addView(both, 1, Ui.gap(Ui.size(Ui.FULL, Ui.WRAP), m, 14, 2, 14, 8));
            head.addView(Ui.button(m, R.drawable.i_menu, "More", v -> {
                Sheet s = new Sheet(m, null, null);
                if (m.canReopen()) s.item(R.drawable.i_reload, "Reopen closed tab", null, () -> { m.leave(); m.reopen(); });
                s.item(R.drawable.i_trash, m.secret() ? "Close all private tabs" : "Close all tabs", null, () -> {
                    if (m.secret()) { m.normal(); m.finishAndRemoveTask(); return; }
                    m.leave();
                    for (Tab x : new ArrayList<>(m.all)) m.close(x);
                }).show();
            }), Ui.size(h, h));
        } else foot.setVisibility(GONE);
        refresh();
        if (name.equals("tabs")) list.post(() -> { View v = column.getChildAt(m.all.indexOf(m.front()) / across()); if (v != null) list.scrollTo(0, Math.max(0, v.getTop() - Ui.dp(m, 40))); });
    }
    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); if (name.equals("downloads")) main.magnet.watch(true); }
    @Override protected void onDetachedFromWindow() { super.onDetachedFromWindow(); if (name.equals("downloads")) main.magnet.watch(false); }
    private boolean touched;
    /** A list that is built again under a finger would lose the tap. */
    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        int a = e.getActionMasked();
        touched = a != MotionEvent.ACTION_UP && a != MotionEvent.ACTION_CANCEL;
        return super.dispatchTouchEvent(e);
    }
    private String title() {
        switch (name) {
            case "tabs": return main.secret() ? "Private tabs" : "Tabs";
            case "clear": return "Clear browsing data";
            case "languages": return "Translation";
            case "about": return "About ViewZero";
            default: return Character.toUpperCase(name.charAt(0)) + name.substring(1);
        }
    }
    /** True when it went back to the screen before. */
    boolean back() {
        if (!name.equals("about") && !name.equals("languages")) return false;
        main.page("settings");
        return true;
    }
    void refresh() {
        fixed.clear();
        switch (name) {
            case "tabs": cards(); break;
            case "history": entries = main.store.history(find); break;
            case "bookmarks": entries = main.store.marks(find); break;
            case "downloads": downloads(); break;
            case "settings": settings(); break;
            case "vault": passwords(); break;
            case "languages": languages(); break;
            case "clear": clear(); break;
            case "about": about(); break;
        }
        if ((name.equals("history") || name.equals("bookmarks")) && entries.isEmpty() || name.equals("downloads") && fixed.isEmpty()) empty();
        else if (empty != null) { removeView(empty); empty = null; }
        column.removeAllViews();
        for (View v : fixed) column.addView(v);
        rows.notifyDataSetChanged();
    }
    private View empty;
    private void empty() {
        if (empty != null) return;
        TextView t = Ui.text(main, !find.isEmpty() ? "Nothing found" : name.equals("history") ? "Pages you visit appear here" : name.equals("bookmarks") ? "Bookmark a page from the menu and it appears here" : "Files you download appear here", 15, Ui.MUTED);
        t.setGravity(Gravity.CENTER);
        empty = t;
        addView(t, indexOfChild(list), Ui.gap(Ui.size(Ui.FULL, Ui.WRAP), main, 24, 60, 24, 0));
    }
    private View closer(String what, Runnable act) {
        View v = Ui.button(main, R.drawable.i_close, what, x -> act.run());
        v.setLayoutParams(Ui.size(Ui.dp(main, 44), Ui.dp(main, 44)));
        return v;
    }
    private View letter(String s) {
        TextView t = Ui.text(main, s.isEmpty() ? "?" : s.substring(0, s.offsetByCodePoints(0, 1)).toUpperCase(Locale.ROOT), 13, Ui.ACCENT);
        t.setTypeface(Ui.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setBackground(Ui.round(main, Ui.CARD, 7));
        return t;
    }
    /** How many tabs fit beside each other. */
    private int across() { return Math.max(2, main.getResources().getConfiguration().screenWidthDp / 200); }
    private void cards() {
        int wide = across();
        for (int i = 0; i < main.all.size(); i += wide) {
            LinearLayout line = Ui.box(main, false);
            line.setGravity(Gravity.TOP);
            line.setPadding(Ui.dp(main, 9), 0, Ui.dp(main, 9), 0);
            for (int n = i; n < i + wide; n++) line.addView(n < main.all.size() ? card(main.all.get(n)) : new View(main), Ui.gap(Ui.rest(), main, 5, 5, 5, 5));
            fixed.add(line);
        }
    }
    private View face(Tab t) {
        if (t.home) return Ui.icon(main, R.drawable.i_home, Ui.ACCENT);
        if (t.icon == null) return letter(Ui.plain(t.url));
        ImageView i = new ImageView(main);
        i.setImageBitmap(t.icon);
        return i;
    }
    /** A tab with its name and a small picture of its page. */
    private View card(Tab t) {
        boolean front = t == main.front();
        LinearLayout c = Ui.box(main, true);
        GradientDrawable back = Ui.round(main, front ? 0xff2f2842 : Ui.PANEL, 16);
        if (front) back.setStroke(Ui.dp(main, 2), Ui.ACCENT);
        c.setBackground(back);
        int edge = Ui.dp(main, 5);
        c.setPadding(edge, 0, edge, edge);
        LinearLayout top = Ui.box(main, false);
        top.addView(face(t), Ui.gap(Ui.size(Ui.dp(main, 18), Ui.dp(main, 18)), main, 7, 0, 7, 0));
        TextView title = Ui.line(main, t.name(), 13, Ui.WHITE);
        title.setTypeface(Ui.BOLD);
        top.addView(title, Ui.rest());
        ImageView close = Ui.button(main, R.drawable.i_close, "Close " + t.name(), v -> main.close(t));
        top.addView(close, Ui.size(Ui.dp(main, 40), Ui.dp(main, 40)));
        c.addView(top, Ui.size(Ui.FULL, Ui.dp(main, 40)));
        boolean known = t.shot != null && t.shotOf.equals(t.place());
        FrameLayout f = new FrameLayout(main);
        f.setOutlineProvider(new ViewOutlineProvider() { @Override public void getOutline(View x, Outline o) { o.setRoundRect(0, 0, x.getWidth(), x.getHeight(), Ui.dp(main, 11)); } });
        f.setClipToOutline(true);
        f.addView(new Peek(main, known ? t.shot : null));
        if (!known) {
            // The tab was not opened since ViewZero started, so there is no picture yet.
            LinearLayout none = Ui.box(main, true);
            none.setGravity(Gravity.CENTER);
            none.addView(face(t), Ui.size(Ui.dp(main, 40), Ui.dp(main, 40)));
            if (!t.home) {
                TextView at = Ui.line(main, Core.host(t.url), 12, Ui.MUTED);
                at.setGravity(Gravity.CENTER);
                none.addView(at, Ui.gap(Ui.size(Ui.FULL, Ui.WRAP), main, 8, 10, 8, 0));
            }
            f.addView(none, new FrameLayout.LayoutParams(Ui.FULL, Ui.FULL));
        }
        c.addView(f, Ui.size(Ui.FULL, Ui.WRAP));
        c.setForeground(Ui.press(main, null, 16));
        c.setFocusable(true);
        c.setContentDescription(t.name() + (front ? ", open now" : ""));
        c.setOnClickListener(v -> { main.leave(); main.select(t); });
        return c;
    }
    private View entry(Store.Entry e, int i) {
        LinearLayout r = Ui.row(main, letter(Ui.plain(e.url)), e.title, Ui.plain(e.url), closer("Delete", () -> { main.store.forget(e); refresh(); }));
        r.setOnClickListener(v -> { main.leave(); main.visit(e.url); });
        r.setOnLongClickListener(v -> { new Sheet(main, e.title, Ui.plain(e.url)).item(R.drawable.i_plus, "Open in new tab", null, () -> { main.leave(); main.fresh(e.url, true); }).item(R.drawable.i_copy, "Copy link", null, () -> main.copy(e.url)).show(); return true; });
        CharSequence day = day(e.time);
        if (!name.equals("history") || i > 0 && day.equals(day(entries.get(i - 1).time))) return r;
        LinearLayout l = Ui.box(main, true);
        l.addView(heading(day.toString()));
        l.addView(r);
        return l;
    }
    private CharSequence day(long time) { return DateUtils.isToday(time) ? "Today" : DateFormat.format("EEEE, d MMMM", time); }
    private View heading(String s) {
        TextView t = Ui.text(main, s, 13, Ui.ACCENT);
        t.setTypeface(Ui.BOLD);
        t.setPadding(Ui.dp(main, 18), Ui.dp(main, 16), Ui.dp(main, 18), Ui.dp(main, 4));
        return t;
    }

    // ---- Downloads
    private void downloads() {
        // Read before the rows are made: a change in between then counts as new.
        drawn = state();
        DownloadManager d = main.getSystemService(DownloadManager.class);
        boolean busy = false;
        try (Cursor c = d.query(new DownloadManager.Query())) {
            while (c != null && c.moveToNext()) {
                long id = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_ID));
                String title = c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE)), from = c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_URI)), type = c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_MEDIA_TYPE));
                int state = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                long done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)), all = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES));
                boolean ready = state == DownloadManager.STATUS_SUCCESSFUL, failed = state == DownloadManager.STATUS_FAILED;
                busy |= !ready && !failed;
                String size = android.text.format.Formatter.formatFileSize(main, ready ? Math.max(done, all) : done);
                String says = (ready ? size : failed ? "Failed" : state == DownloadManager.STATUS_PAUSED ? "Waiting for the connection" : all > 0 ? size + " of " + android.text.format.Formatter.formatFileSize(main, all) : size) + "  ·  " + Core.host(from);
                LinearLayout r = Ui.row(main, Ui.icon(main, R.drawable.i_down, failed ? Ui.RED : ready ? Ui.ACCENT : Ui.MUTED), title, says, closer("Remove", () -> {
                    if (!ready) { d.remove(id); refresh(); return; }
                    new Sheet(main, "Delete " + title + "?", "This deletes the file from your phone. It cannot be undone.").choice("Delete the file", true, () -> { d.remove(id); refresh(); }).choice("Cancel", false, () -> {}).show();
                }));
                r.setOnClickListener(v -> {
                    Uri u = ready ? d.getUriForDownloadedFile(id) : null;
                    if (u == null) { main.say(ready ? "The file is not there any more" : failed ? "This download failed" : "The download is not finished", null, null); return; }
                    try { main.startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(u, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)); }
                    catch (ActivityNotFoundException | SecurityException e) { main.say("No app on this phone can open this file", null, null); }
                });
                fixed.add(0, r);
            }
        }
        List<org.json.JSONObject> all = main.magnet.rows();
        if (!all.isEmpty()) {
            if (!fixed.isEmpty()) fixed.add(0, heading("Files"));
            int at = 0;
            fixed.add(at++, heading("Torrents"));
            for (org.json.JSONObject t : all) fixed.add(at++, torrent(t));
        }
        pace = busy || !all.isEmpty() ? 1000 : 2000;
        // The list of torrents comes from another process and can change at any time.
        if (!ticking) { ticking = true; postDelayed(this::tick, pace); }
    }
    private String drawn = "";
    private int pace;
    /** Everything the list shows, as text. */
    private String state() {
        StringBuilder b = new StringBuilder();
        try (Cursor c = main.getSystemService(DownloadManager.class).query(new DownloadManager.Query())) {
            while (c != null && c.moveToNext()) for (String k : new String[]{DownloadManager.COLUMN_ID, DownloadManager.COLUMN_STATUS, DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR, DownloadManager.COLUMN_TOTAL_SIZE_BYTES}) b.append(c.getString(c.getColumnIndexOrThrow(k))).append(' ');
        }
        return b.append(main.magnet.rows()).toString();
    }
    private void tick() {
        if (touched && isAttachedToWindow()) { postDelayed(this::tick, 300); return; }
        ticking = false;
        // Nobody sees the list while another app is in front, so it waits until ViewZero is back.
        if (!isAttachedToWindow() || getWindowVisibility() != VISIBLE) return;
        if (!state().equals(drawn)) { refresh(); return; }
        ticking = true;
        postDelayed(this::tick, pace);
    }
    @Override protected void onWindowVisibilityChanged(int v) {
        super.onWindowVisibilityChanged(v);
        if (v == VISIBLE && !ticking && name.equals("downloads")) refresh();
    }
    private View torrent(org.json.JSONObject t) {
        long id = t.optLong("id");
        String state = t.optString("state"), title = t.optString("name");
        boolean ready = state.equals("finished"), busy = state.equals("active") || state.equals("search");
        LinearLayout end = Ui.box(main, false);
        int h = Ui.dp(main, 44);
        if (!ready) end.addView(Ui.button(main, busy ? R.drawable.i_pause : R.drawable.i_play, busy ? "Pause" : "Go on", v -> { main.magnet.order(id, busy ? "pause" : "resume"); postDelayed(this::refresh, 250); }), Ui.size(h, h));
        end.addView(closer("Remove", () -> {
            Sheet s = new Sheet(main, ready ? "Remove " + title + "?" : "Cancel " + title + "?", ready ? "Deleted files cannot be brought back." : "This also deletes the part that is already there.");
            Runnable soon = () -> postDelayed(this::refresh, 250);
            if (ready) s.choice("Only remove it from this list", true, () -> { main.magnet.remove(id, false); soon.run(); }).choice("Delete the files too", false, () -> { main.magnet.remove(id, true); soon.run(); }).choice("Cancel", false, () -> {});
            else s.choice("Cancel the torrent", true, () -> { main.magnet.remove(id, true); soon.run(); }).choice("Keep it", false, () -> {});
            s.show();
        }));
        LinearLayout r = Ui.row(main, Ui.icon(main, R.drawable.i_down, state.equals("error") ? Ui.RED : ready ? Ui.ACCENT : Ui.MUTED), title, main.magnet.detail(t), end);
        r.setOnClickListener(v -> { if (ready) main.magnet.open(t); else main.say("The torrent is not finished", null, null); });
        if (ready || t.optLong("total") == 0) return r;
        LinearLayout l = Ui.box(main, true);
        l.addView(r);
        ProgressBar p = new ProgressBar(main, null, android.R.attr.progressBarStyleHorizontal);
        p.setMax(100);
        p.setProgress(Magnet.percent(t));
        l.addView(p, Ui.gap(Ui.size(Ui.FULL, Ui.dp(main, 4)), main, 58, 0, 18, 6));
        return l;
    }

    // ---- The Vault
    boolean vault() { return name.equals("vault"); }
    private void note(String s) {
        TextView t = Ui.text(main, s, 14, Ui.MUTED);
        t.setLineSpacing(0, 1.2f);
        t.setPadding(Ui.dp(main, 18), Ui.dp(main, 6), Ui.dp(main, 18), Ui.dp(main, 6));
        fixed.add(t);
    }
    private void press(String s, boolean strong, Runnable act) {
        FrameLayout f = new FrameLayout(main);
        f.setPadding(Ui.dp(main, 18), Ui.dp(main, 6), Ui.dp(main, 18), Ui.dp(main, 6));
        f.addView(Ui.action(main, s, strong, act));
        fixed.add(f);
    }
    private void passwords() {
        Vault v = main.vault;
        search.setVisibility(v.open() ? VISIBLE : GONE);
        if (!v.exists()) {
            if (main.secret()) { note("Create the Vault in a normal tab first. Private tabs can use it to fill in logins."); return; }
            note("The Vault keeps your passwords encrypted on this phone, and fills them in when you log in. One master password opens it.");
            press("Create the Vault", true, () -> v.create(() -> {}));
            press("Bring in a backup or a CSV file", false, v::bring);
            guarded();
            return;
        }
        if (!v.open()) {
            note("Your passwords are locked.");
            boolean touch = v.fingered() && v.canFinger();
            press(touch ? "Unlock with fingerprint" : v.pinned() ? "Unlock with PIN" : "Unlock", true, () -> v.unlock(() -> {}));
            if (touch && v.pinned()) press("Use PIN", false, () -> v.byPin(() -> {}));
            if (touch || v.pinned()) press("Use master password", false, () -> v.typed(() -> {}));
            guarded();
            return;
        }
        v.touch();
        String find = this.find.trim().toLowerCase(Locale.ROOT);
        int n = 0;
        List<Vault.Entry> all = v.list();
        String front = main.front().form.site;
        for (Vault.Entry e : all) {
            if (!find.isEmpty() && !(e.site + " " + e.user).toLowerCase(Locale.ROOT).contains(find)) continue;
            if (++n > 150) { note("Type above to find the others."); break; }
            LinearLayout r = Ui.row(main, letter(Core.host(e.site).replaceFirst("^www\\.", "")), Core.host(e.site), e.name(), null);
            r.setOnClickListener(x -> {
                v.touch();
                Sheet s = new Sheet(main, Core.host(e.site), e.name());
                if (e.site.equals(front) && main.front().form.kind > 0) s.item(R.drawable.i_key, "Fill in", null, () -> { main.leave(); v.fill(main.front(), e.site, e.user, e.pass, false); });
                s.item(R.drawable.i_copy, "Copy password", "It leaves the clipboard after 30 seconds", () -> v.copy(e.pass));
                if (!e.user.isEmpty()) s.item(R.drawable.i_copy, "Copy user name", null, () -> main.copy(e.user));
                s.item(R.drawable.i_read, "Show password", null, () -> new Sheet(main, e.pass, e.name() + " for " + Core.host(e.site)).choice("Hide", true, () -> {}).show());
                s.item(R.drawable.i_plus, "Open the site", null, () -> { main.leave(); main.fresh(e.site + "/", true); });
                if (!main.secret()) { s.item(R.drawable.i_gear, "Change", null, () -> v.edit(e, null)); s.item(R.drawable.i_trash, "Delete", null, () -> v.delete(e)); }
                s.show();
            });
            fixed.add(r);
        }
        if (all.isEmpty()) note("No passwords here yet. ViewZero asks to save them when you log in to a site. You can also bring in a ViewZero backup, or the CSV file that other browsers export.");
        else if (n == 0) note("Nothing found");
        if (!main.secret()) link(R.drawable.i_plus, "Add a password", null, () -> v.edit(null, front));
        fixed.add(heading("Options"));
        option(R.drawable.i_key, "Suggest saved logins", "Shows a small line on a page where you can sign in", "recommend", main::vaultChanged);
        if (!main.secret()) {
            option(R.drawable.i_star, "Offer to save passwords", "Asks after you sign in to a site. Never in private tabs.", "passwords", null);
            if (v.canFinger()) link(R.drawable.i_finger, v.fingered() ? "Stop using the fingerprint" : "Unlock with your fingerprint", "The master password always works too", () -> v.finger(!v.fingered()));
            if (!v.pinned()) link(R.drawable.i_lock, "Unlock with a PIN", "The master password always works too", () -> v.pin(() -> {}));
            else link(R.drawable.i_lock, "PIN", "Opens the Vault. Change or remove it.", () -> new Sheet(main, "PIN for the Vault", null).choice("Change the PIN", true, () -> v.pin(() -> {})).choice("Remove the PIN", false, () -> { v.noPin(); refresh(); }).show());
            option(R.drawable.i_lock, "Stay unlocked", "Off locks after 10 minutes without use", "vault_stay", v::rest);
            link(R.drawable.i_gear, "Change the master password", null, v::master);
            link(R.drawable.i_down, "Bring in passwords", "A ViewZero backup, also from Windows, or a CSV file from another browser", v::bring);
            link(R.drawable.i_share, "Back up", "An encrypted file that ViewZero opens on any phone or PC", v::backup);
        }
        link(R.drawable.i_lock, "Lock now", null, () -> { v.lock(); main.vaultChanged(); });
        guarded();
    }
    private void guarded() {
        fixed.add(heading("How they are protected"));
        note("AES-256-GCM encrypts them. Argon2id makes each guess of the master password slow and costly. The file is also tied to the key store of this phone, so a stolen copy does not open.");
    }

    // ---- Settings
    private void option(int icon, String title, String detail, String key, Runnable after) {
        Switch s = new Switch(main);
        s.setChecked(main.store.on(key));
        s.setClickable(false);
        s.setFocusable(false);
        LinearLayout r = Ui.row(main, icon == 0 ? null : Ui.icon(main, icon, Ui.ACCENT), title, detail, s);
        r.setPadding(r.getPaddingLeft(), r.getPaddingTop(), Ui.dp(main, 18), r.getPaddingBottom());
        r.setOnClickListener(v -> { boolean on = !s.isChecked(); s.setChecked(on); main.store.set(key, on); if (after != null) after.run(); });
        fixed.add(r);
    }
    private void link(int icon, String title, String detail, Runnable act) {
        LinearLayout r = Ui.row(main, Ui.icon(main, icon, Ui.ACCENT), title, detail, null);
        r.setOnClickListener(v -> act.run());
        fixed.add(r);
    }
    private void settings() {
        fixed.add(heading("Search"));
        link(R.drawable.i_search, "Search engine", main.store.on("duck") ? "DuckDuckGo" : "Google", () -> new Sheet(main, "Search engine", null)
            .choice("Google", !main.store.on("duck"), () -> { main.store.set("duck", false); refresh(); }).choice("DuckDuckGo", main.store.on("duck"), () -> { main.store.set("duck", true); refresh(); }).show());
        option(R.drawable.i_fill, "Search suggestions", "Searches you type go to your search engine. Addresses do not, and private tabs never send any.", "suggest", null);
        fixed.add(heading("Protection"));
        option(R.drawable.i_shield, "Block ads and trackers", Core.ready ? "Uses EasyList, EasyPrivacy and ViewZero's own rules" : "The lists are not loaded, so nothing is blocked", "shield", () -> { for (Tab t : main.all) t.renew(); });
        option(R.drawable.i_mask, "Make this phone hard to recognise", "Sites get slightly different pictures and sounds from it, so that they cannot follow you without cookies", "fingers", () -> { for (Tab t : main.all) t.renew(); });
        option(R.drawable.i_lock, "Secure addresses first", "Tries HTTPS first and warns when a site has none", "secure_first", null);
        link(R.drawable.i_camera, "Site permissions", "Forget what sites may use, so that they ask again", () -> new Sheet(main, "Reset all site permissions?", "Every site has to ask again before it uses your camera, microphone or location.")
            .choice("Reset", true, () -> { main.store.resetSites(); main.say("Site permissions reset", null, null); }).choice("Cancel", false, () -> {}).show());
        option(R.drawable.i_camera, "Only ViewZero may capture", "The phone and other apps can't take screenshots or recordings of ViewZero. The ones in the menu still work.", "guard", main::guard);
        link(R.drawable.i_key, "Vault", main.vault.exists() ? "Your saved passwords" : "Save passwords encrypted on this phone", () -> main.page("vault"));
        Lock lock = new Lock(main);
        link(R.drawable.i_mask, "Private tab lock", !lock.exists() ? "Set a PIN or a password" : (lock.digits() ? "PIN" : "Password") + (lock.fingered() ? " and fingerprint" : ""), () -> lock.settings(this::refresh));
        fixed.add(heading("Browsing"));
        link(R.drawable.i_home, "Default browser", "Open links from other apps in ViewZero", main::beDefault);
        option(R.drawable.i_copy, "Keep tabs", "Shows your tabs again the next time you start ViewZero", "restore", null);
        link(R.drawable.i_lang, "Translation", "Into " + Translate.name(main.translate.mine()), () -> main.page("languages"));
        link(R.drawable.i_trash, "Clear browsing data", "History, cookies and cache", () -> main.page("clear"));
        fixed.add(heading("ViewZero"));
        if (Update.offered()) {
            link(R.drawable.i_reload, "Update ViewZero", main.update.says(), main.update::press);
            option(R.drawable.i_down, "Look for updates", "Asks GitHub each time ViewZero starts. Nothing is installed without you.", "app_updates", null);
        }
        link(R.drawable.i_info, "About ViewZero", version(), () -> main.page("about"));
    }
    private void languages() {
        note("ViewZero translates pages on your phone. No text is sent to anyone.");
        option(R.drawable.i_lang, "Offer to translate", "Shows a small line when a page is in another language", "translate", null);
        link(R.drawable.i_lang, "Translate into", Translate.name(main.translate.mine()), () -> main.translate.pick("Translate into", main.translate.mine(), c -> { main.store.set("tr_to", c); refresh(); }));
        if (!main.store.text("tr_never").isEmpty()) link(R.drawable.i_reload, "Offer every language again", "You chose never for some", () -> { main.store.set("tr_never", ""); refresh(); });
        Map<String, Long> have = main.translate.installed();
        if (!have.isEmpty()) fixed.add(heading("Downloaded"));
        for (Map.Entry<String, Long> e : have.entrySet()) {
            String[] two = e.getKey().split("_");
            fixed.add(Ui.row(main, null, Translate.name(two[0]) + " to " + Translate.name(two[1]), android.text.format.Formatter.formatFileSize(main, e.getValue()), closer("Delete", () -> { main.translate.remove(e.getKey()); refresh(); })));
        }
    }
    private String version() {
        try { return "Version " + main.getPackageManager().getPackageInfo(main.getPackageName(), 0).versionName; } catch (android.content.pm.PackageManager.NameNotFoundException e) { return ""; }
    }
    private int span;
    private final boolean[] what = {true, true, true};
    private void clear() {
        String[] names = {"Last hour", "Last 24 hours", "Last 7 days", "All time"};
        long[] times = {3600_000L, 86400_000L, 7 * 86400_000L, 0};
        link(R.drawable.i_clock, "Time of the history", names[span], () -> {
            Sheet s = new Sheet(main, "Time of the history", null);
            for (int i = 0; i < 4; i++) { int n = i; s.choice(names[i], i == span, () -> { span = n; refresh(); }); }
            s.show();
        });
        String[][] kinds = {{"History", "The pages you visited"}, {"Cookies and site data", "Signs you out of most sites. Always for all time."}, {"Cache", "Saved pictures and files. Always for all time."}};
        for (int i = 0; i < 3; i++) {
            int n = i;
            Switch s = new Switch(main);
            s.setChecked(what[i]);
            s.setClickable(false);
            s.setFocusable(false);
            LinearLayout r = Ui.row(main, null, kinds[i][0], kinds[i][1], s);
            r.setPadding(r.getPaddingLeft(), r.getPaddingTop(), Ui.dp(main, 18), r.getPaddingBottom());
            r.setOnClickListener(v -> { what[n] = !what[n]; s.setChecked(what[n]); });
            fixed.add(r);
        }
        FrameLayout f = new FrameLayout(main);
        f.setPadding(Ui.dp(main, 18), Ui.dp(main, 14), Ui.dp(main, 18), Ui.dp(main, 14));
        f.addView(Ui.action(main, "Delete now", true, () -> {
            if (what[0]) main.store.forgetSince(times[span] == 0 ? 0 : System.currentTimeMillis() - times[span]);
            if (what[1]) Clear.sites(main);
            if (what[2]) Clear.cache(main);
            main.leave();
            main.say("Browsing data deleted", null, null);
        }));
        fixed.add(f);
        option(0, "Delete everything when ViewZero closes", "History, cookies, cache and open tabs. If the phone ends ViewZero, it happens at the next start.", "clear_exit", null);
    }
    private void about() {
        LinearLayout l = Ui.box(main, true);
        l.setGravity(Gravity.CENTER_HORIZONTAL);
        l.setPadding(0, Ui.dp(main, 28), 0, Ui.dp(main, 18));
        ImageView logo = new ImageView(main);
        logo.setImageResource(R.drawable.mark);
        logo.setBackground(Ui.round(main, 0xff130f20, 22));
        l.addView(logo, Ui.size(Ui.dp(main, 84), Ui.dp(main, 84)));
        TextView t = Ui.text(main, "ViewZero", 24, Ui.WHITE);
        t.setTypeface(Ui.BOLD);
        l.addView(t, Ui.gap(Ui.size(Ui.WRAP, Ui.WRAP), main, 0, 12, 0, 0));
        l.addView(Ui.text(main, version() + " for Android", 14, Ui.MUTED), Ui.size(Ui.WRAP, Ui.WRAP));
        fixed.add(l);
        // Google Play does not want links to other ways of paying, so its version has no such button.
        if (Made.UPDATES) link(R.drawable.i_heart, "Support ViewZero", "Donate any amount with PayPal", () -> { main.leave(); main.fresh("https://www.paypal.com/paypalme/muratox667", true); });
        android.content.pm.PackageInfo w = WebView.getCurrentWebViewPackage();
        link(R.drawable.i_info, "Web engine", w == null ? "Not found" : "Android System WebView " + w.versionName, () -> {});
        TextView n = Ui.text(main, "Ad blocking: adblock-rust by Brave Software (MPL-2.0), with data by the EasyList authors. Reading mode: Mozilla Readability (Apache-2.0). Translation: Bergamot by Mozilla (MPL-2.0). Torrents: librqbit by Igor Katson (Apache-2.0).", 12.5f, Ui.MUTED);
        n.setPadding(Ui.dp(main, 18), Ui.dp(main, 12), Ui.dp(main, 18), Ui.dp(main, 24));
        fixed.add(n);
    }
}
