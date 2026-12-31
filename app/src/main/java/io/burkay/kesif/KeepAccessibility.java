package io.burkay.kesif;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * KORUMA SERVISI (Yoldas yontemi) + Oto TestTools doldurma.
 *
 * Android, erisilebilirlik servislerini kullanici kapatmadikca OLDURMEZ ve
 * surec canli tutulur. Ayrica erisilebilirlik acikken (ADB ile bir kez acilir):
 *  - BYD dogrulama ekranindaki sifre alanini uygulamanin kendisinin aldigi guncel
 *    TestTools sifresiyle doldurur ve gri (Cin karakterli) dugmeye basar;
 *  - TestTools'ta "Wireless adb debug switch" + "Debug mode when USB is connected"
 *    anahtarlarini acar;
 *  - ADB'nin "USB hata ayiklamasina izin verilsin mi?" penceresinde "Bu ayardan
 *    her zaman izin ver" kutusunu isaretleyip "Izin Ver"e basar;
 *  - ardindan ADB kurulumunu (erisilebilirlik + stay_on + izleyici) tetikler.
 * RSA penceresi icin her denemede tani kaydi tutulur (pencere/paket/kilit/
 * erisilebilirlik/metin/secenek/tiklama/neden); ardisik 3 basarisiz tiklamadan
 * sonra korlemesine tekrar denenmez.
 * Erisilebilirlik kapaliyken bu otomasyon calismaz; kullanici yalnizca panoya
 * kopyalanan kodu yapistirir.
 */
public class KeepAccessibility extends AccessibilityService {

    private static final String TAG = "KeepAccess";
    private long lastScan;
    private long lastBoxClick;
    private long lastAllowClick;
    private long lastSetText;
    private long lastGreyClick;
    private String lastWritten;
    private long lastSwitchClick;
    private long lastSetup;
    private String code;
    private long codeAt;
    private boolean fetching;
    private long fetchTried;

    // Periyodik tarama: olay gelmese de RSA penceresini 2 sn'de bir kontrol eder.
    private Handler scanHandler;
    private final Runnable scanTick = new Runnable() {
        @Override
        public void run() {
            long now = System.currentTimeMillis();
            if (now - lastScan >= 600) {
                lastScan = now;
                try {
                    scan(now);
                } catch (Throwable t) {
                    Log.d(TAG, "scan: " + t.getClass().getSimpleName());
                }
            }
            Handler h = scanHandler;
            if (h != null) h.postDelayed(this, 2000);
        }
    };

    // RSA penceresi tani durumu.
    private boolean rsaWindowActive;
    private int rsaBoxFails;
    private int rsaAllowFails;
    private boolean rsaApprovedForWindow;
    private long rsaOkAt;
    private String lastRsaNotice = "";
    private String lastDiagLine = "";
    private long lastDiagLogAt;

