package io.github.infinite667.viewzero;

import android.webkit.*;

/** Deletes what browsing left behind. */
final class Clear {
    static void sites(Main m) {
        CookieManager.getInstance().removeAllCookies(null);
        CookieManager.getInstance().flush();
        WebStorage.getInstance().deleteAllData();
        GeolocationPermissions.getInstance().clearAll();
    }
    static void cache(Main m) {
        WebView w = new WebView(m);
        w.clearCache(true);
        w.destroy();
    }
    static void everything(Main m) {
        m.store.forgetSince(0);
        m.store.set("tabs", "[]");
        sites(m);
        cache(m);
    }
}
