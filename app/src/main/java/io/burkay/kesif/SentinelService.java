package io.burkay.kesif;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.graphics.SurfaceTexture;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Park nobeti: arac kapali/ekran kapali iken ekransiz (encoder yuzeyi) surekli
 * kayit. Segmentler halinde SD karta yazar; 16 GB dolunca en eski silinir.
 * stopWithTask=false + START_STICKY ile uygulama kapansa da yasar.
 */
public class SentinelService extends Service {

    public static final String CHAN = "park";
    public static final String PREF_AUTO = "park_auto";
    private static final long SEG_MS = 60_000L; // her dosya 60 sn
    private static final int W = 640;
    private static final int H = 360;
    private static final int FPS = 8;
    private static final int BITRATE = 1_500_000;

    private volatile boolean running = false;
    private Thread worker;
    private PowerManager.WakeLock lock;
    private final Bitmap[] prevSnap = new Bitmap[4];
    private volatile long lastPushMs = 0;
    private volatile long lastBeatMs = 0;
    private static volatile String fotoIstek = null;
    private android.content.BroadcastReceiver cmdRx;

    /** Telefondan anlik foto istegi (kanal adi: Arka/Sol/Sag/On). */
    public static void requestFoto(String cam) {
        fotoIstek = cam == null ? "On" : cam;
    }

    public static void start(Context c) {
        try {
            Intent i = new Intent(c, SentinelService.class);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Throwable ignored) {
        }
    }

