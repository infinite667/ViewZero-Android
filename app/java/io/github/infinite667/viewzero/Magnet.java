package io.github.infinite667.viewzero;

import android.Manifest;
import android.content.*;
import android.net.*;
import android.os.*;
import android.provider.DocumentsContract;
import android.text.format.Formatter;
import java.io.*;
import java.net.URLDecoder;
import java.nio.file.Files;
import java.util.*;
import org.json.*;

/** Asks before a torrent is downloaded, and shows the ones there are. Downloader does the work. */
final class Magnet {
    private static final int LONGEST = 8000;
    static final int LARGEST = 10 << 20;
    private final Main main;
    private IBinder door;
    private boolean bound;
    Magnet(Main main) { this.main = main; }

    static boolean is(String s) {
        if (s == null || s.length() > LONGEST || !s.regionMatches(true, 0, "magnet:?", 0, 8) || !s.toLowerCase(Locale.ROOT).contains("xt=urn:bt")) return false;
        for (int i = 0; i < s.length(); i++) if (Character.isISOControl(s.charAt(i))) return false;
        return true;
    }
    static boolean file(String name, String type) { return name.toLowerCase(Locale.ROOT).endsWith(".torrent") || "application/x-bittorrent".equalsIgnoreCase(type); }
    /** The name in the link, which is only a hint. */
    static String title(String link) {
        for (String p : link.substring(8).split("&")) if (p.regionMatches(true, 0, "dn=", 0, 3)) try { return plain(URLDecoder.decode(p.substring(3), "UTF-8")); } catch (UnsupportedEncodingException | IllegalArgumentException e) { break; }
        return "Torrent";
    }
    static String plain(String s) {
        String t = s.replaceAll("[\\p{Cntrl}\\p{Cf}]", "").trim();
        return t.isEmpty() ? "Torrent" : t.length() > 150 ? t.substring(0, 149) + "…" : t;
    }
    private Sheet ask(String name, Runnable yes) {
        String text = name + "\n\nOther people who share this torrent can see your IP address. ViewZero only downloads and shares nothing back."
            + (main.secret() ? "\n\nThe torrent and its files stay after you close your private tabs." : "")
            + (main.getSystemService(ConnectivityManager.class).isActiveNetworkMetered() ? "\n\nYou are on mobile data." : "");
        return new Sheet(main, "Download this torrent?", text).choice("Download", true, () -> main.phone(yes, needs()));
    }
    private static String[] needs() {
        if (Build.VERSION.SDK_INT >= 33) return new String[]{Manifest.permission.POST_NOTIFICATIONS};
        return Build.VERSION.SDK_INT >= 30 ? new String[0] : new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE};
    }
    void offer(String link, Runnable other) {
        String name = title(link);
        ask(name, () -> start(new Intent().putExtra("link", link).putExtra("name", name))).choice("Open in another app", false, other).choice("Cancel", false, () -> {}).careful().show();
    }
    void offer(byte[] file, String name, Runnable save) {
        String title = plain(name.replaceFirst("(?i)\\.torrent$", ""));
        ask(title, () -> {
            File f = new File(main.getCacheDir(), "add-" + SystemClock.elapsedRealtimeNanos() + ".torrent");
            try { Files.write(f.toPath(), file); } catch (IOException e) { main.say("The torrent could not be saved", null, null); return; }
            start(new Intent().putExtra("file", f.getPath()).putExtra("name", title));
        }).choice("Save the torrent file", false, save).choice("Cancel", false, () -> {}).careful().show();
    }
    private void start(Intent i) {
        if (Build.VERSION.SDK_INT < 30 && main.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED) { main.say("ViewZero may not save files on this phone", null, null); return; }
        if (send(i.putExtra("do", "add"), true)) main.say("Torrent added", "Show", () -> main.page("downloads"));
    }
    private boolean send(Intent i, boolean run) {
        i.setClass(main, Downloader.class).putExtra("run", run);
        try { if (run) main.startForegroundService(i); else main.startService(i); return true; }
        // Android only allows it while ViewZero is in front.
        catch (IllegalStateException | SecurityException e) { main.say("The torrent downloader could not start", null, null); return false; }
    }
    void order(long id, String what) { send(new Intent().putExtra("do", what).putExtra("id", id), what.equals("resume")); }
    void remove(long id, boolean files) { send(new Intent().putExtra("do", "remove").putExtra("id", id).putExtra("files", files), false); }

    // ---- The list
    private final ServiceConnection line = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName n, IBinder b) { door = b; main.refreshed(); }
        @Override public void onServiceDisconnected(ComponentName n) { door = null; }
    };
    void watch(boolean on) {
        if (on == bound) return;
        bound = on;
        if (on) main.bindService(new Intent(main, Downloader.class), line, Context.BIND_AUTO_CREATE);
        else { main.unbindService(line); door = null; }
    }
    List<JSONObject> rows() {
        List<JSONObject> out = new ArrayList<>();
        String s = door == null ? null : Downloader.read(door);
        if (s != null) try { JSONArray a = new JSONArray(s); for (int i = a.length() - 1; i >= 0; i--) out.add(a.getJSONObject(i)); } catch (JSONException e) { /* Shows none. */ }
        return out;
    }
    static int percent(JSONObject r) {
        long all = r.optLong("total");
        return all <= 0 ? 0 : (int) Math.min(100, r.optLong("done") * 100 / all);
    }
    String detail(JSONObject r) {
        long done = r.optLong("done"), all = r.optLong("total"), rate = r.optLong("rate");
        String size = all == 0 ? "" : percent(r) + "% of " + Formatter.formatShortFileSize(main, all), why = r.optString("error");
        switch (r.optString("state")) {
            case "search": return "Looking for people who share it…";
            case "finished": return Formatter.formatShortFileSize(main, all) + "  ·  Torrent";
            case "paused": return (why.isEmpty() ? "Paused" : why) + (size.isEmpty() ? "" : "  ·  " + size);
            case "error": return why.isEmpty() ? "Failed" : why;
        }
        String left = "";
        if (rate > 0) {
            long s = (all - Math.min(done, all)) / rate;
            left = s >= 5400 ? "  ·  " + (s + 1800) / 3600 + " h left" : s >= 90 ? "  ·  " + (s + 30) / 60 + " min left" : s > 0 ? "  ·  " + s + " s left" : "";
        }
        long peers = r.optLong("peers");
        return size + "  ·  " + Formatter.formatShortFileSize(main, rate) + "/s  ·  " + peers + (peers == 1 ? " person" : " people") + left;
    }
    void open(JSONObject r) {
        String single = r.optString("single"), uri = r.optString("uri"), folder = new File(r.optString("folder")).getName();
        String where = "It is in Download/" + Downloader.FOLDER + "/" + folder;
        Intent i = new Intent(Intent.ACTION_VIEW).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if (!single.isEmpty() && !uri.isEmpty()) i.setData(Uri.parse(uri));
        else i.setDataAndType(DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Download/" + Downloader.FOLDER + "/" + folder), DocumentsContract.Document.MIME_TYPE_DIR);
        try { main.startActivity(i); } catch (ActivityNotFoundException | SecurityException e) { main.say(where, null, null); }
    }
}