    @Override
    public void onServiceConnected() {
        super.onServiceConnected();
        Log.d(TAG, "baglandi");
        try {
            AccessibilityServiceInfo info = getServiceInfo();
            if (info != null) {
                info.flags |= AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                        | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
                        | AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
                info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                        | AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED;
                info.notificationTimeout = 150;
                setServiceInfo(info);
            }
        } catch (Throwable ignored) {
        }
        try {
            ServiceWatchdog.restart(this, "erisim");
        } catch (Throwable ignored) {
        }
        try {
            scanHandler = new Handler(Looper.getMainLooper());
            scanHandler.removeCallbacks(scanTick);
            scanHandler.post(scanTick);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        long now = System.currentTimeMillis();
        if (now - lastScan < 600) return;
        lastScan = now;
        try {
            scan(now);
        } catch (Throwable t) {
            Log.d(TAG, "scan: " + t.getClass().getSimpleName());
        }
    }

    @Override
    public void onDestroy() {
        try {
            if (scanHandler != null) scanHandler.removeCallbacks(scanTick);
        } catch (Throwable ignored) {
        }
        scanHandler = null;
        super.onDestroy();
    }

    @Override
    public void onInterrupt() {
    }

    private static final class Node {
        AccessibilityNodeInfo n;
        String pkg;
        String cls;
        String txt;
        String desc;
        boolean clickable;
        boolean checkable;
        boolean checked;
        boolean editable;
    }

    private List<Node> collect(boolean[] bydDev, String[] meta) {
        List<Node> out = new ArrayList<>();
        List<AccessibilityNodeInfo> roots = new ArrayList<>();
        List<String> titles = new ArrayList<>();
        String self = getPackageName();
        if (meta != null) {
            meta[0] = "";
            meta[1] = "";
        }
        try {
            AccessibilityNodeInfo a = getRootInActiveWindow();
            if (a != null) {
                roots.add(a);
                String pt = "";
                try {
                    CharSequence cs = a.getPaneTitle();
                    if (cs != null) pt = cs.toString();
                } catch (Throwable ignored) {
                }
                titles.add(pt);
            }
        } catch (Throwable ignored) {
        }
        try {
            List<AccessibilityWindowInfo> ws = getWindows();
            if (ws != null) {
                for (AccessibilityWindowInfo w : ws) {
                    if (w == null) continue;
                    try {
                        AccessibilityNodeInfo r = w.getRoot();
                        if (r != null) {
                            roots.add(r);
                            String wt = "";
                            try {
                                CharSequence cs = w.getTitle();
                                if (cs != null) wt = cs.toString();
                            } catch (Throwable ignored) {
                            }
                            titles.add(wt);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        for (AccessibilityNodeInfo r : roots) walk(r, out, 0, bydDev);
        if (meta != null) {
            for (int i = 0; i < roots.size() && (meta[1] == null || meta[1].isEmpty()); i++) {
                if (i < titles.size() && titles.get(i) != null && !titles.get(i).trim().isEmpty()) {
                    meta[1] = titles.get(i).trim();
                }
            }
            for (Node x : out) {
                if (!x.pkg.isEmpty() && !x.pkg.equals(self)) {
                    if (meta[0].isEmpty()) meta[0] = x.pkg;
                    if (meta[1].isEmpty()) {
                        String s = (x.txt + " " + x.desc).trim();
                        if (!s.isEmpty()) meta[1] = s.length() > 60 ? s.substring(0, 60) : s;
                    }
                    if (!meta[0].isEmpty() && !meta[1].isEmpty()) break;
                }
            }
        }
        return out;
    }

    private void walk(AccessibilityNodeInfo n, List<Node> out, int depth, boolean[] bydDev) {
        if (n == null || depth > 40 || out.size() > 400) return;
        try {
            Node x = new Node();
            x.n = n;
            CharSequence p = n.getPackageName();
            x.pkg = p == null ? "" : p.toString();
            CharSequence c = n.getClassName();
            x.cls = c == null ? "" : c.toString();
            CharSequence t = n.getText();
            x.txt = t == null ? "" : t.toString();
            CharSequence d = n.getContentDescription();
            x.desc = d == null ? "" : d.toString();
            x.clickable = n.isClickable();
            x.checkable = n.isCheckable();
            x.checked = n.isChecked();
            x.editable = n.isEditable();
            if (x.pkg.contains("byddevelopment")) bydDev[0] = true;
            out.add(x);
            int cnt = n.getChildCount();
            for (int i = 0; i < cnt; i++) {
                AccessibilityNodeInfo ch = null;
                try {
                    ch = n.getChild(i);
                } catch (Throwable ignored) {
                }
                if (ch != null) walk(ch, out, depth + 1, bydDev);
            }
        } catch (Throwable ignored) {
        }
    }

    private static long lastNtfyAt;
    private static String lastForcedMsg = "";
    private static long lastForcedAt;

    /**
     * Oto olayini not eder: dosya logu + prefs ("oto_last", durum JSON'da) ve
     * en fazla 15 sn'de bir ntfy'ye "OTO" olayi (uzaktan teshis icin).
     */
    static void note(Context c, String msg) {
        if (c == null) return;
        try {
            Trace.log(c, "oto", msg);
        } catch (Throwable ignored) {
        }
        try {
            final Context app = c.getApplicationContext();
            android.content.SharedPreferences pr = app.getSharedPreferences("ayar", Context.MODE_PRIVATE);
            String line = new java.text.SimpleDateFormat("HH:mm:ss", Locale.US).format(new java.util.Date())
                    + " " + msg;
            pr.edit().putString("oto_last", line.length() > 150 ? line.substring(0, 150) : line).apply();
            boolean send;
            synchronized (KeepAccessibility.class) {
                long now = System.currentTimeMillis();
                // ntfy gunluk kotasi: OTO tani mesajlari 5 dk'da bir (eski 15 sn kotayi yiyordu).
                send = now - lastNtfyAt > 300000L;
                if (send) lastNtfyAt = now;
            }
            if (send) {
                final String srv = Ntfy.fromPrefs(pr);
                final String tp = pr.getString("ntfy_topic", Ntfy.DEFAULT_TOPIC);
                final String body = Diag.clean(msg);
                new Thread(() -> {
                    try {
                        Ntfy.sendRaw(srv, tp, "OTO", body);
                    } catch (Throwable ignored) {
                    }
                }, "oto-ntfy").start();
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Onemli RSA tani olayini beklemeden gonderir: ayni mesaj 30 sn icinde
     * tekrar ntfy'ye gitmez; Trace ve oto_last her zaman yazilir.
     */
    static void noteNow(Context c, String msg) {
        if (c == null || msg == null) return;
        try {
            Trace.log(c, "oto", msg);
        } catch (Throwable ignored) {
        }
        try {
            final Context app = c.getApplicationContext();
            final SharedPreferences pr = app.getSharedPreferences("ayar", Context.MODE_PRIVATE);
            String line = new java.text.SimpleDateFormat("HH:mm:ss", Locale.US).format(new java.util.Date())
                    + " " + msg;
            pr.edit().putString("oto_last", line.length() > 150 ? line.substring(0, 150) : line).apply();
            boolean send;
            synchronized (KeepAccessibility.class) {
                long now = System.currentTimeMillis();
                send = now - lastNtfyAt > 60000L
                        && (!msg.equals(lastForcedMsg) || now - lastForcedAt > 180000L);
                if (send) {
                    lastForcedMsg = msg;
                    lastForcedAt = now;
                    lastNtfyAt = now;
                }
            }
            if (send) {
                final String srv = Ntfy.fromPrefs(pr);
                final String tp = pr.getString("ntfy_topic", Ntfy.DEFAULT_TOPIC);
                final String body = Diag.clean(msg);
                new Thread(() -> {
                    try {
                        Ntfy.sendRaw(srv, tp, "OTO", body);
                    } catch (Throwable ignored) {
                    }
                }, "oto-ntfy-now").start();
            }
        } catch (Throwable ignored) {
        }
    }

    private static String cleanVal(String s, int max) {
        if (s == null) return "";
        String t = s.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ').trim();
        t = t.replaceAll("\\s+", " ");
        return t.length() > max ? t.substring(0, max) : t;
    }

    /**
     * Tarama tani satirini prefs'e ("oto_scan") yazar; belirgin degisimde veya
     * 10 sn'de bir Trace'e ekler.
     */
    private void writeScanDiag(String pkg, String title, boolean locked, boolean access,
                               boolean textFound, boolean option, String click, String reason) {
        long now = System.currentTimeMillis();
        String line = new java.text.SimpleDateFormat("HH:mm:ss", Locale.US).format(new java.util.Date(now))
                + " pkg=" + cleanVal(pkg, 48)
                + " pencere=" + cleanVal(title, 48)
                + " kilit=" + (locked ? 1 : 0)
                + " erisim=" + (access ? 1 : 0)
                + " metin=" + (textFound ? 1 : 0)
                + " secenek=" + (option ? 1 : 0)
                + " tik=" + (click == null ? "-" : click)
                + " neden=" + cleanVal(reason, 60);
        try {
            SharedPreferences pr = getSharedPreferences("ayar", Context.MODE_PRIVATE);
            pr.edit().putString("oto_scan", line.length() > 240 ? line.substring(0, 240) : line).apply();
        } catch (Throwable ignored) {
        }
        if (!line.equals(lastDiagLine) || now - lastDiagLogAt > 10000L) {
            lastDiagLine = line;
            lastDiagLogAt = now;
            try {
                Trace.log(this, "oto", "scan: " + line);
            } catch (Throwable ignored) {
            }
        }
    }

    private boolean keyguardLocked() {
        try {
            KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
            return km != null && km.isKeyguardLocked();
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean accessibilityOn() {
        try {
            return Protection.isEnabled(this);
        } catch (Throwable t) {
            return false;
        }
    }

    private void rsaNotice(String msg) {
        if (msg == null || msg.isEmpty()) return;
        if (msg.equals(lastRsaNotice)) return;
        lastRsaNotice = msg;
        noteNow(this, msg);
    }

    private void scan(long now) {
        boolean[] bydDev = {false};
        String[] meta = new String[2];
        List<Node> nodes = collect(bydDev, meta);
        if (nodes.isEmpty()) return;
        StringBuilder sb = new StringBuilder();
        for (Node x : nodes) sb.append(x.txt).append(' ').append(x.desc).append(' ');
        String text = sb.toString().toLowerCase(new Locale("tr", "TR"));
        String self = getPackageName();
        boolean ownOnly = true;
        for (Node x : nodes) {
            if (!x.pkg.isEmpty() && !x.pkg.equals(self)) {
                ownOnly = false;
                break;
            }
        }
        if (ownOnly) return;

        // 1) ADB RSA izin penceresi (Turkce / Ingilizce / Cince kaliplar)
        boolean rsa = text.contains("usb hata") || text.contains("usb debug")
                || text.contains("hata ayıklamasına izin") || text.contains("hata ayiklamasina izin")
                || (text.contains("rsa") && text.contains("parmak"))
                || text.contains("allow usb debugging")
                || (text.contains("usb debugging") && (text.contains("always") || text.contains("allow")
                        || text.contains("fingerprint") || text.contains("parmak")
                        || text.contains("computer") || text.contains("bilgisayar")
                        || text.contains("bu ayardan")))
                || (text.contains("usb") && (text.contains("debug") || text.contains("调试")
                        || text.contains("ayıklama") || text.contains("ayiklama"))
                        && (text.contains("izin ver") || text.contains("allow")
                        || text.contains("always") || text.contains("始终") || text.contains("确定")));
        if (rsa) {
            handleRsa(nodes, now, meta[0], meta[1]);
            return;
        }
        if (rsaWindowActive) {
            rsaWindowActive = false;
            rsaBoxFails = 0;
            rsaAllowFails = 0;
            rsaApprovedForWindow = false;
            lastRsaNotice = "";
        }

        // 2) TestTools ekrani (anahtarlar)
        if (text.contains("wireless adb") || text.contains("debug mode when usb")) {
            handleTestTools(nodes, now);
            return;
        }

        // 3) BYD dogrulama ekrani (IMEI + sifre alani)
        Node edit = null;
        for (Node x : nodes) {
            if (x.editable && x.cls.contains("EditText") && !x.pkg.equals(self)) {
                edit = x;
                break;
            }
        }
        boolean verify = edit != null && (bydDev[0] || text.contains("imei"));
        if (verify) {
            handleVerify(nodes, edit, now);
            return;
        }

        // 4) RSA olabilecek pencere ama kaliplar eslesmedi: tani kaydi yaz.
        String lp = meta[0] == null ? "" : meta[0].toLowerCase(new Locale("en", "US"));
        boolean candidate = lp.contains("systemui") || lp.contains("permission")
                || lp.contains("settings") || lp.contains("security")
                || text.contains("adb") || text.contains("usb") || text.contains("hata ayıkla")
                || text.contains("hata ayikla") || text.contains("debug");
        if (candidate) {
            writeScanDiag(meta[0], meta[1], keyguardLocked(), accessibilityOn(), true, false, "-",
                    "RSA kaliplari eslesmedi");
        }
    }

    private void handleRsa(List<Node> nodes, long now, String pkg, String title) {
        Locale tr = new Locale("tr", "TR");
        Node box = null;
        boolean boxPreferred = false;
        Node allow = null;
        for (Node x : nodes) {
            String low = (x.txt + " " + x.desc).toLowerCase(tr);
            if (x.checkable) {
                boolean pref = low.contains("her zaman") || low.contains("always")
                        || low.contains("bu ayardan") || low.contains("始终")
                        || low.contains("从这台计算机");
                if (box == null || (pref && !boxPreferred)) {
                    box = x;
                    boxPreferred = pref;
                }
            }
            if (x.clickable && !x.pkg.equals(getPackageName())) {
                String t = (x.txt + " " + x.desc).trim().toUpperCase(tr).replaceAll("\\s+", " ");
                boolean exact = t.equals("İZİN VER") || t.equals("IZIN VER") || t.equals("ALLOW")
                        || t.equals("ONAYLA") || t.equals("TAMAM") || t.equals("OK")
                        || t.equals("允许") || t.equals("确定");
                boolean shortContain = t.length() <= 18
                        && (t.contains("İZİN VER") || t.contains("IZIN VER")
                        || t.contains("ALLOW") || t.contains("ONAYLA"))
                        && !t.contains("HER ZAMAN") && !t.contains("ALWAYS");
                if (exact || shortContain) allow = x;
            }
        }
        boolean locked = keyguardLocked();
        boolean access = accessibilityOn();
        String cpkg = cleanVal(pkg, 48);
        String cwin = cleanVal(title, 48);

        if (!rsaWindowActive) {
            rsaWindowActive = true;
            rsaBoxFails = 0;
            rsaAllowFails = 0;
            rsaApprovedForWindow = false;
            rsaOkAt = 0;
            lastRsaNotice = "";
            try {
                SharedPreferences pr = getSharedPreferences("ayar", Context.MODE_PRIVATE);
                pr.edit().putBoolean(AdbHelper.PREF_PROMPT_DETECTED, true)
                        .putBoolean(AdbHelper.PREF_PROMPT_APPROVED, false)
                        .putBoolean(AdbHelper.PREF_PROMPT_PENDING, true)
                        .putString(AdbHelper.PREF_WAIT_REASON, "RSA penceresi acik (KeepAccessibility)")
                        .apply();
            } catch (Throwable ignored) {
            }
            rsaNotice("RSA penceresi algilandi: pkg=" + cpkg + " pencere=" + cwin
                    + " kilit=" + (locked ? 1 : 0) + " erisim=" + (access ? 1 : 0)
                    + " secenek=" + (box != null ? 1 : 0) + " dugme=" + (allow != null ? 1 : 0));
        }

        if (locked) {
            writeScanDiag(pkg, title, true, access, true, box != null, "-", "ekran kilitli; tiklama yok");
            rsaNotice("RSA penceresi var ama ekran kilitli: tiklama yok pkg=" + cpkg + " pencere=" + cwin);
            return;
        }

        if (rsaApprovedForWindow) {
            writeScanDiag(pkg, title, false, access, true, box != null, "-",
                    "onay tiklandi, pencere kapanmasi bekleniyor");
            return;
        }

        // 1) "Her zaman izin ver" onay kutusu (en fazla 3 deneme)
        if (box != null && !box.checked) {
            if (rsaBoxFails >= 3) {
                if (allow == null) {
                    String reason = "onay kutusu 3 denemede isaretlenmedi; izin dugmesi yok";
                    writeScanDiag(pkg, title, false, access, true, true, "-", reason);
                    rsaNotice("RSA 'Her zaman izin ver' BASARISIZ: neden=" + reason
                            + " pkg=" + cpkg + " pencere=" + cwin);
                    return;
                }
                // Onay kutusu tekrar denenmez; izin dugmesi varsa asagida denenir.
            } else if (now - lastBoxClick <= 1500) {
                writeScanDiag(pkg, title, false, access, true, true, "-", "onay kutusu tiklama beklemesi");
                return;
            } else {
                lastBoxClick = now;
                boolean ok = false;
                try {
                    ok = box.n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                } catch (Throwable t) {
                    ok = false;
                }
                if (ok) {
                    writeScanDiag(pkg, title, false, access, true, true, "1",
                            "onay kutusu tiklandi: 'Her zaman izin ver'");
                    rsaNotice("RSA 'Her zaman izin ver' tiklandi: true pkg=" + cpkg
                            + " pencere=" + cwin);
                } else {
                    rsaBoxFails++;
                    String reason = "ACTION_CLICK reddedildi (deneme " + rsaBoxFails + "/3)";
                    writeScanDiag(pkg, title, false, access, true, true, "0",
                            "onay kutusu: " + reason);
                    rsaNotice("RSA 'Her zaman izin ver' tiklama BASARISIZ: neden=" + reason
                            + " pkg=" + cpkg + " pencere=" + cwin);
                }
                return;
            }
        }

        // 2) "Izin Ver" dugmesi (en fazla 3 deneme, basaridan sonra tekrar yok)
        if (allow == null) {
            String reason = (box != null && !box.checked && rsaBoxFails >= 3)
                    ? "onay kutusu 3 denemede isaretlenmedi; izin dugmesi bulunamadi"
                    : "izin dugmesi bulunamadi";
            writeScanDiag(pkg, title, false, access, true, box != null, "-", reason);
            rsaNotice("RSA izin dugmesi bulunamadi: neden=" + reason + " pkg=" + cpkg
                    + " pencere=" + cwin + " secenek=" + (box != null ? 1 : 0));
            return;
        }
        if (rsaAllowFails >= 3) {
            String reason = "izin dugmesi 3 denemede tiklanamadi";
            writeScanDiag(pkg, title, false, access, true, box != null, "-", reason);
            rsaNotice("RSA 'Izin Ver' BASARISIZ: neden=" + reason + " pkg=" + cpkg
                    + " pencere=" + cwin);
            return;
        }
        if (now - lastAllowClick <= 2500) {
            writeScanDiag(pkg, title, false, access, true, box != null, "-", "izin dugmesi tiklama beklemesi");
            return;
        }
        lastAllowClick = now;
        boolean ok = false;
        try {
            ok = allow.n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        } catch (Throwable t) {
            ok = false;
        }
        if (ok) {
            rsaApprovedForWindow = true;
            rsaOkAt = now;
            try {
                SharedPreferences pr = getSharedPreferences("ayar", Context.MODE_PRIVATE);
                pr.edit().putBoolean(AdbHelper.PREF_PROMPT_APPROVED, true)
                        .putBoolean(AdbHelper.PREF_PROMPT_PENDING, false)
                        .putString(AdbHelper.PREF_WAIT_REASON, "").apply();
            } catch (Throwable ignored) {
            }
            writeScanDiag(pkg, title, false, access, true, box != null, "1",
                    "izin dugmesi tiklandi");
            rsaNotice("RSA 'Izin Ver' tiklandi: true pkg=" + cpkg + " pencere=" + cwin);
            scheduleSetup(1800);
        } else {
            rsaAllowFails++;
            String reason = "ACTION_CLICK reddedildi (deneme " + rsaAllowFails + "/3)";
            writeScanDiag(pkg, title, false, access, true, box != null, "0",
                    "izin dugmesi: " + reason);
            rsaNotice("RSA 'Izin Ver' tiklama BASARISIZ: neden=" + reason + " pkg=" + cpkg
                    + " pencere=" + cwin);
        }
    }

    private void handleTestTools(List<Node> nodes, long now) {
        if (now - lastSwitchClick < 2500) return;
        boolean clicked = false;
        for (Node x : nodes) {
            if (!x.checkable) continue;
            String label = (x.txt + " " + x.desc).toLowerCase(new Locale("en", "US"));
            boolean want = label.contains("wireless adb") || label.contains("debug mode when usb");
            if (!want || x.checked) continue;
            lastSwitchClick = now;
            clicked = true;
            boolean ok = x.n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            note(this, "TestTools anahtari acildi (" + ok + "): " + label);
        }
        if (clicked) scheduleSetup(2500);
    }

    private void handleVerify(List<Node> nodes, Node edit, long now) {
        String c0 = currentCode(now);
        if (c0 == null) return;
        String cur = edit.txt == null ? "" : edit.txt;
        if (!cur.toUpperCase(new Locale("en", "US")).contains(c0.toUpperCase(new Locale("en", "US")))) {
            // Ayni kodu bir kez yaz: kullanici alani silip elle yazmak isterse
            // otomatik doldurma onun uzerine yazmasin (manuel giris serbest kalsin).
            if (c0.equals(lastWritten)) return;
            if (now - lastSetText < 1500) return;
            lastSetText = now;
            lastWritten = c0;
            Bundle b = new Bundle();
            b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, c0);
            boolean ok = edit.n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
            note(this, "TestTools kodu alana yazildi: " + ok + " kod=" + c0);
            return;
        }
        // Kod alanda: gri (Cin karakterli) dugmeye bas (yoksa ilk Button)
        if (now - lastGreyClick < 4000) return;
        Node grey = null;
        for (Node x : nodes) {
            if (x == edit || x.editable || !x.clickable) continue;
            String t = x.txt == null ? "" : x.txt.trim();
            if (t.matches(".*[\\u4e00-\\u9fff].*")) {
                grey = x;
                break;
            }
        }
        if (grey == null) {
            for (Node x : nodes) {
                if (x == edit || x.editable || !x.clickable) continue;
                if (x.cls.contains("Button")) {
                    grey = x;
                    break;
                }
            }
        }
        if (grey != null) {
            lastGreyClick = now;
            boolean ok = grey.n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            note(this, "TestTools gri dugme tiklandi: " + ok + " (" + grey.txt + ")");
            scheduleSetup(2500);
        }
    }

    /** Guncel TestTools sifresi; yoksa/3 dk gectiyse arka planda electro'dan alir. */
    private String currentCode(long now) {
        if (code != null && now - codeAt < 3 * 60 * 1000L) return code;
        if (!fetching && now - fetchTried > 1500) {
            fetching = true;
            fetchTried = now;
            final Context app = getApplicationContext();
            new Thread(() -> {
                String c0 = OtoTestTools.fetch(app);
                synchronized (KeepAccessibility.this) {
                    if (c0 != null) {
                        code = c0;
                        codeAt = System.currentTimeMillis();
                    }
                    fetching = false;
                }
                if (c0 != null) note(app, "TestTools sifresi electro'dan alindi");
            }, "oto-code").start();
        }
        return code;
    }

    /** Kisa sure sonra ADB kurulumunu dener (RSA penceresi bu servis tarafindan onaylanir). */
    private void scheduleSetup(long delayMs) {
        long now = System.currentTimeMillis();
        if (now - lastSetup < 6000) return;
        lastSetup = now;
        final Context app = getApplicationContext();
        new Thread(() -> {
            try {
                Thread.sleep(delayMs);
            } catch (Throwable ignored) {
            }
            try {
                AdbHelper.setHold(app, false);
                String r = AdbHelper.setup(app);
                note(app, "ADB otomatik kurulum: "
                        + (r == null ? "?" : r.replace('\n', ' ')));
            } catch (Throwable t) {
                note(app, "ADB otomatik kurulum hata: " + t.getClass().getSimpleName());
            }
        }, "oto-setup").start();
    }
}
