package io.github.infinite667.viewzero;

import android.annotation.SuppressLint;
import android.os.SystemClock;
import android.webkit.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.*;
import org.json.*;

/** Translates pages on the phone itself, with the engine and the languages of Mozilla. No text is sent to anyone. */
final class Translate {
    enum State { IDLE, GETTING, WORKING, DONE, FAILED }
    /** The translation of one tab. */
    static final class Job { State state = State.IDLE; String from = "", to = "", site = "", why = ""; int percent, run; }
    static final class Part { String name, route, hash; int size, plain; }
    private static final class Pack { final List<Part> parts = new ArrayList<>(); boolean shift; }

    private static final String HOME = "https://translate.viewzero.invalid/";
    private static final String LIST = "https://firefox.settings.services.mozilla.com/v1/buckets/main/collections/translations-models-v2/records", FILES = "https://firefox-settings-attachments.cdn.mozilla.net/";
    private static final String ENGINE = "{\"name\":\"engine\",\"route\":\"main-workspace/translations-wasm-v2/a76f9efe-b185-4a7f-9c3b-5f5d216d12e6.zst\",\"hash\":\"327fcfc7b7e9d95f6fa0844ebf899cfc05469872ef02d3aef5783182839a6255\",\"size\":1211955,\"plain\":4960506}";
    private static final String OFFLINE = "The language could not be downloaded. Check the connection.";
    static final String[] CODES = ("af sq ar az eu be bn bs bg ca zh-Hans zh-Hant hr cs da nl en et tl fi fr gl de el gu he hi hu is id it ja kn ko lv lt ms ml mr nb fa pl pt ro ru sr sk sl es sv ta te th tr uk ur ug vi").split(" ");

    private final Main main;
    private WebView engine;
    private final Set<String> loaded = new HashSet<>();
    private final Map<String, byte[]> data = new ConcurrentHashMap<>();
    private final Map<Integer, Consumer<JSONObject>> calls = new HashMap<>();
    private int next;
    private long used;
    private boolean preparing;
    private final List<Runnable> queue = new ArrayList<>();

    Translate(Main main) { this.main = main; }

    // ---- Languages
    static String name(String code) {
        switch (code) {
            case "zh-Hans": return "Chinese (Simplified)";
            case "zh-Hant": return "Chinese (Traditional)";
            case "nb": return "Norwegian";
            case "tl": return "Filipino";
            default: return new Locale(code).getDisplayLanguage(Locale.ENGLISH);
        }
    }
    /** The code of a language as ViewZero uses it, or an empty text for one that it does not know. */
    static String norm(String tag) {
        List<String> p = Arrays.asList(tag.trim().replace('_', '-').toLowerCase(Locale.ROOT).split("-"));
        String base = p.get(0);
        switch (base) {
            case "zh": base = p.contains("hant") || p.contains("tw") || p.contains("hk") || p.contains("mo") ? "zh-Hant" : "zh-Hans"; break;
            case "no": case "nn": base = "nb"; break;
            case "iw": base = "he"; break;
            case "in": base = "id"; break;
            case "fil": base = "tl"; break;
        }
        return Arrays.asList(CODES).contains(base) ? base : "";
    }
    String mine() {
        String s = main.store.text("tr_to");
        if (s.isEmpty()) s = norm(Locale.getDefault().toLanguageTag());
        return s.isEmpty() ? "en" : s;
    }
    private static List<String> route(String from, String to) {
        return from.equals("en") || to.equals("en") ? Collections.singletonList(from + "_" + to) : Arrays.asList(from + "_en", "en_" + to);
    }

