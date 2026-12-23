package io.github.infinite667.viewzero;

import android.content.Context;
import java.io.*;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;

/**
 * Encrypts what ViewZero remembers about browsing, with AES-256-GCM. The key is kept in a file that only a second key can open,
 * and that one never leaves the key store of the phone. So a copy of the files is of no use elsewhere.
 */
final class Safe {
    private static final String NAME = "viewzero-data";
    private static final int WRAPPED = 1, BARE = 0;
    private final File file;
    private final Thread loader;
    private final SecureRandom random = new SecureRandom();
    private SecretKeySpec key, names;
    /** The phone gave up the old key for good, so what it had encrypted cannot be read any more. */
    private boolean lost;

    Safe(Context c) {
        file = new File(c.getNoBackupFilesDir(), "data.key");
        // The key store takes a moment, so it works while the screen is being built.
        loader = new Thread(this::load, "key");
        loader.start();
    }
    private void await() {
        boolean cut = false;
        while (loader.isAlive()) try { loader.join(); } catch (InterruptedException e) { cut = true; }
        if (cut) Thread.currentThread().interrupt();
    }
    /** False when the key store does not answer. Then nothing is read, written or deleted until the next start. */
    boolean ready() { await(); return key != null; }
    boolean lost() { await(); return lost; }

    private void load() {
        // Private tabs run in a second process, and both must get the same key.
        try (RandomAccessFile f = new RandomAccessFile(file.getPath() + ".lock", "rw"); FileLock l = f.getChannel().lock()) {
            byte[] raw = null;
            boolean gone = false;
            if (file.exists()) {
                byte[] all = Files.readAllBytes(file.toPath());
                if (all.length == 33 && all[0] == BARE) { raw = Arrays.copyOfRange(all, 1, 33); wrap(raw); }
                else for (int i = 0; i < 3 && raw == null; i++) {
                    if (i > 0) pause();
                    try {
                        raw = Vault.cipher(NAME, false, Arrays.copyOfRange(all, 1, 13)).doFinal(all, 13, all.length - 13);
                        gone = false;
                    } catch (AEADBadTagException | UnrecoverableKeyException | InvalidKeyException e) { gone = true; }
                    catch (GeneralSecurityException | IOException | RuntimeException e) { gone = false; }
                }
                if (raw == null && !gone) return;
            }
            if (raw == null) {
                raw = new byte[32];
                random.nextBytes(raw);
                // A phone whose key store fails still keeps its history. Each start tries again to lock the key away.
                if (!wrap(raw)) write(BARE, raw);
                lost = gone;
            }
            names = new SecretKeySpec(mac(new SecretKeySpec(raw, "HmacSHA256"), "names"), "HmacSHA256");
            key = new SecretKeySpec(mac(new SecretKeySpec(raw, "HmacSHA256"), "data"), "AES");
        } catch (IOException | RuntimeException e) { key = null; }
    }
    private static void pause() { try { Thread.sleep(100); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }
    private boolean wrap(byte[] raw) {
        for (int i = 0; i < 3; i++) {
            if (i > 0) pause();
            try {
                Cipher c = Vault.cipher(NAME, false, null);
                byte[] body = c.doFinal(raw), all = Arrays.copyOf(c.getIV(), 12 + body.length);
                System.arraycopy(body, 0, all, 12, body.length);
                write(WRAPPED, all);
                return true;
            } catch (GeneralSecurityException | IOException | RuntimeException e) { /* Once more. */ }
        }
        return false;
    }
    private void write(int kind, byte[] data) throws IOException {
        File next = new File(file.getPath() + ".new");
        try (FileOutputStream o = new FileOutputStream(next)) { o.write(kind); o.write(data); o.getFD().sync(); }
        Files.move(next.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
    private static byte[] mac(Key k, String s) {
        try {
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(k);
            return m.doFinal(s.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    /** Stands for a name, so that it can be found again without being written down. */
    byte[] name(String s) { await(); return mac(names, s); }
    private Cipher cipher;
    /** What belongs to one place cannot be opened in another. */
    synchronized byte[] seal(String text, byte[] place) {
        await();
        byte[] iv = new byte[12], in = text.getBytes(StandardCharsets.UTF_8);
        random.nextBytes(iv);
        try {
            if (cipher == null) cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
            cipher.updateAAD(place);
            byte[] out = Arrays.copyOf(iv, 28 + in.length);
            cipher.doFinal(in, 0, in.length, out, 12);
            return out;
        } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }
    /** Null when it is damaged. */
    synchronized String open(byte[] data, byte[] place) {
        await();
        if (data.length < 28) return null;
        try {
            if (cipher == null) cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, data, 0, 12));
            cipher.updateAAD(place);
            return new String(cipher.doFinal(data, 12, data.length - 12), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) { return null; }
    }
}
