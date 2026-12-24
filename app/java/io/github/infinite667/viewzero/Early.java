package io.github.infinite667.viewzero;

import android.net.Uri;
import android.webkit.WebView;
import java.lang.reflect.*;
import java.math.BigInteger;
import java.security.SecureRandom;
import java.util.*;
import org.chromium.support_lib_boundary.*;
import org.json.JSONArray;

/**
 * Runs assets/start.js in every page before the page's own code, and answers it.
 * Android has no function of its own for this. Its web engine has one, which Google's androidx.webkit library reaches the same way.
 */
final class Early {
    private static WebViewProviderFactoryBoundaryInterface engine;
    private static Set<String> can;
    private static String script;
    /** New for each start of ViewZero, and for the private tabs. */
    private static final String SECRET = new BigInteger(128, new SecureRandom()).toString(36);

    private final Tab tab;
    private final WebViewProviderBoundaryInterface view;
    private ScriptHandlerBoundaryInterface now;
    private String code;

    private static <T> T as(Class<T> type, InvocationHandler h) { return type.cast(Proxy.newProxyInstance(Early.class.getClassLoader(), new Class<?>[]{type}, h)); }
    private static boolean can(String what) {
        if (can == null) {
            can = new HashSet<>();
            try {
                Method m = Class.forName("org.chromium.support_lib_glue.SupportLibReflectionUtil", false, WebView.getWebViewClassLoader()).getDeclaredMethod("createWebViewProviderFactory");
                engine = as(WebViewProviderFactoryBoundaryInterface.class, (InvocationHandler) m.invoke(null));
                can.addAll(Arrays.asList(engine.getSupportedFeatures()));
            } catch (ReflectiveOperationException | RuntimeException e) { android.util.Log.w("ViewZero", "The web engine is too old for the early script"); }
        }
        return can.contains(what);
    }
    /** Null on phones with an old web engine. */
    static Early in(Tab tab, WebView w) {
        if (!can("DOCUMENT_START_SCRIPT:1") || !can("WEB_MESSAGE_LISTENER")) return null;
        try {
            if (can("ATTRIBUTION_BEHAVIOR")) as(WebSettingsBoundaryInterface.class, as(WebkitToCompatConverterBoundaryInterface.class, engine.getWebkitToCompatConverter()).convertSettings(w.getSettings())).setAttributionBehavior(0);
            return new Early(tab, w);
        } catch (RuntimeException e) { android.util.Log.w("ViewZero", "early", e); return null; }
    }
    private Early(Tab tab, WebView w) {
        this.tab = tab;
        view = as(WebViewProviderBoundaryInterface.class, engine.createWebView(w));
        view.addWebMessageListener("vzAsk", new String[]{"*"}, (p, m, a) -> {
            switch (m.getName()) {
                case "getSupportedFeatures": return new String[]{"WEB_MESSAGE_LISTENER"};
                case "onPostMessage": asked(as(WebMessageBoundaryInterface.class, (InvocationHandler) a[1]).getData(), (Uri) a[2], (Boolean) a[3], as(JsReplyProxyBoundaryInterface.class, (InvocationHandler) a[4])); return null;
                case "equals": return p == a[0];
                case "hashCode": return System.identityHashCode(p);
                case "toString": return "vzAsk";
                default: return null;
            }
        });
        renew();
    }
    /** Sets what the next page gets. */
    void renew() {
        Store s = tab.main.store;
        if (script == null) script = Core.text(tab.main, "start.js").replace("SECRET", SECRET);
        String next = !s.on("shield") ? "" : script.replace("FINGERS", String.valueOf(s.on("fingers"))).replace("EXEMPT", new JSONArray(new ArrayList<>(Tab.EXEMPT)).toString());
        // Without the Shield, the page should not find the listener either.
        if (next.isEmpty()) next = "delete window.vzAsk;";
        if (next.equals(code)) return;
        if (now != null) now.remove();
        now = as(ScriptHandlerBoundaryInterface.class, view.addDocumentStartJavaScript(code = next, new String[]{"*"}));
    }
    /** A page sent the names of the boxes on it. It gets back which of them to hide, and nothing else. */
    private void asked(String names, Uri from, boolean front, JsReplyProxyBoundaryInterface reply) {
        if (names == null || names.length() > 400_000 || !tab.shielded()) return;
        String site = String.valueOf(from);
        String page = front && Core.host(tab.url).equals(Core.host(site)) ? tab.url : site + "/";
        if (!page.startsWith("http")) return;
        int cut = names.indexOf('\n');
        if (cut < 0) return;
        Core.WORK.execute(() -> {
            String found = Core.hidden(page, names.substring(0, cut), names.substring(cut + 1));
            if (!found.isEmpty()) tab.main.runOnUiThread(() -> { try { reply.postMessage(found); } catch (RuntimeException e) { /* The page is gone. */ } });
        });
    }
}
