package io.burkay.kesif;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;

/** PackageInstaller sonucunu bildirir. */
public class InstallResultReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1);
        String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        try {
            NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            String chan = "guncelleme";
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new NotificationChannel(
                        chan, "Guncelleme", NotificationManager.IMPORTANCE_DEFAULT));
            }
            String text;
            if (status == PackageInstaller.STATUS_SUCCESS) {
                text = "Kurulum basarili";
            } else if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                // Sistem kurulum onay ekranini acmami istiyor
                Intent confirm = (Intent) intent.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    context.startActivity(confirm);
                }
                return;
            } else {
                text = "Kurulum iptal/hata (" + status + ") " + (msg == null ? "" : msg);
            }
            Intent open = new Intent(context, MainActivity.class);
            int flag = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
            PendingIntent pi = PendingIntent.getActivity(context, 0, open, flag);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(context, chan)
                    : new Notification.Builder(context);
            b.setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle("Nobetci guncelleme")
                    .setContentText(text)
                    .setAutoCancel(true)
                    .setContentIntent(pi);
            nm.notify(2001, b.build());
        } catch (Throwable ignored) {
        }
    }
}