    // ---- One tab
    /** Asks for the two languages first. */
    void ask(Tab t) {
        if (t.web == null) return;
        String from = t.language.isEmpty() ? t.job.from : t.language, to = mine();
        ask(t, from, to);
    }
    private void ask(Tab t, String from, String to) {
        boolean have = !from.isEmpty() && !from.equals(to);
        for (String p : have ? route(from, to) : Collections.<String>emptyList()) have &= new File(folder(), p + "/about.json").exists();
        Sheet s = new Sheet(main, "Translate this page", have ? "The translation happens on your phone. Nothing is sent." : "ViewZero downloads the language once, about 20 to 70 MB. After that the translation happens on your phone, and nothing is sent.");
        s.item(R.drawable.i_lang, "From: " + (from.isEmpty() ? "choose" : name(from)), "Tap to change", () -> pick("The page is in", from, c -> ask(t, c, to)));
        s.item(R.drawable.i_lang, "To: " + name(to), "Tap to change", () -> pick("Translate into", to, c -> { main.store.set("tr_to", c); ask(t, from, c); }));
        s.choice("Translate", true, () -> {
            if (from.isEmpty() || from.equals(to)) { main.say("Choose two different languages", null, null); return; }
            start(t, from, to);
        }).show();
    }
    void pick(String title, String now, Consumer<String> done) {
        Sheet s = new Sheet(main, title, null);
        List<String> l = new ArrayList<>(Arrays.asList(CODES));
        l.sort(Comparator.comparing(Translate::name));
        for (String c : l) s.item(0, name(c), c.equals(now) ? "Chosen now" : null, () -> done.accept(c));
        s.show();
    }
    void start(Tab t, String from, String to) {
        if (t.web == null || from.isEmpty() || from.equals(to)) return;
        Job j = t.job;
        j.from = from; j.to = to; j.site = Core.host(t.url); j.why = ""; j.percent = 0; j.state = State.WORKING;
        int run = ++j.run;
        main.stripe();
        t.run(main.page() + "\n;vzPage.stop(),vzPage.start(" + JSONObject.quote(from + "-" + to) + "),1", v -> {
            if (!"1".equals(v)) fail(t, run, "This page can't be translated."); else step(t, run, route(from, to));
        });
    }
    void stop(Tab t) {
        t.job.run++;
        t.job.state = State.IDLE;
        t.job.site = "";
        t.language = "";
        t.run("typeof vzPage=='undefined'||vzPage.stop()", null);
        main.stripe();
    }
    /** A new page opened in the tab. The same site in the same language goes on. */
    void seen(Tab t) {
        Job j = t.job;
        if (j.state == State.IDLE) return;
        if (j.state != State.FAILED && j.site.equals(Core.host(t.url)) && j.from.equals(t.language)) { start(t, j.from, j.to); return; }
        j.run++;
        j.state = State.IDLE;
        main.stripe();
    }
    private void fail(Tab t, int run, String why) { if (t.job.run == run) { t.job.why = why; set(t, run, State.FAILED); } }
    private void set(Tab t, int run, State s) { if (t.job.run == run && t.job.state != s) { t.job.state = s; main.stripe(); } }
    private void step(Tab t, int run, List<String> pairs) {
        if (t.job.run != run || t.web == null) return;
        // A tab in the background waits until it is looked at again.
        if (main.front() != t || !main.awake) { main.hand.postDelayed(() -> step(t, run, pairs), 1500); return; }
        t.run("window.vzT=0;typeof vzPage=='undefined'?0:(vzPage.next(false).then(v=>window.vzT=v),1)", a -> {
            if (!"1".equals(a)) return;
            t.run("JSON.stringify(window.vzT)", v -> {
                if (t.job.run != run) return;
                JSONArray texts;
                try { texts = new JSONArray((String) new JSONTokener(v).nextValue()); } catch (JSONException | ClassCastException e) { return; }
                if (texts.length() == 0) { set(t, run, State.DONE); main.hand.postDelayed(() -> step(t, run, pairs), 900); return; }
                work(t, run, pairs, texts, 0);
            });
        });
    }
    private void work(Tab t, int run, List<String> pairs, JSONArray texts, int tries) {
        ready(t, run, pairs, () -> {
            if (t.job.run != run) return;
            set(t, run, State.WORKING);
            call("run", new JSONArray().put(new JSONArray(pairs)).put(texts), r -> {
                if (t.job.run != run) return;
                JSONArray out = r == null ? null : r.optJSONArray("v");
                if (out != null) t.run("vzPage.put(" + out + "),1", x -> step(t, run, pairs));
                else { drop(); if (tries < 1) work(t, run, pairs, texts, tries + 1); else fail(t, run, "The translation stopped. Try again."); }
            });
        });
    }

