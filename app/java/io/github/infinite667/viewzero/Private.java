package io.github.infinite667.viewzero;

import android.content.Intent;
import android.os.*;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.webkit.*;
import android.widget.FrameLayout;
import java.io.File;
import java.util.*;

/** Private tabs. They run in a process of their own with their own web data, which is deleted. */
public final class Private extends Main {
    static final String NAME = "private";
    @Override protected void onCreate(Bundle b) {
        if (!started) {
            wipe(getDataDir());
            WebView.setDataDirectorySuffix(NAME);
        }
        super.onCreate(null);
        if (Build.VERSION.SDK_INT < 33) getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false);
    }
    @Override boolean secret() { return true; }
    @Override protected void onDestroy() {
        super.onDestroy();
        if (!isFinishing()) return;
        // The process ends right after, before the engine can write again. Main deletes what is left.
        wipe(getDataDir());
        android.os.Process.killProcess(android.os.Process.myPid());
    }
    /** Deletes the web data of private tabs. Only while no private window is open. */
    static void wipe(File data) {
        for (File in : new File[]{data, new File(data, "cache")}) {
            File[] list = in.listFiles((d, n) -> n.endsWith("_" + NAME));
            if (list != null) for (File f : list) delete(f);
        }
    }
    static void delete(File f) {
        File[] list = f.isDirectory() && !java.nio.file.Files.isSymbolicLink(f.toPath()) ? f.listFiles() : null;
        if (list != null) for (File c : list) delete(c);
        f.delete();
    }

    // ---- The lock
    @Override void started() { bar(); }
    private Lock lock;
    private View wall;
    private Intent held;
    private int depth;
    private boolean chooser;
    private long left;
    private final List<View> hidden = new ArrayList<>();
    @Override boolean barred() { return wall != null; }
    @Override void enter(Intent i) { if (wall != null) held = i; else super.enter(i); }
    private void bar() {
        if (wall != null) root.removeView(wall);
        else {
            if (lock == null) lock = new Lock(this);
            full(null, null);
            depth = sheets.size();
            for (int i = 0; i < root.getChildCount(); i++) if (root.getChildAt(i).getVisibility() == View.VISIBLE) { hidden.add(root.getChildAt(i)); root.getChildAt(i).setVisibility(View.INVISIBLE); }
        }
        wall = lock.screen(this::unbar, this::normal);
        root.addView(wall, new FrameLayout.LayoutParams(Ui.FULL, Ui.FULL));
    }
    private void unbar() {
        if (wall == null) return;
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(root.getWindowToken(), 0);
        root.removeView(wall);
        wall = null;
        for (View v : hidden) v.setVisibility(View.VISIBLE);
        hidden.clear();
        root.requestFocus();
        if (awake) live();
        Intent i = held;
        held = null;
        if (i != null) super.enter(i);
    }
    @Override protected void onNewIntent(Intent i) {
        // A file chooser that was left behind does not keep the tabs open.
        if (chooser && wall == null) { chooser = false; bar(); }
        super.onNewIntent(i);
    }
    @Override protected void onStart() {
        super.onStart();
        if (chooser && SystemClock.elapsedRealtime() - left > 60_000 && wall == null) bar();
        else if (wall != null) bar();
    }
    @Override protected void onStop() {
        super.onStop();
        left = SystemClock.elapsedRealtime();
        if (!chooser && wall == null && !isFinishing()) bar();
    }
    @Override public void startActivityForResult(Intent i, int code, Bundle b) { super.startActivityForResult(i, code, b); chooser = code >= 0; }
    @Override protected void onActivityResult(int code, int result, Intent i) {
        chooser = false;
        if (code == Lock.OWNER) { if (result == RESULT_OK) lock.choose(this::unbar); }
        else super.onActivityResult(code, result, i);
    }
    @Override public void onBackPressed() {
        if (wall == null || sheets.size() > depth) super.onBackPressed(); else normal();
    }
    /** Shows the other tabs again. These stay open. */
    void normal() { startActivity(new Intent(this, Main.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("go", wall == null ? "tabs" : "")); }
}
