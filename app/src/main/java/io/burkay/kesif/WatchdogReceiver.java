package io.burkay.kesif;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.PowerManager;
import android.os.SystemClock;

/**
 * AlarmManager tabanli gozcu (Yoldas ile ayni yontem).
 * Her 2 dakikada kendini yeniden kurar, servisleri ve ControlLoop thread'lerini
 * kontrol eder. Yoldas da park halinde 2 dakikada bir uyandirma yapiyor; 5 dk
 * aralik, aracin ilk dakikalarda derin uykuya gecmesine yetiyordu.
 */
public class WatchdogReceiver extends BroadcastReceiver {

    private static final long INTERVAL_MS = 2 * 60 * 1000L;
    private static final int REQ = 31;
    /** Alarm aninda CPU'nun servisleri geri getirme ve DURUM gonderme isini bitirmesi icin. */
    private static final long WAKE_MS = 45_000L;

    public static void schedule(Context c) {
        scheduleIn(c, INTERVAL_MS);
    }

    /** Kullanici uygulamayi kapatti: bekleyen alarmi iptal et (yeniden baslatma yok). */
    public static void cancel(Context c) {
        try {
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT
                    | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            PendingIntent pi = PendingIntent.getBroadcast(c, REQ, new Intent(c, WatchdogReceiver.class), flags);
            if (am != null) am.cancel(pi);
            pi.cancel();
            recordPlan(c, 0, false, false);
        } catch (Throwable ignored) {
        }
    }

    private static String bootId() {
        try {
            java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.FileReader("/proc/sys/kernel/random/boot_id"));
            try {
                String s = r.readLine();
                return s == null ? "" : s.trim();
            } finally {
                r.close();
            }
        } catch (Throwable t) {
            return "";
        }
    }

    /** Planlanan alarmin kalici kaydi: wall-clock, elapsedRealtime, boot_id. */
    private static void recordPlan(Context c, long atElapsed, boolean exact, boolean ok) {
        try {
            c.getApplicationContext().getSharedPreferences("ayar", Context.MODE_PRIVATE).edit()
                    .putLong("wd_plan_ms", System.currentTimeMillis())
                    .putLong("wd_plan_el", atElapsed)
                    .putString("wd_plan_boot", bootId())
                    .putBoolean("wd_plan_exact", exact)
                    .putBoolean("wd_plan_ok", ok)
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    /** Alarmi simdi + delayMs sonrasina kurar (kisa gecikmeli kendini toparlama icin). */
    public static boolean scheduleIn(Context c, long delayMs) {
        long at = 0;
        try {
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            if (am == null) {
                recordPlan(c, 0, false, false);
                return false;
            }
            Intent i = new Intent(c, WatchdogReceiver.class);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT
                    | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            PendingIntent pi = PendingIntent.getBroadcast(c, REQ, i, flags);
            at = SystemClock.elapsedRealtime() + Math.max(1000L, delayMs);
            // WAKEUP + allowWhileIdle: cihaz derin uykudayken de calisir.
            // targetSdk 28 (< 31) oldugu icin setExactAndAllowWhileIdle ek izin
            // istemez; kesin saat, Doze'daki 9-15 dk seyreltmesini onler.
            if (Build.VERSION.SDK_INT >= 23) {
                try {
                    am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi);
                    recordPlan(c, at, true, true);
                    return true;
                } catch (Throwable ignored) {
                    // Guvenlik/izin istisnasi olursa esnek kuruluma don.
                }
            }
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi);
            recordPlan(c, at, false, true);
            return true;
        } catch (Throwable ignored) {
            recordPlan(c, at, false, false);
            return false;
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        // Teslim telemetrisi: giris zamani, PID, boot_id, elapsed/uptime ve
        // planlanan zamana gore gecikme (suspend'de alarm gecikir).
        try {
            android.content.SharedPreferences p = context.getApplicationContext()
                    .getSharedPreferences("ayar", Context.MODE_PRIVATE);
            long nowMs = System.currentTimeMillis();
            long el = SystemClock.elapsedRealtime();
            long planEl = p.getLong("wd_plan_el", 0L);
            String bid = bootId();
            String planBoot = p.getString("wd_plan_boot", "");
            boolean sameBoot = planBoot.isEmpty() || planBoot.equals(bid);
            p.edit()
                    .putLong("wd_recv_ms", nowMs)
                    .putLong("wd_recv_el", el)
                    .putLong("wd_recv_up", SystemClock.uptimeMillis())
                    .putInt("wd_recv_pid", android.os.Process.myPid())
                    .putString("wd_recv_boot", bid)
                    .putLong("wd_late_ms", sameBoot && planEl > 0 ? Math.max(0L, el - planEl) : -1L)
                    .putBoolean("wd_same_boot", sameBoot)
                    .putInt("wd_recv_cnt", p.getInt("wd_recv_cnt", 0) + 1)
                    .apply();
        } catch (Throwable ignored) {
        }
        // Receiver bittikten sonra da CPU'nun uyanik kalmasi icin kisa sureli
        // wake lock; WatchdogReceiver bittiginde sistem cihazi tekrar uyutabilir.
        // Suresi sinirli (WAKE_MS); kilit alinamazsa loglanir.
        try {
            PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                PowerManager.WakeLock wl = pm.newWakeLock(
                        PowerManager.PARTIAL_WAKE_LOCK, "burkay:watchdog");
                wl.setReferenceCounted(false);
                wl.acquire(WAKE_MS);
                Trace.log(context, "watchdog", "wl alindi sure=" + (WAKE_MS / 1000) + "sn");
            } else {
                Trace.log(context, "watchdog", "wl YOK: power servisi null");
            }
        } catch (Throwable t) {
            Trace.log(context, "watchdog", "wl hata: " + t.getClass().getSimpleName());
        }
        // goAsync: onReceive donduktan sonra da surecin onceligi dusmesin;
        // servis geri getirme ve DURUM gonderimi bu surede tamamlansin.
        final PendingResult pending;
        try {
            pending = goAsync();
        } catch (Throwable t) {
            Trace.log(context, "watchdog", "goAsync hata: " + t);
            handle(context);
            return;
        }
        Trace.log(context, "watchdog", "alarm pid=" + android.os.Process.myPid()
                + " uptime=" + (SystemClock.elapsedRealtime() / 1000) + "sn");
        handle(context);
        new Thread(() -> {
            try {
                Thread.sleep(15000L);
            } catch (InterruptedException ignored) {
            }
            try {
                if (pending != null) pending.finish();
            } catch (Throwable ignored) {
            }
        }, "wd-async").start();
    }

    private static void handle(Context context) {
        // DiLink bazi surumlerde kaydirarak kapatmada onTaskRemoved gelmez;
        // gorev yigini bos + daemon canliysa burada isaretle ve geri baslatma.
        UserClose.markIfTaskGone(context);
        if (UserClose.isClosed(context)) {
            // Kullanici kapatti; shell daemon devraldi. Alarmi tekrar kurma.
            cancel(context);
            Trace.log(context, "watchdog", "alarm: kullanici kapatti, yeniden planlanmadi");
            return;
        }
        schedule(context);
        ServiceWatchdog.restart(context, "alarm");
    }
}
