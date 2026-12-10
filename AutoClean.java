package com.apkstudio.shell;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

/**
 * خدمة التنظيف التلقائي (Accessibility). تُستدعى من الصفحة عبر جسر Droid دون واجهة جديدة:
 *   Droid.call('com.apkstudio.shell.AutoClean','enabled')            → true/false
 *   Droid.call('com.apkstudio.shell.AutoClean','start', JSON.stringify(pkgs))
 *   Droid.call('com.apkstudio.shell.AutoClean','status')             → JSON
 *   Droid.call('com.apkstudio.shell.AutoClean','stop')
 * لا تضغط أبدًا «مسح البيانات» العادي: تتحقق أن النافذة تخص الكاش قبل أي تأكيد.
 */
public class AutoClean extends AccessibilityService {
    static AutoClean self;
    static final List<String> queue = new ArrayList<>();
    static JSONArray results = new JSONArray();
    static int index = -1;
    static String step = "idle";
    static boolean running;
    final Handler h = new Handler(Looper.getMainLooper());
    final Runnable tick = this::tick, timeout = () -> done("fail");

    static final String[] STORAGE = {"التخزين", "تخزين", "استخدام التخزين", "مساحة التخزين", "Storage & cache", "Storage usage", "Storage"};
    static final String[] CACHE = {"مسح الذاكرة المؤقتة", "مسح ذاكرة التخزين المؤقت", "محو ذاكرة التخزين المؤقت", "مسح ذاكرة التخزين المؤقتة", "Clear cache"};
    static final String[] MIUI_MENU = {"مسح البيانات", "محو البيانات", "Clear data"};
    static final String[] CONFIRM = {"موافق", "حسنًا", "حسنا", "OK"};
    static final boolean MIUI = Build.MANUFACTURER.toLowerCase().matches(".*(xiaomi|redmi|poco).*");

    /* ---------- واجهة JS ---------- */
    public static boolean enabled() { return self != null; }

    public static String start(String json) {
        if (self == null) return "disabled";
        try {
            JSONArray a = new JSONArray(json);
            queue.clear();
            for (int i = 0; i < a.length(); i++) queue.add(a.getString(i));
        } catch (Exception e) { return "bad-json"; }
        results = new JSONArray(); index = -1; running = true;
        self.h.post(self::next);
        return "ok";
    }

    public static void stop() { running = false; step = "stopped"; if (self != null) self.h.removeCallbacksAndMessages(null); }

    public static String status() {
        try {
            JSONObject o = new JSONObject();
            o.put("enabled", self != null).put("running", running).put("step", step)
             .put("index", index).put("total", queue.size())
             .put("current", index >= 0 && index < queue.size() ? queue.get(index) : "")
             .put("results", results);
            return o.toString();
        } catch (Exception e) { return "{}"; }
    }

    /* ---------- التسلسل ---------- */
    void next() {
        h.removeCallbacksAndMessages(null);
        if (!running) return;
        index++;
        if (index >= queue.size()) { running = false; step = "done"; backHome(); return; }
        step = "open";
        Intent i = new Intent("android.settings.APPLICATION_DETAILS_SETTINGS", Uri.parse("package:" + queue.get(index)));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK | Intent.FLAG_ACTIVITY_NO_HISTORY);
        try { startActivity(i); } catch (Exception e) { done("fail"); return; }
        h.postDelayed(timeout, 9000);
    }

    void done(String st) {
        try { results.put(new JSONObject().put("pkg", queue.get(index)).put("st", st)); } catch (Exception ignored) {}
        h.removeCallbacksAndMessages(null);
        h.postDelayed(this::next, 400);
    }

    void backHome() {
        Intent i = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (i != null) { i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); startActivity(i); }
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent e) {
        if (!running) return;
        h.removeCallbacks(tick);
        h.postDelayed(tick, 350);
    }

    void tick() {
        AccessibilityNodeInfo r = getRootInActiveWindow();
        if (r == null || !running) return;
        switch (step) {
            case "open":
                if (click(r, CACHE, false)) { afterCacheClick(); }
                else if (click(r, STORAGE, false)) { step = "storage"; }
                else if (MIUI && click(r, MIUI_MENU, true)) { step = "menu"; }
                else scroll(r);
                break;
            case "storage":
            case "menu":
                if (click(r, CACHE, false)) afterCacheClick(); else scroll(r);
                break;
            case "confirm":
                if (mentionsCache(r) && click(r, CONFIRM, true)) done("ok");
                break;
        }
    }

    /** بعض الأنظمة تمسح فورًا، وبعضها يطلب تأكيدًا: ننتظر النافذة قليلًا ثم نعدّه ناجحًا. */
    void afterCacheClick() {
        step = "confirm";
        h.postDelayed(() -> { if ("confirm".equals(step)) done("ok"); }, 1500);
    }

    /* ---------- أدوات العقد ---------- */
    static boolean click(AccessibilityNodeInfo r, String[] words, boolean exact) {
        for (String w : words) {
            List<AccessibilityNodeInfo> ns = r.findAccessibilityNodeInfosByText(w);
            if (ns == null) continue;
            for (AccessibilityNodeInfo n : ns) {
                CharSequence t = n.getText() != null ? n.getText() : n.getContentDescription();
                String s = t == null ? "" : t.toString().trim();
                if (exact ? !s.equalsIgnoreCase(w) : !s.toLowerCase().contains(w.toLowerCase())) continue;
                AccessibilityNodeInfo c = n;
                while (c != null && !c.isClickable()) c = c.getParent();
                if (c != null && c.isEnabled() && c.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
            }
        }
        return false;
    }

    static boolean mentionsCache(AccessibilityNodeInfo r) {
        for (String w : new String[]{"مؤقت", "المؤقتة", "cache", "Cache"}) {
            List<AccessibilityNodeInfo> ns = r.findAccessibilityNodeInfosByText(w);
            if (ns != null && !ns.isEmpty()) return true;
        }
        return false;
    }

    static boolean scroll(AccessibilityNodeInfo n) {
        if (n == null) return false;
        if (n.isScrollable() && n.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) return true;
        for (int i = 0; i < n.getChildCount(); i++) if (scroll(n.getChild(i))) return true;
        return false;
    }

    @Override protected void onServiceConnected() { self = this; }
    @Override public void onInterrupt() {}
    @Override public boolean onUnbind(Intent i) { self = null; running = false; return super.onUnbind(i); }
}
