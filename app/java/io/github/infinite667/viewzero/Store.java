package io.github.infinite667.viewzero;

import android.content.*;
import android.database.Cursor;
import android.database.sqlite.*;
import android.util.Base64;
import java.nio.ByteBuffer;
import java.util.*;

/**
 * What ViewZero remembers. It lives in the app's own folder, which other apps cannot read.
 * Addresses, titles and open tabs are encrypted. Only how often and when a page was opened is not.
 */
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
    private final Safe safe;
    /** Nothing about a private window is written down. */
    boolean secret;
    private final Map<String, Boolean> forNow = new HashMap<>();

    private Store(Context c) {
        super(c, "viewzero.db", null, 2);
        prefs = c.getSharedPreferences("settings", Context.MODE_PRIVATE);
        safe = new Safe(c);
    }
    @Override public void onCreate(SQLiteDatabase d) {
        for (String t : new String[]{"history", "marks"}) {
            d.execSQL("CREATE TABLE " + t + "(id INTEGER PRIMARY KEY, name BLOB UNIQUE NOT NULL, data BLOB NOT NULL, visits INTEGER NOT NULL, time INTEGER NOT NULL)");
        }
        d.execSQL("CREATE TABLE sites(site BLOB NOT NULL, kind TEXT NOT NULL, allow INTEGER NOT NULL, PRIMARY KEY(site, kind))");
        // Counts every change, because the window with private tabs is a process of its own.
        d.execSQL("CREATE TABLE state(changes INTEGER NOT NULL, clean INTEGER NOT NULL)");
        d.execSQL("INSERT INTO state VALUES(1,1)");
        for (String t : new String[]{"history", "marks"}) for (String on : new String[]{"INSERT", "UPDATE", "DELETE"}) {
            d.execSQL("CREATE TRIGGER " + t + "_" + on + " AFTER " + on + " ON " + t + " BEGIN UPDATE state SET changes=changes+1; END");
        }
    }
    /** Version 1 kept everything readable. This runs as one step: it happens completely, or not at all. */
    @Override public void onUpgrade(SQLiteDatabase d, int from, int to) {
        if (!safe.ready()) throw new IllegalStateException("No key");
        for (String t : new String[]{"history", "marks", "sites"}) d.execSQL("ALTER TABLE " + t + " RENAME TO old_" + t);
        onCreate(d);
        for (String t : new String[]{"history", "marks"}) {
            try (Cursor c = d.rawQuery("SELECT url,title,time" + (t.equals("history") ? ",visits" : ",0") + " FROM old_" + t + " ORDER BY id", null)) {
                while (c.moveToNext()) put(d, t, c.getString(0), c.getString(1), c.getLong(3), c.getLong(2));
            }
        }
        try (Cursor c = d.rawQuery("SELECT site,kind,allow FROM old_sites", null)) {
            while (c.moveToNext()) d.execSQL("INSERT INTO sites VALUES(?,?,?)", new Object[]{safe.name("site " + c.getString(0)), c.getString(1), c.getInt(2)});
        }
        for (String t : new String[]{"history", "marks", "sites"}) d.execSQL("DROP TABLE old_" + t);
        d.execSQL("UPDATE state SET clean=0");
    }
    @Override public void onConfigure(SQLiteDatabase d) {
        d.enableWriteAheadLogging();
        // Overwrites what is deleted.
        ask(d, "PRAGMA secure_delete=ON");
    }
    @Override public void onOpen(SQLiteDatabase d) {
        if (safe.lost()) for (String t : new String[]{"history", "marks", "sites"}) d.delete(t, null, null);
        if (ask(d, "SELECT clean FROM state") == 0) try {
            // Removes the readable text of version 1 from the files as well.
            d.execSQL("VACUUM");
            if (ask(d, "PRAGMA wal_checkpoint(TRUNCATE)") == 0) d.execSQL("UPDATE state SET clean=1");
        } catch (SQLiteException e) { /* The next start tries again. */ }
    }
    private static long ask(SQLiteDatabase d, String sql) {
        try (Cursor c = d.rawQuery(sql, null)) { return c.moveToFirst() ? c.getLong(0) : -1; }
    }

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

    // ---- The open tabs
    private static final byte[] TABS = {'t'};
    void tabs(String s) {
        if (secret) return;
        if (s.equals("[]")) { prefs.edit().remove("open").remove("tabs").apply(); return; }
        if (!safe.ready()) return;
        prefs.edit().putString("open", Base64.encodeToString(safe.seal(s, TABS), Base64.NO_WRAP)).remove("tabs").apply();
    }
    String tabs() {
        // Version 1 kept them readable under this name.
        String old = text("tabs"), now = text("open"), s = null;
        if (!old.isEmpty()) { tabs(old); return old; }
        if (!now.isEmpty() && safe.ready()) try { s = safe.open(Base64.decode(now, Base64.NO_WRAP), TABS); } catch (IllegalArgumentException e) { /* Damaged. */ }
        return s == null ? "" : s;
    }

    // ---- History and bookmarks
    private byte[] name(String table, String url) { return safe.name(table + " " + url); }
    private void put(SQLiteDatabase d, String table, String url, String title, long visits, long time) {
        byte[] n = name(table, url);
        d.execSQL("INSERT OR IGNORE INTO " + table + "(name,data,visits,time) VALUES(?,?,?,?)", new Object[]{n, safe.seal(url + "\n" + title, n), visits, time});
    }
    void visit(String url, String title) {
        if (secret) return;
        long now = System.currentTimeMillis();
        Core.WORK.execute(() -> {
            if (!safe.ready()) return;
            SQLiteDatabase d = getWritableDatabase();
            put(d, "history", url, title, 0, 0);
            d.execSQL("UPDATE history SET visits=visits+1, time=? WHERE name=?", new Object[]{now, name("history", url)});
        });
    }
    void rename(String url, String title) {
        if (secret || title.isEmpty()) return;
        Core.WORK.execute(() -> {
            if (!safe.ready()) return;
            byte[] n = name("history", url);
            getWritableDatabase().execSQL("UPDATE history SET data=? WHERE name=?", new Object[]{safe.seal(url + "\n" + title, n), n});
        });
    }

    /** One page as it is kept in memory, because encrypted text cannot be searched on disk. */
    private static final class Row {
        long id, time, visits, mix; String url, title, low;
    }
    private static final int MOST = 20_000;
    private final Map<String, List<Row>> rows = new HashMap<>();
    private long seen = -1;
    /** Reads the list when something changed, and decrypts only what is new. */
    private synchronized List<Row> rows(String table) {
        if (!safe.ready()) return new ArrayList<>();
        SQLiteDatabase d = getReadableDatabase();
        long now = ask(d, "SELECT changes FROM state");
        if (now != seen) {
            for (String t : new String[]{"history", "marks"}) {
                Map<Long, Row> old = new HashMap<>();
                for (Row r : rows.getOrDefault(t, new ArrayList<>())) old.put(r.id, r);
                List<Row> list = new ArrayList<>();
                try (Cursor c = d.rawQuery("SELECT id,name,data,visits,time FROM " + t + " ORDER BY time DESC LIMIT " + MOST, null)) {
                    while (c.moveToNext()) {
                        byte[] data = c.getBlob(2);
                        // The random start of the data differs each time it is written.
                        long mix = data.length < 8 ? 0 : ByteBuffer.wrap(data).getLong();
                        Row r = old.get(c.getLong(0));
                        if (r == null || r.mix != mix) {
                            String s = safe.open(data, c.getBlob(1));
                            int cut = s == null ? -1 : s.indexOf('\n');
                            if (cut < 0) continue;
                            r = new Row();
                            r.id = c.getLong(0); r.mix = mix; r.url = s.substring(0, cut); r.title = s.substring(cut + 1); r.low = s.toLowerCase(Locale.ROOT);
                        }
                        r.visits = c.getLong(3); r.time = c.getLong(4);
                        list.add(r);
                    }
                }
                rows.put(t, list);
            }
            seen = now;
        }
        return rows.get(table);
    }
    /** Reads everything once in the background, so that the first letter typed does not wait for it. */
    void warm() { Core.WORK.execute(() -> rows("marks")); }
    private synchronized List<Entry> find(String table, String find) {
        String f = find.trim().toLowerCase(Locale.ROOT);
        List<Entry> out = new ArrayList<>();
        for (Row r : rows(table)) {
            if (!r.low.contains(f)) continue;
            out.add(new Entry(r.id, r.url, r.title, r.time, table.equals("marks")));
            if (out.size() == 1000) break;
        }
        return out;
    }
    List<Entry> history(String find) { return find("history", find); }
    List<Entry> marks(String find) { return find("marks", find); }
    /** Addresses that start like this come first, then bookmarks, then what is opened most. */
    synchronized List<Entry> suggest(String find) {
        String f = find.trim().toLowerCase(Locale.ROOT);
        List<Row> hits = new ArrayList<>();
        Set<String> marked = new HashSet<>();
        Map<Row, Long> rank = new IdentityHashMap<>();
        for (String t : new String[]{"marks", "history"}) for (Row r : rows(t)) {
            boolean mark = t.equals("marks");
            if (mark) marked.add(r.url); else if (marked.contains(r.url)) continue;
            if (!r.low.contains(f)) continue;
            boolean first = r.low.startsWith("https://" + f) || r.low.startsWith("https://www." + f);
            rank.put(r, (first ? 1L << 40 : 0) + (mark ? 1000 : r.visits));
            hits.add(r);
        }
        hits.sort((a, b) -> Long.compare(rank.get(b), rank.get(a)));
        List<Entry> out = new ArrayList<>();
        for (Row r : hits.subList(0, Math.min(5, hits.size()))) out.add(new Entry(r.id, r.url, r.title, r.time, marked.contains(r.url)));
        return out;
    }
    void forget(Entry e) { getWritableDatabase().delete(e.mark ? "marks" : "history", "id=?", new String[]{"" + e.id}); }
    void forgetSince(long time) {
        try {
            getWritableDatabase().delete("history", "time>=?", new String[]{"" + time});
            getWritableDatabase().execSQL("VACUUM");
        } catch (IllegalStateException e) { /* Version 1 is still there and the key store is silent. */ }
    }
    boolean marked(String url) {
        for (Row r : rows("marks")) if (r.url.equals(url)) return true;
        return false;
    }
    /** Adds the page, or removes it when it is already there. */
    boolean mark(String url, String title) {
        if (!safe.ready()) return false;
        SQLiteDatabase d = getWritableDatabase();
        SQLiteStatement s = d.compileStatement("DELETE FROM marks WHERE name=?");
        s.bindBlob(1, name("marks", url));
        if (s.executeUpdateDelete() > 0) return false;
        put(d, "marks", url, title, 0, System.currentTimeMillis());
        return true;
    }

    // ---- Sites. Their names are never read back, so a stand-in is enough.
    /** What the person decided for a site: null when it was never asked. */
    Boolean choice(String site, String kind) {
        Boolean b = forNow.get(kind + " " + site);
        if (b != null || secret || !safe.ready()) return b;
        SQLiteStatement s = getReadableDatabase().compileStatement("SELECT coalesce(max(allow),-1) FROM sites WHERE site=? AND kind=?");
        s.bindBlob(1, safe.name("site " + site));
        s.bindString(2, kind);
        long n = s.simpleQueryForLong();
        return n < 0 ? null : n == 1;
    }
    void choose(String site, String kind, boolean allow, boolean keep) {
        forNow.put(kind + " " + site, allow);
        if (keep && !secret && safe.ready()) getWritableDatabase().execSQL("INSERT OR REPLACE INTO sites VALUES(?,?,?)", new Object[]{safe.name("site " + site), kind, allow ? 1 : 0});
    }
    void reset(String site) {
        forNow.keySet().removeIf(k -> k.endsWith(" " + site));
        if (!secret && safe.ready()) getWritableDatabase().execSQL("DELETE FROM sites WHERE site=?", new Object[]{safe.name("site " + site)});
    }
    void resetSites() { forNow.clear(); if (safe.ready()) getWritableDatabase().delete("sites", null, null); }
    Map<String, Boolean> choices(String site) {
        Map<String, Boolean> out = new TreeMap<>();
        for (String k : new String[]{"camera", "microphone", "location", "protected video"}) { Boolean b = choice(site, k); if (b != null) out.put(k, b); }
        return out;
    }
}
