package io.burkay.kesif;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/** Uygulamanin arka planda yasamasini saglar (foreground + wakelock + restart job). */
public class KeepAliveService extends Service {

    public static final String CHAN = "keep";
    private static final int JOB_ID = 4721;
    /** Ekran kapandiktan sonra oto parkin baslamasi icin bekleme (kisa kapanmalar icin). */
    private static final long AUTO_PARK_DELAY_MS = 90_000L;
    /**
     * true: ekran kapaninca park nobeti beklemeden baslar (arac beyni ekrani
     * kapatip kisa sure sonra uykuya alabiliyor; 90 sn beklemek parkin hic
     * baslamamasina yol aciyordu). Ekran kisa surede acilirsa mevcut
     * ACTION_SCREEN_ON mantigi otomatik baslatilan parki durdurur.
     */
    private static final boolean AUTO_PARK_ON_SCREEN_OFF_IMMEDIATE = true;
    private PowerManager.WakeLock lock;
    private WifiManager.WifiLock wifiLock;
    private static volatile boolean wifiLockHeld = false;
    private android.os.Handler h;
    private Runnable pendingAutoPark;
    private BroadcastReceiver screenRx;

    public static boolean wifiLockHeld() {
        return wifiLockHeld;
    }

    public static void start(Context c) {
        try {
            Intent i = new Intent(c, KeepAliveService.class);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "burkay:nobetci");
            lock.setReferenceCounted(false);
            lock.acquire();
        } catch (Throwable t) {
            Trace.log(this, "keep", "wakeLock hata: " + t);
        }
        // Wi-Fi radyosunu ekran kapaliyken de acik tut (Yoldas'in "CPU ve Wi-Fi
        // destegi" ile ayni amac). Bazi head unit'ler ekran kapaninca Wi-Fi'yi
        // guc tasarrufuna alip ntfy baglantisini kesebiliyor.
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "burkay:nobetci:wifi");
                wifiLock.setReferenceCounted(false);
                wifiLock.acquire();
                wifiLockHeld = wifiLock.isHeld();
            }
        } catch (Throwable t) {
            Trace.log(this, "keep", "wifiLock hata: " + t);
        }
        scheduleRestartJob();
        WatchdogReceiver.schedule(this);
        // Telefonla iletisimi burada baslat: Activity kapansa da surer
        ControlLoop.start(this);
        registerScreenWatcher();
        Trace.log(this, "keep", "servis basladi pid=" + android.os.Process.myPid()
                + " uptime=" + (android.os.SystemClock.elapsedRealtime() / 1000) + "sn"
                + " wake=" + (lock != null && lock.isHeld())
                + " wifiLock=" + wifiLockHeld);
    }

    /**
     * Oto park: arac kapaninca head unit ekrani da kapanir. Ekran kapali kalirsa
     * (90 sn) park nobetini otomatik baslatir; ekran acilinca (arac acildi)
     * kendiliginden baslattigi nobeti durdurur. Kullanici kendi actigi nobete dokunmaz.
     */
    private void registerScreenWatcher() {
        try {
            h = new android.os.Handler();
            screenRx = new BroadcastReceiver() {
                @Override
                public void onReceive(Context c, Intent i) {
                    SharedPreferences p = c.getSharedPreferences("ayar", Context.MODE_PRIVATE);
                    if (Intent.ACTION_SCREEN_OFF.equals(i.getAction())) {
                        // Surus kaydi acikken ekran kapandi = arac kapaniyor:
                        // dashcam'i kapat, servis park moduna donsun (hareket algilama acilir).
                        if (SentinelService.dashcam) {
                            SentinelService.dashcam = false;
                            p.edit().putBoolean("dash_on", false).apply();
                        }
                        Trace.log(c, "keep", "ekran KAPANDI park="
                                + p.getBoolean(SentinelService.PREF_AUTO, false)
                                + " apark=" + p.getBoolean("auto_park", false)
                                + " dash=" + SentinelService.dashcam);
                        // Kapanmadan once son durumu hemen yayinla; 90 sn sonra
                        // park baslarsa ayrica bir DURUM daha gider.
                        ControlLoop.sendStatusAsync(c);
                        if (p.getBoolean("auto_park", false)
                                && !p.getBoolean(SentinelService.PREF_AUTO, false)) {
                            if (pendingAutoPark != null) h.removeCallbacks(pendingAutoPark);
                            if (AUTO_PARK_ON_SCREEN_OFF_IMMEDIATE) {
                                Trace.log(KeepAliveService.this, "keep", "oto park hemen baslatiliyor");
                                SentinelService.autoStartedByScreen = true;
                                p.edit().putBoolean(SentinelService.PREF_AUTO_SCREEN, true).apply();
                                SentinelService.start(KeepAliveService.this);
                            } else {
                                pendingAutoPark = () -> {
                                    SharedPreferences pp = getSharedPreferences("ayar", Context.MODE_PRIVATE);
                                    if (pp.getBoolean("auto_park", false)
                                            && !pp.getBoolean(SentinelService.PREF_AUTO, false)) {
                                        Trace.log(KeepAliveService.this, "keep", "oto park baslatiliyor (90sn)");
                                        SentinelService.autoStartedByScreen = true;
                                        pp.edit().putBoolean(SentinelService.PREF_AUTO_SCREEN, true).apply();
                                        SentinelService.start(KeepAliveService.this);
                                    }
                                };
                                h.postDelayed(pendingAutoPark, AUTO_PARK_DELAY_MS);
                            }
                        }
                    } else if (Intent.ACTION_SCREEN_ON.equals(i.getAction())) {
                        if (pendingAutoPark != null) {
                            h.removeCallbacks(pendingAutoPark);
                            pendingAutoPark = null;
                        }
                        boolean autoStopped = false;
                        if ((SentinelService.autoStartedByScreen
                                || p.getBoolean(SentinelService.PREF_AUTO_SCREEN, false))
                                && p.getBoolean(SentinelService.PREF_AUTO, false)) {
                            SentinelService.autoStartedByScreen = false;
                            p.edit().putBoolean(SentinelService.PREF_AUTO, false)
                                    .putBoolean(SentinelService.PREF_AUTO_SCREEN, false).apply();
                            SentinelService.stop(KeepAliveService.this);
                            autoStopped = true;
                        }
                        Trace.log(c, "keep", "ekran ACILDI park="
                                + p.getBoolean(SentinelService.PREF_AUTO, false)
                                + " otoParkDurduruldu=" + autoStopped);
                        ControlLoop.sendStatusAsync(c);
                    }
                }
            };
            IntentFilter f = new IntentFilter(Intent.ACTION_SCREEN_OFF);
            f.addAction(Intent.ACTION_SCREEN_ON);
            registerReceiver(screenRx, f);
        } catch (Throwable ignored) {
        }
    }

    private void scheduleRestartJob() {
        try {
            JobScheduler js = (JobScheduler) getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return;
            JobInfo job = new JobInfo.Builder(JOB_ID, new ComponentName(this, RestarterJobService.class))
                    .setPersisted(true)
                    .setPeriodic(15 * 60 * 1000L)
                    .build();
            js.schedule(job);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(7, buildNotification());
        return START_STICKY;
    }

    private Notification buildNotification() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            NotificationChannel ch = new NotificationChannel(
                    CHAN, "Nobetci calisiyor", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        Intent i = new Intent(this, MainActivity.class);
        int flag = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
        PendingIntent pi = PendingIntent.getActivity(this, 0, i, flag);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHAN)
                : new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle("Nobetci calisiyor")
                .setContentText("Kameralar arka planda aktif")
                .setOngoing(true)
                .setContentIntent(pi);
        return b.build();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // Kullanici uygulamayi recents'ten kaldirsa bile servisi geri getir.
        Trace.log(this, "keep", "gorevden kaldirildi pid=" + android.os.Process.myPid());
        try {
            Intent i = new Intent(this, KeepAliveService.class);
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
            else startService(i);
        } catch (Throwable ignored) {
        }
        // Gorev kaldirilinca surec hemen oldurulebiliyor; 5 sn sonra kisa bir
        // alarmla kendini geri getirmeyi dene (arac uykuya gecmeden once).
        boolean alarmOk = false;
        try {
            alarmOk = WatchdogReceiver.scheduleIn(this, 5000L);
        } catch (Throwable ignored) {
        }
        Trace.log(this, "keep", "gorev sonrasi 5sn alarm=" + alarmOk);
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        try {
            if (screenRx != null) unregisterReceiver(screenRx);
        } catch (Throwable ignored) {
        }
        try {
            if (h != null && pendingAutoPark != null) h.removeCallbacks(pendingAutoPark);
        } catch (Throwable ignored) {
        }
        try {
            if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        } catch (Throwable ignored) {
        }
        wifiLockHeld = false;
        try {
            if (lock != null && lock.isHeld()) lock.release();
        } catch (Throwable ignored) {
        }
        Trace.log(this, "keep", "servis yok edildi pid=" + android.os.Process.myPid()
                + " uptime=" + (android.os.SystemClock.elapsedRealtime() / 1000) + "sn");
        super.onDestroy();
    }
}
