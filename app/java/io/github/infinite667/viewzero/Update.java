package io.github.infinite667.viewzero;

import android.app.PendingIntent;
import android.content.*;
import android.content.pm.*;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import org.json.*;

/**
 * Finds a newer ViewZero for Android on GitHub. Nothing is downloaded or installed until the person asks.
 * Android only accepts a file with the same signature as the app that is there.
 */
final class Update {
    enum State { UNKNOWN, CHECKING, LATEST, FOUND, GETTING, INSTALLING, FAILED }
    static final class Release {
        final String version, hash; final long size;
        Release(String version, String hash, long size) { this.version = version; this.hash = hash; this.size = size; }
        String page() { return "https://github.com/infinite667/ViewZero-Android/releases/tag/" + TAG + version; }
    }
    private static final String TAG = "v", FILE = "ViewZero-Android.apk", DONE = "io.github.infinite667.viewzero.INSTALLED";
    private static final int LARGEST = 15 << 20;
    private static final long DAY = 24 * 3_600_000L;
    static State state = State.UNKNOWN;
    static Release found;
    static String wrong = "";
    static int part;
    private static long last;
    private final Main main;
    /** Waits for the person to allow ViewZero to install, in the settings of the phone. */
    private boolean asked;
    private BroadcastReceiver answer;
    private final Runnable silent = () -> { if (state == State.INSTALLING) stop(); };
    Update(Main main) { this.main = main; }

    static boolean offered() { return Made.UPDATES; }
    static boolean waiting() { return found != null && state != State.INSTALLING; }
    private void set(State s) { state = s; main.updateChanged(); }
    private void fail(String s) { wrong = s; set(State.FAILED); }

