package io.burkay.kesif;

import android.content.Context;
import android.content.SharedPreferences;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Locale;

/**
 * Aracin derin uykuya (STR) girmesini engellemeye calisir. Iki ayri yol dener:
 *
 *  1) AP hold: ADB shell (uid 2000) ile vendor.peripheral.shutdown_critical_list
 *     listesine kendi tokenimizi ekler ve vendor.peripheral.nobetci.state=ONLINE yapar.
 *     Boylece sistem kapanirken bu tokeni "kritik" sayip kapatmaz. ADB yardimcisi
 *     (adb_helper) acik ve arac wireless ADB'si yetkiliyse calisir.
 *  2) BYD HAL keep-awake: GERCEK uygulama Context'i ile BYDAutoPowerDevice.set(
 *     MCU hold) + wakeUpMcu() ve BYDAutoSpecialDevice sentry flag'leri denenir.
 *     IZIN TAKLIDI YOKTUR: izinler imza duzeyindeyse HAL "izin yok" doner ve bu
 *     durustce raporlanir.
 *
 * Kullanici kapaliysa (keep_awake_on=false) hicbir sey yapilmaz. Acikken 5 sn'de bir
 * tazelenir. 12V aku dusukse (aku_low veya voltaj < AkuGuard.LOW_V) guvenlik icin
 * otomatik kapatilir ve telefona UYKU ENGEL bildirimi gonderilir.
 */
public final class KeepAwake {

    static final String P = "ayar";
    static final String PREF_ON = "keep_awake_on";
    static final String PREF_AP = "ka_ap";
    static final String PREF_HAL = "ka_hal";
    static final String PREF_MSG = "ka_msg";
    static final String PREF_LAST = "ka_last_ms";
    static final String PREF_CNT = "ka_cnt";

    static final String TOKEN = "nobetci";
    static final String PROP_LIST = "vendor.peripheral.shutdown_critical_list";
    static final String PROP_STATE = "vendor.peripheral.nobetci.state";
    static final String AP_OK = "OK";
    static final String AP_NO = "yok";
    static final String AP_NO_ADB = "ADB yok";

    static final String POWER_CLS = "android.hardware.bydauto.power.BYDAutoPowerDevice";
    static final String[] SPECIAL_CLS = {
            "android.hardware.bydauto.special.BYDAutoSpecialDevice",
            "android.hardware.special.BYDAutoSpecialDevice"
    };
    static final int FEAT_POWER_HOLD = -1442840502;
    static final int FEAT_SENTRY_ENTER = 1901;
    static final int FEAT_SENTRY_STATE = 1902;
    static final int FEAT_SENTRY_ENTER_D4 = 782237711;
    static final int FEAT_SENTRY_STATE_D4 = 782237728;

    static final long TICK_MS = 5000L;
    static final long AP_CHECK_MS = 10000L;
    static final long AP_RETRY_MS = 30000L;
    static final long HAL_REFRESH_MS = 15000L;
    static final long HAL_RETRY_MS = 60000L;

    private static volatile boolean started = false;
    private static volatile boolean apOk = false;
    private static volatile boolean halOk = false;
    private static volatile long lastAdbTryMs = 0;
    private static volatile long lastHalTryMs = 0;
    private static volatile boolean released = true;

    private KeepAwake() {
    }

