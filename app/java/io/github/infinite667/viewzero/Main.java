package io.github.infinite667.viewzero;

import android.Manifest;
import android.*;
import android.app.*;
import android.app.role.RoleManager;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.provider.*;
import android.text.*;
import android.view.*;
import android.view.inputmethod.*;
import android.webkit.*;
import android.widget.*;
import java.io.OutputStream;
import java.net.URISyntaxException;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.function.Consumer;
import org.json.*;

/** The window of ViewZero. */
public class Main extends Activity {
    static boolean started;
    static final int ASK = 1, FILE = 2, ROLE = 3, AWAKE = 5;
    Store store;
    Vault vault;
    Update update;
    Translate translate;
    Magnet magnet;
    FrameLayout root, middle;
    private LinearLayout column, top, bottom, find;
    private EditText address, finder;
    private ImageView lock, reload, reader, clear, back, forward;
    private TextView count, tabs, found, shield;
    private View bar, cover;
    private Home home;
    private View fault;
    private Pages page;
    private Suggest suggest;
    final List<Tab> all = new ArrayList<>();
    /** New tabs that a page asked for, until their first address is known. */
    final Set<Tab> waiting = new HashSet<>();
    private final List<String> closed = new ArrayList<>();
    private Tab front;
    final Deque<Sheet> sheets = new ArrayDeque<>();
    private View whole;
    private WebChromeClient.CustomViewCallback wholeDone;
    private String pageScript;
    final Handler hand = new Handler(Looper.getMainLooper());

