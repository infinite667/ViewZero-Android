package io.github.infinite667.viewzero;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.media.MediaScannerConnection;
import android.net.*;
import android.os.*;
import android.text.format.Formatter;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.json.*;

/**
 * Downloads torrents, in a process of its own that exists only while it is needed. Everything here happens on one thread.
 * The list of torrents is encrypted like the history. The screens read it through a binder and send orders as intents.
 */
public final class Downloader extends Service {
    static final String FOLDER = "ViewZero torrents";
    private static final int WORKING = 1, READ = IBinder.FIRST_CALL_TRANSACTION, LARGEST = 10 << 20;
    private static final byte[] LIST = {'l'}, FILE = {'f'};
    private final List<JSONObject> rows = new ArrayList<>();
    private final Set<Long> live = new HashSet<>();
    private Handler hand;
    private HandlerThread thread;
    private Safe safe;
    private File list;
    private volatile String shown = "[]";
    private boolean engine, front;
    private int last, ticks;
    private PowerManager.WakeLock wake;

    /** What the screens may read, as text. */
    private final Binder door = new Binder() {
        @Override protected boolean onTransact(int code, Parcel in, Parcel out, int flags) throws RemoteException {
            if (code != READ) return super.onTransact(code, in, out, flags);
            out.writeString(shown);
            return true;
        }
    };
    static String read(IBinder b) {
        Parcel in = Parcel.obtain(), out = Parcel.obtain();
        try { return b.transact(READ, in, out, 0) ? out.readString() : null; }
        catch (RemoteException e) { return null; }
        finally { in.recycle(); out.recycle(); }
    }
    static File base() { return new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), FOLDER); }

    @Override public void onCreate() {
        super.onCreate();
        safe = new Safe(this);
        list = new File(getNoBackupFilesDir(), "torrents");
        NotificationManager n = getSystemService(NotificationManager.class);
        NotificationChannel busy = new NotificationChannel("torrents", "Torrents being downloaded", NotificationManager.IMPORTANCE_LOW);
        busy.setShowBadge(false);
        n.createNotificationChannel(busy);
        n.createNotificationChannel(new NotificationChannel("finished", "Finished torrents", NotificationManager.IMPORTANCE_DEFAULT));
        wake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ViewZero:torrents");
        wake.setReferenceCounted(false);
        thread = new HandlerThread("torrents");
        thread.start();
        hand = new Handler(thread.getLooper());
        hand.post(this::load);
    }
    @Override public IBinder onBind(Intent i) { return door; }
    @Override public int onStartCommand(Intent i, int flags, int id) {
        // Android ends an app that promises this and then does not do it, so it comes before everything else.
        if (i != null && i.getBooleanExtra("run", false)) show(note("Starting…", 0, true));
        hand.post(() -> { last = id; if (i != null) obey(i); step(); });
        return START_NOT_STICKY;
    }
    /** Android 15 allows this kind of work for six hours a day. */
    @Override public void onTimeout(int id, int kind) {
        stopForeground(STOP_FOREGROUND_REMOVE);
        front = false;
        hand.post(() -> { for (JSONObject r : rows) if (busy(r)) halt(r, "Android stopped it because it ran for a long time"); step(); });
    }
    @Override public void onDestroy() {
        hand.post(() -> { quit(); thread.quitSafely(); });
        super.onDestroy();
    }

    // ---- What is remembered
    private File bytes(long id) { return new File(list, id + ".torrent"); }
    private void load() {
        list.mkdirs();
        if (!safe.ready()) return;
        try {
            String s = safe.open(Files.readAllBytes(new File(list, "list").toPath()), LIST);
            JSONArray a = new JSONArray(s == null ? "[]" : s);
            for (int i = 0; i < a.length(); i++) {
                JSONObject r = a.getJSONObject(i);
                // Android or the phone ended ViewZero in the middle of it.
                if (busy(r)) r.put("state", "paused");
                r.remove("rate");
                rows.add(r);
            }
        } catch (IOException | JSONException e) { /* The first time there is none. */ }
        publish();
    }
    private void save() {
        publish();
        if (!safe.ready()) return;
        write(new File(list, "list"), safe.seal(new JSONArray(rows).toString(), LIST));
    }
    private static void write(File f, byte[] data) {
        File next = new File(f.getPath() + ".new");
        try {
            Files.write(next.toPath(), data);
            Files.move(next.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) { next.delete(); }
    }
    private byte[] kept(long id) {
        try {
            String s = safe.ready() ? safe.open(Files.readAllBytes(bytes(id).toPath()), FILE) : null;
            return s == null ? null : android.util.Base64.decode(s, android.util.Base64.NO_WRAP);
        } catch (IOException | IllegalArgumentException e) { return null; }
    }
    private void keep(long id, byte[] data) {
        if (safe.ready()) write(bytes(id), safe.seal(android.util.Base64.encodeToString(data, android.util.Base64.NO_WRAP), FILE));
    }
    private void publish() {
        JSONArray a = new JSONArray();
        for (JSONObject r : rows) try {
            JSONObject o = new JSONObject();
            for (String k : new String[]{"id", "name", "state", "done", "total", "rate", "peers", "error", "folder", "single", "uri"}) if (r.has(k)) o.put(k, r.get(k));
            a.put(o);
        } catch (JSONException e) { /* It has only plain values. */ }
        shown = a.toString();
    }
    private JSONObject row(long id) {
        for (JSONObject r : rows) if (r.optLong("id") == id) return r;
        return null;
    }
    private static boolean busy(JSONObject r) { String s = r.optString("state"); return s.equals("search") || s.equals("active"); }
    private static void put(JSONObject r, String k, Object v) { try { r.put(k, v); } catch (JSONException e) { throw new IllegalStateException(e); } }

    // ---- Orders
    private void obey(Intent i) {
        String what = String.valueOf(i.getStringExtra("do"));
        if (what.equals("add")) { fresh(i); return; }
        JSONObject r = row(i.getLongExtra("id", 0));
        if (r == null) return;
        switch (what) {
            case "pause": if (busy(r)) halt(r, ""); break;
            case "resume": if (!busy(r) && !r.optString("state").equals("finished")) { put(r, "mobile", metered()); begin(r); } break;
            case "remove": remove(r, i.getBooleanExtra("files", false)); break;
        }
        save();
    }
    private void fresh(Intent i) {
        String link = i.getStringExtra("link"), path = i.getStringExtra("file");
        byte[] data = null;
        if (path != null) {
            File f = new File(path);
            try { if (f.length() <= LARGEST) data = Files.readAllBytes(f.toPath()); } catch (IOException e) { /* Told below. */ }
            f.delete();
        }
        if (link == null && data == null) return;
        for (JSONObject r : rows) if (link != null && link.equals(r.optString("link")) && !r.optString("state").equals("finished")) { if (!busy(r)) begin(r); save(); return; }
        JSONObject r = new JSONObject();
        long id = System.currentTimeMillis();
        while (row(id) != null) id++;
        put(r, "id", id);
        put(r, "name", i.getStringExtra("name"));
        put(r, "folder", "");
        put(r, "mobile", metered());
        if (link != null) put(r, "link", link);
        if (data != null) keep(id, data);
        rows.add(r);
        begin(r);
        save();
    }
    private void begin(JSONObject r) {
        long id = r.optLong("id");
        put(r, "error", "");
        put(r, "state", "search");
        if (!engine) {
            base().mkdirs();
            String wrong = Torrents.begin(base().getPath());
            if (wrong != null) { fail(r, "The torrent downloader could not start"); android.util.Log.w("ViewZero", wrong); return; }
            engine = true;
        }
        if (live.contains(id)) { Torrents.pause(id, false); return; }
        byte[] data = kept(id);
        if (data == null && r.optString("link").isEmpty()) { fail(r, "The torrent file is missing"); return; }
        Torrents.add(id, r.optString("link"), data, r.optString("folder"));
        live.add(id);
    }
    private void halt(JSONObject r, String why) {
        put(r, "state", "paused");
        put(r, "error", why);
        r.remove("rate");
        if (live.contains(r.optLong("id"))) Torrents.pause(r.optLong("id"), true);
    }
    private void fail(JSONObject r, String why) {
        put(r, "state", "error");
        put(r, "error", why);
        r.remove("rate");
        if (live.remove(r.optLong("id"))) Torrents.remove(r.optLong("id"), false);
    }
    private void remove(JSONObject r, boolean files) {
        long id = r.optLong("id");
        String folder = r.optString("folder"), names = r.optString("files");
        // While it still looks for the file list, the engine cleans up what it may just be making.
        if (live.remove(id)) Torrents.remove(id, files);
        if (files && !folder.isEmpty()) delete(new File(folder), names);
        bytes(id).delete();
        rows.remove(r);
    }
    /** Deletes only the files of this torrent, and then the folders that are empty. */
    private static void delete(File folder, String names) {
        if (!base().equals(folder.getParentFile())) return;
        for (String n : names.split("\n")) {
            if (n.isEmpty()) continue;
            File f = new File(folder, n);
            f.delete();
            for (File up = f.getParentFile(); up != null && !up.equals(folder) && up.delete(); ) up = up.getParentFile();
        }
        folder.delete();
    }
    private boolean metered() { return getSystemService(ConnectivityManager.class).isActiveNetworkMetered(); }

    // ---- Every second while something is downloading
    private final Runnable tick = this::step;
    private void step() {
        hand.removeCallbacks(tick);
        if (engine) look();
        boolean any = false;
        for (JSONObject r : rows) any |= busy(r);
        publish();
        if (any) {
            if (!wake.isHeld()) wake.acquire(7 * 3_600_000L);
            if (front) tell();
            hand.postDelayed(tick, 1000);
            return;
        }
        quit();
        save();
        if (front) { stopForeground(STOP_FOREGROUND_REMOVE); front = false; }
        // Not when another order is already on its way.
        stopSelf(last);
    }
    private void quit() {
        if (engine) Torrents.end();
        engine = false;
        live.clear();
        if (wake.isHeld()) wake.release();
    }
    private void look() {
        boolean changed = false, mobile = ++ticks % 5 == 0 && metered();
        try {
            JSONArray a = new JSONArray(String.valueOf(Torrents.report()));
            for (int i = 0; i < a.length(); i++) {
                JSONObject n = a.getJSONObject(i);
                long id = n.getLong("key");
                JSONObject r = row(id);
                if (r == null) continue;
                String state = n.getString("state");
                // Also while it is paused, so that a later start finds the same folder again.
                if (!busy(r) && (state.equals("search") || state.equals("error") || !r.optString("files").isEmpty())) continue;
                if (state.equals("error")) { fail(r, n.optString("error")); changed = true; continue; }
                if (state.equals("search")) { if (mobile && !r.optBoolean("mobile")) { halt(r, "Wi-Fi is gone"); changed = true; } continue; }
                if (r.optString("files").isEmpty()) {
                    String files = String.valueOf(Torrents.files(id));
                    byte[] data = Torrents.bytes(id);
                    if (data != null) keep(id, data);
                    put(r, "files", files);
                    put(r, "single", files.indexOf('\n') < 0 ? files : "");
                    put(r, "folder", n.getString("folder"));
                    if (!n.isNull("name")) put(r, "name", n.getString("name"));
                    changed = true;
                }
                if (!busy(r)) continue;
                for (String k : new String[]{"done", "total", "rate", "peers"}) put(r, k, n.optLong(k));
                if (state.equals("finished")) { finished(r); changed = true; continue; }
                long need = n.optLong("total") - n.optLong("done"), room = base().getUsableSpace();
                // A phone without any free space stops working well, so some stays.
                if (room > 0 && need + (200L << 20) > room) { halt(r, "Not enough space: " + Formatter.formatShortFileSize(this, need) + " more needed"); changed = true; }
                else if (mobile && !r.optBoolean("mobile")) { halt(r, "Wi-Fi is gone"); changed = true; }
                else put(r, "state", "active");
            }
        } catch (JSONException e) { android.util.Log.w("ViewZero", "torrents", e); }
        if (changed) save();
    }
    private void finished(JSONObject r) {
        long id = r.optLong("id");
        put(r, "state", "finished");
        r.remove("rate");
        r.remove("link");
        live.remove(id);
        Torrents.remove(id, false);
        bytes(id).delete();
        // Other apps, such as a video player, find the files only after this.
        List<String> all = new ArrayList<>();
        for (String n : r.optString("files").split("\n")) all.add(new File(r.optString("folder"), n).getPath());
        boolean single = all.size() == 1;
        MediaScannerConnection.scanFile(this, all.toArray(new String[0]), null, (path, uri) -> { if (single && uri != null) hand.post(() -> { put(r, "uri", uri.toString()); save(); }); });
        Notification n = new Notification.Builder(this, "finished").setSmallIcon(R.drawable.i_down).setColor(Ui.TONE).setContentTitle("Torrent downloaded").setContentText(r.optString("name"))
            .setVisibility(Notification.VISIBILITY_PRIVATE).setAutoCancel(true).setContentIntent(open()).build();
        getSystemService(NotificationManager.class).notify("done", (int) id, n);
    }

    // ---- The notification, which Android wants to see while this runs
    private PendingIntent open() {
        return PendingIntent.getActivity(this, 1, new Intent(this, Main.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("go", "downloads"), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }
    private Notification note(String text, int percent, boolean unknown) {
        return new Notification.Builder(this, "torrents").setSmallIcon(R.drawable.i_down).setColor(Ui.TONE).setContentTitle("Downloading torrents").setContentText(text)
            .setProgress(100, percent, unknown).setOngoing(true).setOnlyAlertOnce(true).setVisibility(Notification.VISIBILITY_PRIVATE).setContentIntent(open()).build();
    }
    private void show(Notification n) {
        if (Build.VERSION.SDK_INT >= 29) startForeground(WORKING, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC); else startForeground(WORKING, n);
        front = true;
    }
    private void tell() {
        long done = 0, total = 0, rate = 0;
        int n = 0;
        String name = "";
        for (JSONObject r : rows) if (busy(r)) { n++; name = r.optString("name"); done += r.optLong("done"); total += r.optLong("total"); rate += r.optLong("rate"); }
        String text = (n > 1 ? n + " torrents" : name) + (rate > 0 ? "  ·  " + Formatter.formatShortFileSize(this, rate) + "/s" : "");
        getSystemService(NotificationManager.class).notify(WORKING, note(text, total == 0 ? 0 : (int) (done * 100 / total), total == 0));
    }
}