    // ---- Looking
    /** At every start, like on Windows, and once a day while ViewZero stays open. */
    void look(boolean now) {
        if (!Made.UPDATES || main.secret() || state == State.CHECKING || state == State.GETTING || state == State.INSTALLING) return;
        if (!now) {
            if (!main.store.on("app_updates")) return;
            if (found != null) { ready(); return; }
            if (last > 0 && SystemClock.elapsedRealtime() - last < 60_000) return;
        }
        last = SystemClock.elapsedRealtime();
        String mine = version();
        set(State.CHECKING);
        Core.WORK.execute(() -> {
            Release r = null;
            boolean ok = false;
            HttpURLConnection c = null;
            try {
                c = open(Made.LIST);
                try (InputStream in = c.getInputStream()) {
                    ByteArrayOutputStream b = new ByteArrayOutputStream();
                    copy(in, b, 1 << 16, null, 0);
                    r = read(new String(b.toByteArray(), StandardCharsets.UTF_8), mine);
                    ok = true;
                }
            } catch (IOException | JSONException e) { /* Told below. */ }
            finally { if (c != null) c.disconnect(); }
            Release got = r;
            boolean fine = ok;
            main.runOnUiThread(() -> {
                if (!fine) { if (now) fail("ViewZero could not reach GitHub"); else set(State.UNKNOWN); return; }
                main.store.time("update_time", System.currentTimeMillis());
                found = got;
                set(got == null ? State.LATEST : State.FOUND);
                if (got != null && !now) ready();
            });
        });
    }
    private void ready() { main.say("ViewZero " + found.version + " is ready", "Update", this::offer); }
    /** Milliseconds since the last answer. */
    private long since() {
        long gone = System.currentTimeMillis() - main.store.time("update_time");
        return gone < 0 ? DAY : gone;
    }
    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15_000);
        c.setReadTimeout(20_000);
        c.setRequestProperty("User-Agent", "ViewZero");
        return c;
    }
    private interface Tell { void at(long bytes); }
    private static long copy(InputStream in, OutputStream out, long most, Tell tell, long step) throws IOException {
        byte[] b = new byte[1 << 16];
        long all = 0, told = 0;
        for (int n; (n = in.read(b)) > 0; ) {
            out.write(b, 0, n);
            if ((all += n) > most) throw new IOException("size");
            if (tell != null && all - told >= step) tell.at(told = all);
        }
        return all;
    }
    /** Three numbers, or null. */
    static int[] numbers(String v) {
        if (!v.matches("\\d{1,5}\\.\\d{1,5}\\.\\d{1,5}")) return null;
        String[] p = v.split("\\.");
        return new int[]{Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2])};
    }
    private static boolean newer(String a, String b) {
        int[] x = numbers(a), y = numbers(b);
        if (x == null || y == null) return false;
        for (int i = 0; i < 3; i++) if (x[i] != y[i]) return x[i] > y[i];
        return false;
    }
    /** The small file beside each release names its version, size and checksum. GitHub's API would allow only 60 questions an hour. */
    private static Release read(String text, String mine) throws JSONException {
        JSONObject o = new JSONObject(text);
        String v = o.getString("version"), hash = o.getString("sha256");
        long size = o.getLong("size");
        if (numbers(v) == null || !hash.matches("[0-9a-f]{64}") || size < 500_000 || size > LARGEST) throw new JSONException("release");
        return newer(v, mine) ? new Release(v, hash, size) : null;
    }
    private String version() {
        try { return main.getPackageManager().getPackageInfo(main.getPackageName(), 0).versionName; } catch (PackageManager.NameNotFoundException e) { return ""; }
    }

    // ---- Installing
    String says() {
        switch (state) {
            case CHECKING: return "Checking…";
            case LATEST: return "You have the newest version";
            case FOUND: return "ViewZero " + found.version + " is ready";
            case GETTING: return "Downloading, " + part + "%";
            case INSTALLING: return "Installing…";
            case FAILED: return wrong;
            default: return "From GitHub, after asking you";
        }
    }
    void press() { if (waiting() && state != State.GETTING && state != State.CHECKING) offer(); else look(true); }
    void offer() {
        Release r = found;
        if (r == null) return;
        new Sheet(main, "Update to ViewZero " + r.version + "?", "Downloads " + android.text.format.Formatter.formatShortFileSize(main, r.size) + " from GitHub. ViewZero closes while Android installs it. Your data stays.")
            .choice("Update", true, this::start).choice("What's new", false, () -> { main.leave(); main.fresh(r.page(), true); }).choice("Later", false, () -> {}).show();
    }
    private void start() {
        if (main.getPackageManager().canRequestPackageInstalls()) { get(); return; }
        new Sheet(main, "Allow ViewZero to install updates", "Android asks for this once. On the next screen, turn on \"Allow from this source\", then come back.").choice("Continue", true, () -> {
            asked = true;
            try { main.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + main.getPackageName()))); }
            catch (ActivityNotFoundException e) { asked = false; fail("This phone does not allow it"); }
        }).choice("Cancel", false, () -> {}).show();
    }
    /** The update was not installed. Told as soon as ViewZero is in front again, because Android or the phone may cover it. */
    private boolean stopped;
    private void stop() {
        set(State.FOUND);
        stopped = true;
        if (main.awake) tell();
    }
    /** Samsung's Auto Blocker stops apps from outside the stores, and does not tell the app that asked. */
    private void tell() {
        if (!stopped || found == null) return;
        stopped = false;
        boolean samsung = Build.MANUFACTURER.equalsIgnoreCase("samsung");
        Sheet s = new Sheet(main, "The update was not installed", samsung
            ? "If you did not cancel it, Auto Blocker on your phone has probably stopped it. It blocks apps that do not come from an app store.\n\nTo update, open Settings, \"Security and privacy\", \"Auto Blocker\" and turn it off. Update ViewZero, then turn it on again."
            : "If you did not cancel it, a protection on your phone has probably stopped it. You still have the version from before, and your data is safe.");
        if (samsung) s.choice("Open the phone's settings", true, () -> {
            try { main.startActivity(new Intent(Settings.ACTION_SECURITY_SETTINGS)); } catch (ActivityNotFoundException | SecurityException e) { main.say("Open the settings of your phone yourself", null, null); }
        });
        s.choice("Try again", !samsung, this::start).choice("Later", false, () -> {}).show();
    }
    /** The person came back to ViewZero. */
    void back() {
        if (state != State.UNKNOWN && since() >= DAY) main.hand.postDelayed(() -> { if (main.awake) look(false); }, 3000);
        if (asked) { asked = false; if (main.getPackageManager().canRequestPackageInstalls()) get(); else stop(); return; }
        tell();
        if (state == State.INSTALLING) main.hand.postDelayed(() -> { if (state == State.INSTALLING && main.awake) stop(); }, 4000);
    }
    private void get() {
        Release r = found;
        if (r == null || state == State.GETTING) return;
        part = 0;
        set(State.GETTING);
        Core.WORK.execute(() -> {
            File f = new File(main.getCacheDir(), "update.apk");
            String bad = null;
            HttpURLConnection c = null;
            try {
                c = open(Made.FILES + TAG + r.version + "/" + FILE);
                MessageDigest d = MessageDigest.getInstance("SHA-256");
                long size;
                try (InputStream in = c.getInputStream(); OutputStream out = new DigestOutputStream(new FileOutputStream(f), d)) {
                    size = copy(in, out, LARGEST, n -> main.runOnUiThread(() -> { part = (int) Math.min(99, n * 100 / r.size); main.updateChanged(); }), r.size / 20 + 1);
                }
                StringBuilder s = new StringBuilder();
                for (byte x : d.digest()) s.append(String.format("%02x", x));
                if (size != r.size || !s.toString().equals(r.hash)) bad = "The download did not match its checksum";
                else if (!ours(f, r)) bad = "The download is not a newer ViewZero";
            } catch (IOException | NoSuchAlgorithmException e) { bad = "The download stopped. Try again."; }
            finally { if (c != null) c.disconnect(); }
            String why = bad;
            if (why == null) try { install(f); } catch (IOException | RuntimeException e) { why = "Android could not start the update"; }
            f.delete();
            String say = why;
            main.runOnUiThread(() -> { if (say != null) { if (say.startsWith("The download did") || say.startsWith("The download is")) found = null; fail(say); main.say(say, null, null); } });
        });
    }
    private boolean ours(File f, Release r) {
        try {
            PackageManager m = main.getPackageManager();
            PackageInfo n = m.getPackageArchiveInfo(f.getPath(), 0);
            return n != null && n.packageName.equals(main.getPackageName()) && r.version.equals(n.versionName) && n.getLongVersionCode() > m.getPackageInfo(main.getPackageName(), 0).getLongVersionCode();
        } catch (PackageManager.NameNotFoundException e) { return false; }
    }
    @SuppressWarnings("deprecation")
    private void install(File f) throws IOException {
        PackageInstaller p = main.getPackageManager().getPackageInstaller();
        for (PackageInstaller.SessionInfo old : p.getMySessions()) try { p.abandonSession(old.getSessionId()); } catch (SecurityException e) { /* It is gone. */ }
        PackageInstaller.SessionParams o = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        o.setAppPackageName(main.getPackageName());
        o.setSize(f.length());
        int id = p.createSession(o);
        try (PackageInstaller.Session s = p.openSession(id)) {
            try (InputStream in = new FileInputStream(f); OutputStream out = s.openWrite("base.apk", 0, f.length())) {
                copy(in, out, LARGEST, null, 0);
                s.fsync(out);
            }
            main.runOnUiThread(this::listen);
            PendingIntent t = PendingIntent.getBroadcast(main, 0, new Intent(DONE).setPackage(main.getPackageName()), PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0));
            main.runOnUiThread(() -> { set(State.INSTALLING); main.hand.postDelayed(silent, 12_000); });
            s.commit(t.getIntentSender());
        } catch (IOException | RuntimeException e) { p.abandonSession(id); throw e; }
    }
    @SuppressWarnings("deprecation")
    private void listen() {
        if (answer != null) return;
        answer = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                main.hand.removeCallbacks(silent);
                int s = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
                if (s == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    Intent ask = i.getParcelableExtra(Intent.EXTRA_INTENT);
                    try { if (ask != null) main.startActivity(ask); } catch (ActivityNotFoundException | SecurityException e) { fail("Android could not start the update"); }
                } else if (s == PackageInstaller.STATUS_FAILURE || s == PackageInstaller.STATUS_FAILURE_ABORTED || s == PackageInstaller.STATUS_FAILURE_BLOCKED) stop();
                else if (s != PackageInstaller.STATUS_SUCCESS) { fail(s == PackageInstaller.STATUS_FAILURE_STORAGE ? "This phone has no space left" : "Android refused the update"); main.say(wrong, null, null); }
            }
        };
        IntentFilter f = new IntentFilter(DONE);
        if (Build.VERSION.SDK_INT >= 33) main.registerReceiver(answer, f, Context.RECEIVER_NOT_EXPORTED); else main.registerReceiver(answer, f, "io.github.infinite667.viewzero.OWN", null);
    }
    void drop() { main.hand.removeCallbacks(silent); if (answer != null) main.unregisterReceiver(answer); answer = null; }
}
