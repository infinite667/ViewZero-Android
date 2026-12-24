package io.github.infinite667.viewzero;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.net.http.SslError;
import android.os.*;
import android.view.*;
import android.view.inputmethod.*;
import android.webkit.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.*;

/** One tab. Its web view exists only while it is in use, and comes back when it is needed. */
@SuppressLint("SetJavaScriptEnabled")
final class Tab {
    private static int next = 1;
    /** Sites where the person turned the Shield off, until ViewZero closes. */
    static final Set<String> EXEMPT = Collections.synchronizedSet(new HashSet<>());
    enum Fault { INSECURE, UNTRUSTED, NOT_FOUND, FAILED, STOPPED }

    final Main main;
    final int id = next++;
    WebView web;
    private Bundle saved;
    String url = "";
    /** The page that requests belong to. The engine asks about them on threads of its own. */
    private volatile String page = "";
    String title = "";
    Bitmap icon;
    /** How the page looked last, and which page that was. */
    Bitmap shot;
    String shotOf = "";
    boolean home = true, loading, readable, reading, desktop, untrusted;
    /** The new address was chosen but its page is not there yet, so the old one stays hidden. */
    boolean covered;
    private Early early;
    /** The web view holds the error page of Android, which nobody should see. */
    private boolean broken;
    private boolean arriving;
    String language = "";
    int progress;
    long used = SystemClock.elapsedRealtime();
    Fault fault;
    String faultUrl;
    /** The page that opened this tab, until this tab has shown that it is not an advert. */
    String opener;
    Tab parent;
    final AtomicInteger blocked = new AtomicInteger();
    private volatile boolean shielded = true;
    private int visit;
    private final Set<String> seen = new HashSet<>();

    Tab(Main main) { this.main = main; }

    String name() {
        if (home) return "New tab";
        return !title.isEmpty() ? title : Ui.plain(url);
    }
    /** Which screen this tab shows, so that an old picture is not taken for a new page. */
    String place() { return home ? "" : url; }
    boolean shielded() { return shielded; }
    private void look(String page) {
        shielded = main.store.on("shield") && !EXEMPT.contains(Core.host(page));
    }

    // ---- Opening pages
    /** The person chose this address. */
    void open(String to) {
        Core.clear(id);
        spoken = 0;
        quiet = false;
        go(to);
    }
    void go(String to) {
        home = false;
        if (!Core.allowed(to)) return;
        String step = main.store.on("secure_first") ? Core.step(id, to) : null;
        if (step != null && step.isEmpty()) { fail(Fault.INSECURE, to); return; }
        String real = step == null ? to : step;
        fault = null;
        url = real;
        if (web == null) { web = make(); main.attach(this); if (saved != null) web.restoreState(saved); saved = null; }
        renew();
        used = SystemClock.elapsedRealtime();
        // The part after # only moves on the same page.
        covered = broken || !same(web.getUrl(), real);
        arriving = false;
        loading = true;
        progress = 5;
        web.loadUrl(real);
        main.changed(this);
    }
    private static boolean same(String a, String b) {
        return a != null && b.indexOf('#') > 0 && a.split("#")[0].equals(b.split("#")[0]);
    }
    void uncover() {
        if (!covered || broken) return;
        covered = false;
        main.changed(this);
    }
    /** The person goes back or forward from a message. */
    void leaving() {
        fault = null;
        if (!broken) return;
        covered = loading = true;
        arriving = false;
    }
    void halt() {
        web.stopLoading();
        loading = false;
        if (broken) fail(Fault.FAILED, url); else { covered = false; main.changed(this); }
    }
    /** Gets the engine ready while the first screen is shown, so that the first page opens sooner. */
    void warm() { if (web == null && home && url.isEmpty() && saved == null) web = make(); }
    /** A web view for this tab, with the page that it showed before. */
    WebView wake() {
        used = SystemClock.elapsedRealtime();
        if (web != null) return web;
        web = make();
        main.attach(this);
        if (saved != null && web.restoreState(saved) != null) saved = null;
        else if (!url.isEmpty() && !home) { saved = null; web.loadUrl(url); }
        return web;
    }
    /** Frees the memory of the page. */
    void sleep() {
        if (web == null) return;
        Bundle b = new Bundle();
        saved = web.saveState(b) != null ? b : null;
        drop();
    }
    void drop() {
        if (web == null) return;
        WebView w = web;
        broken = false;
        web = null;
        early = null;
        loading = reading = readable = false;
        form = new Form();
        typedPass = null;
        job.run++;
        job.state = Translate.State.IDLE;
        visit++;
        main.detach(w);
        w.stopLoading();
        w.setWebChromeClient(null);
        w.setWebViewClient(new WebViewClient());
        w.destroy();
    }
    void close() {
        shot = null;
        drop();
        Core.clear(id);
        Core.failed(id);
    }
    void retry() {
        Fault f = fault;
        String to = faultUrl;
        fault = null;
        if (f == Fault.STOPPED || to == null) { if (web == null) wake(); else web.reload(); } else open(to);
        main.changed(this);
    }
    void trust() {
        String to = faultUrl;
        fault = null;
        Core.accept(to);
        open(to);
    }
    private void fail(Fault f, String at) {
        covered = false;
        fault = f;
        faultUrl = at;
        loading = false;
        url = at;
        main.changed(this);
    }

