package io.burkay.kesif;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Shell daemon supervisor'in uygulamayi arka planda geri getirmesi icin.
 *
 * Eskiden AppSupervisor "am start -n pkg/.MainActivity" calistiriyordu; bu
 * aktiviteyi (ve FLAG_TURN_SCREEN_ON ile ekrani) aciyordu. Artik bu yayin
 * yalnizca KeepAliveService'i / ControlLoop'u baslatir; ekran ve pencere
 * acilmaz. Kullanici uygulamayi kapatmissa (UserClose) hicbir sey yapilmaz.
 */
public class DaemonStartReceiver extends BroadcastReceiver {

    public static final String ACTION = "io.burkay.kesif.action.START_BACKGROUND";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null) return;
        try {
            Trace.log(context, "watchdog", "supervisor arka plan baslatma");
            if (UserClose.isClosed(context)) {
                Trace.log(context, "watchdog", "supervisor: kullanici kapatti, baslatilmadi");
                return;
            }
            WatchdogReceiver.schedule(context);
            KeepAliveService.start(context);
            ControlLoop.start(context);
        } catch (Throwable t) {
            try {
                Trace.log(context, "watchdog", "supervisor baslatma hata: " + t);
            } catch (Throwable ignored) {
            }
        }
    }
}
