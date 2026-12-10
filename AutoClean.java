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
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * AutoClean v4 — تنظيف تلقائي آمن يعمل على أنواع الهواتف دون الاعتماد على اسم زر محدد.
 *
 * ما الجديد عن v3:
 *  1) مطابقة بالجذر لا بالجملة: أي زر نصه يحوي جذر الكاش (مؤقت / cache / كاش / temporaire) مع فعل مسح (مسح / محو / clear / vider ...)
 *     يُعدّ زر كاش، بعد تطبيع النص (إزالة التشكيل والتطويل واتجاهات الكتابة وتوحيد الألف والياء والتاء المربوطة).
 *  2) قائمة منع مطلقة: لا يُضغط أي زر نصه يذكر بيانات / data / حساب / إلغاء تثبيت / إيقاف إجباري ... حتى لو ذكر الكاش.
 *     التنقل إلى صفحة التخزين لا يضغط أبدًا زرًا فيه فعل مسح (مثل «محو مساحة التخزين»).
 *  3) «مسح البيانات» لا يُضغط إلا كحل أخير بعد توقف التقدم، وإن فتح نافذة حذف يُلغى فورًا ويُعطَّل الضغط عليه لبقية التشغيل.
 *  4) تحقق بعد الضغط: يقارن الأرقام المعروضة (حجم الكاش) قبل الضغط وبعده، ويعيد الضغط مرة واحدة إن لم يتغير شيء.
 *  5) لا يضغط أبدًا داخل التطبيق الهدف ولا داخل هذا التطبيق، فقط داخل نافذة الإعدادات.
 *
 * JS: Droid.call('com.apkstudio.shell.AutoClean', 'enabled' | 'start' json | 'status' | 'stop' | 'setWords' json)
 * setWords: {"storage":[..],"cache":[..],"menu":[..],"confirm":[..],"wipe":[..],"cancel":[..],
 *            "stems":[..],"verbs":[..],"deny":[..],"allowMenu":true|false}
 */
public class AutoClean extends AccessibilityService {
    static final int VERSION = 4;
    static AutoClean self;
    static final List<String> queue = new ArrayList<>();
    static JSONArray results = new JSONArray(), trace = new JSONArray();
    static int index = -1;
    static String step = "idle";
    static boolean running;

    /* حالة التشغيل الحالي */
    static boolean allowMenu = true, menuBlocked;
    static int idle, retry;
    static String preSig = "";
    static long verifyUntil;

    static String[] STORAGE = {"استخدام سعة التخزين", "التخزين وذاكرة التخزين المؤقت", "استخدام التخزين", "مساحة التخزين", "التخزين", "تخزين",
        "Storage & cache", "Storage usage", "Storage", "Stockage", "Espace de stockage", "Utilisation du stockage"};
    static String[] CACHE = {"مسح التخزين المؤقت", "مسح ذاكرة التخزين المؤقت", "مسح ذاكرة التخزين المؤقتة", "محو ذاكرة التخزين المؤقت",
        "مسح الذاكرة المؤقتة", "محو الذاكرة المؤقتة", "Clear cache", "Vider le cache"};
    static String[] MENU = {"مسح البيانات", "محو البيانات", "Clear data"};
    static String[] CONFIRM = {"موافق", "حسنًا", "حسنا", "تأكيد", "OK", "Confirm", "Confirmer", "Oui"};
    static String[] CACHE_HINT = {"مؤقت", "cache", "كاش", "temporaire"};
    static String[] WIPE = {"نهائي", "سيتم حذف", "بيانات التطبيق", "جميع البيانات", "all data", "permanently", "définitivement", "toutes les données"};
    static String[] CANCEL = {"إلغاء", "الغاء", "Cancel", "Annuler"};
    static String[] DANGER = {"جميع البيانات", "كل البيانات", "all data", "الحسابات", "accounts", "toutes les données", "comptes"};
    /* جذور الكاش والأفعال والمنع: تُطبَّع قبل المقارنة */
    static String[] STEMS = {"مؤقت", "cache", "كاش", "مخبأ", "temporaire", "temporary"};
    static String[] VERBS = {"مسح", "محو", "امسح", "احذف", "حذف", "تنظيف", "نظف", "clear", "delete", "clean", "wipe", "remove",
        "vider", "effacer", "supprimer", "nettoyer"};
    static String[] DENY = {"بيانات", "data", "données", "حساب", "account", "compte", "uninstall", "إلغاء التثبيت", "تثبيت", "force",
        "إجبار", "إيقاف", "disable", "تعطيل", "reset", "إعادة", "factory", "format", "désinstaller"};

