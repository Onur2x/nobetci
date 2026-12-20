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

    /** Alarmi simdi + delayMs sonrasina kurar (kisa gecikmeli kendini toparlama icin). */
    public static boolean scheduleIn(Context c, long delayMs) {
        try {
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return false;
            Intent i = new Intent(c, WatchdogReceiver.class);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT
                    | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            PendingIntent pi = PendingIntent.getBroadcast(c, REQ, i, flags);
            long at = SystemClock.elapsedRealtime() + Math.max(1000L, delayMs);
            // WAKEUP + allowWhileIdle: cihaz derin uykudayken de calisir.
            // targetSdk 28 (< 31) oldugu icin setExactAndAllowWhileIdle ek izin
            // istemez; kesin saat, Doze'daki 9-15 dk seyreltmesini onler.
            if (Build.VERSION.SDK_INT >= 23) {
                try {
                    am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi);
                    return true;
                } catch (Throwable ignored) {
                    // Guvenlik/izin istisnasi olursa esnek kuruluma don.
                }
            }
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        // Receiver bittikten sonra da CPU'nun uyanik kalmasi icin kisa sureli
        // wake lock; WatchdogReceiver bittiginde sistem cihazi tekrar uyutabilir.
        try {
            PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                PowerManager.WakeLock wl = pm.newWakeLock(
                        PowerManager.PARTIAL_WAKE_LOCK, "burkay:watchdog");
                wl.setReferenceCounted(false);
                wl.acquire(WAKE_MS);
            }
        } catch (Throwable ignored) {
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
        schedule(context);
        ServiceWatchdog.restart(context, "alarm");
    }
}
