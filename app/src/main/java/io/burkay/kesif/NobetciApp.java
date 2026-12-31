package io.burkay.kesif;

import android.app.Application;
import android.content.Context;

/**
 * Uygulama sureci basladiginda surec kimligini ve Java cokmelerini park/log.txt'ye
 * yazar. Boylece sonraki acilista surecin neden/ne zaman yeniden basladigi
 * (watchdog alarmi mi, cokme mi, sistem mi oldurdu) ayirt edilebilir.
 *
 * Not: Surec SIGKILL ile oldurulurse (LMK / sistem) bu sinifin hicbir kodu
 * calismaz; o durumda yalnizca onceki surec ile yeni surecin pid/uptime
 * farkindan anlasilir.
 */
public class NobetciApp extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        final Context app = getApplicationContext();
        try {
            Trace.log(app, "surec", "basladi pid=" + android.os.Process.myPid()
                    + " uptime=" + (android.os.SystemClock.elapsedRealtime() / 1000) + "sn");
        } catch (Throwable ignored) {
        }
        // Daemon devir sinyali: uygulama canliyken 1 sn'de bir heartbeat yazilir.
        // Yalniz ana surecte: :adb yardimci sureci NobetciApp'i ayrica calistirir;
        // orada da yazilirsa uygulama kapaliyken beacon taze kalir ve daemon
        // kamerayi hic devralamaz.
        try {
            if (isMainProcess(app)) {
                Cam.init(app);
                NobetciBeacon.start(app);
            }
        } catch (Throwable ignored) {
        }
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                StringBuilder sb = new StringBuilder();
                sb.append("thread=").append(t == null ? "?" : t.getName())
                        .append(' ').append(e.getClass().getName())
                        .append(e.getMessage() == null ? "" : ": " + e.getMessage());
                StackTraceElement[] st = e.getStackTrace();
                for (int i = 0; i < st.length && i < 12; i++) {
                    sb.append(" | ").append(st[i].toString());
                }
                Throwable cause = e.getCause();
                if (cause != null) sb.append(" | cause=").append(cause);
                Trace.log(app, "crash", sb.toString());
            } catch (Throwable ignored) {
            }
            if (prev != null) {
                try {
                    prev.uncaughtException(t, e);
                } catch (Throwable ignored) {
                }
            } else {
                android.os.Process.killProcess(android.os.Process.myPid());
                System.exit(10);
            }
        });
    }

    /** Ana surec mi? (:adb yardimci sureci ayni pakette ayri isimle calisir.) */
    static boolean isMainProcess(Context c) {
        try {
            String name = c.getApplicationInfo().processName;
            String cur = currentProcessName();
            return cur == null || cur.isEmpty() || cur.equals(name);
        } catch (Throwable t) {
            return true;
        }
    }

    private static String currentProcessName() {
        try {
            java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.FileReader("/proc/self/cmdline"));
            try {
                String s = r.readLine();
                if (s == null) return "";
                int z = s.indexOf('\0');
                return (z >= 0 ? s.substring(0, z) : s).trim();
            } finally {
                r.close();
            }
        } catch (Throwable t) {
            return "";
        }
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        // Yalnizca bellek baskisi sinyalleri (ui_hidden/background her ekran
        // degisiminde gelebiliyor, onlari yazma).
        if (level == TRIM_MEMORY_RUNNING_LOW
                || level == TRIM_MEMORY_RUNNING_CRITICAL
                || level == TRIM_MEMORY_COMPLETE) {
            try {
                Trace.log(this, "bellek", "trim level=" + level);
            } catch (Throwable ignored) {
            }
        }
    }
}
