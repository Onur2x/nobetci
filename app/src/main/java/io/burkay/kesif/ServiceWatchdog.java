package io.burkay.kesif;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

/** Servisler oldurulurse yeniden baslatir (watchdog). */
public class ServiceWatchdog extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        restart(context, "broadcast");
    }

    public static void restart(Context c) {
        restart(c, "?");
    }

    /**
     * @param source restart'i tetikleyen yol (alarm/job/erisim/boot/broadcast);
     *               tani logunda surecin neden geri geldigini ayirt etmek icin.
     */
    public static void restart(Context c, String source) {
        if (c == null) return;
        try {
            Trace.log(c, "watchdog", "restart kaynak=" + source
                    + " userClosed=" + UserClose.isClosed(c)
                    + " daemonAlive=" + UserClose.daemonAlive(c));
        } catch (Throwable ignored) {
        }
        // Kullanici uygulamayi kapatti ve shell daemon canli: uygulamayi geri getirme
        // (watchdog/job/boot disinda). Daemon olu ise normal davranis.
        if (UserClose.isClosed(c)) {
            try {
                WatchdogReceiver.cancel(c);
            } catch (Throwable ignored) {
            }
            return;
        }
        try {
            WatchdogReceiver.schedule(c);
        } catch (Throwable ignored) {
        }
        try {
            KeepAliveService.start(c);
        } catch (Throwable ignored) {
        }
        try {
            SharedPreferences p = c.getSharedPreferences("ayar", Context.MODE_PRIVATE);
            // Watchdog yeniden baslatma gecmisi (tani ekrani + olay kaydi).
            int wd = p.getInt("wd_restarts", 0) + 1;
            p.edit().putInt("wd_restarts", wd)
                    .putLong("wd_last_ms", System.currentTimeMillis()).apply();
            Diag.event(c, "watchdog", "warn", "RESTART", "count=" + wd);
            if (p.getBoolean(SentinelService.PREF_AUTO, false)) {
                // Surus kaydi acik kalmissa flag'i geri yukle (yeni surecte static alan sifirlanir)
                SentinelService.dashcam = p.getBoolean("dash_on", false);
                if (!p.getBoolean("aku_guard", true)) {
                    // Aku korumasi ayarlardan kapatildi: bekleme durumunu temizle ve baslat.
                    if (p.getBoolean("aku_low", false)) p.edit().putBoolean("aku_low", false).apply();
                    SentinelService.start(c);
                } else if (p.getBoolean("aku_low", false)) {
                    // Aku korumasi: voltaj hala dusuk/gecersizse baslatma. Devam icin
                    // RESUME_CONFIRM ardisik gecerli yuksek okuma gerekir (histerezis).
                    double v = Vehicle.auxVolt(c);
                    if (AkuGuard.valid(v) && AkuGuard.fresh(0) && v >= AkuGuard.RESUME_V) {
                        int rc = p.getInt("aku_resume", 0) + 1;
                        if (rc >= AkuGuard.RESUME_CONFIRM) {
                            p.edit().putBoolean("aku_low", false).putString("aku_state", "OK")
                                    .putInt("aku_resume", 0).apply();
                            Diag.event(c, "aku", "info", "RESUME_OK", String.format(java.util.Locale.US, "%.1fV", v));
                            SentinelService.start(c);
                        } else {
                            p.edit().putInt("aku_resume", rc).putString("aku_state", "LOW_HOLD").apply();
                        }
                    } else {
                        // Hala dusuk ya da voltaj okunamiyor: guvenli tarafta (duraklatilmis) kal.
                        if (p.getInt("aku_resume", 0) != 0) {
                            p.edit().putInt("aku_resume", 0)
                                    .putString("aku_state", AkuGuard.valid(v) ? "LOW_HOLD" : "UNKNOWN").apply();
                        }
                    }
                } else {
                    SentinelService.start(c);
                }
            }
            if (p.getBoolean("adb_helper", false)) {
                AdbHelperService.start(c);
            }
        } catch (Throwable t) {
            Trace.log(c, "watchdog", "servis geri getirme hata: " + t);
        }
        // Servisleri baslatmak yetmez: ControlLoop thread'leri olmus olabilir.
        // Her watchdog turunda akis/heartbeat sagligini kontrol et.
        try {
            ControlLoop.watchdogTick(c);
        } catch (Throwable t) {
            Trace.log(c, "watchdog", "ControlLoop tetikleme hata: " + t);
        }
    }
}
