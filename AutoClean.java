package com.apkstudio.shell;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

/**
 * AutoClean v3 — تنظيف تلقائي كامل: يضغط «التخزين» و«مسح البيانات» (شاومي) و«مسح ذاكرة التخزين المؤقت» و«موافق» بنفسه.
 * JS: Droid.call('com.apkstudio.shell.AutoClean', 'enabled' | 'start' json | 'status' | 'stop' | 'setWords' json)
 * حماية: لا يؤكد أي نافذة تذكر «جميع البيانات» أو الحسابات؛ يؤكد فقط ما يخص الكاش.
 */
public class AutoClean extends AccessibilityService {
    static AutoClean self;
    static final List<String> queue = new ArrayList<>();
    static JSONArray results = new JSONArray(), trace = new JSONArray();
    static int index = -1;
    static String step = "idle";
    static boolean running;

    static String[] STORAGE = {"التخزين", "تخزين", "استخدام التخزين", "مساحة التخزين", "التخزين وذاكرة التخزين المؤقت", "Storage & cache", "Storage usage", "Storage"};
    static String[] CACHE = {"مسح ذاكرة التخزين المؤقت", "مسح ذاكرة التخزين المؤقتة", "محو ذاكرة التخزين المؤقت", "مسح الذاكرة المؤقتة", "محو الذاكرة المؤقتة", "مسح ذاكرة التخزين المؤقّت", "Clear cache"};
    static String[] MENU = {"مسح البيانات", "محو البيانات", "Clear data", "Manage space"};
    static String[] CONFIRM = {"موافق", "حسنًا", "حسنا", "تأكيد", "OK", "Confirm"};
    static String[] CACHE_HINT = {"مؤقت", "مؤقّت", "cache"};
    static String[] WIPE = {"نهائي", "سيتم حذف", "بيانات التطبيق", "جميع البيانات", "all data", "permanently"};
    static String[] CANCEL = {"إلغاء", "الغاء", "Cancel"};
    static String[] DANGER = {"جميع البيانات", "كل البيانات", "all data", "الحسابات", "accounts"};

    final Handler h = new Handler(Looper.getMainLooper());
    final Runnable tick = this::tick, timeout = () -> done("fail");
    View bar;
    TextView barText;

    /* ---------- واجهة JS ---------- */
    public static boolean enabled() { return self != null; }

    public static String start(String json) {
        if (self == null) return "disabled";
        try {
            JSONArray a = new JSONArray(json);
            queue.clear();
            for (int i = 0; i < a.length(); i++) queue.add(a.getString(i));
        } catch (Exception e) { return "bad-json"; }
        results = new JSONArray(); trace = new JSONArray(); index = -1; running = true;
        self.h.post(() -> { self.showBar(); self.next(); });
        return "ok";
    }

    public static void stop() {
        running = false; step = "stopped";
        if (self != null) self.h.post(() -> { self.h.removeCallbacksAndMessages(null); self.hideBar(); self.backHome(); });
    }

    public static String status() {
        try {
            return new JSONObject().put("enabled", self != null).put("running", running).put("step", step)
                .put("index", index).put("total", queue.size())
                .put("current", index >= 0 && index < queue.size() ? queue.get(index) : "")
                .put("results", results).put("trace", trace).toString();
        } catch (Exception e) { return "{}"; }
    }

    /** يسمح للصفحة بإضافة صيغ أزرار جديدة دون إعادة ترجمة: {"storage":[..],"cache":[..],"menu":[..],"confirm":[..]} */
    public static String setWords(String json) {
        try {
            JSONObject o = new JSONObject(json);
            if (o.has("storage")) STORAGE = arr(o.getJSONArray("storage"));
            if (o.has("cache")) CACHE = arr(o.getJSONArray("cache"));
            if (o.has("menu")) MENU = arr(o.getJSONArray("menu"));
            if (o.has("confirm")) CONFIRM = arr(o.getJSONArray("confirm"));
            if (o.has("wipe")) WIPE = arr(o.getJSONArray("wipe"));
            if (o.has("cancel")) CANCEL = arr(o.getJSONArray("cancel"));
            return "ok";
        } catch (Exception e) { return "bad-json"; }
    }

    static String[] arr(JSONArray a) throws Exception {
        String[] r = new String[a.length()];
        for (int i = 0; i < r.length; i++) r[i] = a.getString(i);
        return r;
    }

    static void t(String m) { if (trace.length() > 400) trace = new JSONArray(); trace.put((index + 1) + ": " + m); }

