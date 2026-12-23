package io.github.infinite667.viewzero;

import android.app.ActivityManager;
import android.content.*;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.net.Uri;
import android.os.*;
import android.security.keystore.*;
import android.text.InputType;
import android.util.Base64;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.function.*;
import javax.crypto.*;
import javax.crypto.spec.*;
import org.json.*;

/** The saved passwords: opening them, filling them in and saving new ones. The encryption is in the Rust part. */
final class Vault {
    static final class Entry {
        final long id, changed; final String site, user, pass;
        Entry(long id, String site, String user, String pass, long changed) { this.id = id; this.site = site; this.user = user; this.pass = pass; this.changed = changed; }
        String name() { return user.isEmpty() ? "No user name" : user; }
    }
    static final int SAVE = 4, OPEN = 5;
    private static final String DEVICE = "vault-device", FINGER = "vault-finger", PIN = "vault-pin";
    private static final long REST = 10 * 60_000;
    private final Main main;
    private final File file;
    private long used;
    private String script;

    Vault(Main main) {
        this.main = main;
        file = new File(main.getFilesDir(), "passwords.vault");
    }
    boolean exists() { return file.exists(); }
    boolean open() { return Core.vaultIsOpen(); }
    void touch() { used = SystemClock.elapsedRealtime(); }
    void lock() { Core.vaultLock(); }
    private final Runnable watch = this::rest;
    /** Locks after ten minutes without use. */
    void rest() {
        main.hand.removeCallbacks(watch);
        if (!open() || main.store.on("vault_stay")) return;
        long left = used + REST - SystemClock.elapsedRealtime();
        if (left <= 0) { lock(); main.vaultChanged(); } else main.hand.postDelayed(watch, left + 500);
    }
    List<Entry> list() {
        List<Entry> out = new ArrayList<>();
        String s = Core.vaultList();
        if (s == null || s.isEmpty()) return out;
        String[] p = s.split("\0", -1);
        for (int i = 0; i + 4 < p.length; i += 5) out.add(new Entry(Long.parseLong(p[i]), p[i + 1], p[i + 2], p[i + 3], Long.parseLong(p[i + 4])));
        out.sort(Comparator.comparing((Entry e) -> Core.host(e.site)).thenComparing(e -> e.user));
        return out;
    }
    List<Entry> at(String site) {
        List<Entry> out = list();
        out.removeIf(e -> !e.site.equals(site));
        return out;
    }

    // ---- The key store of the phone
    private static SecretKey key(String name, boolean finger) throws GeneralSecurityException, IOException {
        KeyStore k = KeyStore.getInstance("AndroidKeyStore");
        k.load(null);
        SecretKey old = (SecretKey) k.getKey(name, null);
        if (old != null) return old;
        KeyGenParameterSpec.Builder b = new KeyGenParameterSpec.Builder(name, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256);
        if (finger) b.setUserAuthenticationRequired(true).setInvalidatedByBiometricEnrollment(true);
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        g.init(b.build());
        return g.generateKey();
    }
    static Cipher cipher(String name, boolean finger, byte[] iv) throws GeneralSecurityException, IOException {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        if (iv == null) c.init(Cipher.ENCRYPT_MODE, key(name, finger)); else c.init(Cipher.DECRYPT_MODE, key(name, finger), new GCMParameterSpec(128, iv));
        return c;
    }
    private static byte[] seal(Cipher c, byte[] data) throws GeneralSecurityException {
        byte[] body = c.doFinal(data), out = Arrays.copyOf(c.getIV(), 12 + body.length);
        System.arraycopy(body, 0, out, 12, body.length);
        return out;
    }
    /** The secret that ties the file to this phone. Null when the phone cannot open it. */
    private byte[] secret() {
        byte[] s = Core.vaultDevice(file.getPath());
        if (s == null || s.length < 13) return null;
        try { return cipher(DEVICE, false, Arrays.copyOf(s, 12)).doFinal(s, 12, s.length - 12); }
        catch (GeneralSecurityException | IOException e) { return null; }
    }
    private int memory() {
        ActivityManager.MemoryInfo m = new ActivityManager.MemoryInfo();
        main.getSystemService(ActivityManager.class).getMemoryInfo(m);
        return (m.totalMem > 3_300_000_000L ? 256 : 64) * 1024;
    }
    private static String why(int code) {
        return code == 1 ? "That master password is not right." : code == 2 ? "The Vault changed. Unlock it again." : "The passwords could not be read or saved on this phone.";
    }

