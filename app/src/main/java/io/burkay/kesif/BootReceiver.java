package io.burkay.kesif;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Cihaz acilinca / guncellenince servisleri geri getirir. */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        // Hangi yayin geldigini logda ayirt et: QUICKBOOT_POWERON ise cihaz reboot
        // olmadan hizli uykudan uyanmis olabilir (uptime artmaya devam eder).
        String action = intent != null ? intent.getAction() : null;
        // Yeniden baslatma/guncelleme: kullanici kapatma isareti gecersiz.
        UserClose.clearForBoot(context);
        ServiceWatchdog.restart(context, "boot:" + action);
    }
}
