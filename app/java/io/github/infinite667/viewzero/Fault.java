package io.github.infinite667.viewzero;

import android.view.*;
import android.widget.*;

/** ViewZero's own messages for pages that did not open. */
final class Fault {
    static View view(Main m, Tab t) {
        String title, text;
        switch (t.fault) {
            case INSECURE:
                title = "This site isn't secure";
                text = "ViewZero opens HTTP sites over HTTPS to protect you, but this site doesn't support it.\nIf you continue, others on your network could read or change what you see and send.";
                break;
            case UNTRUSTED:
                title = "This connection isn't private";
                text = "The site could not prove its identity, so ViewZero did not open it.";
                break;
            case NOT_FOUND:
                title = "This site can't be found";
                text = "Check the address for typing mistakes, or check your internet connection.";
                break;
            case STOPPED:
                title = "This page stopped";
                text = "It used too much memory or had a problem. Your other tabs are not affected.";
                break;
            default:
                title = "This page couldn't be opened";
                text = "Try again. If it keeps happening, the site may have a problem.";
        }
        LinearLayout l = Ui.box(m, true);
        l.setGravity(Gravity.CENTER);
        l.setPadding(Ui.dp(m, 32), Ui.dp(m, 24), Ui.dp(m, 32), Ui.dp(m, 24));
        l.addView(Ui.icon(m, R.drawable.i_warn, t.fault == Tab.Fault.NOT_FOUND || t.fault == Tab.Fault.FAILED || t.fault == Tab.Fault.STOPPED ? Ui.ACCENT : Ui.RED), Ui.size(Ui.dp(m, 56), Ui.dp(m, 56)));
        TextView h = Ui.text(m, title, 21, Ui.WHITE);
        h.setTypeface(Ui.BOLD);
        h.setGravity(Gravity.CENTER);
        l.addView(h, Ui.gap(Ui.size(Ui.WRAP, Ui.WRAP), m, 0, 14, 0, 8));
        TextView b = Ui.text(m, text, 14.5f, Ui.MUTED);
        b.setGravity(Gravity.CENTER);
        b.setLineSpacing(0, 1.2f);
        l.addView(b);
        boolean risky = t.fault == Tab.Fault.INSECURE;
        l.addView(Ui.action(m, risky || t.fault == Tab.Fault.UNTRUSTED ? "Go back" : "Try again", true, () -> {
            if (risky || t.fault == Tab.Fault.UNTRUSTED) m.onBackPressed(); else t.retry();
        }), Ui.gap(Ui.size(Ui.dp(m, 220), Ui.WRAP), m, 0, 26, 0, 0));
        if (risky) l.addView(Ui.action(m, "Continue anyway", false, t::trust), Ui.gap(Ui.size(Ui.dp(m, 220), Ui.WRAP), m, 0, 10, 0, 0));
        ScrollView s = new ScrollView(m);
        s.setFillViewport(true);
        s.setBackgroundColor(Ui.BG);
        s.setClickable(true);
        s.addView(l);
        return s;
    }
}