    // ---- The engine
    private void call(String name, JSONArray list, Consumer<JSONObject> done) {
        if (engine == null) { done.accept(null); return; }
        used = SystemClock.elapsedRealtime();
        int id = ++next;
        calls.put(id, done);
        engine.evaluateJavascript("w.postMessage({id:" + id + ",name:\"" + name + "\",list:" + list + "})", null);
        main.hand.postDelayed(() -> { Consumer<JSONObject> c = calls.remove(id); if (c != null) c.accept(null); }, 90_000);
    }
    private final class Ear {
        @JavascriptInterface public void done(int id, String s) {
            main.hand.post(() -> {
                used = SystemClock.elapsedRealtime();
                if (id == 0) { Runnable r = booted; booted = null; if (r != null) r.run(); return; }
                Consumer<JSONObject> c = calls.remove(id);
                if (c != null) try { c.accept(new JSONObject(s)); } catch (JSONException e) { c.accept(null); }
            });
        }
    }
    private Runnable booted;
    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    private void boot(Runnable then, Runnable bad) {
        booted = then;
        main.hand.postDelayed(() -> { if (booted == then) { drop(); bad.run(); } }, 20_000);
        engine = new WebView(main);
        WebSettings s = engine.getSettings();
        s.setJavaScriptEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        engine.addJavascriptInterface(new Ear(), "ear");
        engine.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView w, WebResourceRequest r) {
                String u = r.getUrl().toString();
                byte[] b = null;
                String kind = "application/octet-stream";
                if (u.equals(HOME)) { kind = "text/html"; b = "<!doctype html><meta charset=utf-8><script>const w=new Worker('/worker');w.onmessage=e=>ear.done(e.data.id,JSON.stringify(e.data));w.onerror=()=>ear.done(-1,'');ear.done(0,'')</script>".getBytes(StandardCharsets.UTF_8); }
                else if (u.equals(HOME + "worker")) { kind = "text/javascript"; b = (Core.text(main, "bergamot.js") + "\n" + Core.text(main, "translate.js")).getBytes(StandardCharsets.UTF_8); }
                else if (u.startsWith(HOME)) b = data.remove(u.substring(HOME.length()));
                Map<String, String> h = new HashMap<>();
                h.put("Cache-Control", "no-store");
                h.put("Content-Security-Policy", "default-src 'none'; script-src 'self' 'unsafe-inline' 'wasm-unsafe-eval'; worker-src 'self'; connect-src 'self'");
                return new WebResourceResponse(kind, kind.startsWith("text") ? "utf-8" : null, b == null ? 404 : 200, b == null ? "Not found" : "OK", h, new ByteArrayInputStream(b == null ? new byte[0] : b));
            }
            @Override public boolean shouldOverrideUrlLoading(WebView w, WebResourceRequest r) { return true; }
            @Override public boolean onRenderProcessGone(WebView w, RenderProcessGoneDetail d) { if (engine == w) drop(); else w.destroy(); return true; }
        });
        engine.loadUrl(HOME);
        used = SystemClock.elapsedRealtime();
        main.hand.postDelayed(this::rest, 30_000);
    }
    private void drop() {
        WebView w = engine;
        engine = null;
        loaded.clear();
        data.clear();
        booted = null;
        List<Consumer<JSONObject>> all = new ArrayList<>(calls.values());
        calls.clear();
        if (w != null) w.destroy();
        for (Consumer<JSONObject> c : all) c.accept(null);
    }
    /** Frees the memory a while after the last use. */
    void rest() {
        if (engine == null) return;
        if (!preparing && calls.isEmpty() && SystemClock.elapsedRealtime() - used > 90_000) drop(); else main.hand.postDelayed(this::rest, 30_000);
    }
    /** Runs `then` when these languages are in the engine. */
    private void ready(Tab t, int run, List<String> pairs, Runnable then) {
        if (engine != null && loaded.containsAll(pairs)) { then.run(); return; }
        if (preparing) { queue.add(() -> ready(t, run, pairs, then)); return; }
        preparing = true;
        Runnable after = () -> { preparing = false; if (!queue.isEmpty()) queue.remove(0).run(); };
        new Thread(() -> {
            Map<String, byte[]> got = new HashMap<>();
            List<JSONArray> loads = new ArrayList<>();
            String bad = null;
            try { gather(pairs, got, loads, n -> main.hand.post(() -> { if (t.job.run == run) { t.job.percent = n; t.job.state = State.GETTING; main.stripe(); } })); }
            catch (Problem e) { bad = e.getMessage(); }
            catch (IOException | JSONException | GeneralSecurityException | OutOfMemoryError e) { bad = OFFLINE; }
            String why = bad;
            main.hand.post(() -> {
                if (why != null) { fail(t, run, why); after.run(); return; }
                data.putAll(got);
                set(t, run, State.WORKING);
                Runnable bad2 = () -> { drop(); fail(t, run, "The translation could not start. Android System WebView may need an update."); after.run(); };
                Runnable load = () -> load(loads, 0, ok -> { if (ok) { then.run(); after.run(); } else bad2.run(); });
                if (engine == null) boot(load, bad2); else load.run();
            });
        }, "languages").start();
    }
    private void load(List<JSONArray> all, int i, Consumer<Boolean> done) {
        if (i == all.size()) { done.accept(true); return; }
        String pair = all.get(i).optString(0);
        call("load", all.get(i), r -> {
            if (r == null || !r.optBoolean("v")) { android.util.Log.w("ViewZero", "translation: " + r); done.accept(false); return; }
            // The engine keeps two directions.
            if (loaded.size() > 1) loaded.retainAll(Collections.singleton(all.get(0).optString(0)));
            loaded.add(pair);
            load(all, i + 1, done);
        });
    }

    // ---- The files
    private static final class Problem extends IOException { Problem(String s) { super(s); } }
    private File folder() { return new File(main.getNoBackupFilesDir(), "languages"); }
    private static Part part(JSONObject o) throws JSONException {
        Part p = new Part();
        p.name = o.getString("name"); p.route = o.getString("route"); p.hash = o.getString("hash"); p.size = o.getInt("size"); p.plain = o.getInt("plain");
        boolean fine = p.name.matches("engine|model|lex|vocab|srcvocab|trgvocab") && p.size > 0 && p.size <= 90 << 20 && p.plain > 0 && p.plain <= 200 << 20 && p.hash.matches("[0-9a-f]{64}") && p.route.matches("[A-Za-z0-9/._-]+");
        if (!fine) throw new JSONException("part");
        return p;
    }
    /** The best complete set of files for one direction. */
    private static Pack find(JSONArray all, String pair) throws JSONException {
        String[] two = pair.split("_");
        Map<String, Pack> sets = new TreeMap<>();
        for (int i = 0; i < all.length(); i++) {
            JSONObject r = all.getJSONObject(i);
            String filter = r.optString("filter_expression");
            if (!two[0].equals(r.optString("sourceLanguage")) || !two[1].equals(r.optString("targetLanguage")) || filter.contains("== 'Android'") || filter.contains("channel")) continue;
            String a = r.optString("architecture");
            JSONObject f = r.getJSONObject("attachment");
            Part p = part(new JSONObject().put("name", r.getString("fileType")).put("route", f.getString("location")).put("hash", f.getString("hash")).put("size", f.getInt("size")).put("plain", r.getInt("decompressedSize")));
            Pack k = sets.computeIfAbsent((a.equals("base-memory") ? 3 : a.equals("tiny") ? 2 : 1) + r.getString("version"), x -> new Pack());
            if (k.parts.stream().anyMatch(o -> o.name.equals(p.name))) continue;
            k.parts.add(p);
            if (p.name.equals("model")) k.shift = r.optString("name").contains("intgemm8.bin");
        }
        Pack best = null;
        for (Pack k : sets.values()) {
            Set<String> n = new HashSet<>();
            for (Part p : k.parts) n.add(p.name);
            if (n.contains("model") && (n.contains("vocab") || n.contains("srcvocab") && n.contains("trgvocab"))) best = k;
        }
        return best;
    }
    private void gather(List<String> pairs, Map<String, byte[]> out, List<JSONArray> loads, IntConsumer tell) throws IOException, JSONException, GeneralSecurityException {
        Pack core = new Pack();
        core.parts.add(part(new JSONObject(ENGINE)));
        Map<String, Pack> plan = new LinkedHashMap<>();
        plan.put("engine", core);
        JSONArray listing = null;
        Set<String> fresh = new HashSet<>();
        for (String pair : pairs) {
            Pack k = new Pack();
            File about = new File(folder(), pair + "/about.json");
            if (about.exists()) {
                JSONObject o = new JSONObject(new String(java.nio.file.Files.readAllBytes(about.toPath()), StandardCharsets.UTF_8));
                k.shift = o.optBoolean("shift");
                for (int i = 0; i < o.getJSONArray("parts").length(); i++) k.parts.add(part(o.getJSONArray("parts").getJSONObject(i)));
            } else {
                tell.accept(0);
                if (listing == null) listing = new JSONObject(new String(get(LIST, 8 << 20, n -> {}), StandardCharsets.UTF_8)).getJSONArray("data");
                k = find(listing, pair);
                if (k == null) throw new Problem("These languages can't be translated yet.");
                fresh.add(pair);
            }
            plan.put(pair, k);
        }
        long missing = 0;
        for (Map.Entry<String, Pack> e : plan.entrySet()) for (Part p : e.getValue().parts) if (new File(folder(), e.getKey() + "/" + p.name + ".zst").length() != p.size) missing += p.size;
        long all = Math.max(1, missing), done = 0;
        for (Map.Entry<String, Pack> e : plan.entrySet()) {
            File dir = new File(folder(), e.getKey());
            JSONArray names = new JSONArray(), parts = new JSONArray();
            for (Part p : e.getValue().parts) {
                File f = new File(dir, p.name + ".zst");
                byte[] b = f.length() == p.size ? java.nio.file.Files.readAllBytes(f.toPath()) : null;
                if (b == null || !sha(b).equals(p.hash)) {
                    long before = done;
                    b = get(FILES + p.route, p.size, n -> tell.accept((int) Math.min(99, (before + n) * 100 / all)));
                    if (!sha(b).equals(p.hash)) throw new IOException("hash");
                    done += p.size;
                    dir.mkdirs();
                    File temp = new File(dir, p.name + ".new");
                    try (FileOutputStream o = new FileOutputStream(temp)) { o.write(b); } catch (IOException x) { temp.delete(); throw new Problem("There is no room to save the language."); }
                    if (!temp.renameTo(f)) throw new Problem("The language could not be saved.");
                }
                byte[] plain = Core.unpack(b, p.plain);
                if (plain == null) throw new Problem("A language file is damaged.");
                out.put(p.name.equals("engine") ? "engine" : e.getKey() + "/" + p.name, plain);
                names.put(p.name);
                parts.put(new JSONObject().put("name", p.name).put("route", p.route).put("hash", p.hash).put("size", p.size).put("plain", p.plain));
            }
            if (e.getKey().equals("engine")) continue;
            loads.add(new JSONArray().put(e.getKey()).put(names).put(e.getValue().shift));
            if (fresh.contains(e.getKey())) try (FileOutputStream o = new FileOutputStream(new File(dir, "about.json"))) { o.write(new JSONObject().put("shift", e.getValue().shift).put("parts", parts).toString().getBytes(StandardCharsets.UTF_8)); }
        }
    }
    private static String sha(byte[] b) throws GeneralSecurityException {
        StringBuilder s = new StringBuilder();
        for (byte x : MessageDigest.getInstance("SHA-256").digest(b)) s.append(String.format("%02x", x));
        return s.toString();
    }
    private static byte[] get(String url, int limit, IntConsumer tell) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15_000);
        c.setReadTimeout(20_000);
        c.setRequestProperty("User-Agent", "ViewZero");
        try (InputStream in = c.getInputStream()) {
            if (c.getResponseCode() != 200) throw new IOException("status");
            ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 20);
            byte[] b = new byte[1 << 16];
            int told = 0;
            for (int n; (n = in.read(b)) > 0; ) {
                out.write(b, 0, n);
                if (out.size() > limit) throw new IOException("size");
                if (out.size() - told > 300_000) tell.accept(told = out.size());
            }
            return out.toByteArray();
        } finally { c.disconnect(); }
    }
    /** What is downloaded: the direction and its size. */
    Map<String, Long> installed() {
        Map<String, Long> out = new TreeMap<>();
        File[] l = folder().listFiles(f -> f.getName().contains("_"));
        if (l != null) for (File d : l) { long n = 0; File[] in = d.listFiles(); if (in != null) for (File f : in) n += f.length(); out.put(d.getName(), n); }
        return out;
    }
    void remove(String pair) { if (installed().containsKey(pair)) Private.delete(new File(folder(), pair)); }
}