    public static void stop(Context c) {
        try {
            c.stopService(new Intent(c, SentinelService.class));
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "burkay:park");
            lock.setReferenceCounted(false);
            lock.acquire();
        } catch (Throwable ignored) {
        }
        // Telefondan foto/rec komutlari (park nobeti aktifken)
        cmdRx = new android.content.BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent i) {
                if (ControlLoop.CMD_FOTO.equals(i.getAction())) {
                    requestFoto(i.getStringExtra("cam"));
                } else if (ControlLoop.CMD_REC.equals(i.getAction())) {
                    requestFoto("On"); // park modunda rec = anlik foto+video yerine foto
                }
            }
        };
        try {
            android.content.IntentFilter f = new android.content.IntentFilter();
            f.addAction(ControlLoop.CMD_FOTO);
            f.addAction(ControlLoop.CMD_REC);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(cmdRx, f, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(cmdRx, f);
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(8, buildNotification());
        getSharedPreferences("ayar", Context.MODE_PRIVATE).edit().putBoolean(PREF_AUTO, true).apply();
        WatchdogReceiver.schedule(this);
        if (!running) {
            running = true;
            worker = new Thread(this::loop, "park-loop");
            worker.setDaemon(true);
            worker.start();
        }
        return START_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(new Intent(this, SentinelService.class));
            else startService(new Intent(this, SentinelService.class));
        } catch (Throwable ignored) {
        }
        super.onTaskRemoved(rootIntent);
    }

    private void loop() {
        log("loop basladi");
        try {
            Cam.ensureOpen();
        } catch (Throwable t) {
            log("ensureOpen hata: " + t);
        }
        String[] cams = {"Arka", "Sol", "Sag", "On"}; // avm kanal 1..4
        while (running) {
            try {
                boolean awake = Mcu.ensureAwake(this);
                boolean open = Cam.ensureOpen();
                log("tur: awake=" + awake + " avmAcik=" + open + " mcu=" + Mcu.read(this)
                        + " (" + Mcu.available(this) + ")");
                if (!open) {
                    Thread.sleep(3000);
                    continue;
                }
                File dir = Store.sub(this, "park");
                long segStart = System.currentTimeMillis();
                String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date(segStart));
                SurfaceRecorder[] recs = new SurfaceRecorder[cams.length];
                boolean bound = false;
                long lastRepair = System.currentTimeMillis();
                for (int ch = 1; ch <= cams.length; ch++) {
                    try {
                        File f = new File(dir, "park_" + cams[ch - 1] + "_" + stamp + ".mp4");
                        SurfaceRecorder r = new SurfaceRecorder(f, W, H, FPS, BITRATE);
                        SurfaceTexture st = r.start();
                        if (st == null) {
                            log("kanal " + ch + " encoder baslamadi");
                            continue;
                        }
                        boolean ok = Cam.avm().addTexture(st, ch);
                        log("kanal " + ch + " addTexture=" + ok);
                        if (ok) {
                            recs[ch - 1] = r;
                            bound = true;
                        } else {
                            r.stop();
                        }
                    } catch (Throwable t) {
                        log("kanal " + ch + " hata: " + t);
                    }
                    try {
                        Thread.sleep(250); // kanallari kademeli bagla (bir kanal ac kalmasin)
                    } catch (InterruptedException ignored) {
                    }
                }
                if (bound) {
                    boolean p = Cam.avm().startPreview();
                    log("startPreview=" + p);
                    AppState.sentryOn = true;
                    AppState.liveCams = 4;
                    try {
                        Thread.sleep(1800);
                    } catch (InterruptedException ignored) {
                    }
                    // Her kameradan gercek (ekransiz GL) JPEG al + hareket algila
                    for (int ch = 1; ch <= cams.length; ch++) {
                        if (recs[ch - 1] == null) continue;
                        File jf = new File(dir, "park_" + cams[ch - 1] + "_" + stamp + ".jpg");
                        boolean okj = recs[ch - 1].snapshot(jf, 2500);
                        log("foto " + cams[ch - 1] + "=" + okj
                                + (jf.exists() ? (" " + (jf.length() / 1024) + "KB") : ""));
                        if (okj) {
                            try {
                                checkMotion(ch, cams[ch - 1], jf);
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                    // 5 dakikada bir canli kanit: bir kamerayi telefona gonder
                    long nowBeat = System.currentTimeMillis();
                    if (nowBeat - lastBeatMs > 300000 && recs[3] != null) {
                        lastBeatMs = nowBeat;
                        File bjf = new File(dir, "canli_" + stamp + ".jpg");
                        if (recs[3].snapshot(bjf, 2500)) {
                            log("canli " + (bjf.length() / 1024) + "KB");
                            pushPhoto(bjf, cams[3], "canli");
                        }
                    }
                }
                while (running && (System.currentTimeMillis() - segStart) < SEG_MS) {
                    try {
                        Mcu.ensureAwake(this);
                        String istek = fotoIstek;
                        if (istek != null) {
                            fotoIstek = null;
                            int tch = -1;
                            for (int i = 0; i < cams.length; i++) if (cams[i].equals(istek)) tch = i;
                            if (tch >= 0 && recs[tch] != null) {
                                File jf = new File(dir, "istek_" + cams[tch] + "_"
                                        + System.currentTimeMillis() + ".jpg");
                                if (recs[tch].snapshot(jf, 2500)) {
                                    log("istek foto " + cams[tch] + " " + (jf.length() / 1024) + "KB");
                                    pushPhoto(jf, cams[tch], "istek");
                                }
                            }
                        }
                        // Segment ortasinda kare almayan kanali yeniden bagla
                        if (System.currentTimeMillis() - lastRepair > 12000) {
                            lastRepair = System.currentTimeMillis();
                            boolean repaired = false;
                            for (int i = 0; i < cams.length; i++) {
                                if (recs[i] == null) continue;
                                if (recs[i].frames() >= 3) continue;
                                log("kanal " + (i + 1) + " bos, yeniden baglaniyor");
                                try {
                                    File f2 = new File(dir, "park_" + cams[i] + "_" + stamp + "_r.mp4");
                                    recs[i].stop();
                                    File f = new File(dir, "park_" + cams[i] + "_" + stamp + ".mp4");
                                    if (f.exists() && f.length() < 64 * 1024) f.delete();
                                    SurfaceRecorder r = new SurfaceRecorder(f2, W, H, FPS, BITRATE);
                                    SurfaceTexture st = r.start();
                                    if (st != null && Cam.avm().addTexture(st, i + 1)) {
                                        recs[i] = r;
                                        repaired = true;
                                    } else {
                                        r.stop();
                                        recs[i] = null;
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                            if (repaired) Cam.avm().startPreview();
                        }
                        Thread.sleep(400);
                    } catch (InterruptedException e) {
                        break;
                    }
                }
                for (int i = 0; i < recs.length; i++) {
                    if (recs[i] != null) recs[i].stop();
                }
                StringBuilder sizes = new StringBuilder("boyutlar:");
                for (int ch = 1; ch <= cams.length; ch++) {
                    File f = new File(dir, "park_" + cams[ch - 1] + "_" + stamp + ".mp4");
                    sizes.append(' ').append(cams[ch - 1]).append('=')
                            .append(f.exists() ? (f.length() / 1024) + "KB" : "yok");
                }
                log(sizes.toString());
                Store.trim(dir);
                log("segment bitti");
            } catch (Throwable t) {
                log("tur hata: " + t);
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException e) {
                    break;
                }
            }
        }
    }

    /** Gercek JPEG karesinden hareket algilar; tetiklenirse telefona gonderir. */
    private void checkMotion(int ch, String cam, File jpg) {
        Bitmap tiny;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = 8;
            tiny = BitmapFactory.decodeFile(jpg.getAbsolutePath(), o);
        } catch (Throwable t) {
            return;
        }
        if (tiny == null) return;
        Bitmap prev = prevSnap[ch - 1];
        prevSnap[ch - 1] = tiny;
        if (prev == null) return;

        double d = diff(prev, tiny);
        long now = System.currentTimeMillis();
        String reason = "skor=" + String.format(Locale.US, "%.3f", d);
        log("hareket " + cam + " " + reason);
        if (d > 0.12 && now - lastPushMs > 60000) {
            lastPushMs = now;
            pushPhoto(jpg, cam, reason);
        }
    }

    private static double diff(Bitmap a, Bitmap b) {
        if (a == null || b == null) return 0;
        if (a.getWidth() != b.getWidth() || a.getHeight() != b.getHeight()) return 1;
        int w = a.getWidth();
        int h = a.getHeight();
        long sum = 0;
        int count = 0;
        for (int y = 0; y < h; y += 2) {
            for (int x = 0; x < w; x += 2) {
                int p1 = a.getPixel(x, y);
                int p2 = b.getPixel(x, y);
                sum += Math.abs(((p1 >> 16) & 0xFF) - ((p2 >> 16) & 0xFF));
                sum += Math.abs(((p1 >> 8) & 0xFF) - ((p2 >> 8) & 0xFF));
                sum += Math.abs((p1 & 0xFF) - (p2 & 0xFF));
                count += 3;
            }
        }
        return count == 0 ? 0 : (sum / (double) count) / 255.0;
    }

    private void pushPhoto(File jpg, String cam, String reason) {
        SharedPreferences p = getSharedPreferences("ayar", Context.MODE_PRIVATE);
        String topic = p.getString("ntfy_topic", "");
        if (topic == null || topic.trim().isEmpty()) return;
        String server = p.getString("ntfy_server", "https://ntfy.sh");
        try {
            Ntfy n = new Ntfy(server, topic);
            String when = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
            String r = n.sendPhoto(jpg, cam + " hareket", cam + " | " + reason + " | " + when, 4);
            log("ntfy " + cam + ": " + r);
        } catch (Throwable t) {
            log("ntfy hata: " + t);
        }
    }

    private void log(String s) {        try {
            File dir = Store.sub(this, "park");
            File f = new File(dir, "log.txt");
            if (f.length() > 256 * 1024) f.delete();
            java.io.FileOutputStream fos = new java.io.FileOutputStream(f, true);
            String line = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date())
                    + "  " + s + "\n";
            fos.write(line.getBytes("UTF-8"));
            fos.close();
        } catch (Throwable ignored) {
        }
        try {
            android.util.Log.d("Sentinel", s);
        } catch (Throwable ignored) {
        }
    }

    private Notification buildNotification() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            NotificationChannel ch = new NotificationChannel(CHAN, "Park nobeti", NotificationManager.IMPORTANCE_LOW);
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
                .setContentTitle("Park nobeti kayit aliyor")
                .setContentText("Arac kapali olsa da kameralar kayitta")
                .setOngoing(true)
                .setContentIntent(pi);
        return b.build();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        running = false;
        getSharedPreferences("ayar", Context.MODE_PRIVATE).edit().putBoolean(PREF_AUTO, false).apply();
        if (worker != null) {
            try {
                worker.join(1500);
            } catch (InterruptedException ignored) {
            }
        }
        try {
            if (lock != null && lock.isHeld()) lock.release();
        } catch (Throwable ignored) {
        }
        try {
            if (cmdRx != null) unregisterReceiver(cmdRx);
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }
}
