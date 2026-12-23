package io.github.infinite667.viewzero;

import android.content.*;
import android.database.Cursor;
import android.database.sqlite.*;
import java.util.*;

/** What ViewZero remembers. It lives in the app's own folder, which other apps cannot read. */
final class Store extends SQLiteOpenHelper {
    static final class Entry {
        final long id, time; final String url, title; final boolean mark;
        Entry(long id, String url, String title, long time, boolean mark) { this.id = id; this.url = url; this.title = title; this.time = time; this.mark = mark; }
    }
    private static Store one;
    static synchronized Store get(Context c) {
        if (one == null) one = new Store(c.getApplicationContext());
        return one;
    }
    private final SharedPreferences prefs;
    /** Nothing about a private window is written down. */
    boolean secret;
    private final Map<String, Boolean> forNow = new HashMap<>();

    private Store(Context c) {
        super(c, "viewzero.db", null, 1);
        prefs = c.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }
    @Override public void onCreate(SQLiteDatabase d) {
        d.execSQL("CREATE TABLE history(id INTEGER PRIMARY KEY, url TEXT UNIQUE NOT NULL, title TEXT NOT NULL, visits INTEGER NOT NULL, time INTEGER NOT NULL)");
        d.execSQL("CREATE INDEX by_time ON history(time)");
        d.execSQL("CREATE TABLE marks(id INTEGER PRIMARY KEY, url TEXT UNIQUE NOT NULL, title TEXT NOT NULL, time INTEGER NOT NULL)");
        d.execSQL("CREATE TABLE sites(site TEXT NOT NULL, kind TEXT NOT NULL, allow INTEGER NOT NULL, PRIMARY KEY(site, kind))");
    }
    @Override public void onUpgrade(SQLiteDatabase d, int from, int to) {}
    @Override public void onConfigure(SQLiteDatabase d) { d.enableWriteAheadLogging(); }

    private static final Set<String> OFF = new HashSet<>(Arrays.asList("duck", "clear_exit", "clear_site_data", "vault_stay"));
    boolean on(String key) { return prefs.getBoolean(key, !OFF.contains(key)); }
    void set(String key, boolean on) { if (!secret) prefs.edit().putBoolean(key, on).apply(); }
    long time(String key) { return prefs.getLong(key, 0); }
    void time(String key, long at) { if (!secret) prefs.edit().putLong(key, at).apply(); }
    int number(String key, int normal) { return prefs.getInt(key, normal); }
    void set(String key, int n) { if (!secret) prefs.edit().putInt(key, n).apply(); }
    String text(String key) { return prefs.getString(key, ""); }
    void set(String key, String s) { if (!secret) prefs.edit().putString(key, s).apply(); }
    String provider() { return on("duck") ? "https://duckduckgo.com/" : "https://www.google.com/search"; }

    void visit(String url, String title) {
        if (secret) return;
        long now = System.currentTimeMillis();
        Core.WORK.execute(() -> {
            SQLiteDatabase d = getWritableDatabase();
            d.execSQL("INSERT OR IGNORE INTO history(url,title,visits,time) VALUES(?,?,0,0)", new Object[]{url, title});
            d.execSQL("UPDATE history SET visits=visits+1, time=? WHERE url=?", new Object[]{now, url});
        });
    }
    void rename(String url, String title) {
        if (secret || title.isEmpty()) return;
        Core.WORK.execute(() -> getWritableDatabase().execSQL("UPDATE history SET title=? WHERE url=?", new Object[]{title, url}));
    }
    List<Entry> history(String find) {
        return list("SELECT id,url,title,time,0 FROM history WHERE url LIKE ?1 ESCAPE '\\' OR title LIKE ?1 ESCAPE '\\' ORDER BY time DESC LIMIT 1000", like(find));
    }
    List<Entry> marks(String find) {
        return list("SELECT id,url,title,time,1 FROM marks WHERE url LIKE ?1 ESCAPE '\\' OR title LIKE ?1 ESCAPE '\\' ORDER BY time DESC LIMIT 1000", like(find));
    }
    List<Entry> suggest(String find) {
        return list("SELECT id,url,title,visits,mark FROM (SELECT id,url,title,1000 AS visits,1 AS mark FROM marks UNION ALL SELECT id,url,title,visits,0 FROM history WHERE url NOT IN (SELECT url FROM marks))"
            + " WHERE url LIKE ?1 ESCAPE '\\' OR title LIKE ?1 ESCAPE '\\' ORDER BY (url LIKE 'https://' || ?2 ESCAPE '\\' OR url LIKE 'https://www.' || ?2 ESCAPE '\\') DESC, visits DESC LIMIT 5", like(find), like(find).substring(1));
    }
    private static String like(String s) { return "%" + s.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"; }
    private List<Entry> list(String sql, String... args) {
        List<Entry> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(sql, args)) {
            while (c.moveToNext()) out.add(new Entry(c.getLong(0), c.getString(1), c.getString(2), c.getLong(3), c.getInt(4) == 1));
        }
        return out;
    }
    void forget(Entry e) { getWritableDatabase().delete(e.mark ? "marks" : "history", "id=?", new String[]{"" + e.id}); }
    void forgetSince(long time) { getWritableDatabase().delete("history", "time>=?", new String[]{"" + time}); getWritableDatabase().execSQL("VACUUM"); }
    boolean marked(String url) {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT 1 FROM marks WHERE url=?", new String[]{url})) { return c.moveToFirst(); }
    }
    /** Adds the page, or removes it when it is already there. */
    boolean mark(String url, String title) {
        if (getWritableDatabase().delete("marks", "url=?", new String[]{url}) > 0) return false;
        ContentValues v = new ContentValues();
        v.put("url", url); v.put("title", title); v.put("time", System.currentTimeMillis());
        getWritableDatabase().insert("marks", null, v);
        return true;
    }

    /** What the person decided for a site: null when it was never asked. */
    Boolean choice(String site, String kind) {
        Boolean b = forNow.get(kind + " " + site);
        if (b != null || secret) return b;
        try (Cursor c = getReadableDatabase().rawQuery("SELECT allow FROM sites WHERE site=? AND kind=?", new String[]{site, kind})) {
            return c.moveToFirst() ? c.getInt(0) == 1 : null;
        }
    }
    void choose(String site, String kind, boolean allow, boolean keep) {
        forNow.put(kind + " " + site, allow);
        if (keep && !secret) getWritableDatabase().execSQL("INSERT OR REPLACE INTO sites VALUES(?,?,?)", new Object[]{site, kind, allow ? 1 : 0});
    }
    void reset(String site) {
        forNow.keySet().removeIf(k -> k.endsWith(" " + site));
        if (!secret) getWritableDatabase().delete("sites", "site=?", new String[]{site});
    }
    void resetSites() { forNow.clear(); getWritableDatabase().delete("sites", null, null); }
    Map<String, Boolean> choices(String site) {
        Map<String, Boolean> out = new TreeMap<>();
        for (String k : new String[]{"camera", "microphone", "location", "protected video"}) { Boolean b = choice(site, k); if (b != null) out.put(k, b); }
        return out;
    }
}
