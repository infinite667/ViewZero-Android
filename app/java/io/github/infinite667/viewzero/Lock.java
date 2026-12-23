package io.github.infinite667.viewzero;

import android.app.KeyguardManager;
import android.content.Intent;
import android.os.SystemClock;
import android.security.keystore.*;
import android.text.InputType;
import android.util.Base64;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.function.Consumer;
import javax.crypto.*;
import javax.crypto.spec.PBEKeySpec;
import org.json.*;

/**
 * The PIN or password in front of private tabs. Only a check value is kept. It needs a key that never leaves
 * the key store of this phone, so a copy of the file is of no use for guessing.
 */
final class Lock {
    static final int OWNER = 6;
    private static final String CHECK = "private-check", FINGER = "private-finger";
    private final Main main;
    private final File file;
    Lock(Main main) { this.main = main; file = new File(main.getFilesDir(), "private.lock"); }

    // ---- What is stored. Both processes use it, so it is read each time.
    private JSONObject read() { return read(file); }
    private boolean write(JSONObject o) { return write(file, o); }
    static JSONObject read(File file) {
        try { return new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8)); } catch (IOException | JSONException e) { return new JSONObject(); }
    }
    static boolean write(File file, JSONObject o) {
        File next = new File(file.getPath() + ".new");
        try {
            Files.write(next.toPath(), o.toString().getBytes(StandardCharsets.UTF_8));
            Files.move(next.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            return true;
        } catch (IOException e) { return false; }
    }
    static JSONObject with(JSONObject o, String key, Object value) {
        try { return o.put(key, value); } catch (JSONException e) { throw new IllegalStateException(e); }
    }
    /** Whether a lock was set. A damaged file still counts as locked. */
    boolean exists() { return file.exists(); }
    boolean digits() { return read().optBoolean("pin"); }
    boolean fingered() { return read().optBoolean("finger") && main.vault.canFinger(); }

    static byte[] check(String name, String typed, byte[] salt) throws GeneralSecurityException, IOException {
        KeyStore k = KeyStore.getInstance("AndroidKeyStore");
        k.load(null);
        SecretKey key = (SecretKey) k.getKey(name, null);
        if (key == null) {
            KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, "AndroidKeyStore");
            g.init(new KeyGenParameterSpec.Builder(name, KeyProperties.PURPOSE_SIGN).build());
            key = g.generateKey();
        }
        byte[] slow = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(new PBEKeySpec(typed.toCharArray(), salt, 120_000, 256)).getEncoded();
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(key);
        return m.doFinal(slow);
    }
    /** Milliseconds until the next try. Five wrong ones cost half a minute, and more of them ever longer. */
    static long wait(JSONObject o) {
        int wrong = o.optInt("wrong");
        if (wrong < 5) return 0;
        long pause = Math.min(3_600_000, 30_000L << Math.min(7, wrong - 5)), now = SystemClock.elapsedRealtime(), last = o.optLong("last");
        // Counted since the phone started, because anyone can move its clock.
        return Math.max(0, pause - (now >= last ? now - last : now));
    }
    static String later(long left) { return "Too many wrong tries. Wait " + (left > 90_000 ? left / 60_000 + 1 + " minutes." : left / 1000 + 1 + " seconds."); }
    /** Answers with null when it is right, or with a text for the person. */
    private void test(String typed, Consumer<String> done) {
        Core.WORK.execute(() -> {
            String bad;
            synchronized (Lock.class) {
                JSONObject o = read();
                long left = wait(o);
                if (left > 0) bad = later(left);
                else try {
                    // Counted before the check, so that closing the app does not give a free try.
                    int wrong = o.optInt("wrong");
                    boolean kept = write(with(with(o, "wrong", wrong + 1), "last", SystemClock.elapsedRealtime()));
                    boolean right = kept && MessageDigest.isEqual(check(CHECK, typed, Base64.decode(o.optString("salt"), Base64.NO_WRAP)), Base64.decode(o.optString("check"), Base64.NO_WRAP));
                    if (right) write(with(o, "wrong", 0));
                    bad = right ? null : o.optBoolean("pin") ? "That PIN is not right." : "That password is not right.";
                } catch (GeneralSecurityException | IOException | IllegalArgumentException e) { bad = "The key store of this phone did not answer. Try again."; }
            }
            String say = bad;
            main.runOnUiThread(() -> done.accept(say));
        });
    }

    // ---- Setting it
    void choose(Runnable then) {
        new Sheet(main, "Lock private tabs", "Choose what opens them.").choice("PIN", true, () -> set(true, then)).choice("Password", false, () -> set(false, then)).show();
    }
    private void set(boolean pin, Runnable then) {
        String mark = pin ? "#" : "*";
        main.vault.form(pin ? "Choose a PIN" : "Choose a password", "ViewZero asks for it each time you go to private tabs.", new String[]{mark + (pin ? "PIN, at least 4 digits" : "Password, at least 6 characters"), mark + "The same again"}, null, "Save", (v, done) -> {
            if (v[0].length() < (pin ? 4 : 6)) { done.accept(pin ? "Use at least 4 digits." : "Use at least 6 characters."); return; }
            if (!v[0].equals(v[1])) { done.accept("The two entries are not the same."); return; }
            Core.WORK.execute(() -> {
                boolean ok = false;
                try {
                    byte[] salt = new byte[16];
                    new SecureRandom().nextBytes(salt);
                    JSONObject o = new JSONObject();
                    with(with(with(o, "pin", pin), "salt", Base64.encodeToString(salt, Base64.NO_WRAP)), "check", Base64.encodeToString(check(CHECK, v[0], salt), Base64.NO_WRAP));
                    synchronized (Lock.class) { ok = write(with(o, "finger", read().optBoolean("finger"))); }
                } catch (GeneralSecurityException | IOException e) { /* Told below. */ }
                boolean fine = ok;
                main.runOnUiThread(() -> {
                    done.accept(fine ? null : "The key store of this phone did not answer. Try again.");
                    if (!fine) return;
                    if (fingered() || !main.vault.canFinger()) { then.run(); return; }
                    new Sheet(main, "Use your fingerprint too?", "It uses the fingerprints of this phone. The " + (pin ? "PIN" : "password") + " always works as well.")
                        .choice("Use fingerprint", true, () -> { finger(true); then.run(); }).choice("Not now", false, then).otherwise(then).show();
                });
            });
        }).show();
    }
    private void finger(boolean on) {
        Vault.forget(FINGER);
        write(with(read(), "finger", on));
    }
    /** The line in Settings. */
    void settings(Runnable changed) {
        if (!exists()) { choose(changed); return; }
        String what = digits() ? "PIN" : "Password";
        main.vault.form("Private tab lock", null, new String[]{(digits() ? "#" : "*") + what + " you have now"}, null, "Continue", (v, done) -> test(v[0], bad -> {
            done.accept(bad);
            if (bad != null) return;
            Sheet s = new Sheet(main, "Private tab lock", null).item(R.drawable.i_lock, "Change the PIN or password", null, () -> choose(changed));
            if (main.vault.canFinger()) s.item(R.drawable.i_finger, fingered() ? "Stop using the fingerprint" : "Use your fingerprint too", null, () -> { finger(!fingered()); changed.run(); });
            s.show();
        })).show();
    }

    // ---- The screen in front of private tabs
    View screen(Runnable open, Runnable away) {
        LinearLayout l = Ui.box(main, true);
        l.setGravity(Gravity.CENTER_HORIZONTAL);
        l.setPadding(Ui.dp(main, 28), Ui.dp(main, 84), Ui.dp(main, 28), Ui.dp(main, 24));
        ScrollView all = new ScrollView(main);
        all.setBackgroundColor(0xff130f20);
        all.setClickable(true);
        all.setFillViewport(true);
        all.addView(l);
        l.addView(Ui.icon(main, R.drawable.i_mask, Ui.ACCENT), Ui.size(Ui.dp(main, 60), Ui.dp(main, 60)));
        boolean set = exists(), pin = digits();
        TextView title = Ui.text(main, set ? "Private tabs are locked" : "Lock your private tabs", 21, Ui.WHITE);
        title.setTypeface(Ui.BOLD);
        title.setGravity(Gravity.CENTER);
        l.addView(title, Ui.gap(Ui.size(Ui.FULL, Ui.WRAP), main, 0, 14, 0, 6));
        TextView note = Ui.text(main, set ? "Enter your " + (pin ? "PIN" : "password") + "." : "Set a PIN or a password first. Only you can open private tabs then.", 14.5f, Ui.MUTED);
        note.setGravity(Gravity.CENTER);
        l.addView(note, Ui.gap(Ui.size(Ui.FULL, Ui.WRAP), main, 0, 0, 0, 14));
        if (set) {
            EditText e = new EditText(main);
            Vault.hide(e, pin);
            e.setBackground(Ui.round(main, Ui.CARD, 14));
            e.setHint(pin ? "PIN" : "Password");
            e.setHintTextColor(Ui.MUTED);
            e.setTextColor(Ui.WHITE);
            e.setTextSize(18);
            e.setGravity(Gravity.CENTER);
            e.setPadding(Ui.dp(main, 16), Ui.dp(main, 13), Ui.dp(main, 16), Ui.dp(main, 13));
            e.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
            e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
            boolean[] busy = {false};
            Runnable go = () -> {
                if (busy[0] || e.length() == 0) return;
                busy[0] = true;
                test(e.getText().toString(), bad -> {
                    busy[0] = false;
                    if (!all.isAttachedToWindow()) return;
                    if (bad == null) { open.run(); return; }
                    e.setText("");
                    note.setTextColor(Ui.RED);
                    note.setText(bad);
                });
            };
            e.setOnEditorActionListener((v, a, k) -> { if (k == null || k.getAction() == KeyEvent.ACTION_UP) go.run(); return true; });
            l.addView(e, Ui.gap(Ui.size(Ui.FULL, Ui.WRAP), main, 0, 0, 0, 10));
            l.addView(Ui.action(main, "Unlock", true, go), Ui.gap(Ui.size(Ui.FULL, Ui.WRAP), main, 0, 0, 0, 10));
            Runnable finger = () -> touch(() -> { if (all.isAttachedToWindow()) open.run(); });
            if (fingered()) {
                l.addView(Ui.action(main, "Use fingerprint", false, finger), Ui.gap(Ui.size(Ui.FULL, Ui.WRAP), main, 0, 0, 0, 10));
                all.postDelayed(() -> { if (all.isAttachedToWindow() && main.awake) finger.run(); }, 250);
            } else all.postDelayed(() -> { if (all.isAttachedToWindow() && main.awake) { e.requestFocus(); main.keys(e); } }, 250);
        } else {
            l.addView(Ui.action(main, "Choose a PIN", true, () -> set(true, open)), Ui.gap(Ui.size(Ui.FULL, Ui.WRAP), main, 0, 0, 0, 10));
            l.addView(Ui.action(main, "Choose a password", false, () -> set(false, open)), Ui.gap(Ui.size(Ui.FULL, Ui.WRAP), main, 0, 0, 0, 10));
        }
        l.addView(Ui.action(main, "Back to normal tabs", false, away), Ui.gap(Ui.size(Ui.FULL, Ui.WRAP), main, 0, 0, 0, 14));
        if (set) {
            TextView lost = Ui.text(main, "Forgot it?", 14, Ui.ACCENT);
            lost.setPadding(Ui.dp(main, 16), Ui.dp(main, 10), Ui.dp(main, 16), Ui.dp(main, 10));
            lost.setOnClickListener(v -> lost());
            l.addView(lost, Ui.size(Ui.WRAP, Ui.WRAP));
        }
        return all;
    }
    private void touch(Runnable open) {
        Cipher c;
        try { c = Vault.cipher(FINGER, true, null); }
        catch (GeneralSecurityException | IOException e) {
            // The fingerprints of the phone changed. The PIN or password has to turn this on again.
            finger(false);
            main.say("The fingerprints of this phone changed. Turn the fingerprint on again in Settings.", null, null);
            return;
        }
        main.vault.prompt("Unlock private tabs", digits() ? "Use PIN" : "Use password", c, k -> {
            try { k.doFinal(new byte[16]); } catch (GeneralSecurityException e) { return; }
            write(with(read(), "wrong", 0));
            open.run();
        }, () -> {});
    }
    /** Only who can unlock the phone itself may choose a new one. */
    @SuppressWarnings("deprecation")
    private void lost() {
        Intent i = main.getSystemService(KeyguardManager.class).createConfirmDeviceCredentialIntent("Reset the private tab lock", "Unlock your phone to choose a new PIN or password.");
        if (i == null) { new Sheet(main, "This phone has no screen lock", "ViewZero can't check that it is you. Set a screen lock in the settings of your phone, then try again.").choice("OK", true, () -> {}).show(); return; }
        main.startActivityForResult(i, OWNER);
    }
}