    boolean secret() { return false; }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        boolean cold = !started;
        started = true;
        store = Store.get(this);
        store.secret = secret();
        Core.start(this);
        vault = new Vault(this);
        translate = new Translate(this);
        update = new Update(this);
        magnet = new Magnet(this);
        guard();
        build();
        if (!secret() && cold && store.on("clear_exit")) Clear.everything(this);
        if (!secret() && store.on("restore")) restore();
        if (all.isEmpty()) add(new Tab(this)); else select(all.get(Math.max(0, Math.min(all.size() - 1, store.number("front", 0)))));
        started();
        enter(getIntent());
        // Wakes the web engine once the first screen is there, so that the first page opens sooner.
        hand.postDelayed(() -> { workers(); if (front != null) front.warm(); store.warm(); }, 500);
        hand.postDelayed(() -> { if (!isDestroyed()) update.look(false); }, 3000);
    }
    private static boolean watched;
    /** Pages can load things through a worker, which no tab sees. */
    void workers() {
        if (watched) return;
        watched = true;
        if (Made.TEST) WebView.setWebContentsDebuggingEnabled(true);
        ServiceWorkerController.getInstance().setServiceWorkerClient(new ServiceWorkerClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebResourceRequest r) {
                String from = null;
                for (Map.Entry<String, String> h : r.getRequestHeaders().entrySet()) if (h.getKey().equalsIgnoreCase("Referer")) from = h.getValue();
                String to = r.getUrl().toString();
                if (from == null || !to.startsWith("http") || !store.on("shield") || Tab.EXEMPT.contains(Core.host(from))) return null;
                return Core.unwanted(to, from, "?") ? Tab.no(false) : null;
            }
        });
    }
    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); setIntent(i); enter(i); }
    /** Whether a lock is in front of the tabs. */
    boolean barred() { return false; }
    void started() {}
    void enter(Intent i) { arrive(i); }
    private void arrive(Intent i) {
        String go = i == null ? null : i.getStringExtra("go");
        if (go != null) {
            i.removeExtra("go");
            if (go.equals("tabs") || go.equals("downloads")) { leave(); page(go); }
            if (go.equals("new")) { leave(); if (!front.home || !front.url.isEmpty()) fresh(null, true); }
        }
        String to = i == null || (i.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0 ? null : i.getDataString();
        if (to == null || !Core.allowed(to)) return;
        i.setData(null);
        leave();
        if (front.home && front.url.isEmpty()) visit(to); else fresh(to, true);
    }
    @Override protected void onResume() {
        super.onResume();
        awake = true;
        vault.rest();
        if (!barred()) live();
        home.tick();
        if (!secret()) tidy(5);
        update.back();
    }
    void live() {
        if (front == null) return;
        if (front.web != null) { front.web.onResume(); front.web.resumeTimers(); }
        Core.show(front.id, true);
    }
    /** Deletes what closed private tabs left. Their process can take a moment to end. */
    private void tidy(int tries) {
        Core.WORK.execute(() -> {
            boolean open = false;
            List<ActivityManager.RunningAppProcessInfo> l = getSystemService(ActivityManager.class).getRunningAppProcesses();
            if (l != null) for (ActivityManager.RunningAppProcessInfo p : l) open |= p.processName.endsWith(":" + Private.NAME);
            if (!open) Private.wipe(getDataDir());
            else if (tries > 1) root.postDelayed(() -> tidy(tries - 1), 1000);
        });
    }
    @Override protected void onStop() {
        super.onStop();
        if (film != null) film.stop();
    }
    @Override protected void onPause() {
        super.onPause();
        awake = false;
        save();
        CookieManager.getInstance().flush();
        if (front != null) {
            Core.show(front.id, false);
            if (front.web != null) front.web.onPause();
        }
    }
    @Override protected void onDestroy() {
        if (isFinishing() && !secret() && store.on("clear_exit")) Clear.everything(this);
        update.drop();
        magnet.watch(false);
        for (Tab t : all) t.drop();
        super.onDestroy();
    }
    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_BACKGROUND || level == TRIM_MEMORY_RUNNING_CRITICAL || level == TRIM_MEMORY_RUNNING_LOW) { rest(1); shots(4); }
    }
    @Override public void onConfigurationChanged(Configuration c) { super.onConfigurationChanged(c); if (film != null) film.stop(); home.arrange(); }

    // ---- Tabs
    Tab front() { return front; }
    private void add(Tab t) { all.add(t); select(t); }
    Tab fresh(String url, boolean show) {
        Tab t = new Tab(this);
        t.parent = show ? null : front;
        int at = show || front == null ? all.size() : all.indexOf(front) + 1;
        all.add(at, t);
        if (url != null) { if (show) t.open(url); else { t.home = false; t.url = url; t.title = Ui.plain(url); } }
        if (show) select(t); else changed(t);
        return t;
    }
    void select(Tab t) {
        waiting.remove(t);
        if (!all.contains(t)) all.add(front == null ? all.size() : all.indexOf(front) + 1, t);
        if (front != t) {
            snap(null);
            if (whole != null) full(null, null);
            if (front != null) {
                Core.show(front.id, false);
                if (front.web != null) front.web.onPause();
            }
            endFind();
            front = t;
            Core.show(t.id, true);
        }
        t.used = SystemClock.elapsedRealtime();
        if (!t.home && t.fault == null) t.wake().onResume();
        release();
        show();
        rest(AWAKE);
    }
    /** Lets the tabs sleep that were not used for the longest time. */
    private void rest(int keep) {
        List<Tab> awake = new ArrayList<>();
        for (Tab t : all) if (t.web != null && t != front) awake.add(t);
        awake.sort((a, b) -> Long.compare(b.used, a.used));
        for (int i = Math.max(0, keep - 1); i < awake.size(); i++) awake.get(i).sleep();
    }
    // ---- Small pictures of the tabs. They stay in memory and are never written down.
    private long covered;
    /** Takes a picture of the page in front, unless something else is on the screen. `then` runs in any case. */
    void snap(Runnable then) {
        Tab t = front;
        int w = middle.getWidth(), h = Math.min(middle.getHeight(), Math.round(w * Peek.TALL));
        // What was closed a moment ago is still in the last picture of the screen.
        boolean clear = t != null && awake && !barred() && page == null && whole == null && sheets.isEmpty() && !address.hasFocus() && !t.covered && SystemClock.uptimeMillis() - covered > 250;
        if (!clear || w < 2 || h < 2) { if (then != null) then.run(); return; }
        String of = t.place();
        int[] at = new int[2];
        middle.getLocationInWindow(at);
        Bitmap b = Bitmap.createBitmap(w / 2, h / 2, Bitmap.Config.ARGB_8888);
        Runnable[] next = {then};
        Runnable go = () -> { Runnable r = next[0]; next[0] = null; if (r != null) r.run(); };
        try {
            PixelCopy.request(getWindow(), new Rect(at[0], at[1], at[0] + w, at[1] + h), b, r -> {
                if (r == PixelCopy.SUCCESS && all.contains(t) && t.place().equals(of)) {
                    // Half the memory, and nobody sees the difference at this size.
                    t.shot = b.copy(Bitmap.Config.RGB_565, false);
                    t.shotOf = of;
                    shots(24);
                }
                b.recycle();
                go.run();
            }, hand);
        } catch (IllegalArgumentException e) { go.run(); return; }
        // The screen does not wait for a slow phone.
        hand.postDelayed(go, 200);
    }
    private void shots(int keep) {
        List<Tab> have = new ArrayList<>();
        for (Tab t : all) if (t.shot != null) have.add(t);
        have.sort((a, b) -> Long.compare(b.used, a.used));
        for (int i = keep; i < have.size(); i++) have.get(i).shot = null;
    }
    void close(Tab t) {
        int at = all.indexOf(t);
        if (at < 0) return;
        if (!t.home && Core.allowed(t.url)) closed.add(t.url);
        all.remove(t);
        Tab parent = t.parent;
        t.close();
        if (front != t) { show(); return; }
        front = null;
        if (all.isEmpty()) add(new Tab(this));
        else select(parent != null && all.contains(parent) ? parent : all.get(Math.min(at, all.size() - 1)));
    }
    /** Closes a tab that a page opened. */
    void discard(Tab t) {
        hand.post(() -> { if (waiting.remove(t)) t.close(); else close(t); });
    }
    void reopen() {
        if (closed.isEmpty()) { say("There is no closed tab to reopen", null, null); return; }
        fresh(closed.remove(closed.size() - 1), true);
    }
    void updateChanged() { if (page != null) page.updateChanged(); }
    boolean canReopen() { return !closed.isEmpty(); }
    private void save() {
        if (secret()) return;
        JSONArray a = new JSONArray();
        int at = 0;
        for (Tab t : all) {
            if (t.home || !Core.allowed(t.url)) continue;
            if (t == front) at = a.length();
            a.put(new JSONArray().put(t.url).put(t.title));
        }
        store.tabs(a.toString());
        store.set("front", at);
    }
    private void restore() {
        try {
            JSONArray a = new JSONArray(store.tabs());
            for (int i = 0; i < a.length(); i++) {
                Tab t = new Tab(this);
                t.url = a.getJSONArray(i).getString(0);
                t.title = a.getJSONArray(i).getString(1);
                t.home = !Core.allowed(t.url);
                all.add(t);
            }
        } catch (JSONException e) { /* The first start has none. */ }
    }
    void attach(Tab t) { if (t == front) show(); }
    void detach(WebView w) { if (w.getParent() != null) ((ViewGroup) w.getParent()).removeView(w); }

    // ---- The screen
    private void build() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);
        // Otherwise the address bar could take the focus by itself.
        root.setFocusableInTouchMode(true);
        root.setDefaultFocusHighlightEnabled(false);
        column = Ui.box(this, true);
        root.addView(column, new FrameLayout.LayoutParams(Ui.FULL, Ui.FULL));
        int h = Ui.dp(this, 44);

        top = Ui.box(this, false);
        top.setPadding(Ui.dp(this, 8), Ui.dp(this, 6), Ui.dp(this, 8), Ui.dp(this, 6));
        LinearLayout field = Ui.box(this, false);
        field.setBackground(Ui.round(this, Ui.FIELD, 14));
        lock = Ui.button(this, R.drawable.i_search, "About this site", v -> about());
        field.addView(lock, Ui.size(h, h));
        address = new EditText(this);
        address.setBackground(null);
        address.setSingleLine(true);
        address.setTextSize(15.5f);
        address.setTextColor(Ui.WHITE);
        address.setHintTextColor(Ui.MUTED);
        address.setPadding(0, 0, 0, 0);
        address.setSelectAllOnFocus(true);
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setImeOptions(EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_EXTRACT_UI | (secret() ? EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING : 0));
        address.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        address.setOnEditorActionListener((v, a, e) -> {
            if (e != null && e.getAction() != KeyEvent.ACTION_DOWN) return true;
            enter(address.getText().toString());
            return true;
        });
        address.setOnFocusChangeListener((v, on) -> focus(on));
        address.addTextChangedListener(new Typed(s -> { if (address.hasFocus()) { suggest.typed(s); clear.setVisibility(s.isEmpty() ? View.GONE : View.VISIBLE); } }));
        field.addView(address, Ui.rest());
        clear = Ui.button(this, R.drawable.i_close, "Delete the text", v -> address.setText(""));
        reader = Ui.button(this, R.drawable.i_read, "Reading mode", v -> { if (front.web != null) front.read(); });
        LinearLayout guard = Ui.box(this, false);
        guard.setGravity(Gravity.CENTER);
        ImageView g = Ui.icon(this, R.drawable.i_shield, Ui.ACCENT);
        guard.addView(g, Ui.size(Ui.dp(this, 19), Ui.dp(this, 19)));
        shield = Ui.text(this, "", 12, Ui.ACCENT);
        shield.setTypeface(Ui.BOLD);
        shield.setPadding(Ui.dp(this, 3), 0, 0, 0);
        guard.addView(shield);
        guard.setBackground(Ui.press(this, null, 14));
        guard.setPadding(Ui.dp(this, 8), 0, Ui.dp(this, 8), 0);
        guard.setContentDescription("Shield");
        guard.setOnClickListener(v -> about());
        count = shield;
        reload = Ui.button(this, R.drawable.i_reload, "Reload", v -> reload());
        for (View v : new View[]{clear, reader}) field.addView(v, Ui.size(h, h));
        field.addView(guard, Ui.size(Ui.WRAP, h));
        field.addView(reload, Ui.size(h, h));
        top.addView(field, Ui.size(0, h));
        ((LinearLayout.LayoutParams) field.getLayoutParams()).weight = 1;
        clock = Ui.text(this, "", 13, Ui.WHITE);
        clock.setTypeface(Ui.BOLD);
        clock.setGravity(Gravity.CENTER);
        clock.setBackground(Ui.press(this, Ui.round(this, 0xffc23b4b, 14), 14));
        clock.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 12), 0);
        clock.setContentDescription("Stop recording");
        clock.setVisibility(View.GONE);
        clock.setOnClickListener(v -> record());
        top.addView(clock, Ui.gap(Ui.size(Ui.WRAP, h), this, 8, 0, 0, 0));
        column.addView(top, Ui.size(Ui.FULL, Ui.WRAP));

        find = Ui.box(this, false);
        find.setVisibility(View.GONE);
        find.setPadding(Ui.dp(this, 16), Ui.dp(this, 6), Ui.dp(this, 8), Ui.dp(this, 6));
        finder = new EditText(this);
        finder.setBackground(null);
        finder.setSingleLine(true);
        finder.setHint("Find on this page");
        finder.setTextColor(Ui.WHITE);
        finder.setHintTextColor(Ui.MUTED);
        finder.setTextSize(15.5f);
        finder.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        finder.addTextChangedListener(new Typed(s -> { if (front.web != null && find.getVisibility() == View.VISIBLE) { if (s.isEmpty()) found.setText(""); front.web.findAllAsync(s); } }));
        finder.setOnEditorActionListener((v, a, e) -> { if (front.web != null) front.web.findNext(true); return true; });
        find.addView(finder, Ui.size(0, h));
        ((LinearLayout.LayoutParams) finder.getLayoutParams()).weight = 1;
        found = Ui.text(this, "", 13, Ui.MUTED);
        find.addView(found);
        find.addView(Ui.button(this, R.drawable.i_up, "Previous", v -> { if (front.web != null) front.web.findNext(false); }), Ui.size(h, h));
        find.addView(Ui.button(this, R.drawable.i_next, "Next", v -> { if (front.web != null) front.web.findNext(true); }), Ui.size(h, h));
        find.addView(Ui.button(this, R.drawable.i_close, "Close", v -> endFind()), Ui.size(h, h));
        column.addView(find, Ui.size(Ui.FULL, Ui.WRAP));

        middle = new FrameLayout(this);
        LinearLayout.LayoutParams mp = Ui.size(Ui.FULL, 0);
        mp.weight = 1;
        column.addView(middle, mp);
        home = new Home(this);
        middle.addView(home);
        cover = new View(this);
        cover.setBackgroundColor(Ui.BG);
        cover.setClickable(true);
        cover.setVisibility(View.GONE);
        middle.addView(cover, new FrameLayout.LayoutParams(Ui.FULL, Ui.FULL));
        bar = new View(this);
        bar.setBackgroundColor(Ui.ACCENT);
        bar.setPivotX(0);
        bar.setVisibility(View.GONE);
        middle.addView(bar, new FrameLayout.LayoutParams(Ui.FULL, Ui.dp(this, 2.5f)));

        bottom = Ui.box(this, false);
        bottom.setPadding(Ui.dp(this, 6), Ui.dp(this, 2), Ui.dp(this, 6), Ui.dp(this, 2));
        back = Ui.button(this, R.drawable.i_back, "Back", v -> back());
        forward = Ui.button(this, R.drawable.i_forward, "Forward", v -> forward());
        tabs = Ui.text(this, "1", 12.5f, Ui.WHITE);
        tabs.setTypeface(Ui.BOLD);
        tabs.setGravity(Gravity.CENTER);
        FrameLayout many = new FrameLayout(this);
        android.graphics.drawable.GradientDrawable ring = Ui.round(this, 0, 7);
        ring.setStroke(Ui.dp(this, 1.8f), secret() ? Ui.ACCENT : Ui.WHITE);
        tabs.setBackground(ring);
        many.addView(tabs, new FrameLayout.LayoutParams(Ui.dp(this, 25), Ui.dp(this, 25), Gravity.CENTER));
        many.setBackground(Ui.press(this, null, 14));
        many.setContentDescription("Tabs");
        many.setFocusable(true);
        many.setOnClickListener(v -> snap(() -> { if (page == null && !isDestroyed()) page("tabs"); }));
        many.setOnLongClickListener(v -> { fresh(null, true); return true; });
        for (View v : new View[]{back, forward, Ui.button(this, R.drawable.i_home, "Home", v -> goHome()), many, Ui.button(this, R.drawable.i_menu, "Menu", v -> menu())}) {
            LinearLayout.LayoutParams p = Ui.size(0, Ui.dp(this, 46));
            p.weight = 1;
            bottom.addView(v, p);
        }
        column.addView(bottom, Ui.size(Ui.FULL, Ui.WRAP));

        suggest = new Suggest(this);
        suggest.setVisibility(View.GONE);
        strip = Ui.box(this, false);
        strip.setBackground(Ui.round(this, 0xf6211d2e, 16));
        strip.setElevation(Ui.dp(this, 6));
        strip.setClickable(true);
        strip.setPadding(Ui.dp(this, 14), Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8));
        strip.setVisibility(View.GONE);
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(Ui.FULL, Ui.WRAP, Gravity.BOTTOM);
        sp.setMargins(Ui.dp(this, 10), 0, Ui.dp(this, 10), Ui.dp(this, 10));
        middle.addView(strip, sp);
        middle.addView(suggest, new FrameLayout.LayoutParams(Ui.FULL, Ui.FULL));
        root.setOnApplyWindowInsetsListener((v, i) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                Insets s = whole != null ? Insets.NONE : i.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                root.setPadding(s.left, s.top, s.right, s.bottom);
                boolean keys = i.isVisible(WindowInsets.Type.ime());
                bottom.setVisibility(keys ? View.GONE : View.VISIBLE);
                return WindowInsets.CONSUMED;
            }
            if (whole != null) root.setPadding(0, 0, 0, 0);
            else root.setPadding(i.getSystemWindowInsetLeft(), i.getSystemWindowInsetTop(), i.getSystemWindowInsetRight(), i.getSystemWindowInsetBottom());
            return i.consumeSystemWindowInsets();
        });
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        setContentView(root);
    }
    static final class Typed implements TextWatcher {
        private final Consumer<String> act;
        Typed(Consumer<String> act) { this.act = act; }
        @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
        @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
        @Override public void afterTextChanged(Editable e) { act.accept(e.toString()); }
    }
    void changed(Tab t) { if (t == front) show(); }
    void counted(Tab t) { hand.post(() -> { if (t == front) shieldText(); }); }
    private void shieldText() {
        int n = front.blocked.get();
        count.setText(front.home ? "" : !front.shielded() ? "Off" : n > 99 ? "99+" : "" + n);
        ((View) count.getParent()).setVisibility(front.home || address.hasFocus() ? View.GONE : View.VISIBLE);
    }
    void progress(Tab t) {
        if (t != front) return;
        boolean on = !t.home && t.loading && t.progress < 100 && t.fault == null;
        bar.setVisibility(on ? View.VISIBLE : View.GONE);
        bar.setScaleX(Math.max(6, t.progress) / 100f);
    }
    /** Brings the screen in line with the tab in front. */
    private void show() {
        Tab t = front;
        if (t == null) return;
        boolean editing = address.hasFocus();
        for (int i = middle.getChildCount() - 1; i >= 0; i--) {
            View v = middle.getChildAt(i);
            if (v instanceof WebView && v != t.web) middle.removeViewAt(i);
        }
        if (t.web != null && t.web.getParent() == null) middle.addView(t.web, 0, new FrameLayout.LayoutParams(Ui.FULL, Ui.FULL));
        if (t.web != null) t.web.setVisibility(t.home || t.fault != null ? View.INVISIBLE : View.VISIBLE);
        cover.setVisibility(!t.home && t.covered && t.fault == null ? View.VISIBLE : View.GONE);
        home.setVisibility(t.home ? View.VISIBLE : View.GONE);
        if (fault != null) { middle.removeView(fault); fault = null; }
        if (!t.home && t.fault != null) {
            fault = Fault.view(this, t);
            middle.addView(fault, middle.indexOfChild(bar), new FrameLayout.LayoutParams(Ui.FULL, Ui.FULL));
        }
        if (!editing) address.setText(t.home ? "" : t.reading ? t.name() : Ui.plain(t.url));
        address.setHint(secret() ? "Search or type an address (private)" : "Search or type an address");
        boolean safe = t.url.startsWith("https://") && t.fault == null;
        lock.setImageResource(t.home || editing ? R.drawable.i_search : safe ? R.drawable.i_lock : R.drawable.i_warn);
        lock.setColorFilter(t.home || editing || safe ? Ui.MUTED : Ui.RED);
        reload.setImageResource(t.loading ? R.drawable.i_close : R.drawable.i_reload);
        reload.setContentDescription(t.loading ? "Stop" : "Reload");
        reload.setVisibility(t.home || editing ? View.GONE : View.VISIBLE);
        reader.setVisibility(!t.home && !editing && t.fault == null && (t.readable || t.reading) ? View.VISIBLE : View.GONE);
        reader.setColorFilter(t.reading ? Ui.ACCENT : Ui.WHITE);
        clear.setVisibility(editing && address.length() > 0 ? View.VISIBLE : View.GONE);
        back.setAlpha(canBack(t) ? 1 : 0.35f);
        forward.setAlpha(t.home ? (!t.url.isEmpty() ? 1 : 0.35f) : t.web != null && t.web.canGoForward() ? 1 : 0.35f);
        tabs.setText(all.size() > 99 ? ":D" : "" + all.size());
        shieldText();
        progress(t);
        if (page != null) page.tabsChanged();
        stripe();
    }
    private boolean canBack(Tab t) { return !t.home; }
    private void focus(boolean on) {
        if (front == null) return;
        InputMethodManager keys = getSystemService(InputMethodManager.class);
        if (on) {
            endFind();
            address.setText(front.home ? "" : front.url);
            address.selectAll();
            suggest.open(address.getText().toString());
            suggest.setVisibility(View.VISIBLE);
            keys.showSoftInput(address, 0);
        } else {
            suggest.setVisibility(View.GONE);
            keys.hideSoftInputFromWindow(root.getWindowToken(), 0);
        }
        show();
    }
    void edit() { address.requestFocus(); }
    void fill(String s) { address.setText(s); address.setSelection(s.length()); }
    private void release() {
        if (!address.hasFocus()) return;
        root.requestFocus();
        address.clearFocus();
    }
    /** What the person typed: an address, or words to search for. */
    void enter(String s) {
        if (s.trim().isEmpty()) return;
        if (Magnet.is(s.trim())) { release(); torrent(s.trim()); return; }
        String to = Core.resolve(s, store.provider());
        if (to == null) { say("ViewZero can't open this address", null, null); return; }
        visit(to);
    }
    void visit(String to) {
        Tab t = front;
        t.home = false;
        release();
        t.open(to);
        select(t);
    }
    private void reload() {
        if (front.fault != null) front.retry();
        else if (front.web == null) select(front);
        else if (front.loading) { front.halt(); }
        else front.web.reload();
    }
    private void goHome() {
        leave();
        front.home = true;
        if (front.web != null) front.web.onPause();
        show();
    }
    private void forward() {
        if (front.home) {
            if (front.url.isEmpty()) return;
            front.home = false;
            select(front);
        } else if (front.web != null && front.web.canGoForward()) { front.leaving(); front.web.goForward(); show(); }
    }
    @Override public void onBackPressed() {
        if (!sheets.isEmpty()) sheets.peek().close();
        else if (whole != null) full(null, null);
        else if (page != null) { if (!page.back()) leave(); }
        else if (address.hasFocus()) release();
        else if (find.getVisibility() == View.VISIBLE) endFind();
        else if (front.home) { if (secret()) { boolean more = all.size() > 1 || !front.url.isEmpty(); normal(); if (!more) finishAndRemoveTask(); } else moveTaskToBack(true); }
        else back();
    }
    private void back() {
        if (front.home) return;
        if (front.reading) { front.unread(this::step); return; }
        step();
    }
    private void step() {
        Tab t = front;
        if (t.fault != null) {
            // The page behind the message is still the one before, unless the engine failed itself.
            boolean own = t.web != null && t.web.getUrl() != null && !Ui.plain(t.web.getUrl()).equals(Ui.plain(t.faultUrl)) && Core.allowed(t.web.getUrl()) && (t.fault == Tab.Fault.INSECURE || t.fault == Tab.Fault.UNTRUSTED);
            t.leaving();
            if (own && !t.covered) { t.url = t.web.getUrl(); show(); return; }
        }
        if (t.web != null && t.web.canGoBack()) { t.web.goBack(); show(); }
        else if (t.parent != null && all.contains(t.parent)) close(t);
        else { t.home = true; show(); }
    }

    // ---- Pages and sheets
    void page(String name) {
        release();
        if (page != null) root.removeView(page);
        note(null);
        page = new Pages(this, name);
        root.addView(page, new FrameLayout.LayoutParams(Ui.FULL, Ui.FULL));
    }
    void leave() {
        if (page == null) return;
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(root.getWindowToken(), 0);
        root.removeView(page);
        page = null;
        covered = SystemClock.uptimeMillis();
        show();
    }
    void sheet(Sheet s) { sheets.push(s); }
    void sheetGone(Sheet s) { sheets.remove(s); covered = SystemClock.uptimeMillis(); }
    void refreshed() { if (page != null) page.refresh(); }
    private void menu() {
        Tab t = front;
        // From here a new tab can come to the front, and then it is too late.
        snap(null);
        boolean web = !t.home && t.fault == null && Core.allowed(t.url);
        Sheet s = new Sheet(this, null, null);
        if (web) {
            boolean marked = store.marked(t.url);
            s.quick(R.drawable.i_star, marked ? "Unmark" : "Bookmark", () -> say(store.mark(t.url, t.name()) ? "Bookmark saved" : "Bookmark removed", null, null));
            s.quick(R.drawable.i_share, "Share", () -> share(t.url));
            s.quick(R.drawable.i_search, "Find", this::startFind);
            s.quick(R.drawable.i_camera, "Screenshot", () -> hand.postDelayed(this::shot, 250));
            s.quick(R.drawable.i_film, film == null ? "Record" : "Stop", this::record);
        }
        if (!secret() && Update.waiting() && Update.state != Update.State.GETTING) s.item(R.drawable.i_down, "Update to ViewZero " + Update.found.version, null, update::offer);
        s.item(R.drawable.i_plus, "New tab", null, () -> fresh(null, true));
        if (!secret()) s.item(R.drawable.i_mask, "New private tab", null, () -> hidden(null));
        else s.item(R.drawable.i_copy, "Normal tabs", "Private tabs stay open", this::normal);
        if (web) {
            s.item(R.drawable.i_read, t.reading ? "Close reading mode" : "Reading mode", null, t::read);
            if (t.job.state == Translate.State.IDLE) s.item(R.drawable.i_lang, "Translate", null, () -> translate.ask(t)); else s.item(R.drawable.i_lang, "Show the original", null, () -> translate.stop(t));
            if (t.form.kind > 0 && vault.exists()) s.item(R.drawable.i_key, "Fill in a login", null, () -> vault.choose(t));
            s.item(R.drawable.i_desk, t.desktop ? "Mobile site" : "Desktop site", null, () -> t.desktop(!t.desktop));
        }
        s.item(R.drawable.i_key, "Vault", null, () -> page("vault"));
        s.item(R.drawable.i_star, "Bookmarks", null, () -> page("bookmarks"));
        if (!secret()) s.item(R.drawable.i_clock, "History", null, () -> page("history"));
        s.item(R.drawable.i_down, "Downloads", null, () -> page("downloads"));
        if (!secret()) {
            s.item(R.drawable.i_trash, "Clear browsing data", null, () -> page("clear"));
            s.item(R.drawable.i_gear, "Settings", null, () -> page("settings"));
        }
        s.show();
    }
    /** Private tabs know the way back. */
    void normal() {}
    void hidden(String url) { hidden(url, "new"); }
    void hidden(String url, String go) {
        Intent i = new Intent(this, Private.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (url != null) i.setData(Uri.parse(url)); else i.putExtra("go", go);
        startActivity(i);
    }
    /** What ViewZero knows about the site in front. */
    private void about() {
        Tab t = front;
        if (address.hasFocus()) { enter(address.getText().toString()); return; }
        if (t.home) { edit(); return; }
        String host = Core.host(t.url), from = Core.origin(t.url);
        boolean safe = t.url.startsWith("https://") && t.fault == null;
        Sheet s = new Sheet(this, host.isEmpty() ? "This page" : host, safe ? "The connection is secure. Others on your network cannot read what you send." : "The connection is not secure. Others on your network could read or change what you see and send.");
        boolean on = t.shielded();
        if (!store.on("shield")) s.item(R.drawable.i_shield, "The Shield is off", "Turn it on in Settings", () -> page("settings"));
        else s.item(R.drawable.i_shield, on ? "Shield is on: " + t.blocked.get() + " blocked" : "Shield is off for this site", on ? "Turn it off if this site does not work" : "Turn it on again", () -> {
            if (on) Tab.EXEMPT.add(host); else Tab.EXEMPT.remove(host);
            for (Tab each : all) each.renew();
            if (t.web != null) t.web.reload();
        });
        if (from != null) for (Map.Entry<String, Boolean> e : store.choices(from).entrySet()) {
            String kind = e.getKey();
            s.item(kind.equals("camera") ? R.drawable.i_camera : kind.equals("location") ? R.drawable.i_place : R.drawable.i_mic, Character.toUpperCase(kind.charAt(0)) + kind.substring(1) + ": " + (e.getValue() ? "allowed" : "blocked"), "Tap to change",
                () -> { store.choose(from, kind, !e.getValue(), true); if (t.web != null) t.web.reload(); });
        }
        s.item(R.drawable.i_copy, "Copy address", null, () -> copy(t.url));
        s.show();
    }
    void copy(String s) {
        getSystemService(android.content.ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("ViewZero", s));
        if (Build.VERSION.SDK_INT < 33) say("Copied", null, null);
    }
    void share(String url) {
        startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url), null));
    }
    private View note;
    private void note(View v) { if (note != null) root.removeView(note); note = v; }
    void say(String s, String act, Runnable run) {
        note(null);
        LinearLayout l = Ui.box(this, false);
        l.setBackground(Ui.round(this, 0xff322d42, 14));
        l.setPadding(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16), Ui.dp(this, 12));
        TextView t = Ui.text(this, s, 14, Ui.WHITE);
        l.addView(t, act == null ? Ui.size(Ui.WRAP, Ui.WRAP) : Ui.rest());
        View mine = l;
        if (act != null) {
            TextView a = Ui.text(this, act, 14, Ui.ACCENT);
            a.setTypeface(Ui.BOLD);
            a.setPadding(Ui.dp(this, 16), 0, 0, 0);
            a.setOnClickListener(v -> { root.removeView(mine); run.run(); });
            l.addView(a);
        }
        note = l;
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(act == null ? Ui.WRAP : Ui.FULL, Ui.WRAP, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        p.setMargins(Ui.dp(this, 16), 0, Ui.dp(this, 16), Ui.dp(this, 64));
        root.addView(l, p);
        l.announceForAccessibility(s);
        hand.postDelayed(() -> root.removeView(mine), act == null ? 2600 : 5000);
    }
    String page() {
        if (pageScript == null) pageScript = "if(typeof vzPage=='undefined'){" + Core.text(this, "page.js") + "}";
        return pageScript;
    }

    // ---- Find
    private void startFind() {
        find.setVisibility(View.VISIBLE);
        top.setVisibility(View.GONE);
        finder.setText("");
        finder.requestFocus();
        finder.postDelayed(() -> getSystemService(InputMethodManager.class).showSoftInput(finder, 0), 80);
    }
    private void endFind() {
        if (find.getVisibility() != View.VISIBLE) return;
        find.setVisibility(View.GONE);
        top.setVisibility(View.VISIBLE);
        if (front != null && front.web != null) front.web.clearMatches();
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(root.getWindowToken(), 0);
    }
    void found(int at, int all) { found.setText(finder.length() == 0 ? "" : all == 0 ? "None" : (at + 1) + " of " + all); }

    // ---- Things a page asks for
    boolean held(Tab t) {
        if (t.web == null) return false;
        WebView.HitTestResult h = t.web.getHitTestResult();
        int kind = h.getType();
        String at = h.getExtra();
        if (kind == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) {
            Message m = new Handler(Looper.getMainLooper(), x -> { linkSheet(t, x.getData().getString("url"), x.getData().getString("src")); return true; }).obtainMessage();
            t.web.requestFocusNodeHref(m);
            return true;
        }
        if (kind == WebView.HitTestResult.SRC_ANCHOR_TYPE) { linkSheet(t, at, null); return true; }
        if (kind == WebView.HitTestResult.IMAGE_TYPE) { linkSheet(t, null, at); return true; }
        return false;
    }
    private void linkSheet(Tab t, String link, String image) {
        boolean web = link != null && Core.allowed(link), pic = image != null && Core.allowed(image);
        if (!web && !pic) return;
        Sheet s = new Sheet(this, null, web ? link.length() > 160 ? link.substring(0, 160) + "…" : link : image.length() > 160 ? image.substring(0, 160) + "…" : image);
        if (web) {
            s.item(R.drawable.i_plus, "Open in new tab", null, () -> { Tab n = fresh(link, false); say("Opened in a new tab", "Show", () -> { if (all.contains(n)) select(n); }); });
            if (!secret()) s.item(R.drawable.i_mask, "Open in private tab", null, () -> hidden(link));
            s.item(R.drawable.i_copy, "Copy link", null, () -> copy(link));
            s.item(R.drawable.i_share, "Share link", null, () -> share(link));
        }
        if (pic) s.item(R.drawable.i_down, "Save picture", null, () -> picture(t, image));
        s.show();
    }
    /** A link for another app. Only with the person's yes, and only to what the app offers to browsers. */
    void outside(Tab t, String to, boolean clicked) {
        if (!clicked || t != front || barred()) return;
        Intent i;
        try { i = to.startsWith("intent:") ? Intent.parseUri(to, Intent.URI_INTENT_SCHEME) : new Intent(Intent.ACTION_VIEW, Uri.parse(to)); }
        catch (URISyntaxException e) { return; }
        String instead = i.getStringExtra("browser_fallback_url");
        String scheme = i.getScheme() == null ? "" : i.getScheme().toLowerCase(Locale.ROOT);
        if (Arrays.asList("file", "content", "javascript", "data", "android.resource").contains(scheme)) return;
        i.addCategory(Intent.CATEGORY_BROWSABLE);
        i.setComponent(null);
        i.setSelector(null);
        i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (Magnet.is(to)) { torrent(to); return; }
        new Sheet(this, "Open another app?", Core.host(t.url) + " wants to open another app on your phone.")
            .choice("Open", true, () -> {
                try { startActivity(i); }
                catch (ActivityNotFoundException | SecurityException e) {
                    if (instead != null && Core.allowed(instead)) visit(instead); else say("No app on this phone can open this", null, null);
                }
            }).choice("Stay here", false, () -> { if (instead != null && Core.allowed(instead)) visit(instead); }).careful().show();
    }
    private void torrent(String link) {
        magnet.offer(link, () -> {
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(link)).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
            catch (ActivityNotFoundException | SecurityException e) { say("There is no torrent app on this phone", null, null); }
        });
    }
    void download(Tab t, String url, String agent, String about, String type, long size) {
        // Nothing about private tabs shows on top of their lock.
        if (barred()) return;
        if (!Core.allowed(url)) { say("ViewZero can't save this kind of file yet", null, null); return; }
        String name = URLUtil.guessFileName(url, about, type);
        if (Magnet.file(name, type) && size <= Magnet.LARGEST) {
            follow(t, url, Magnet.LARGEST, (last, data) -> {
                if (barred()) return;
                // Every torrent file is a list that starts like this.
                if (data == null || data.length == 0 || data[0] != 'd') { say("The torrent file could not be loaded", null, null); return; }
                magnet.offer(data, name, () -> fetch(t, last, name, type));
            });
            return;
        }
        String big = size > 0 ? android.text.format.Formatter.formatFileSize(this, size) + " from " : "From ";
        boolean app = name.toLowerCase(Locale.ROOT).endsWith(".apk");
        new Sheet(this, "Download " + name + "?", big + Core.host(url) + (app ? "\nThis file can install an app. Only continue if you trust the site." : ""))
            .choice("Download", true, () -> fetch(t, url, name, type)).choice("Cancel", false, () -> {}).careful().show();
    }
    /**
     * The download service of Android sends the same cookies along when an address leads to another one, even to
     * another site. So ViewZero finds the last address first, and each site only gets its own cookies.
     */
    private void picture(Tab t, String image) {
        follow(t, image, 0, (last, data) -> { if (last != null) fetch(t, last, URLUtil.guessFileName(last, null, null), null); else say("The picture could not be saved", null, null); });
    }
    /** Tells the last address, or null, and with `most` above 0 also what is there. */
    private void follow(Tab t, String from, int most, java.util.function.BiConsumer<String, byte[]> done) {
        String agent = agent(t), page = t.url;
        new Thread(() -> {
            String at = from;
            byte[] data = null;
            boolean ok = false;
            try {
                for (int i = 0; i < 10 && !ok; i++) {
                    java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(at).openConnection();
                    try {
                        c.setInstanceFollowRedirects(false);
                        c.setConnectTimeout(15_000);
                        c.setReadTimeout(15_000);
                        c.setRequestProperty("User-Agent", agent);
                        String cookie = CookieManager.getInstance().getCookie(at);
                        if (cookie != null) c.setRequestProperty("Cookie", cookie);
                        if (Core.host(page).equals(Core.host(at))) c.setRequestProperty("Referer", page);
                        int code = c.getResponseCode();
                        String next = c.getHeaderField("Location");
                        if (code < 300 || code > 399) { ok = code < 400; if (ok && most > 0) data = body(c, most); }
                        else if (next == null) break;
                        else {
                            String to = new java.net.URL(new java.net.URL(at), next).toString();
                            if (!Core.allowed(to) || at.startsWith("https:") && !to.startsWith("https:")) break;
                            at = to;
                            continue;
                        }
                        break;
                    } finally { c.disconnect(); }
                }
            } catch (java.io.IOException | RuntimeException e) { /* Told below. */ }
            String last = ok ? at : null;
            byte[] got = data;
            runOnUiThread(() -> { if (!isDestroyed()) done.accept(last, got); });
        }, "follow").start();
    }
    private static byte[] body(java.net.HttpURLConnection c, int most) throws java.io.IOException {
        try (java.io.InputStream in = c.getInputStream()) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[1 << 16];
            for (int n; (n = in.read(b)) > 0; ) { out.write(b, 0, n); if (out.size() > most) throw new java.io.IOException("size"); }
            return out.toByteArray();
        }
    }
    private String agent(Tab t) { return t.web != null ? t.web.getSettings().getUserAgentString() : WebSettings.getDefaultUserAgent(this); }
    private void fetch(Tab t, String url, String name, String type) {
        try {
            DownloadManager.Request r = new DownloadManager.Request(Uri.parse(url));
            String cookie = CookieManager.getInstance().getCookie(url);
            if (cookie != null) r.addRequestHeader("Cookie", cookie);
            r.addRequestHeader("User-Agent", agent(t));
            if (Core.host(t.url).equals(Core.host(url))) r.addRequestHeader("Referer", t.url);
            if (type != null) r.setMimeType(type);
            r.setTitle(name);
            r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            r.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
            getSystemService(DownloadManager.class).enqueue(r);
            say("Downloading " + name, "Show", () -> page("downloads"));
        } catch (RuntimeException e) { say("The download could not start", null, null); }
    }

    /** A message or question of a page: 0 is a message, 1 a question, 2 asks for a text, 3 asks before leaving. */
    void speak(Tab t, String url, String text, String value, int kind, JsResult r) {
        // Only the page that the person looks at may speak, and never on top of the private tab lock.
        if (t != front || t.home || !awake || barred() || t.quiet) {
            if (kind == 3) r.confirm(); else r.cancel();
            if (t.quiet) t.hush();
            return;
        }
        String host = Core.host(url), what = text == null ? "" : text.length() > 1500 ? text.substring(0, 1500) + "…" : text;
        Runnable quiet = () -> { t.quiet = true; if (kind == 3) r.confirm(); else r.cancel(); };
        boolean many = ++t.spoken > 2;
        if (kind == 2) {
            Sheet s = vault.form(host + " asks", what, new String[]{"Your answer"}, new String[]{value == null ? "" : value}, "OK", (v, done) -> { ((JsPromptResult) r).confirm(v[0]); done.accept(null); });
            if (many) s.choice("Stop messages from this page", false, quiet);
            s.careful().otherwise(r::cancel).show();
            return;
        }
        Sheet s = kind == 3 ? new Sheet(this, "Leave this page?", "What you typed on " + host + " may not be saved.") : new Sheet(this, host + " says", what);
        s.choice(kind == 3 ? "Leave" : "OK", true, r::confirm);
        if (kind != 0) s.choice(kind == 3 ? "Stay" : "Cancel", false, r::cancel);
        if (many) s.choice("Stop messages from this page", false, quiet);
        s.careful().otherwise(r::cancel).show();
    }

    private Runnable afterAsk;
    /** The phone's own question comes after ours, once for each kind. */
    void phone(Runnable then, String... what) {
        List<String> missing = new ArrayList<>();
        for (String p : what) if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) missing.add(p);
        if (missing.isEmpty()) { then.run(); return; }
        afterAsk = then;
        requestPermissions(missing.toArray(new String[0]), ASK);
    }
    @Override public void onRequestPermissionsResult(int code, String[] names, int[] results) {
        Runnable r = afterAsk;
        afterAsk = null;
        if (r != null) r.run();
    }
    private boolean has(String p) { return checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED; }
    private Sheet asking;
    private PermissionRequest asked;
    void permit(Tab t, PermissionRequest r) {
        Map<String, String> want = new LinkedHashMap<>();
        for (String k : r.getResources()) {
            if (k.equals(PermissionRequest.RESOURCE_VIDEO_CAPTURE)) want.put("camera", k);
            if (k.equals(PermissionRequest.RESOURCE_AUDIO_CAPTURE)) want.put("microphone", k);
            if (k.equals(PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID)) want.put("protected video", k);
        }
        String from = Core.origin(r.getOrigin().toString());
        if (from == null || want.isEmpty() || t != front || barred()) { r.deny(); return; }
        ask(from, new ArrayList<>(want.keySet()), s -> { asking = s; asked = r; }, ok -> {
            if (asked == r) { asked = null; asking = null; }
            if (!ok) { r.deny(); return; }
            List<String> need = new ArrayList<>();
            if (want.containsKey("camera")) need.add(Manifest.permission.CAMERA);
            if (want.containsKey("microphone")) need.add(Manifest.permission.RECORD_AUDIO);
            phone(() -> {
                List<String> give = new ArrayList<>();
                if (want.containsKey("camera") && has(Manifest.permission.CAMERA)) give.add(want.get("camera"));
                if (want.containsKey("microphone") && has(Manifest.permission.RECORD_AUDIO)) give.add(want.get("microphone"));
                if (want.containsKey("protected video")) give.add(want.get("protected video"));
                if (give.size() < want.size()) r.deny(); else r.grant(give.toArray(new String[0]));
            }, need.toArray(new String[0]));
        });
    }
    void unpermit(PermissionRequest r) { if (asked == r && asking != null) asking.close(); }
    void place(Tab t, String from, GeolocationPermissions.Callback c) {
        String site = Core.origin(from);
        if (site == null || t != front || barred()) { c.invoke(from, false, false); return; }
        ask(site, Collections.singletonList("location"), s -> {}, ok -> {
            if (!ok) { c.invoke(from, false, false); return; }
            phone(() -> c.invoke(from, has(Manifest.permission.ACCESS_COARSE_LOCATION) || has(Manifest.permission.ACCESS_FINE_LOCATION), false), Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION);
        });
    }
    private void ask(String site, List<String> kinds, Consumer<Sheet> shown, Consumer<Boolean> done) {
        boolean known = true;
        for (String k : kinds) {
            Boolean b = store.choice(site, k);
            if (b != null && !b) { done.accept(false); return; }
            known &= b != null;
        }
        if (known) { done.accept(true); return; }
        boolean video = kinds.contains("protected video");
        String what = video ? "play protected video" : "use your " + String.join(" and ", kinds);
        Sheet s = new Sheet(this, "Allow " + Core.host(site) + " to " + what + "?", video ? "The site gets a number that belongs to this phone, to check its licence." : "You can change this later by tapping the lock beside the address.");
        Consumer<Boolean[]> pick = a -> { for (String k : kinds) store.choose(site, k, a[0], a[1]); done.accept(a[0]); };
        s.choice("Allow", true, () -> pick.accept(new Boolean[]{true, true}));
        s.choice("Only this time", false, () -> pick.accept(new Boolean[]{true, false}));
        s.choice("Block", false, () -> pick.accept(new Boolean[]{false, true}));
        s.careful().otherwise(() -> done.accept(false)).show();
        shown.accept(s);
    }
    private ValueCallback<Uri[]> files;
    boolean choose(ValueCallback<Uri[]> c, WebChromeClient.FileChooserParams p) {
        if (files != null) files.onReceiveValue(null);
        files = c;
        Intent i = p.createIntent();
        if (p.getMode() == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try { startActivityForResult(i, FILE); } catch (ActivityNotFoundException e) { files = null; return false; }
        return true;
    }
    @Override protected void onActivityResult(int code, int result, Intent i) {
        if (code == Vault.SAVE || code == Vault.OPEN) vault.picked(code, result == RESULT_OK && i != null ? i.getData() : null);
        if (code == FILE && files != null) {
            Uri[] out = null;
            if (result == RESULT_OK && i != null) {
                ClipData c = i.getClipData();
                if (c != null) { out = new Uri[c.getItemCount()]; for (int n = 0; n < out.length; n++) out[n] = c.getItemAt(n).getUri(); }
                else if (i.getData() != null) out = new Uri[]{i.getData()};
                // Only what the chooser gave, never ViewZero's own files.
                if (out != null) for (Uri u : out) if (!"content".equals(u.getScheme())) { out = null; break; }
            }
            files.onReceiveValue(out);
            files = null;
        }
        if (page != null) page.refresh();
    }
    void beDefault() {
        RoleManager r = getSystemService(RoleManager.class);
        if (r.isRoleHeld(RoleManager.ROLE_BROWSER)) { say("ViewZero is your default browser", null, null); return; }
        try { startActivityForResult(r.createRequestRoleIntent(RoleManager.ROLE_BROWSER), ROLE); }
        catch (ActivityNotFoundException e) { startActivity(new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)); }
    }
    void full(View v, WebChromeClient.CustomViewCallback c) {
        if (whole != null) {
            root.removeView(whole);
            whole = null;
            if (wholeDone != null) wholeDone.onCustomViewHidden();
        }
        whole = v;
        wholeDone = c;
        if (v != null) {
            v.setBackgroundColor(0xff000000);
            root.addView(v, new FrameLayout.LayoutParams(Ui.FULL, Ui.FULL));
            // Otherwise a page could draw an address bar of its own unnoticed.
            say(Core.host(front.url) + " fills the screen. Go back to leave.", null, null);
        }
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController k = getWindow().getInsetsController();
            k.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            if (v != null) k.hide(WindowInsets.Type.systemBars()); else k.show(WindowInsets.Type.systemBars());
        } else getWindow().getDecorView().setSystemUiVisibility(v == null ? 0 : View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        root.requestApplyInsets();
    }

    // ---- The line at the bottom: a login that fits, or a language that can be translated
    boolean awake;
    private LinearLayout strip;
    private String striped = "";
    private final Set<String> ignored = new HashSet<>();
    void vaultChanged() { striped = ""; stripe(); if (page != null) page.refresh(); }
    void keys(View v) { getSystemService(InputMethodManager.class).showSoftInput(v, 0); }
    void stripe() {
        Tab t = front;
        if (t == null || strip == null) return;
        String text = null, act = null;
        int icon = R.drawable.i_key;
        Runnable run = null, no = () -> { t.form.hidden = true; stripe(); };
        boolean shown = !t.home && t.fault == null && !t.covered && t.web != null;
        Tab.Form f = t.form;
        Translate.Job j = t.job;
        String key = !shown ? "" : t.id + f.site + f.kind + f.enter + f.fresh + f.hidden + vault.open() + j.state + j.percent + t.language + t.url.hashCode() + ignored.size();
        if (key.equals(striped)) return;
        striped = key;
        if (shown && f.kind > 0 && !f.hidden && vault.exists() && store.on("recommend")) {
            String site = f.site;
            if (f.kind == 2 && f.fresh) {
                text = "New password here?"; act = "Suggest";
                run = () -> { f.hidden = true; vault.fill(t, site, "", Core.vaultSuggest(), true); stripe(); };
            } else if (f.enter && !vault.open()) {
                text = "Log in with a saved password?"; act = "Unlock";
                run = () -> vault.unlock(() -> { List<Vault.Entry> l = vault.at(site); if (l.size() == 1 && front == t && t.form.site.equals(site)) { f.hidden = true; vault.fill(t, site, l.get(0).user, l.get(0).pass, false); } else if (l.isEmpty()) say("Nothing is saved for this site yet", null, null); stripe(); });
            } else if (f.enter) {
                List<Vault.Entry> l = vault.at(site);
                if (l.size() == 1) { text = "Log in as " + l.get(0).name() + "?"; act = "Fill in"; run = () -> { f.hidden = true; vault.fill(t, site, l.get(0).user, l.get(0).pass, false); stripe(); }; }
                else if (l.size() > 1) { text = "Log in with a saved account?"; act = "Choose"; run = () -> vault.choose(t); }
            }
        }
        if (shown && text == null) {
            icon = R.drawable.i_lang;
            String mine = translate.mine();
            if (j.state == Translate.State.GETTING) { text = "Downloading the language: " + j.percent + "%"; act = "Stop"; run = () -> translate.stop(t); no = null; }
            else if (j.state == Translate.State.WORKING) { text = "Translating into " + Translate.name(j.to); act = "Original"; run = () -> translate.stop(t); no = null; }
            else if (j.state == Translate.State.FAILED) { text = j.why; act = "Try again"; run = () -> translate.start(t, j.from, j.to); no = () -> translate.stop(t); }
            else if (j.state == Translate.State.IDLE && store.on("translate") && !t.language.isEmpty() && !t.language.equals(mine) && !ignored.contains(t.language) && !("," + store.text("tr_never") + ",").contains("," + t.language + ",")) {
                String from = t.language;
                text = "Translate from " + Translate.name(from) + "?"; act = "Translate"; run = () -> translate.ask(t);
                no = () -> { ignored.add(from); say("Not again until ViewZero closes", "Never for " + Translate.name(from), () -> store.set("tr_never", store.text("tr_never") + "," + from)); stripe(); };
            }
        }
        strip.removeAllViews();
        strip.setVisibility(text == null ? View.GONE : View.VISIBLE);
        if (text == null) return;
        Runnable yes = run, off = no;
        strip.addView(Ui.icon(this, icon, Ui.ACCENT), Ui.size(Ui.dp(this, 22), Ui.dp(this, 22)));
        TextView w = Ui.text(this, text, 14, Ui.WHITE);
        w.setMaxLines(2);
        w.setEllipsize(TextUtils.TruncateAt.END);
        strip.addView(w, Ui.gap(Ui.rest(), this, 12, 0, 8, 0));
        TextView b = Ui.text(this, act, 14, Ui.WHITE);
        b.setTypeface(Ui.BOLD);
        b.setBackground(Ui.press(this, Ui.round(this, Ui.TONE, 11), 11));
        b.setPadding(Ui.dp(this, 14), Ui.dp(this, 9), Ui.dp(this, 14), Ui.dp(this, 9));
        b.setOnClickListener(v -> yes.run());
        strip.addView(b);
        if (off != null) strip.addView(Ui.button(this, R.drawable.i_close, "Close", v -> off.run()), Ui.size(Ui.dp(this, 42), Ui.dp(this, 42)));
    }

    // ---- Recording
    private Record film;
    private TextView clock;
    /** True while passwords are on the screen. */
    boolean hiding() { return page != null && page.vault() || !sheets.isEmpty(); }
    private void record() {
        if (film != null) { film.stop(); return; }
        int[] at = new int[2];
        middle.getLocationInWindow(at);
        try { film = new Record(this, new Rect(at[0], at[1], at[0] + middle.getWidth(), at[1] + middle.getHeight()), this::filmed); }
        catch (java.io.IOException e) { say("This phone could not start a recording", null, null); return; }
        clock.setVisibility(View.VISIBLE);
        second();
    }
    private void second() {
        if (film == null) return;
        long s = (SystemClock.elapsedRealtime() - film.began) / 1000;
        clock.setText(String.format(Locale.ROOT, "■ %d:%02d", s / 60, s % 60));
        hand.postDelayed(this::second, 1000);
    }
    private void filmed(Uri u) {
        film = null;
        clock.setVisibility(View.GONE);
        say(u == null ? "The recording could not be saved" : "Recording saved in Movies", u == null ? null : "Open", () -> {
            try { startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(u, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)); }
            catch (ActivityNotFoundException e) { say("No app on this phone can open videos", null, null); }
        });
    }
    /** Keeps screenshots and recordings by the phone and by other apps out. ViewZero's own still work. */
    void guard() {
        if (store.on("guard")) getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE); else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }

    // ---- Screenshot
    private void shot() {
        int[] at = new int[2];
        middle.getLocationInWindow(at);
        if (middle.getWidth() == 0) return;
        Bitmap b = Bitmap.createBitmap(middle.getWidth(), middle.getHeight(), Bitmap.Config.ARGB_8888);
        PixelCopy.request(getWindow(), new Rect(at[0], at[1], at[0] + b.getWidth(), at[1] + b.getHeight()), b, r -> {
            if (r != PixelCopy.SUCCESS) { say("The screenshot could not be taken", null, null); return; }
            Core.WORK.execute(() -> {
                ContentValues v = new ContentValues();
                v.put(MediaStore.Images.Media.DISPLAY_NAME, "ViewZero " + new SimpleDateFormat("yyyy-MM-dd HH-mm-ss", Locale.ROOT).format(new Date()) + ".png");
                v.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
                v.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/ViewZero");
                v.put(MediaStore.Images.Media.IS_PENDING, 1);
                Uri u = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
                boolean ok = false;
                if (u != null) try (OutputStream o = getContentResolver().openOutputStream(u)) { ok = b.compress(Bitmap.CompressFormat.PNG, 100, o); } catch (Exception e) { /* Told below. */ }
                if (ok) { v.clear(); v.put(MediaStore.Images.Media.IS_PENDING, 0); getContentResolver().update(u, v, null, null); }
                else if (u != null) getContentResolver().delete(u, null, null);
                boolean saved = ok;
                runOnUiThread(() -> say(saved ? "Screenshot saved in Pictures" : "The screenshot could not be saved", saved ? "Open" : null, () -> {
                    try { startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(u, "image/png").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)); }
                    catch (ActivityNotFoundException e) { say("No app on this phone can open pictures", null, null); }
                }));
            });
        }, hand);
    }
}