    /* ---------- التسلسل ---------- */
    void next() {
        h.removeCallbacksAndMessages(null);
        if (!running) return;
        index++;
        if (index >= queue.size()) { running = false; step = "done"; hideBar(); backHome(); return; }
        step = "open";
        String pkg = queue.get(index);
        say("تنظيف تلقائي " + (index + 1) + " / " + queue.size() + "\n" + pkg);
        t("فتح " + pkg);
        Intent i = new Intent("android.settings.APPLICATION_DETAILS_SETTINGS", Uri.parse("package:" + pkg));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK | Intent.FLAG_ACTIVITY_NO_HISTORY);
        try { startActivity(i); } catch (Exception e) { t("تعذر الفتح"); done("fail"); return; }
        h.postDelayed(timeout, 12000);
        h.postDelayed(tick, 900);
    }

    void done(String st) {
        try {
            JSONObject o = new JSONObject().put("pkg", queue.get(index)).put("st", st);
            if (!"ok".equals(st)) o.put("seen", seen());
            results.put(o);
        } catch (Exception ignored) {}
        t(st);
        h.removeCallbacksAndMessages(null);
        h.postDelayed(this::next, 500);
    }

    void backHome() {
        Intent i = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (i != null) { i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT); startActivity(i); }
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent e) {
        if (!running) return;
        h.removeCallbacks(tick);
        h.postDelayed(tick, 400);
    }

    void tick() {
        if (!running) return;
        AccessibilityNodeInfo r = getRootInActiveWindow();
        if (r == null) { h.postDelayed(tick, 600); return; }
        List<AccessibilityNodeInfo> all = new ArrayList<>();
        collect(r, all, 0);
        // نافذة حذف كل البيانات لا تذكر الكاش: نضغط «إلغاء» فورًا ونكمل، ولا نؤكدها أبدًا
        if (!"open".equals(step) && has(all, WIPE) && !has(all, CACHE_HINT) && click(all, CANCEL)) { t("ألغى نافذة حذف البيانات"); done("fail"); return; }
        switch (step) {
            case "open":
                if (click(all, CACHE)) afterCache();
                else if (click(all, STORAGE)) step = "storage";
                else if (click(all, MENU)) step = "menu";
                else if (!scroll(r)) h.postDelayed(tick, 800);
                break;
            case "storage":
                if (click(all, CACHE)) afterCache();
                else if (click(all, MENU)) step = "menu";
                else if (!scroll(r)) h.postDelayed(tick, 800);
                break;
            case "menu":
                if (click(all, CACHE)) afterCache(); else h.postDelayed(tick, 600);
                break;
            case "confirm":
                if (!has(all, DANGER) && has(all, CACHE_HINT) && click(all, CONFIRM)) done("ok");
                break;
        }
    }

    /** بعض الأنظمة تمسح فورًا وبعضها يطلب تأكيدًا: ننتظر نافذة التأكيد قليلًا ثم نعدّه منجزًا (والصفحة تتحقق بالحجم). */
    void afterCache() {
        step = "confirm";
        h.postDelayed(tick, 500);
        h.postDelayed(() -> { if ("confirm".equals(step)) done("ok"); }, 2000);
    }

    /* ---------- العقد ---------- */
    static void collect(AccessibilityNodeInfo n, List<AccessibilityNodeInfo> out, int d) {
        if (n == null || d > 35 || out.size() > 800) return;
        out.add(n);
        for (int i = 0; i < n.getChildCount(); i++) collect(n.getChild(i), out, d + 1);
    }

    static String txt(AccessibilityNodeInfo n) {
        CharSequence c = n.getText() != null ? n.getText() : n.getContentDescription();
        return c == null ? "" : c.toString().trim().toLowerCase();
    }

    static boolean click(List<AccessibilityNodeInfo> all, String[] words) {
        for (int pass = 0; pass < 2; pass++)
            for (String w : words) {
                String lw = w.toLowerCase();
                for (AccessibilityNodeInfo n : all) {
                    String s = txt(n);
                    if (s.isEmpty()) continue;
                    if (pass == 0 ? !s.equals(lw) : !(s.contains(lw) && s.length() <= lw.length() + 14)) continue;
                    AccessibilityNodeInfo c = n;
                    while (c != null && !c.isClickable()) c = c.getParent();
                    if (c != null && c.isEnabled() && c.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { t("ضغط «" + s + "»"); return true; }
                }
            }
        return false;
    }

    static boolean has(List<AccessibilityNodeInfo> all, String[] words) {
        for (AccessibilityNodeInfo n : all) { String s = txt(n); for (String w : words) if (s.contains(w.toLowerCase())) return true; }
        return false;
    }

    static boolean scroll(AccessibilityNodeInfo n) {
        if (n == null) return false;
        if (n.isScrollable() && n.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) return true;
        for (int i = 0; i < n.getChildCount(); i++) if (scroll(n.getChild(i))) return true;
        return false;
    }

    String seen() {
        AccessibilityNodeInfo r = getRootInActiveWindow();
        if (r == null) return "(لا نافذة)";
        List<AccessibilityNodeInfo> all = new ArrayList<>();
        collect(r, all, 0);
        StringBuilder b = new StringBuilder(String.valueOf(r.getPackageName())).append(" :: ");
        int k = 0;
        for (AccessibilityNodeInfo n : all) { String s = txt(n); if (!s.isEmpty() && s.length() < 60 && k++ < 30) b.append(s).append(n.isClickable() ? "*" : "").append(" | "); }
        return b.toString();
    }

    /* ---------- شريط عائم فوق الإعدادات مع زر إيقاف ---------- */
    void showBar() {
        if (bar != null) return;
        try {
            LinearLayout l = new LinearLayout(this);
            l.setBackgroundColor(0xF0151D31);
            l.setPadding(28, 14, 28, 14);
            l.setGravity(Gravity.CENTER_VERTICAL);
            barText = new TextView(this);
            barText.setTextColor(Color.WHITE);
            barText.setTextSize(13);
            l.addView(barText, new LinearLayout.LayoutParams(0, -2, 1));
            Button b = new Button(this);
            b.setText("إيقاف");
            b.setOnClickListener(v -> stop());
            l.addView(b);
            WindowManager.LayoutParams p = new WindowManager.LayoutParams(-1, -2,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
            p.gravity = Gravity.TOP;
            p.y = 90;
            ((WindowManager) getSystemService(WINDOW_SERVICE)).addView(l, p);
            bar = l;
        } catch (Exception e) { t("الشريط: " + e); }
    }

    void hideBar() {
        if (bar == null) return;
        try { ((WindowManager) getSystemService(WINDOW_SERVICE)).removeView(bar); } catch (Exception ignored) {}
        bar = null; barText = null;
    }

    void say(String s) { if (barText != null) barText.setText(s); }

    @Override protected void onServiceConnected() { self = this; }
    @Override public void onInterrupt() {}
    @Override public boolean onUnbind(Intent i) { running = false; hideBar(); self = null; return super.onUnbind(i); }
}