    /** KeepAliveService baslarken bir kez cagirir; dongu 5 sn'de bir calisir. */
    public static void start(Context c) {
        if (c == null || started) return;
        started = true;
        final Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        Thread t = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    tick(app);
                } catch (Throwable ignored) {
                }
                try {
                    Thread.sleep(TICK_MS);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "keep-awake");
        t.setDaemon(true);
        t.start();
    }

    public static boolean isEnabled(Context c) {
        return c != null && c.getSharedPreferences(P, Context.MODE_PRIVATE)
                .getBoolean(PREF_ON, false);
    }

    /** Dongu turu: acikken tazele, kapaliyken bir kez birak. */
    static synchronized void tick(Context c) {
        SharedPreferences pr = c.getSharedPreferences(P, Context.MODE_PRIVATE);
        if (!pr.getBoolean(PREF_ON, false)) {
            if (!released) {
                String sum = releaseAll(c, pr);
                released = true;
                Trace.log(c, "uykuengel", "birakildi: " + sum);
            }
            return;
        }
        released = false;
        String low = akuLowReason(c, pr);
        if (low != null) {
            pr.edit().putBoolean(PREF_ON, false).apply();
            String sum = releaseAll(c, pr);
            released = true;
            String msg = "Otomatik kapatildi: " + low + " | birakma: " + sum;
            save(c, pr, AP_NO, "kapali", msg);
            Trace.log(c, "uykuengel", msg);
            Diag.event(c, "uykuengel", "warn", "AKU_DUSUK", msg);
            notifyNow(c, msg);
            return;
        }
        long now = System.currentTimeMillis();
        // AP hold: her 10 sn'de durum kontrolu; degilse hemen uygula.
        if (now - lastAdbTryMs >= AP_CHECK_MS) {
            doAp(c, pr);
        }
        // HAL hold: basariliysa 15 sn'de bir tazele, basarisizsa 60 sn'de bir dene.
        long gap = halOk ? HAL_REFRESH_MS : HAL_RETRY_MS;
        if (now - lastHalTryMs >= gap) {
            doHal(c, pr, true);
        }
    }

    /** Anahtar durumunu degistirir, hemen uygular/birakir ve ozet dondurur. */
    public static synchronized String setEnabled(Context c, boolean on) {
        SharedPreferences pr = c.getSharedPreferences(P, Context.MODE_PRIVATE);
        pr.edit().putBoolean(PREF_ON, on).apply();
        start(c);
        String sum;
        if (on) {
            released = false;
            lastAdbTryMs = 0;
            lastHalTryMs = 0;
            sum = applyNow(c);
        } else {
            sum = releaseNow(c);
        }
        Trace.log(c, "uykuengel", (on ? "ACIK" : "KAPALI") + ": " + sum.replace('\n', ' '));
        Diag.event(c, "uykuengel", "info", on ? "AC" : "KAPAT", Diag.clean(sum));
        notifyNow(c, (on ? "ACIK" : "KAPALI") + " | " + sum);
        return sum;
    }

    /** Hemen bir tur uygular (dongu de bunu kullanir). */
    public static synchronized String applyNow(Context c) {
        SharedPreferences pr = c.getSharedPreferences(P, Context.MODE_PRIVATE);
        if (!pr.getBoolean(PREF_ON, false)) {
            return "kapali";
        }
        String low = akuLowReason(c, pr);
        if (low != null) {
            pr.edit().putBoolean(PREF_ON, false).apply();
            String sum = releaseAll(c, pr);
            released = true;
            String msg = "Otomatik kapatildi: " + low + " | birakma: " + sum;
            save(c, pr, AP_NO, "kapali", msg);
            notifyNow(c, msg);
            return msg;
        }
        doAp(c, pr);
        doHal(c, pr, true);
        return summary(c);
    }

    /** Acikken birakir; kapaliyken de cagrilabilir (idempotent). */
    public static synchronized String releaseNow(Context c) {
        SharedPreferences pr = c.getSharedPreferences(P, Context.MODE_PRIVATE);
        String sum = releaseAll(c, pr);
        released = true;
        Trace.log(c, "uykuengel", "birakildi: " + sum.replace('\n', ' '));
        Diag.event(c, "uykuengel", "info", "BIRAK", Diag.clean(sum));
        notifyNow(c, "KAPALI | " + sum);
        return sum;
    }

    /** Kisa ozet (telefon/UI icin). */
    public static String summary(Context c) {
        SharedPreferences pr = c.getSharedPreferences(P, Context.MODE_PRIVATE);
        String ap = pr.getString(PREF_AP, AP_NO);
        String hal = pr.getString(PREF_HAL, "yok");
        return "ap=" + ap + " | hal=" + hal;
    }

    // ------------------------------------------------------------------ AP hold

    static String applyScript() {
        return "P=" + PROP_LIST + "; S=" + PROP_STATE + "; T=" + TOKEN + "; "
                + "CUR=$(getprop $P); echo \"BEFORE=$CUR\"; "
                + "case \" $CUR \" in *\" $T \"*) ;; *) setprop $P \"${CUR:+$CUR }$T\" || { echo BAD_LIST; exit 2; };; esac; "
                + "setprop $S ONLINE || { echo BAD_STATE; exit 3; }; "
                + "[ \"$(getprop $S)\" = ONLINE ] || { echo BAD_STATE_CHECK; exit 4; }; "
                + "NEW=$(getprop $P); echo \"AFTER=$NEW\"; "
                + "case \" $NEW \" in *\" $T \"*) echo APPLIED;; *) echo BAD_TOKEN; exit 5;; esac";
    }

    static String checkScript() {
        return "P=" + PROP_LIST + "; S=" + PROP_STATE + "; T=" + TOKEN + "; "
                + "SV=$(getprop $S); LV=$(getprop $P); echo \"STATE=$SV\"; "
                + "if [ \"$SV\" = ONLINE ]; then "
                + "case \" $LV \" in *\" $T \"*) echo OK;; *) echo NO;; esac; "
                + "else echo NO; fi";
    }

    static String releaseScript() {
        return "P=" + PROP_LIST + "; S=" + PROP_STATE + "; T=" + TOKEN + "; "
                + "setprop $S OFFLINE; CUR=$(getprop $P); NEW=\"\"; "
                + "for t in $CUR; do [ \"$t\" = \"$T\" ] || NEW=\"${NEW:+$NEW }$t\"; done; "
                + "[ \"$NEW\" = \"$CUR\" ] || setprop $P \"$NEW\"; "
                + "NOW=$(getprop $P); echo \"STATE=$(getprop $S)\"; echo \"LIST=$NOW\"; "
                + "case \" $NOW \" in *\" $T \"*) echo BAD_TOKEN; exit 5;; *) echo RELEASED;; esac";
    }

    /** ADB shell ciktisinda tam satir olarak OK var mi? (checkScript sonucu) */
    static boolean checkOk(String out) {
        if (out == null) return false;
        for (String l : out.split("\\r?\\n")) {
            if ("OK".equals(l.trim())) return true;
        }
        return false;
    }

    static boolean applied(String out) {
        return out != null && out.contains("APPLIED");
    }

    static boolean releasedOut(String out) {
        return out != null && out.contains("RELEASED");
    }

    private static void doAp(Context c, SharedPreferences pr) {
        long now = System.currentTimeMillis();
        // Basarisizlikta daha uzun bekle (adin taramasi / onay penceresi tetiklememek icin).
        lastAdbTryMs = now + (AP_RETRY_MS - AP_CHECK_MS);
        boolean allowAdb = pr.getBoolean("adb_helper", false) || AP_OK.equals(pr.getString(PREF_AP, ""));
        if (!allowAdb || AdbHelper.onHold(c)) {
            apOk = false;
            pr.edit().putString(PREF_AP, AP_NO_ADB).apply();
            return;
        }
        AdbClient cl;
        try {
            cl = AdbHelper.conn(c);
        } catch (Throwable t) {
            cl = null;
        }
        if (cl == null) {
            apOk = false;
            pr.edit().putString(PREF_AP, AP_NO_ADB).apply();
            return;
        }
        lastAdbTryMs = System.currentTimeMillis();
        try {
            String chk = cl.shell(checkScript(), 5000);
            if (checkOk(chk)) {
                apOk = true;
                pr.edit().putString(PREF_AP, AP_OK).apply();
                return;
            }
            String out = cl.shell(applyScript(), 6000);
            boolean ok = applied(out);
            apOk = ok;
            pr.edit().putString(PREF_AP, ok ? AP_OK : AP_NO).apply();
            if (ok) {
                pr.edit().putInt(PREF_CNT, pr.getInt(PREF_CNT, 0) + 1).apply();
            } else {
                lastAdbTryMs = System.currentTimeMillis() + (AP_RETRY_MS - AP_CHECK_MS);
            }
            pr.edit().putLong(PREF_LAST, System.currentTimeMillis()).apply();
        } catch (Throwable t) {
            apOk = false;
            pr.edit().putString(PREF_AP, AP_NO).apply();
            lastAdbTryMs = System.currentTimeMillis() + (AP_RETRY_MS - AP_CHECK_MS);
        }
    }

    private static String apRelease(Context c, SharedPreferences pr) {
        boolean allowAdb = pr.getBoolean("adb_helper", false) || AP_OK.equals(pr.getString(PREF_AP, ""));
        if (!allowAdb || AdbHelper.onHold(c)) return AP_NO_ADB;
        try {
            AdbClient cl = AdbHelper.conn(c);
            if (cl == null) return AP_NO_ADB;
            String out = cl.shell(releaseScript(), 6000);
            return releasedOut(out) ? "birakildi" : "birakilamadi";
        } catch (Throwable t) {
            return "hata:" + t.getClass().getSimpleName();
        }
    }

    // ------------------------------------------------------------------ HAL hold

    private static Context realCtx(Context c) {
        try {
            Context app = c.getApplicationContext();
            return app != null ? app : c;
        } catch (Throwable t) {
            return c;
        }
    }

    private static Class<?> loadCls(String name) {
        try {
            ClassLoader cl = KeepAwake.class.getClassLoader();
            if (cl != null) return Class.forName(name, false, cl);
        } catch (Throwable ignored) {
        }
        try {
            return Class.forName(name, false, ClassLoader.getSystemClassLoader());
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static final class R {
        boolean ok;
        String msg;
        R(boolean ok, String msg) { this.ok = ok; this.msg = msg; }
    }

    private static String shortErr(Throwable t) {
        Throwable x = t;
        if (x instanceof InvocationTargetException && x.getCause() != null) x = x.getCause();
        String n = x.getClass().getSimpleName();
        String m = x.getMessage();
        boolean perm = (x instanceof SecurityException)
                || (m != null && (m.contains("PERMISSION_DENIED") || m.contains("permission") || m.contains("Permission")));
        if (perm) return "izin yok";
        return "hata:" + n;
    }

    private static Object getInstance(Class<?> k, Context real) throws Throwable {
        Method gi = BydHalDiscovery.findGetInstance(k);
        if (gi == null) throw new NoSuchMethodException("getInstance");
        try {
            if (BydHalDiscovery.getInstanceUsesContext(gi)) return gi.invoke(null, real);
            return gi.invoke(null);
        } catch (InvocationTargetException e) {
            throw e.getTargetException() != null ? e.getTargetException() : e;
        }
    }

    /** BYD HAL'e tek bir feature yazar (gercek Context; izin taklidi YOK). */
    private static R halWrite(Context real, Object dev, String devCls, int feature, int value) {
        try {
            Class<?> evCls = loadCls("android.hardware.bydauto.BYDAutoEventValue");
            if (evCls == null) return new R(false, "eventvalue yok");
            Object ev = evCls.getConstructor().newInstance();
            try {
                evCls.getField("intValue").setInt(ev, value);
            } catch (NoSuchFieldException nf) {
                try {
                    Method s = evCls.getMethod("setIntValue", int.class);
                    s.invoke(ev, value);
                } catch (Throwable t) {
                    return new R(false, "intValue yok");
                }
            }
            Method set = dev.getClass().getMethod("set", int[].class, evCls);
            Object res = set.invoke(dev, new int[]{feature}, ev);
            if (res == null) return new R(true, "OK");
            if (res instanceof Boolean) return ((Boolean) res) ? new R(true, "OK") : new R(false, "rc=false");
            if (res instanceof Number) {
                int rc = ((Number) res).intValue();
                return rc >= 0 ? new R(true, "OK") : new R(false, "rc=" + rc);
            }
            return new R(true, "OK");
        } catch (Throwable t) {
            return new R(false, shortErr(t));
        }
    }

    private static R deviceWrite(Context real, String clsName, int[][] features) {
        R first = null;
        Class<?> k = loadCls(clsName);
        if (k == null) return new R(false, "sinif yok");
        Object dev;
        try {
            dev = getInstance(k, real);
        } catch (Throwable t) {
            return new R(false, "getInstance " + shortErr(t));
        }
        if (dev == null) return new R(false, "getInstance null");
        for (int[] f : features) {
            R r = halWrite(real, dev, clsName, f[0], f[1]);
            if (first == null) first = r;
            if (!r.ok) return first != null && first.ok ? new R(true, "OK") : r;
        }
        // DiLink 4 ek sentry cifti (0x2EA0) basarisiz olsa da ana cift yeterli.
        return first != null ? first : new R(false, "feature yok");
    }

    private static R halPower(Context real, boolean hold) {
        Class<?> k = loadCls(POWER_CLS);
        if (k == null) return new R(false, "sinif yok");
        Object dev;
        try {
            dev = getInstance(k, real);
        } catch (Throwable t) {
            return new R(false, "getInstance " + shortErr(t));
        }
        if (dev == null) return new R(false, "getInstance null");
        R r = halWrite(real, dev, POWER_CLS, FEAT_POWER_HOLD, hold ? 1 : 0);
        if (hold && r.ok) {
            try {
                Method w = dev.getClass().getMethod("wakeUpMcu");
                w.invoke(dev);
            } catch (Throwable ignored) {
                // wakeUpMcu basarisiz olsa da power hold yazildi
            }
        }
        return r;
    }

    private static R halSpecial(Context real, boolean hold) {
        R last = new R(false, "sinif yok");
        int[][] base = {{FEAT_SENTRY_ENTER, hold ? 1 : 0}, {FEAT_SENTRY_STATE, hold ? 1 : 2}};
        int[][] d4 = {{FEAT_SENTRY_ENTER, hold ? 1 : 0}, {FEAT_SENTRY_STATE, hold ? 1 : 2},
                {FEAT_SENTRY_ENTER_D4, hold ? 1 : 0}, {FEAT_SENTRY_STATE_D4, hold ? 1 : 2}};
        for (String cn : SPECIAL_CLS) {
            Class<?> k = loadCls(cn);
            if (k == null) continue;
            R r = deviceWrite(real, cn, d4);
            last = r;
            if (r.ok) return r;
            // d4 cifti reddedildiyse yalniz temel cifti dene (DiLink 3 yolu)
            r = deviceWrite(real, cn, base);
            last = r;
            if (r.ok) return r;
        }
        return last;
    }

    /** HAL keep-awake sonucu: "power=... special=..." ve genel basari. */
    private static String halSet(Context c, boolean hold, boolean[] okOut) {
        Context real = realCtx(c);
        R p = halPower(real, hold);
        R s = halSpecial(real, hold);
        boolean ok = p.ok || s.ok;
        if (okOut != null && okOut.length > 0) okOut[0] = ok;
        return "power=" + p.msg + " special=" + s.msg;
    }

    private static void doHal(Context c, SharedPreferences pr, boolean hold) {
        lastHalTryMs = System.currentTimeMillis();
        boolean[] ok = new boolean[]{false};
        String s = halSet(c, hold, ok);
        halOk = ok[0];
        pr.edit().putString(PREF_HAL, s).putLong(PREF_LAST, System.currentTimeMillis()).apply();
    }

    // ------------------------------------------------------------------ ortak

    /** 12V aku dusuk mu? Dusukse neden metni, degilse null. */
    static String akuLowReason(Context c, SharedPreferences pr) {
        if (pr != null && pr.getBoolean("aku_low", false)) return "aku_low";
        try {
            double v = Vehicle.auxVolt(c);
            if (AkuGuard.valid(v) && v < AkuGuard.LOW_V) {
                return String.format(Locale.US, "12V=%.1fV", v);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** Test edilebilir karar: voltaj 12V icin dusuk sayilir mi? */
    static boolean isAkuLow(double v) {
        return AkuGuard.valid(v) && v < AkuGuard.LOW_V;
    }

    private static String releaseAll(Context c, SharedPreferences pr) {
        String ap = apRelease(c, pr);
        boolean[] ok = new boolean[]{false};
        String hal = halSet(c, false, ok);
        apOk = false;
        halOk = false;
        pr.edit().putString(PREF_AP, AP_NO).putString(PREF_HAL, "kapali").apply();
        return "ap=" + ap + " | hal=" + hal;
    }

    private static void save(Context c, SharedPreferences pr, String ap, String hal, String msg) {
        pr.edit().putString(PREF_AP, ap).putString(PREF_HAL, hal).putString(PREF_MSG, msg)
                .putLong(PREF_LAST, System.currentTimeMillis()).apply();
    }

    static void notifyNow(Context c, String msg) {
        try {
            SharedPreferences pr = c.getSharedPreferences(P, Context.MODE_PRIVATE);
            String srv = Ntfy.fromPrefs(pr);
            String tp = pr.getString("ntfy_topic", Ntfy.DEFAULT_TOPIC);
            Ntfy.sendRaw(srv, tp, "UYKU ENGEL", msg);
        } catch (Throwable ignored) {
        }
    }
}