    static String[] nStems, nVerbs, nDeny;
    static { rebuild(); }

    static final int M_NAV = 0, M_CACHE = 1, M_MENU = 2, M_CONFIRM = 3, M_CANCEL = 4;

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
        results = new JSONArray(); trace = new JSONArray(); index = -1; running = true; menuBlocked = false;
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
                .put("version", VERSION).put("menuBlocked", menuBlocked)
                .put("index", index).put("total", queue.size())
                .put("current", index >= 0 && index < queue.size() ? queue.get(index) : "")
                .put("results", results).put("trace", trace).toString();
        } catch (Exception e) { return "{}"; }
    }

    /** يسمح للصفحة بإضافة صيغ جديدة دون إعادة ترجمة. */
    public static String setWords(String json) {
        try {
            JSONObject o = new JSONObject(json);
            if (o.has("storage")) STORAGE = arr(o.getJSONArray("storage"));
            if (o.has("cache")) CACHE = arr(o.getJSONArray("cache"));
            if (o.has("menu")) MENU = arr(o.getJSONArray("menu"));
            if (o.has("confirm")) CONFIRM = arr(o.getJSONArray("confirm"));
            if (o.has("wipe")) WIPE = arr(o.getJSONArray("wipe"));
            if (o.has("cancel")) CANCEL = arr(o.getJSONArray("cancel"));
            if (o.has("stems")) STEMS = arr(o.getJSONArray("stems"));
            if (o.has("verbs")) VERBS = arr(o.getJSONArray("verbs"));
            if (o.has("deny")) DENY = arr(o.getJSONArray("deny"));
            if (o.has("allowMenu")) allowMenu = o.getBoolean("allowMenu");
            rebuild();
            return "ok";
        } catch (Exception e) { return "bad-json"; }
    }

    static String[] arr(JSONArray a) throws Exception {
        String[] r = new String[a.length()];
        for (int i = 0; i < r.length; i++) r[i] = a.getString(i);
        return r;
    }

    static void rebuild() { nStems = normAll(STEMS); nVerbs = normAll(VERBS); nDeny = normAll(DENY); }

    static String[] normAll(String[] w) {
        List<String> l = new ArrayList<>();
        for (String s : w) { String n = norm(s); if (!n.isEmpty()) l.add(n); }
        return l.toArray(new String[0]);
    }

    static void t(String m) { if (trace.length() > 400) trace = new JSONArray(); trace.put((index + 1) + ": " + m); }

    /* ---------- تطبيع النص ---------- */
    /** يزيل التشكيل والتطويل وعلامات الاتجاه، ويوحّد الألف والياء والتاء المربوطة، ويحوّل إلى أحرف صغيرة. */
    static String norm(String s) {
        if (s == null || s.isEmpty()) return "";
        String d = Normalizer.normalize(s, Normalizer.Form.NFD);
        StringBuilder b = new StringBuilder(d.length());
        boolean sp = true;
        for (int i = 0; i < d.length(); i++) {
            char c = d.charAt(i);
            int ty = Character.getType(c);
            if (ty == Character.NON_SPACING_MARK || ty == Character.ENCLOSING_MARK || ty == Character.COMBINING_SPACING_MARK
                || ty == Character.FORMAT || c == 'ـ') continue;
            if (c == 'ى') c = 'ي';
            else if (c == 'ة') c = 'ه';
            if (Character.isWhitespace(c) || c == ' ') { if (!sp) b.append(' '); sp = true; continue; }
            sp = false;
            b.append(Character.toLowerCase(c));
        }
        return b.toString().trim();
    }

    static String raw(AccessibilityNodeInfo n) {
        CharSequence c = n.getText() != null ? n.getText() : n.getContentDescription();
        if (c == null) return "";
        String s = c.toString().trim();
        return s.length() > 200 ? s.substring(0, 200) : s;
    }

    /** لقطة للشاشة: العقد ونصوصها الأصلية والمطبَّعة تُحسب مرة واحدة في كل دورة. */
    static final class Scr {
        final List<AccessibilityNodeInfo> nodes = new ArrayList<>();
        final List<String> raw = new ArrayList<>(), n = new ArrayList<>();

        static Scr of(AccessibilityNodeInfo root) {
            Scr s = new Scr();
            List<AccessibilityNodeInfo> all = new ArrayList<>();
            collect(root, all, 0);
            for (AccessibilityNodeInfo x : all) { String r = raw(x); s.nodes.add(x); s.raw.add(r); s.n.add(norm(r)); }
            return s;
        }
    }

    static boolean any(String x, String[] normWords) {
        for (String w : normWords) if (x.contains(w)) return true;
        return false;
    }

    static boolean has(Scr s, String[] words) {
        String[] nw = normAll(words);
        for (String x : s.n) if (!x.isEmpty() && any(x, nw)) return true;
        return false;
    }

    /** زر مسح كاش: جذر الكاش + فعل مسح + لا شيء من قائمة المنع، ونص قصير. */
    static boolean isCacheButton(String x) {
        return !x.isEmpty() && x.length() <= 48 && any(x, nStems) && any(x, nVerbs) && !any(x, nDeny);
    }

    static boolean allowed(String x, int mode) {
        switch (mode) {
            case M_NAV: return !any(x, nVerbs) && !any(x, nDeny);
            case M_CACHE: return !any(x, nDeny);
            case M_CONFIRM: return !any(x, nDeny);
            default: return true;
        }
    }

    static boolean hasDigit(String x) {
        for (int i = 0; i < x.length(); i++) if (Character.isDigit(x.charAt(i))) return true;
        return false;
    }

    /** بصمة الأرقام المعروضة (أحجام الكاش وغيرها): تتغير بعد المسح الناجح. */
    static String sig(Scr s) {
        List<String> l = new ArrayList<>();
        for (String x : s.n) if (x.length() < 30 && hasDigit(x)) l.add(x);
        Collections.sort(l);
        return l.toString();
    }

    /* ---------- التسلسل ---------- */
    void next() {
        h.removeCallbacksAndMessages(null);
        if (!running) return;
        index++;
        if (index >= queue.size()) { running = false; step = "done"; hideBar(); backHome(); return; }
        step = "open"; idle = 0; retry = 0; preSig = "";
        String pkg = queue.get(index);
        say("تنظيف تلقائي " + (index + 1) + " / " + queue.size() + "\n" + pkg);
        t("فتح " + pkg);
        Intent i = new Intent("android.settings.APPLICATION_DETAILS_SETTINGS", Uri.parse("package:" + pkg));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK | Intent.FLAG_ACTIVITY_NO_HISTORY);
        try { startActivity(i); } catch (Exception e) { t("تعذر الفتح"); done("fail"); return; }
        h.postDelayed(timeout, 15000);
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
        again(400);
    }

    void again(long ms) { h.removeCallbacks(tick); h.postDelayed(tick, ms); }

    void tick() {
        if (!running) return;
        AccessibilityNodeInfo r = getRootInActiveWindow();
        if (r == null) { again(600); return; }
        /* أمان: لا نضغط أبدًا داخل التطبيق الهدف ولا داخل هذا التطبيق، فقط في نافذة الإعدادات */
        String rp = String.valueOf(r.getPackageName());
        String target = index >= 0 && index < queue.size() ? queue.get(index) : "";
        if (rp.equals(target) || rp.equals(getPackageName())) { again(700); return; }
        Scr s = Scr.of(r);
        /* نافذة حذف كل البيانات لا تذكر الكاش: نضغط «إلغاء» فورًا ولا نؤكدها أبدًا */
        if (!"open".equals(step) && has(s, WIPE) && !has(s, CACHE_HINT) && click(s, CANCEL, M_CANCEL)) {
            if ("menu".equals(step)) { menuBlocked = true; t("«مسح البيانات» يفتح نافذة حذف على هذا الهاتف: عُطّل الضغط عليه"); }
            t("ألغى نافذة حذف البيانات");
            done("fail");
            return;
        }
        switch (step) {
            case "open":
                if (clickCache(s)) break;
                if (click(s, STORAGE, M_NAV)) { step = "storage"; idle = 0; }
                else noProgress(r, s);
                break;
            case "storage":
                if (!clickCache(s)) noProgress(r, s);
                break;
            case "menu":
                if (!clickCache(s)) again(600);
                break;
            case "confirm":
                if (!has(s, DANGER) && has(s, CACHE_HINT) && click(s, CONFIRM, M_CONFIRM)) { t("أكّد نافذة الكاش"); startVerify(); }
                else again(400);
                break;
            case "verify":
                if (!has(s, DANGER) && has(s, CACHE_HINT) && click(s, CONFIRM, M_CONFIRM)) { t("أكّد نافذة الكاش"); startVerify(); break; }
                if (!sig(s).equals(preSig)) { t("تحقق: تغيّر الحجم المعروض"); done("ok"); }
                else if (System.currentTimeMillis() > verifyUntil) {
                    if (retry < 1 && click(s, CACHE, M_CACHE)) { retry++; t("لم يتغير الحجم: أعاد الضغط"); startVerify(); }
                    else { t("لم يُرصد تغيّر على الشاشة (القياس الفعلي في الصفحة)"); done("ok"); }
                } else again(400);
                break;
        }
    }

    boolean clickCache(Scr s) {
        String pre = sig(s);
        if (click(s, CACHE, M_CACHE)) { afterCache(pre); return true; }
        return false;
    }

    /** لا تقدّم: نمرّر الشاشة، وإن توقف التمرير ثلاث دورات جرّبنا «مسح البيانات» كحل أخير (إلا إن عُطّل). */
    void noProgress(AccessibilityNodeInfo r, Scr s) {
        if (scroll(r)) { again(900); return; }
        idle++;
        if (idle >= 3 && allowMenu && !menuBlocked && click(s, MENU, M_MENU)) { step = "menu"; idle = 0; return; }
        again(800);
    }

    /** بعض الأنظمة تمسح فورًا وبعضها يطلب تأكيدًا: ننتظر نافذة التأكيد قليلًا ثم نتحقق من تغيّر الأرقام. */
    void afterCache(String pre) {
        preSig = pre;
        step = "confirm";
        again(500);
        h.postDelayed(() -> { if ("confirm".equals(step)) startVerify(); }, 1800);
    }

    void startVerify() {
        step = "verify";
        verifyUntil = System.currentTimeMillis() + 2600;
        again(500);
    }

    /* ---------- العقد ---------- */
    static void collect(AccessibilityNodeInfo n, List<AccessibilityNodeInfo> out, int d) {
        if (n == null || d > 35 || out.size() > 800) return;
        out.add(n);
        for (int i = 0; i < n.getChildCount(); i++) collect(n.getChild(i), out, d + 1);
    }

    static boolean click(Scr s, String[] words, int mode) {
        for (int pass = 0; pass < 3; pass++) {
            if (pass == 2) {
                if (mode != M_CACHE) break;
                for (int i = 0; i < s.n.size(); i++)
                    if (isCacheButton(s.n.get(i)) && press(s.nodes.get(i), s.raw.get(i), true)) return true;
                break;
            }
            for (String w : words) {
                String nw = norm(w);
                if (nw.isEmpty()) continue;
                for (int i = 0; i < s.n.size(); i++) {
                    String x = s.n.get(i);
                    if (x.isEmpty()) continue;
                    if (pass == 1 && nw.length() < 4 && (mode == M_CONFIRM || mode == M_CANCEL)) continue; // كلمات قصيرة (OK/Oui) بمطابقة تامة فقط
                    boolean m = pass == 0 ? x.equals(nw) : (x.contains(nw) && x.length() <= nw.length() + 14);
                    if (!m || !allowed(x, mode)) continue;
                    if (press(s.nodes.get(i), s.raw.get(i), mode != M_MENU)) return true;
                }
            }
        }
        return false;
    }

    static boolean press(AccessibilityNodeInfo n, String rawText, boolean strict) {
        AccessibilityNodeInfo c = n;
        while (c != null && !c.isClickable()) c = c.getParent();
        if (c == null || !c.isEnabled()) return false;
        if (c != n && strict) {
            if (c.getChildCount() > 8) return false;
            String cx = norm(raw(c));
            if (!cx.isEmpty() && any(cx, nDeny)) return false;
        }
        if (c.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { t("ضغط «" + rawText + "»"); return true; }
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
        Scr s = Scr.of(r);
        StringBuilder b = new StringBuilder(String.valueOf(r.getPackageName())).append(" :: ");
        int k = 0;
        for (int i = 0; i < s.nodes.size(); i++) {
            String x = s.raw.get(i).toLowerCase(Locale.ROOT);
            if (!x.isEmpty() && x.length() < 60 && k++ < 40) b.append(x).append(s.nodes.get(i).isClickable() ? "*" : "").append(" | ");
        }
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
