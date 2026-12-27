package io.burkay.kesif;

import android.content.Context;

import java.lang.reflect.Method;

/**
 * BYD "auto" sistem servisi uzerinden MCU uyandirma.
 *
 * Durumlar ayri tutulur; setInt() donusu YALNIZCA "komut kabul edildi"
 * anlamina gelir, MCU'nun/AP'nin gercekten uyandigi anlamina gelmez. Gercek
 * uyanma getInt() ile sinirli sure boyunca geri okunarak (readback) teyit edilir.
 *
 * Servis kesfi basarisiz olursa kalici olarak cache'lenmez; RETRY_MS sonra
 * yeniden denenir (izin reddi / servis yok / binder hatasi ayri raporlanir).
 */
public final class Mcu {

    private static final int SVC_KEY = 1005;
    private static final int READ_TOKEN = -1728053245;  // 0x99000003
    private static final int WAKE_TOKEN = -1442840502;  // 0xAA00000A

    /** Basarisiz kesiften sonra yeniden deneme araligi. */
    static final long RETRY_MS = 20000L;
    /** Uyandirma komutundan sonra geri okuma (readback) penceresi. */
    static final long CONFIRM_MS = 3000L;
    private static final long POLL_MS = 300L;

    private static Object auto;
    private static Method getInt;
    private static Method setInt;
    private static long lastFailMs = 0L;
    private static String lastErr = "SERVICE_NULL";
    private static volatile String lastState = "MCU_UNKNOWN";

    private Mcu() {
    }

    private static synchronized boolean init(Context c) {
        if (auto != null && getInt != null && setInt != null) return true;
        if (c == null) {
            lastErr = "SERVICE_NULL";
            return false;
        }
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastFailMs < RETRY_MS && lastErr.startsWith("SERVICE_NULL")) {
            // Kisa sure once denendi ve bulunamadi: bekle.
            return false;
        }
        try {
            Object a = c.getApplicationContext().getSystemService("auto");
            if (a == null) {
                auto = null;
                getInt = null;
                setInt = null;
                lastErr = "SERVICE_NULL";
                lastFailMs = now;
                return false;
            }
            Method g = a.getClass().getMethod("getInt", int.class, int.class);
            Method s = a.getClass().getMethod("setInt", int.class, int.class, int.class);
            auto = a;
            getInt = g;
            setInt = s;
            lastErr = "";
            return true;
        } catch (SecurityException se) {
            reset(now, "MCU_READ_DENIED");
        } catch (Throwable t) {
            reset(now, "BINDER_ERROR:" + t.getClass().getSimpleName());
        }
        return false;
    }

    private static void reset(long now, String err) {
        auto = null;
        getInt = null;
        setInt = null;
        lastErr = err;
        lastFailMs = now;
    }

    public static String lastError() {
        return lastErr == null ? "" : lastErr;
    }

    public static String lastState() {
        return lastState;
    }

    public static boolean available(Context c) {
        return init(c);
    }

    /** Ham okuma; hata durumunda -1 (ayrinti lastError'da). */
    private static int readRaw(Context c) throws Exception {
        Object r = getInt.invoke(auto, SVC_KEY, READ_TOKEN);
        return r instanceof Number ? ((Number) r).intValue() : -1;
    }

    public static int read(Context c) {
        if (!init(c)) return -1;
        try {
            return readRaw(c);
        } catch (SecurityException se) {
            lastErr = "MCU_READ_DENIED";
            return -1;
        } catch (Throwable t) {
            // Binder kopmus olabilir: servisi yeniden kesfetmeye izin ver.
            reset(android.os.SystemClock.elapsedRealtime(), "BINDER_ERROR:" + t.getClass().getSimpleName());
            return -1;
        }
    }

    /**
     * MCU uyandirma denemesi ve sonucu.
     * Donus: MCU_WAKE_CONFIRMED, MCU_WAKE_REQUESTED, MCU_WAKE_TIMEOUT,
     * MCU_READ_DENIED, MCU_WRITE_DENIED, MCU_STATE_&lt;n&gt;, SERVICE_NULL, BINDER_ERROR:...
     */
    public static synchronized String wakeStatus(Context c) {
        String st = wakeInner(c);
        lastState = st;
        try {
            if (c != null) {
                c.getApplicationContext().getSharedPreferences("ayar", Context.MODE_PRIVATE)
                        .edit().putLong("mcu_ts", System.currentTimeMillis())
                        .putString("mcu_state", st).apply();
            }
        } catch (Throwable ignored) {
        }
        return st;
    }

    private static String wakeInner(Context c) {
        if (!init(c)) {
            lastState = lastErr.isEmpty() ? "SERVICE_NULL" : lastErr;
            return lastState;
        }
        int s;
        try {
            s = readRaw(c);
        } catch (SecurityException se) {
            lastErr = "MCU_READ_DENIED";
            lastState = "MCU_READ_DENIED";
            return lastState;
        } catch (Throwable t) {
            reset(android.os.SystemClock.elapsedRealtime(), "BINDER_ERROR:" + t.getClass().getSimpleName());
            lastState = lastErr;
            return lastState;
        }
        if (s == 1 || s == 10) {
            lastState = "MCU_WAKE_CONFIRMED";
            return lastState;
        }
        if (s != 0) {
            lastState = "MCU_STATE_" + s;
            return lastState;
        }
        int code;
        try {
            Object r = setInt.invoke(auto, SVC_KEY, WAKE_TOKEN, 1);
            code = r instanceof Number ? ((Number) r).intValue() : 0;
        } catch (SecurityException se) {
            lastErr = "MCU_WRITE_DENIED";
            lastState = "MCU_WRITE_DENIED";
            return lastState;
        } catch (Throwable t) {
            reset(android.os.SystemClock.elapsedRealtime(), "BINDER_ERROR:" + t.getClass().getSimpleName());
            lastState = lastErr;
            return lastState;
        }
        if (code != 0) {
            // Komut kabul edilmedi; fiziksel uyanma beklemek anlamsiz.
            lastState = "MCU_WAKE_REQUESTED(rejected:" + code + ")";
            return lastState;
        }
        // Komut kabul edildi: MCU durumunu sinirli sure boyunca geri oku.
        long deadline = android.os.SystemClock.elapsedRealtime() + CONFIRM_MS;
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            try {
                Thread.sleep(POLL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            try {
                int v = readRaw(c);
                if (v == 1 || v == 10) {
                    lastState = "MCU_WAKE_CONFIRMED";
                    return lastState;
                }
            } catch (Throwable ignored) {
            }
        }
        lastState = "MCU_WAKE_TIMEOUT";
        return lastState;
    }

    /** MCU yalnizca geri okumayla teyit edildiyse true; komut kabulu yetmez. */
    public static boolean ensureAwake(Context c) {
        return "MCU_WAKE_CONFIRMED".equals(wakeStatus(c));
    }
}
