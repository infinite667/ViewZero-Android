package io.github.infinite667.viewzero;

import android.view.*;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

/** Suggestions below the address bar: this phone's history and bookmarks, and words from the search engine. */
final class Suggest extends ScrollView {
    private final Main main;
    private final LinearLayout list;
    private String text = "";
    private Runnable later;
    private List<Store.Entry> own = new ArrayList<>();
    private List<String> words = new ArrayList<>();
    Suggest(Main m) {
        super(m);
        main = m;
        setBackgroundColor(Ui.BG);
        setClickable(true);
        list = Ui.box(m, true);
        addView(list);
    }
    void open(String s) { text = ""; start(); scrollTo(0, 0); }
    void typed(String s) {
        s = s.trim();
        if (s.equals(text)) return;
        text = s;
        String now = s;
        removeCallbacks(later);
        if (s.isEmpty() || s.equals(main.front().url)) { start(); return; }
        own = main.store.suggest(s);
        words.removeIf(w -> !w.toLowerCase(Locale.ROOT).startsWith(now.toLowerCase(Locale.ROOT)));
        fill();
        // Only text that would be a search anyway goes out, and never from a private tab.
        String to = Core.resolve(s, main.store.provider());
        if (main.secret() || !main.store.on("suggest") || s.length() < 2 || s.length() > 100 || to == null || !to.startsWith(main.store.provider())) return;
        later = () -> Core.WORK.execute(() -> {
            List<String> got = fetch(now);
            main.runOnUiThread(() -> { if (now.equals(text)) { words = got; fill(); } });
        });
        postDelayed(later, 180);
    }
    private List<String> fetch(String s) {
        List<String> out = new ArrayList<>();
        HttpURLConnection c = null;
        try {
            String q = URLEncoder.encode(s, "UTF-8");
            c = (HttpURLConnection) new URL(main.store.on("duck") ? "https://duckduckgo.com/ac/?type=list&q=" + q : "https://www.google.com/complete/search?client=firefox&ie=utf-8&oe=utf-8&q=" + q).openConnection();
            c.setConnectTimeout(4000);
            c.setReadTimeout(4000);
            c.setRequestProperty("User-Agent", "Mozilla/5.0");
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) {
                byte[] part = new byte[8192];
                for (int n; b.size() < 65536 && (n = in.read(part)) > 0; ) b.write(part, 0, n);
            }
            JSONArray a = new JSONArray(new String(b.toByteArray(), StandardCharsets.UTF_8)).getJSONArray(1);
            for (int i = 0; i < a.length() && out.size() < 6; i++) if (a.getString(i).length() <= 120 && !a.getString(i).equalsIgnoreCase(s)) out.add(a.getString(i));
        } catch (IOException | JSONException e) { /* Suggestions are only a help. */ }
        finally { if (c != null) c.disconnect(); }
        return out;
    }
    private void fill() {
        list.removeAllViews();
        String to = Core.resolve(text, main.store.provider());
        boolean search = to != null && to.startsWith(main.store.provider());
        if (to != null) add(search ? R.drawable.i_search : R.drawable.i_forward, text, search ? "Search with " + (main.store.on("duck") ? "DuckDuckGo" : "Google") : "Open this address", to, null);
        Set<String> seen = new HashSet<>(), names = new HashSet<>();
        for (Store.Entry e : own) seen.add(Core.host(e.url));
        // The address of a well-known site that starts like this.
        String begin = text.toLowerCase(Locale.ROOT).replaceFirst("^(https?://)?(www\\.)?", "");
        int n = 0;
        if (!begin.isEmpty()) for (String k : KNOWN) if (n < 2 && k.startsWith(begin) && !k.equals(begin) && !has(seen, k)) { add(R.drawable.i_forward, k, "Open this address", "https://" + k + "/", k); n++; }
        for (Store.Entry e : own) if (names.add(Core.host(e.url) + " " + e.title)) site(e);
        for (String w : words) { String u = Core.resolve(w, main.store.provider()); if (u != null) add(R.drawable.i_search, w, null, u, w); }
    }
    /** Sites that many people open, so that their addresses can be completed on a new phone too. This list never leaves the phone. */
    private static final String[] KNOWN = ("youtube.com google.com facebook.com instagram.com whatsapp.com wikipedia.org reddit.com x.com tiktok.com linkedin.com amazon.com netflix.com github.com gmail.com maps.google.com "
        + "translate.google.com drive.google.com spotify.com twitch.tv discord.com pinterest.com telegram.org ebay.com aliexpress.com temu.com booking.com airbnb.com tripadvisor.com imdb.com paypal.com microsoft.com outlook.com "
        + "office.com apple.com icloud.com samsung.com yahoo.com bing.com duckduckgo.com stackoverflow.com medium.com quora.com bbc.com cnn.com theguardian.com nytimes.com reuters.com espn.com flashscore.com weather.com "
        + "accuweather.com speedtest.net dropbox.com zoom.us canva.com figma.com notion.so steampowered.com epicgames.com roblox.com soundcloud.com vimeo.com archive.org claude.ai chatgpt.com openai.com adobe.com etsy.com "
        + "walmart.com ikea.com zara.com hm.com nike.com adidas.com uber.com wolt.com wise.com revolut.com binance.com coinbase.com tumblr.com threads.net snapchat.com messenger.com signal.org proton.me mozilla.org").split(" ");
    private void start() {
        own.clear(); words.clear(); list.removeAllViews();
        // Private tabs do not show where the person went before.
        List<Store.Entry> often = main.secret() ? new ArrayList<>() : main.store.suggest("");
        Set<String> seen = new HashSet<>();
        if (!often.isEmpty()) {
            head("Visited often");
            for (Store.Entry e : often) if (seen.add(Core.host(e.url))) site(e);
        }
        if (seen.size() > 3) return;
        head("Popular sites");
        for (int i = 0, n = 0; i < KNOWN.length && n < 5; i++) if (!has(seen, KNOWN[i])) { add(R.drawable.i_forward, KNOWN[i], null, "https://" + KNOWN[i] + "/", KNOWN[i]); n++; }
    }
    private static boolean has(Set<String> hosts, String site) {
        for (String h : hosts) if (h.equals(site) || h.endsWith("." + site)) return true;
        return false;
    }
    private void head(String s) {
        TextView t = Ui.text(main, s, 13, Ui.ACCENT);
        t.setTypeface(Ui.BOLD);
        t.setPadding(Ui.dp(main, 18), Ui.dp(main, 14), Ui.dp(main, 18), Ui.dp(main, 4));
        list.addView(t);
    }
    private void site(Store.Entry e) {
        String plain = Ui.plain(e.url);
        int cut = plain.indexOf('?');
        if (plain.length() > 60) plain = (cut > 0 && cut < 60 ? plain.substring(0, cut) : plain.substring(0, 60)) + "…";
        add(e.mark ? R.drawable.i_star : R.drawable.i_clock, e.title, plain, e.url, e.url);
    }
    private void add(int icon, String title, String detail, String to, String fill) {
        View end = fill == null ? null : Ui.button(main, R.drawable.i_fill, "Put in the address bar", v -> main.fill(fill));
        if (end != null) end.setLayoutParams(Ui.size(Ui.dp(main, 42), Ui.dp(main, 42)));
        View r = Ui.row(main, Ui.icon(main, icon, Ui.MUTED), title, detail, end);
        r.setOnClickListener(v -> main.visit(to));
        list.addView(r);
    }
}