    // ---- The web view
    private WebView make() {
        main.workers();
        WebView w = new Web(main);
        w.setBackgroundColor(0xffffffff);
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(main.store.on("scripts"));
        s.setDomStorageEnabled(true);
        s.setSupportMultipleWindows(true);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setMediaPlaybackRequiresUserGesture(true);
        agent(s);
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, false);
        w.setWebViewClient(new Client());
        w.setWebChromeClient(new Chrome());
        w.setDownloadListener((u, agent, about, type, size) -> {
            page = url;
            look(url);
            loading = false;
            uncover();
            main.download(this, u, agent, about, type, size);
            // A tab that was only opened for this file.
            if (opener != null || w.copyBackForwardList().getSize() == 0) main.discard(this); else main.changed(this);
        });
        if (main.vault.exists()) w.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        w.setOnTouchListener((v, e) -> {
            // Before the page hears about it, so that what was typed is not lost when a button sends it.
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN && form.kind > 0) scan();
            if (e.getActionMasked() == MotionEvent.ACTION_UP) v.postDelayed(this::scan, 600);
            return false;
        });
        w.setOnLongClickListener(v -> main.held(this));
        w.setFindListener((at, all, done) -> main.found(at, all));
        early = Early.in(this, w);
        return w;
    }
    /** The usual name of this engine, without the words that mark a page inside another app. */
    private void agent(WebSettings s) {
        String a = WebSettings.getDefaultUserAgent(main).replace("; wv)", ")").replaceFirst("Version/\\d+\\.\\d+ ", "");
        if (desktop) a = a.replaceFirst("\\(Linux; Android [^)]*\\)", "(X11; Linux x86_64)").replace(" Mobile ", " ");
        s.setUserAgentString(a);
    }
    void desktop(boolean on) {
        desktop = on;
        if (web == null) return;
        agent(web.getSettings());
        web.reload();
    }
    void run(String code, ValueCallback<String> done) {
        if (web == null) return;
        int at = visit;
        web.evaluateJavascript(code, v -> { if (at == visit && web != null && done != null) done.onReceiveValue(v); });
    }

    private final class Client extends WebViewClient {
        @Override public boolean shouldOverrideUrlLoading(WebView w, WebResourceRequest r) {
            String to = r.getUrl().toString();
            boolean web = to.regionMatches(true, 0, "http://", 0, 7) || to.regionMatches(true, 0, "https://", 0, 8);
            if (!r.isForMainFrame()) return !web && !to.startsWith("about:") && !to.startsWith("blob:") && !to.startsWith("data:");
            if (unwanted(to)) return true;
            if (to.startsWith("about:") || to.startsWith("blob:")) return false;
            if (!web) {
                uncover();
                main.outside(Tab.this, to, r.hasGesture());
                return true;
            }
            if (!Core.allowed(to)) return true;
            if (Core.advert(id, r.hasGesture(), to)) {
                count(to);
                main.say("Stopped an advert that wanted to take over this tab", null, null);
                return true;
            }
            welcome();
            String step = main.store.on("secure_first") ? Core.step(id, to) : null;
            if (step == null) return false;
            if (step.isEmpty()) fail(Fault.INSECURE, to); else w.loadUrl(step);
            return true;
        }
        @Override public WebResourceResponse shouldInterceptRequest(WebView w, WebResourceRequest r) {
            String to = r.getUrl().toString();
            if (r.isForMainFrame()) {
                page = to;
                look(to);
                // Here and not when the page starts, because its first requests can come before that.
                blocked.set(0);
                return null;
            }
            if (!shielded || !to.startsWith("http")) return null;
            String kind = kind(r);
            if (!Core.unwanted(to, page, kind)) return null;
            count(to);
            return no(kind.equals("subdocument"));
        }
        @Override public void onPageStarted(WebView w, String at, Bitmap b) {
            if (unwanted(at)) { w.stopLoading(); return; }
            if (at.startsWith("http")) {
                String step = main.store.on("secure_first") ? Core.step(id, at) : null;
                if (step != null) {
                    w.stopLoading();
                    if (step.isEmpty()) fail(Fault.INSECURE, at); else w.loadUrl(step);
                    return;
                }
                welcome();
            }
            arriving = true;
            visit++;
            url = page = at;
            look(at);
            icon = null;
            title = "";
            fault = null;
            untrusted = reading = readable = false;
            form = new Form();
            language = "";
            loading = true;
            seen.clear();
            main.changed(Tab.this);
        }
        @Override public void onPageCommitVisible(WebView w, String at) {
            // A secure page arrived, so there is nothing to go back to.
            if (fault == null && at.startsWith("https://")) Core.arrived(id, at);
            if (fault == null) broken = false;
            if (arriving) uncover();
            hide(false);
        }
        @Override public void doUpdateVisitedHistory(WebView w, String at, boolean again) {
            if (!at.equals(url) && at.startsWith("http")) { url = at; readable = false; main.changed(Tab.this); }
            if (!again && fault == null && Core.allowed(at)) main.store.visit(at, w.getTitle() == null || w.getTitle().isEmpty() ? Ui.plain(at) : w.getTitle());
        }
        @Override public void onPageFinished(WebView w, String at) {
            if (covered && !arriving) return;
            if (fault == null) broken = false;
            covered = false;
            loading = false;
            main.changed(Tab.this);
            if (fault != null) return;
            // Many adverts arrive after the page itself, so look for them a few more times.
            hide(false);
            int now = visit;
            for (int wait : new int[]{600, 2000, 5000, 12000})
                w.postDelayed(() -> { if (now == visit && web == w && main.front() == Tab.this) hide(true); }, wait);
            w.postDelayed(() -> { if (now == visit && web == w) facts(); }, 700);
            w.postDelayed(() -> { if (now == visit && web == w && main.front() == Tab.this) main.snap(null); }, 1000);
            for (int wait : new int[]{300, 1500, 4000}) w.postDelayed(() -> { if (now == visit && web == w) scan(); }, wait);
        }
        @Override public void onReceivedError(WebView w, WebResourceRequest r, WebResourceError e) {
            if (!r.isForMainFrame() || fault != null) return;
            String why = String.valueOf(e.getDescription());
            if (why.contains("ERR_ABORTED") || why.contains("ERR_BLOCKED_BY_CLIENT")) { if (r.getUrl().toString().equals(url)) uncover(); return; }
            broken = true;
            String plain = Core.failed(id);
            if (plain != null) fail(Fault.INSECURE, plain);
            else fail(e.getErrorCode() == ERROR_HOST_LOOKUP ? Fault.NOT_FOUND : Fault.FAILED, r.getUrl().toString());
        }
        @Override public void onReceivedSslError(WebView w, SslErrorHandler h, SslError e) {
            h.cancel();
            String at = e.getUrl();
            if (fault != null || at == null || !Core.host(at).equals(Core.host(url)) || !loading && !at.equals(url)) return;
            String plain = Core.failed(id);
            if (plain != null) fail(Fault.INSECURE, plain); else { untrusted = true; fail(Fault.UNTRUSTED, at); }
        }
        @Override public boolean onRenderProcessGone(WebView w, RenderProcessGoneDetail d) {
            if (web == w) {
                boolean front = main.front() == Tab.this;
                saved = null;
                drop();
                if (front && !home) fail(Fault.STOPPED, url);
            }
            return true;
        }
    }
    /** What a request is for. Android only tells what it accepts. */
    private static String kind(WebResourceRequest r) {
        String accept = "";
        for (Map.Entry<String, String> h : r.getRequestHeaders().entrySet()) if (h.getKey().equalsIgnoreCase("Accept")) accept = h.getValue();
        if (accept.startsWith("text/html")) return "subdocument";
        if (accept.startsWith("text/css")) return "stylesheet";
        if (accept.startsWith("image/")) return "image";
        String p = String.valueOf(r.getUrl().getPath()).toLowerCase(Locale.ROOT);
        if (p.endsWith(".js") || p.endsWith(".mjs")) return "script";
        if (p.endsWith(".woff2") || p.endsWith(".woff") || p.endsWith(".ttf")) return "font";
        if (p.endsWith(".mp4") || p.endsWith(".webm") || p.endsWith(".mp3") || p.endsWith(".m4a")) return "media";
        return r.getMethod().equals("POST") ? "xhr" : "?";
    }
    /**
     * The answer to a blocked request. A page can take any answer, even a refusal, as a sign that the request went out,
     * so it fails like a lost connection. A frame gets an empty page instead, because a failure would draw an error in it.
     */
    static WebResourceResponse no(boolean frame) {
        InputStream in = frame ? new ByteArrayInputStream(new byte[0]) : new InputStream() {
            @Override public int read() throws IOException { throw new IOException("Blocked"); }
            @Override public int available() throws IOException { throw new IOException("Blocked"); }
        };
        return new WebResourceResponse("text/plain", "utf-8", 403, "Blocked", Collections.singletonMap("Cache-Control", "no-store"), in);
    }
    private void count(String what) {
        blocked.incrementAndGet();
        main.counted(this);
    }
    /** A new tab that a page opened: true when it is an advert, which closes it. */
    private boolean unwanted(String to) {
        if (opener == null || !to.startsWith("http")) return false;
        if (!shieldedAt(opener) || !Core.popup(to, opener)) return false;
        if (parent != null) parent.count(to);
        main.discard(this);
        main.say("Blocked a pop-up", null, null);
        return true;
    }
    private boolean shieldedAt(String page) { return main.store.on("shield") && !EXEMPT.contains(Core.host(page)); }
    private void welcome() {
        if (opener == null) return;
        opener = null;
        home = false;
        main.select(this);
    }

    /** The Shield or a setting changed. Counts from the next page. */
    void renew() { if (early != null) early.renew(); }
    /** For phones whose web engine cannot run Early. */
    /** Hides the empty places of adverts. The page only gets rules that hide, never code from a list. */
    private void hide(boolean again) {
        if (early != null || !shielded || web == null || !url.startsWith("http")) return;
        String page = url;
        run(("(()=>{const c=new Set,i=new Set,l=document.getElementsByTagName('*'),t=l.length;for(let n=0;n<t&&n<2400;n++){const e=l[LATE?t-1-n:n];if(c.size+i.size>=1500)break;"
            + "if(e.id&&e.id.length<90)i.add(e.id);for(const a of e.classList){if(a.length<90)c.add(a);if(c.size>1500)break}}return [[...c],[...i]]})()").replace("LATE", again ? "1" : "0"), v -> {
            StringBuilder[] names = {new StringBuilder(), new StringBuilder()};
            boolean fresh = false;
            try {
                JSONArray a = new JSONArray(v);
                for (int k = 0; k < 2; k++) for (int n = 0; n < a.getJSONArray(k).length(); n++) {
                    String s = a.getJSONArray(k).getString(n);
                    if (s.indexOf(' ') < 0 && seen.size() < 20000 && seen.add(k + s)) { names[k].append(s).append(' '); fresh = true; }
                }
            } catch (JSONException e) { return; }
            if (again && !fresh) return;
            int at = visit;
            Core.WORK.execute(() -> {
                String found = Core.hide(page, names[0].toString(), names[1].toString());
                if (!found.isEmpty()) main.runOnUiThread(() -> {
                    if (at != visit || web == null) return;
                    JSONArray rules = new JSONArray();
                    for (String s : found.split("\n")) if (seen.add("s" + s)) rules.put(s);
                    if (rules.length() > 0) run("(()=>{if(location.hostname.replace(/\\.$/,'')!==" + JSONObject.quote(Core.host(page)) + ")return;const s=document.createElement('style');(document.head||document.documentElement).append(s);for(const rule of "
                        + rules + ")try{s.sheet.insertRule(rule+'{display:none!important}')}catch{}})()", null);
                });
            });
        });
    }

    // ---- Login forms
    /** Looks at a login form just before Enter sends it, so that the last letters are not missed. */
    private final class Web extends WebView {
        Web(Context c) { super(c); }
        @Override public boolean dispatchKeyEvent(KeyEvent e) {
            if (e.getKeyCode() == KeyEvent.KEYCODE_ENTER && form.kind > 0) {
                if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) scan();
                postDelayed(() -> super.dispatchKeyEvent(e), 60);
                return true;
            }
            return super.dispatchKeyEvent(e);
        }
        @Override public InputConnection onCreateInputConnection(EditorInfo i) {
            InputConnection c = super.onCreateInputConnection(i);
            // What is typed in private tabs should not turn up in the suggestions of the keyboard.
            if (main.secret()) i.imeOptions |= EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING;
            return c == null ? null : new InputConnectionWrapper(c, false) {
                @Override public boolean performEditorAction(int action) {
                    if (form.kind == 0) return super.performEditorAction(action);
                    main.hand.post(Tab.this::scan);
                    main.hand.postDelayed(() -> super.performEditorAction(action), 60);
                    return true;
                }
            };
        }
    }
    /** What the page in front asks for: 2 has a password field, 1 only a name. */
    static final class Form { String site = ""; int kind; boolean enter, fresh, hidden; }
    Form form = new Form();
    final Translate.Job job = new Translate.Job();
    private String lastSite = "", lastUser = "", typedSite, typedUser, typedPass;
    private long typedAt;
    private int typedIn, gone;
    private boolean looking;
    private void scan() {
        if (web == null || fault != null || home || covered || main.front() != this || !main.vault.exists() || !url.startsWith("http")) return;
        run(main.vault.script("null", false), v -> {
            JSONObject o;
            try { o = new JSONObject(v); } catch (JSONException e) { return; }
            String site = o.optString("o"), user = o.optString("u"), pass = o.optString("p");
            // Passwords belong only to encrypted pages, and to pages from this phone.
            if (Core.origin(site) == null) return;
            int kind = o.optInt("f");
            boolean enter = o.optBoolean("s"), fresh = o.optBoolean("n");
            if (kind != form.kind || enter != form.enter || fresh != form.fresh || !site.equals(form.site)) {
                form.kind = kind; form.enter = enter; form.fresh = fresh; form.site = site;
                main.stripe();
            }
            if (kind == 1 && !user.isEmpty()) { lastSite = site; lastUser = user; }
            if (kind == 2 && !pass.isEmpty()) {
                typedSite = site;
                typedUser = user.isEmpty() && site.equals(lastSite) ? lastUser : user;
                typedPass = pass;
                typedAt = SystemClock.elapsedRealtime();
                typedIn = visit;
                gone = 0;
            } else if (typedPass != null) {
                if (SystemClock.elapsedRealtime() - typedAt > 90_000 || kind == 2 && typedIn != visit && !loading) typedPass = null;
                // The form went away, so the site most likely accepted it.
                else if (kind == 2 || loading) gone = 0;
                else if (++gone > 3) { String p = typedPass; typedPass = null; main.vault.offer(typedSite, typedUser, p); }
            }
            if ((kind > 0 || typedPass != null) && !looking) { looking = true; main.hand.postDelayed(this::again, typedPass != null ? 300 : 600); }
        });
    }
    private void again() {
        looking = false;
        if (main.awake) scan();
    }

    // ---- Reading mode
    private void facts() {
        if (web == null || !url.startsWith("http") || main.front() != this) return;
        run(main.page() + "\n;vzPage.look()", v -> {
            try { JSONObject o = new JSONObject(v); readable = o.optBoolean("read"); language = Translate.norm(o.optString("lang")); } catch (JSONException e) { return; }
            main.translate.seen(this);
            main.changed(this);
        });
    }
    void read() {
        int size = main.store.number("read_size", 19), theme = main.store.number("read_theme", 0);
        String show = "(()=>{const on=vzPage.read(" + size + "," + theme + ");vzLast=null;if(on){const l=()=>vzPage.heard().then(v=>{vzLast=v;if(v.open)l()});l()}return on})()";
        run(main.page() + "\n;var vzLast;" + (reading ? "" : Core.text(main, "article.js")) + "\n;" + show, v -> {
            boolean on = "true".equals(v);
            if (!on && !reading) main.say("There is no article on this page to read", null, null);
            reading = on;
            main.changed(this);
        });
    }
    /** Closes the reading view. `none` runs when it was closed already. */
    void unread(Runnable none) {
        run("(()=>{const l=typeof vzLast=='undefined'?null:vzLast,o=vzPage.look().open;if(o)vzPage.read(0,0);return{o,l}})()", v -> {
            reading = false;
            try {
                JSONObject a = new JSONObject(v), l = a.optJSONObject("l");
                if (l != null && l.has("size")) {
                    main.store.set("read_size", Math.max(14, Math.min(32, l.optInt("size", 19))));
                    main.store.set("read_theme", Math.max(0, Math.min(2, l.optInt("theme"))));
                }
                if (!a.optBoolean("o")) none.run();
            } catch (JSONException e) { none.run(); }
            main.changed(this);
        });
    }

    /** How often this page spoke up, and whether the person had enough of it. */
    int spoken;
    boolean quiet;
    private int hushed;
    private long hushedAt;
    /** A page that goes on forever would stop all the others too, so it ends. */
    void hush() {
        long now = SystemClock.elapsedRealtime();
        if (now - hushedAt > 3000) { hushedAt = now; hushed = 0; }
        if (++hushed < 60 || web == null) return;
        hushed = 0;
        WebViewRenderProcess p = web.getWebViewRenderProcess();
        if (p != null) p.terminate();
    }

    private final class Chrome extends WebChromeClient {
        @Override public boolean onJsAlert(WebView w, String at, String text, JsResult r) { main.speak(Tab.this, at, text, null, 0, r); return true; }
        @Override public boolean onJsConfirm(WebView w, String at, String text, JsResult r) { main.speak(Tab.this, at, text, null, 1, r); return true; }
        @Override public boolean onJsPrompt(WebView w, String at, String text, String value, JsPromptResult r) { main.speak(Tab.this, at, text, value, 2, r); return true; }
        @Override public boolean onJsBeforeUnload(WebView w, String at, String text, JsResult r) { main.speak(Tab.this, at, text, null, 3, r); return true; }
        @Override public void onProgressChanged(WebView w, int n) { progress = n; main.progress(Tab.this); }
        @Override public void onReceivedTitle(WebView w, String t) {
            if (fault != null || t == null) return;
            title = t.startsWith("http://") || t.startsWith("https://") ? "" : t;
            if (!title.isEmpty() && url.equals(w.getUrl())) main.store.rename(url, title);
            main.changed(Tab.this);
        }
        @Override public void onReceivedIcon(WebView w, Bitmap b) { icon = b; }
        @Override public boolean onCreateWindow(WebView w, boolean dialog, boolean gesture, Message m) {
            if (!gesture) {
                count("");
                main.say("Blocked a pop-up", null, null);
                return false;
            }
            Tab t = new Tab(main);
            t.opener = url;
            t.parent = Tab.this;
            t.home = false;
            t.web = t.make();
            Core.opened(id, url);
            ((WebView.WebViewTransport) m.obj).setWebView(t.web);
            m.sendToTarget();
            main.waiting.add(t);
            // An empty window that the page fills itself has no address to judge.
            w.postDelayed(() -> { if (t.opener != null && main.waiting.contains(t)) { t.url = "about:blank"; t.welcome(); } }, 2500);
            return true;
        }
        @Override public void onCloseWindow(WebView w) { main.discard(Tab.this); }
        @Override public void onPermissionRequest(PermissionRequest r) { main.permit(Tab.this, r); }
        @Override public void onPermissionRequestCanceled(PermissionRequest r) { main.unpermit(r); }
        @Override public void onGeolocationPermissionsShowPrompt(String from, GeolocationPermissions.Callback c) { main.place(Tab.this, from, c); }
        @Override public boolean onShowFileChooser(WebView w, ValueCallback<Uri[]> c, FileChooserParams p) { return main.choose(c, p); }
        @Override public void onShowCustomView(View v, CustomViewCallback c) { main.full(v, c); }
        @Override public void onHideCustomView() { main.full(null, null); }
        @Override public Bitmap getDefaultVideoPoster() { return Bitmap.createBitmap(1, 1, Bitmap.Config.ALPHA_8); }
    }
}