    // ---- Questions with fields
    static void hide(EditText e, boolean digits) {
        e.setSingleLine(true);
        e.setInputType(digits ? InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        e.setTypeface(android.graphics.Typeface.DEFAULT);
    }
    static void forget(String key) {
        try { KeyStore k = KeyStore.getInstance("AndroidKeyStore"); k.load(null); k.deleteEntry(key); } catch (GeneralSecurityException | IOException e) { /* Nothing was there. */ }
    }
    interface Check { /** Calls `done` with a text for the person, or with null to close. */ void run(String[] values, Consumer<String> done); }
    /** A star before a name hides what is typed there, and # does that for digits. */
    Sheet form(String title, String text, String[] names, String[] values, String button, Check check) {
        Sheet s = new Sheet(main, title, text);
        EditText[] all = new EditText[names.length];
        TextView note = Ui.text(main, "", 13.5f, Ui.RED);
        note.setPadding(Ui.dp(main, 20), Ui.dp(main, 8), Ui.dp(main, 20), 0);
        note.setVisibility(View.GONE);
        boolean[] busy = {false};
        Runnable go = () -> {
            if (busy[0]) return;
            String[] v = new String[all.length];
            for (int i = 0; i < v.length; i++) v[i] = all[i].getText().toString();
            busy[0] = true;
            note.setTextColor(Ui.MUTED);
            note.setText("One moment…");
            note.setVisibility(View.VISIBLE);
            check.run(v, bad -> {
                busy[0] = false;
                if (bad == null) { s.done(); return; }
                note.setTextColor(Ui.RED);
                note.setText(bad);
                if (all.length == 1) all[0].selectAll();
            });
        };
        for (int i = 0; i < names.length; i++) {
            boolean pin = names[i].startsWith("#"), hide = pin || names[i].startsWith("*");
            EditText e = all[i] = new EditText(main);
            e.setBackground(Ui.round(main, Ui.CARD, 14));
            e.setHint(hide ? names[i].substring(1) : names[i]);
            e.setTextColor(Ui.WHITE);
            e.setHintTextColor(Ui.MUTED);
            e.setTextSize(15.5f);
            e.setPadding(Ui.dp(main, 16), Ui.dp(main, 13), Ui.dp(main, 16), Ui.dp(main, 13));
            if (hide) hide(e, pin);
            else { e.setSingleLine(true); e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS); e.setTypeface(android.graphics.Typeface.DEFAULT); }
            e.setImeOptions((i == names.length - 1 ? EditorInfo.IME_ACTION_DONE : EditorInfo.IME_ACTION_NEXT) | EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
            e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
            if (values != null) e.setText(values[i]);
            int after = i + 1;
            e.setOnEditorActionListener((v, a, k) -> {
                if (k == null || k.getAction() == KeyEvent.ACTION_UP) { if (after < all.length) all[after].requestFocus(); else go.run(); }
                return true;
            });
            s.body.addView(e, Ui.gap(Ui.size(Ui.FULL, Ui.WRAP), main, 18, 8, 18, 0));
        }
        s.body.addView(note);
        s.body.addView(Ui.action(main, button, true, go), Ui.gap(Ui.size(Ui.FULL, Ui.WRAP), main, 18, 12, 18, 0));
        all[0].requestFocus();
        all[0].postDelayed(() -> main.keys(all[0]), 200);
        return s;
    }
    private void work(IntSupplier job, IntConsumer done) {
        Core.WORK.execute(() -> { int r = job.getAsInt(); main.runOnUiThread(() -> done.accept(r)); });
    }
    private void opened() { touch(); rest(); main.vaultChanged(); }

    void create(Runnable then) {
        form("Choose a master password", "It opens all saved passwords. ViewZero never stores or sends it. If you forget it, nobody can recover your passwords, so write it down in a safe place.",
            new String[]{"*Master password, at least 10 characters", "*The same again"}, null, "Create the Vault", (v, done) -> {
                if (v[0].length() < 10) { done.accept("Use at least 10 characters. A few random words work well."); return; }
                if (!v[0].equals(v[1])) { done.accept("The two entries are not the same."); return; }
                byte[] secret = new byte[32], sealed;
                new SecureRandom().nextBytes(secret);
                try { sealed = seal(cipher(DEVICE, false, null), secret); }
                catch (GeneralSecurityException | IOException e) { done.accept("The key store of this phone did not answer."); return; }
                work(() -> Core.vaultCreate(file.getPath(), v[0], secret, sealed, memory()), r -> {
                    done.accept(r == 0 ? null : why(r));
                    if (r != 0) return;
                    main.store.set("vault_finger", "");
                    noPin();
                    opened();
                    then.run();
                    Sheet s = new Sheet(main, "A quicker way to unlock?", "Your master password always works too. You can change this later in the Vault.");
                    if (canFinger()) s.choice("Use fingerprint", true, () -> finger(true));
                    s.choice("Use a PIN", !canFinger(), () -> pin(() -> {})).choice("Not now", false, () -> {}).show();
                });
            }).show();
    }
    /** Runs `then` once the Vault is open. */
    void unlock(Runnable then) {
        if (!exists()) { create(then); return; }
        if (open()) { touch(); then.run(); return; }
        String saved = main.store.text("vault_finger");
        if (saved.isEmpty() || !canFinger()) { byPin(then); return; }
        byte[] b = Base64.decode(saved, Base64.NO_WRAP);
        Cipher c;
        try { c = cipher(FINGER, true, Arrays.copyOf(b, 12)); }
        catch (GeneralSecurityException | IOException e) { finger(false); byPin(then); return; }
        prompt("Unlock the Vault", pinned() ? "Use PIN" : "Use master password", c, k -> {
            byte[] key;
            try { key = k.doFinal(b, 12, b.length - 12); } catch (GeneralSecurityException e) { typed(then); return; }
            int r = Core.vaultOpenWith(file.getPath(), key);
            Arrays.fill(key, (byte) 0);
            if (r == 0) { opened(); then.run(); } else { finger(false); byPin(then); }
        }, () -> byPin(then));
    }
    void typed(Runnable then) {
        form("Unlock the Vault", null, new String[]{"*Master password"}, null, "Unlock", (v, done) -> {
            byte[] secret = secret();
            if (secret == null) { done.accept("This phone can't open the file. Restore a backup instead."); return; }
            work(() -> Core.vaultOpen(file.getPath(), v[0], secret), r -> { done.accept(r == 0 ? null : why(r)); if (r == 0) { opened(); then.run(); } });
        }).show();
    }

    // ---- Fingerprint
    boolean canFinger() {
        BiometricManager m = main.getSystemService(BiometricManager.class);
        if (m == null) return false;
        return (Build.VERSION.SDK_INT >= 30 ? m.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) : m.canAuthenticate()) == BiometricManager.BIOMETRIC_SUCCESS;
    }
    boolean fingered() { return !main.store.text("vault_finger").isEmpty(); }
    void finger(boolean on) {
        if (!on) {
            main.store.set("vault_finger", "");
            forget(FINGER);
            main.vaultChanged();
            return;
        }
        Cipher c;
        try { finger(false); c = cipher(FINGER, true, null); }
        catch (GeneralSecurityException | IOException e) { main.say("This phone can't protect the Vault with a fingerprint", null, null); return; }
        prompt("Use your fingerprint for the Vault", "Cancel", c, k -> {
            byte[] key = Core.vaultKey();
            if (key == null) return;
            try { main.store.set("vault_finger", Base64.encodeToString(seal(k, key), Base64.NO_WRAP)); } catch (GeneralSecurityException e) { return; }
            Arrays.fill(key, (byte) 0);
            main.vaultChanged();
            main.say("Your fingerprint now opens the Vault", null, null);
        }, () -> {});
    }
    void prompt(String title, String other, Cipher c, Consumer<Cipher> yes, Runnable no) {
        BiometricPrompt.Builder b = new BiometricPrompt.Builder(main).setTitle(title).setNegativeButton(other, main.getMainExecutor(), (d, w) -> no.run());
        if (Build.VERSION.SDK_INT >= 30) b.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG);
        b.build().authenticate(new BiometricPrompt.CryptoObject(c), new CancellationSignal(), main.getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
            @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult r) { yes.accept(r.getCryptoObject().getCipher()); }
            @Override public void onAuthenticationError(int code, CharSequence s) { if (code == BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT || code == BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT_PERMANENT) no.run(); }
        });
    }

    // ---- PIN
    /**
     * The key of the Vault, sealed with a key made from the PIN and from a key that never leaves the key store
     * of this phone. A copy of the file is of no use for guessing, and ten wrong tries delete it.
     */
    private File pinFile() { return new File(main.getFilesDir(), "vault.pin"); }
    boolean pinned() { return pinFile().exists(); }
    void noPin() { pinFile().delete(); forget(PIN); }
    void pin(Runnable then) {
        form("Choose a PIN for the Vault", "Your master password always works too.", new String[]{"#PIN, at least 6 digits", "#The same again"}, null, "Save", (v, done) -> {
            if (v[0].length() < 6) { done.accept("Use at least 6 digits."); return; }
            if (!v[0].equals(v[1])) { done.accept("The two entries are not the same."); return; }
            if (v[0].chars().distinct().count() == 1 || "01234567890123456789".contains(v[0]) || "98765432109876543210".contains(v[0])) { done.accept("That PIN is too easy to guess."); return; }
            byte[] key = Core.vaultKey();
            if (key == null) { done.accept("The Vault is locked. Unlock it first."); return; }
            work(() -> {
                try {
                    byte[] salt = new byte[16];
                    new SecureRandom().nextBytes(salt);
                    noPin();
                    Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
                    c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(Lock.check(PIN, v[0], salt), "AES"));
                    org.json.JSONObject o = Lock.with(new org.json.JSONObject(), "salt", Base64.encodeToString(salt, Base64.NO_WRAP));
                    return Lock.write(pinFile(), Lock.with(o, "key", Base64.encodeToString(seal(c, key), Base64.NO_WRAP))) ? 0 : 1;
                } catch (GeneralSecurityException | IOException e) { return 1; }
                finally { Arrays.fill(key, (byte) 0); }
            }, r -> {
                done.accept(r == 0 ? null : "The key store of this phone did not answer. Try again.");
                if (r != 0) return;
                touch();
                main.vaultChanged();
                main.say("Your PIN now opens the Vault", null, null);
                then.run();
            });
        }).show();
    }
    /** Null when the PIN opened the Vault, or else a text for the person. */
    private String tryPin(String typed) {
        synchronized (Lock.class) {
            if (!pinned()) return "The PIN is gone. Use the master password.";
            org.json.JSONObject o = Lock.read(pinFile());
            long left = Lock.wait(o);
            if (left > 0) return Lock.later(left);
            // Counted before the check, so that closing the app does not give a free try.
            int wrong = o.optInt("wrong") + 1;
            if (!Lock.write(pinFile(), Lock.with(Lock.with(o, "wrong", wrong), "last", SystemClock.elapsedRealtime()))) return "This phone has no space left.";
            byte[] key = null;
            try {
                byte[] b = Base64.decode(o.optString("key"), Base64.NO_WRAP);
                Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
                c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(Lock.check(PIN, typed, Base64.decode(o.optString("salt"), Base64.NO_WRAP)), "AES"), new GCMParameterSpec(128, b, 0, 12));
                key = c.doFinal(b, 12, b.length - 12);
                int r = Core.vaultOpenWith(file.getPath(), key);
                if (r != 0) { noPin(); return "This PIN does not fit the Vault any more. Use the master password."; }
                Lock.write(pinFile(), Lock.with(o, "wrong", 0));
                return null;
            } catch (AEADBadTagException e) {
                if (wrong < 10) return "That PIN is not right.";
                noPin();
                return "Ten wrong tries, so the PIN is gone. Use the master password.";
            } catch (GeneralSecurityException | IOException | IllegalArgumentException e) { return "The key store of this phone did not answer. Use the master password."; }
            finally { if (key != null) Arrays.fill(key, (byte) 0); }
        }
    }
    void byPin(Runnable then) {
        if (!pinned()) { typed(then); return; }
        Sheet s = form("Unlock the Vault", null, new String[]{"#PIN"}, null, "Unlock", (v, done) -> Core.WORK.execute(() -> {
            String bad = tryPin(v[0]);
            main.runOnUiThread(() -> { done.accept(bad); if (bad == null) { opened(); then.run(); } else if (!pinned()) main.vaultChanged(); });
        }));
        s.body.addView(Ui.action(main, "Use master password", false, () -> { s.done(); typed(then); }), Ui.gap(Ui.size(Ui.FULL, Ui.WRAP), main, 18, 8, 18, 0));
        s.show();
    }

    // ---- Changing things
    void edit(Entry e, String site) {
        form(e == null ? "Add a password" : "Change this password", null, new String[]{"Site, such as example.com", "User name", "Password"},
            new String[]{e == null ? site : e.site, e == null ? "" : e.user, e == null ? "" : e.pass}, "Save", (v, done) -> {
                String at = v[0].trim();
                String from = at.contains(" ") ? null : Core.resolve(at, "https://www.google.com/search");
                from = from == null || !at.contains(".") && !at.contains("localhost") ? null : Core.origin(from);
                if (from == null) { done.accept("Enter the address of the site, such as example.com."); return; }
                if (v[2].isEmpty()) { done.accept("Enter a password."); return; }
                int r = Core.vaultSave(e == null ? 0 : e.id, from, v[1].trim(), v[2]);
                done.accept(r == 0 ? null : why(r));
                main.vaultChanged();
            }).show();
    }
    void delete(Entry e) {
        new Sheet(main, "Delete this password?", e.name() + " for " + Core.host(e.site) + ". This cannot be undone.")
            .choice("Delete", true, () -> { int r = Core.vaultDelete(e.id); if (r != 0) main.say(why(r), null, null); main.vaultChanged(); }).choice("Cancel", false, () -> {}).show();
    }
    void master() {
        form("New master password", null, new String[]{"*Master password you have now", "*New master password, at least 10 characters", "*The new one again"}, null, "Save", (v, done) -> {
            if (v[1].length() < 10) { done.accept("Use at least 10 characters. A few random words work well."); return; }
            if (!v[1].equals(v[2])) { done.accept("The two entries are not the same."); return; }
            byte[] old = secret(), fresh = new byte[32], sealed;
            new SecureRandom().nextBytes(fresh);
            try { sealed = seal(cipher(DEVICE, false, null), fresh); } catch (GeneralSecurityException | IOException e) { done.accept("The key store of this phone did not answer."); return; }
            work(() -> Core.vaultMaster(v[0], old, v[1], fresh, sealed, memory()), r -> {
                done.accept(r == 0 ? null : why(r));
                if (r != 0) return;
                boolean had = fingered() || pinned();
                finger(false);
                noPin();
                main.vaultChanged();
                main.say(had ? "Master password changed. Set the fingerprint or PIN again." : "Master password changed", null, null);
            });
        }).show();
    }
    private String waiting;
    void backup() {
        form("Back up the Vault", "The backup is encrypted. It opens on any phone or PC with the master password.", new String[]{"*Master password"}, null, "Choose where", (v, done) -> {
            File temp = new File(main.getCacheDir(), "backup.vault");
            temp.delete();
            byte[] secret = secret();
            work(() -> Core.vaultBackup(v[0], secret, temp.getPath(), 256 * 1024), r -> {
                done.accept(r == 0 ? null : why(r));
                if (r != 0) return;
                try { main.startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, "ViewZero passwords.vault"), SAVE); }
                catch (ActivityNotFoundException e) { temp.delete(); main.say("This phone has no app to save files", null, null); }
            });
        }).show();
    }
    void bring() {
        try { main.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), OPEN); }
        catch (ActivityNotFoundException e) { main.say("This phone has no app to open files", null, null); }
    }
    void picked(int code, Uri u) {
        File temp = new File(main.getCacheDir(), code == SAVE ? "backup.vault" : "import.tmp");
        if (u == null || !"content".equals(u.getScheme())) { temp.delete(); return; }
        Core.WORK.execute(() -> {
            boolean ok = false;
            try (InputStream in = code == SAVE ? new FileInputStream(temp) : main.getContentResolver().openInputStream(u);
                 OutputStream out = code == SAVE ? main.getContentResolver().openOutputStream(u, "wt") : new FileOutputStream(temp)) {
                byte[] b = new byte[1 << 16];
                long all = 0;
                for (int n; (n = in.read(b)) > 0 && all < 20 << 20; all += n) out.write(b, 0, n);
                ok = true;
            } catch (IOException | RuntimeException e) { /* Told below. */ }
            boolean fine = ok;
            if (code == SAVE) { temp.delete(); main.runOnUiThread(() -> main.say(fine ? "Backup saved. It opens with your master password." : "The backup could not be saved", null, null)); return; }
            byte[] device = fine ? Core.vaultDevice(temp.getPath()) : null;
            String csv = device == null && fine ? csv(temp) : null;
            if (device == null || device.length > 0) temp.delete();
            main.runOnUiThread(() -> {
                if (!fine) main.say("The file could not be read", null, null);
                else if (device != null && device.length > 0) main.say("That file only opens on its own device. Use Back up there.", null, null);
                else if (device != null) form("Open the backup", null, new String[]{"*Master password of the backup"}, null, "Bring in", (v, done) -> {
                    String[] got = {null};
                    work(() -> { got[0] = Core.vaultRead(temp.getPath(), v[0]); return got[0] == null ? 1 : 0; }, r -> {
                        done.accept(r == 0 ? null : why(r));
                        if (r != 0) return;
                        temp.delete();
                        List<String> three = new ArrayList<>();
                        String[] p = got[0].split("\0", -1);
                        for (int i = 0; i + 4 < p.length; i += 5) three.addAll(Arrays.asList(p[i + 1], p[i + 2], p[i + 3]));
                        merge(three);
                    });
                }).show();
                else if (csv == null) main.say("No passwords were found in that file", null, null);
                else merge(Arrays.asList(csv.split("\0", -1)));
            });
        });
    }
    private void merge(List<String> three) {
        unlock(() -> {
            int before = list().size(), r = Core.vaultMerge(String.join("\0", three)), added = list().size() - before;
            main.vaultChanged();
            main.say(r != 0 ? why(r) : added == 0 ? "Everything in that file was here already" : added == 1 ? "1 password was added" : added + " passwords were added", null, null);
        });
    }
    /** The file that other browsers export: a line with names first, then one line for each password. */
    private static String csv(File f) {
        String s;
        try { s = new String(java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8); } catch (IOException e) { return null; }
        if (s.startsWith("\ufeff")) s = s.substring(1);
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i <= s.length(); i++) {
            char c = i < s.length() ? s.charAt(i) : '\n';
            if (quoted && i < s.length()) {
                if (c != '"') cell.append(c);
                else if (i + 1 < s.length() && s.charAt(i + 1) == '"') { cell.append('"'); i++; }
                else quoted = false;
            } else if (c == '"') quoted = true;
            else if (c == ',' || c == '\n') {
                row.add(cell.toString());
                cell.setLength(0);
                if (c == '\n') { rows.add(row); row = new ArrayList<>(); }
            } else if (c != '\r') cell.append(c);
        }
        int url = -1, user = -1, pass = -1;
        List<String> head = rows.get(0);
        for (int i = 0; i < head.size(); i++) {
            String h = head.get(i).trim().toLowerCase(Locale.ROOT);
            if (url < 0 && (h.equals("url") || h.equals("login_uri") || h.equals("website"))) url = i;
            if (user < 0 && (h.equals("username") || h.equals("login_username") || h.equals("user name"))) user = i;
            if (pass < 0 && (h.equals("password") || h.equals("login_password"))) pass = i;
        }
        if (url < 0 || pass < 0) return null;
        List<String> out = new ArrayList<>();
        for (List<String> r : rows.subList(1, rows.size())) {
            if (r.size() <= Math.max(url, Math.max(user, pass)) || r.get(pass).isEmpty()) continue;
            String from = Core.origin(r.get(url).trim());
            if (from != null) out.addAll(Arrays.asList(from, user < 0 ? "" : r.get(user), r.get(pass)));
        }
        return out.isEmpty() ? null : String.join("\0", out);
    }

    // ---- On a page
    String script(String fill, boolean fresh) {
        if (script == null) script = Core.text(main, "login.js").trim();
        return script + "(" + fill + "," + fresh + ")";
    }
    void fill(Tab t, String site, String user, String pass, boolean fresh) {
        touch();
        t.run(script(new JSONArray(Arrays.asList(site, user, pass)).toString(), fresh), v -> { if (v == null || !v.contains("true")) main.say("The login fields are not there any more", null, null); });
    }
    /** Everything for the site in front. */
    void choose(Tab t) {
        String site = t.form.site;
        unlock(() -> {
            if (main.front() != t || !t.form.site.equals(site)) return;
            List<Entry> l = at(site);
            Sheet s = new Sheet(main, l.isEmpty() ? "Nothing is saved for this site" : "Log in to " + Core.host(site), null);
            for (Entry e : l) s.item(R.drawable.i_key, e.name(), null, () -> fill(t, site, e.user, e.pass, false));
            s.item(R.drawable.i_star, "Suggest a strong password", null, () -> fill(t, site, "", Core.vaultSuggest(), true));
            s.item(R.drawable.i_gear, "Open the Vault", null, () -> main.page("vault")).show();
        });
    }
    /** The person signed in somewhere. Asks what to do with the password that they typed. */
    void offer(String site, String user, String pass) {
        if (!exists() || main.secret() || !main.store.on("passwords") || Boolean.FALSE.equals(main.store.choice(site, "passwords"))) return;
        String who = (user.isEmpty() ? "" : user + " · ") + Core.host(site);
        if (open()) {
            Entry old = null;
            for (Entry e : at(site)) {
                if (e.pass.equals(pass) && (user.isEmpty() || e.user.equals(user))) return;
                if (e.user.equals(user)) old = e;
            }
            if (old != null) { replace(old, pass, who); return; }
        }
        new Sheet(main, "Save this password?", who)
            .choice(open() ? "Save" : "Unlock and save", true, () -> unlock(() -> {
                for (Entry e : at(site)) {
                    if (!e.user.equals(user)) continue;
                    if (e.pass.equals(pass)) main.say("This password was already saved", null, null); else replace(e, pass, who);
                    return;
                }
                save(0, site, user, pass);
            }))
            .choice("Not now", false, () -> {}).choice("Never for this site", false, () -> main.store.choose(site, "passwords", false, true)).careful().show();
    }
    private void replace(Entry old, String pass, String who) {
        new Sheet(main, "Update this password?", who).choice("Update", true, () -> save(old.id, old.site, old.user, pass))
            .choice("Keep both", false, () -> save(0, old.site, old.user, pass)).choice("Not now", false, () -> {}).show();
    }
    private void save(long id, String site, String user, String pass) {
        int r = Core.vaultSave(id, site, user, pass);
        main.say(r == 0 ? "Password saved in ViewZero" : why(r), null, null);
        main.vaultChanged();
    }
    private int copies;
    void copy(String s) {
        ClipboardManager c = main.getSystemService(ClipboardManager.class);
        ClipData d = ClipData.newPlainText("ViewZero", s);
        PersistableBundle b = new PersistableBundle();
        b.putBoolean("android.content.extra.IS_SENSITIVE", true);
        d.getDescription().setExtras(b);
        c.setPrimaryClip(d);
        int mine = ++copies;
        ClipboardManager.OnPrimaryClipChangedListener other = () -> copies++;
        main.hand.postDelayed(() -> { if (mine == copies) c.addPrimaryClipChangedListener(other); }, 500);
        main.hand.postDelayed(() -> { c.removePrimaryClipChangedListener(other); if (mine == copies) c.clearPrimaryClip(); }, 30_000);
        main.say("Copied. It leaves the clipboard after 30 seconds.", null, null);
    }
}
