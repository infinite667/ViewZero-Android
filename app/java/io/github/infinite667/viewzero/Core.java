package io.github.infinite667.viewzero;

import android.content.Context;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;

/** The Rust part, which ViewZero shares with its versions for other systems. */
final class Core {
    static { System.loadLibrary("viewzero"); }
    static final ExecutorService WORK = Executors.newFixedThreadPool(2);
    private static final CountDownLatch READY = new CountDownLatch(1);
    private static boolean started;
    /** False when the lists could not be read, and nothing is blocked. */
    static volatile boolean ready;

    static native boolean load(byte[] lists);
    static native boolean blocked(String url, String page, String kind);
    static native boolean popup(String url, String page);
    static native String hide(String url, String classes, String ids);
    static native String resolve(String input, String base);
    static native boolean allowed(String url);
    static native String host(String url);
    static native String origin(String url);
    /** Null: open it. Empty: warn first. Otherwise: open this address instead. */
    static native String step(int tab, String url);
    static native String failed(int tab);
    static native void arrived(int tab, String url);
    static native void accept(String url);
    static native void opened(int tab, String page);
    static native void show(int tab, boolean on);
    static native void clear(int tab);
    static native boolean advert(int tab, boolean clicked, String to);
    // ---- The Vault. Numbers: 0 is fine, 1 a wrong password or file, 2 changed or locked, 3 the storage.
    static native byte[] vaultDevice(String path);
    static native int vaultCreate(String path, String master, byte[] secret, byte[] sealed, int memory);
    static native int vaultOpen(String path, String master, byte[] secret);
    static native int vaultOpenWith(String path, byte[] key);
    static native byte[] vaultKey();
    static native void vaultLock();
    static native boolean vaultIsOpen();
    static native String vaultList();
    static native int vaultSave(long id, String site, String user, String pass);
    static native int vaultDelete(long id);
    static native int vaultMerge(String list);
    static native int vaultMaster(String old, byte[] secret, String fresh, byte[] next, byte[] sealed, int memory);
    static native int vaultBackup(String master, byte[] secret, String target, int memory);
    static native String vaultRead(String path, String master);
    static native String vaultSuggest();
    static native byte[] unpack(byte[] data, int plain);

    /** Reads the lists beside the first screen, so that it does not wait for them. */
    static synchronized void start(Context c) {
        if (started) return;
        started = true;
        Context app = c.getApplicationContext();
        Thread t = new Thread(() -> {
            try { ready = load(asset(app, "filters.bin")); } catch (IOException e) { android.util.Log.e("ViewZero", "lists", e); }
            READY.countDown();
        }, "lists");
        t.start();
    }
    /** The first page waits for the lists, so no advert slips through at the start. */
    static boolean unwanted(String url, String page, String kind) {
        try { READY.await(4, TimeUnit.SECONDS); } catch (InterruptedException e) { return false; }
        return blocked(url, page, kind);
    }
    /** What to hide, once the lists are there. */
    static String hidden(String page, String classes, String ids) {
        try { READY.await(4, TimeUnit.SECONDS); } catch (InterruptedException e) { return ""; }
        return hide(page, classes, ids);
    }
    static byte[] asset(Context c, String name) throws IOException {
        try (InputStream in = c.getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(in.available(), 1024));
            byte[] b = new byte[1 << 16];
            for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
            return out.toByteArray();
        }
    }
    static String text(Context c, String name) {
        try { return new String(asset(c, name), StandardCharsets.UTF_8); } catch (IOException e) { return ""; }
    }
}
