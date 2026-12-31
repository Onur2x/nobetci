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
    /**
     * Park nobeti ekran kapaninca otomatik baslatildiysa true (kalici). Boylece
     * surec/cihaz yeniden baslasa bile ekran ACILDI olayinda otomatik park
     * dogru sekilde durdurulur; kullanicinin elle actigi park etkilenmez.
     */
    public static final String PREF_AUTO_SCREEN = "park_auto_screen";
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

    /** Ekran kapaninca oto baslatildi (KeepAliveService); ekran acilinca durur. */
    public static volatile boolean autoStartedByScreen = false;
    /**
     * Surus kaydi (dashcam) modu: ayni surekli kayit motoru, ama hareket
     * algilama/bildirim yok; kayitler 'sur' dizinine sur_ on ekiyle yazilir.
     * Ekran kapaninca (arac kapaniyor) park moduna geri duser.
     */
    public static volatile boolean dashcam = false;
    /** 12V aku esikleri: altinda park duraklar, duzelince watchdog devam ettirir. */
    public static final double AKU_LOW_V = AkuGuard.LOW_V;
    public static final double AKU_RESUME_V = AkuGuard.RESUME_V;
    private volatile long liveUntilMs = 0;
    private volatile String liveCam = null;
    /** Bu segmentte hareket olayi yakalandi (kamera adi) + olay ani (video kilibi icin). */
    private volatile String segEventCam = null;
    private long segEventMs = 0;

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
            SharedPreferences p = c.getSharedPreferences("ayar", Context.MODE_PRIVATE);
            p.edit().putBoolean(PREF_AUTO_SCREEN, false).apply();
            autoStartedByScreen = false;
        } catch (Throwable ignored) {
        }
        try {
            c.stopService(new Intent(c, SentinelService.class));
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        if (UserClose.isClosed(this)) {
            // Kullanici kapatti, shell daemon devraldi: park servisi/wakelock baslatma.
            stopSelf();
            return;
        }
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
                } else if (ControlLoop.CMD_LIVE.equals(i.getAction())) {
                    liveCam = i.getStringExtra("cam");
                    int sec = i.getIntExtra("sec", 30);
                    liveUntilMs = sec <= 0 ? 0 : System.currentTimeMillis() + sec * 1000L;
                }
            }
        };
        try {
            android.content.IntentFilter f = new android.content.IntentFilter();
            f.addAction(ControlLoop.CMD_FOTO);
            f.addAction(ControlLoop.CMD_REC);
            f.addAction(ControlLoop.CMD_LIVE);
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
        if (UserClose.isClosed(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        startForeground(8, buildNotification());
        getSharedPreferences("ayar", Context.MODE_PRIVATE).edit().putBoolean(PREF_AUTO, true).apply();
        WatchdogReceiver.schedule(this);
        if (!running) {
            running = true;
            worker = new Thread(this::loop, "park-loop");
            worker.setDaemon(true);
            worker.start();
            Trace.log(this, "park", "servis baslatildi dash=" + dashcam);
            // Park basladiginda telefona hemen durum bildir (ekran kapanma DURUM'undan
            // ayri bir zaman damgasi; hangi asamada susuldugunu ayirt eder).
            // Watchdog servisi her turda start() cagirdigi icin yalniz ilk baslatmada.
            ControlLoop.sendStatusAsync(this);
        }
        return START_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // KeepAliveService ile ayni kural: daemon canliyken kaydirarak kapatma
        // kapatma isareti yazar; park servisi kendini geri baslatmaz.
        if (UserClose.handleTaskRemoved(this)) {
            try {
                WatchdogReceiver.cancel(this);
            } catch (Throwable ignored) {
            }
            Trace.log(this, "park", "kullanici kapatti isareti (SentinelService); yeniden baslatma yok");
            super.onTaskRemoved(rootIntent);
            return;
        }
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(new Intent(this, SentinelService.class));
            else startService(new Intent(this, SentinelService.class));
        } catch (Throwable ignored) {
        }
        super.onTaskRemoved(rootIntent);
    }

    private volatile String akuState = "";
    private AkuGuard.State akuGuardState;

    private static boolean akuValid(double v) {
        return AkuGuard.valid(v);
    }

    private void setAkuState(SharedPreferences pr, String st) {
        if (!st.equals(akuState)) {
            akuState = st;
            log("aku durum: " + st);
        }
        if (!st.equals(pr.getString("aku_state", ""))) {
            pr.edit().putString("aku_state", st).apply();
        }
    }

    /**
     * 12V koruma kontrolu: durum makinesi AkuGuard'da (birim testli).
     * - Okunamayan/gecersiz/bayat voltaj ASLA OK sayilmaz; kayit durdurulmaz
     *   (koruma zaten aktifse LOW_HOLD olarak devam eder).
     * - Tek dusuk okuma kaydi durdurmaz; iki ardisik gecerli dusuk okuma gerekir.
     * - Devam icin 12.3 V ve iki ardisik teyit gerekir (histerezis).
     * true = park kaydi durdurulmali.
     */
    private boolean akuCheckStop(SharedPreferences pr) {
        if (akuGuardState == null) {
            akuGuardState = new AkuGuard.State();
            akuGuardState.low = pr.getBoolean("aku_low", false);
            akuGuardState.state = pr.getString("aku_state", AkuGuard.UNKNOWN);
            akuGuardState.resumeCount = pr.getInt("aku_resume", 0);
        }
        long t0 = System.currentTimeMillis();
        double aku = Vehicle.auxVolt(this);
        long age = System.currentTimeMillis() - t0;
        boolean wasLow = akuGuardState.low;
        AkuGuard.Result r = AkuGuard.evaluate(akuGuardState, aku, age);
        akuGuardState = r.state;
        setAkuState(pr, akuGuardState.state);
        SharedPreferences.Editor ed = null;
        if (akuGuardState.low != pr.getBoolean("aku_low", false)) {
            if (ed == null) ed = pr.edit();
            ed.putBoolean("aku_low", akuGuardState.low);
        }
        if (akuGuardState.resumeCount != pr.getInt("aku_resume", 0)) {
            if (ed == null) ed = pr.edit();
            ed.putInt("aku_resume", akuGuardState.resumeCount);
        }
        if (ed != null) ed.apply();
        if (r.warn && akuGuardState.low && !wasLow) {
            log("aku dusuk (teyitli): " + String.format(Locale.US, "%.1fV", aku)
                    + " -> park duraklatildi");
            warnAku(aku);
            Diag.event(this, "aku", "warn", "LOW_STOP", String.format(Locale.US, "%.1fV", aku));
        } else if (wasLow && !akuGuardState.low) {
            log("aku duzeldi (teyitli): " + String.format(Locale.US, "%.1fV", aku) + " -> devam");
            Diag.event(this, "aku", "info", "RESUME_OK", String.format(Locale.US, "%.1fV", aku));
        }
        return r.stop;
    }

    private void loop() {
        log("loop basladi");
        try {
            Cam.ensureOpen();
        } catch (Throwable t) {
            log("ensureOpen hata: " + t);
        }
        String[] cams = {"Arka", "Sol", "Sag", "On"}; // avm kanal 1..4
        int openFail = 0;
        while (running) {
            try {
                // 12V aku korumasi: voltaj kritikse akuyu korumak icin kaydi duraklat.
                // Ayarlardan kapatilabilir (aku_guard); kapatilmissa bekleme durumu temizlenir.
                SharedPreferences pr = getSharedPreferences("ayar", Context.MODE_PRIVATE);
                // Surus sirasinda sarj oluyor zaten; aku korumasi yalniz park modunda.
                if (!dashcam && pr.getBoolean("aku_guard", true)) {
                    if (akuCheckStop(pr)) {
                        ControlLoop.sendStatusAsync(this);
                        running = false;
                        stopSelf();
                        return;
                    }
                } else if (pr.getBoolean("aku_low", false)) {
                    pr.edit().putBoolean("aku_low", false).apply();
                }
                boolean awake = Mcu.ensureAwake(this);
                boolean open = Cam.ensureOpen();
                if (!open) {
                    openFail++;
                    // Her 3 sn'de log yazmak yerine ilk denemede ve sonra 10 turda bir.
                    if (openFail == 1 || openFail % 10 == 0) {
                        log("avm kapali: deneme=" + openFail + " awake=" + awake
                                + " mcu=" + Mcu.read(this) + " (" + Mcu.available(this) + ")");
                    }
                    // Uyandirma komutu kabul edilse bile AVM acilmadiysa denemeyi
                    // seyrelt: ilk 5 tur 3 sn, sonra 10 sn.
                    Thread.sleep(openFail < 5 ? 3000 : 10000);
                    continue;
                }
                if (openFail > 0) log("avm acildi (deneme=" + openFail + ")");
                openFail = 0;
                log("tur: awake=" + awake + " avmAcik=true mcu=" + Mcu.read(this)
                        + " (" + Mcu.available(this) + ")");
                File dir = Store.sub(this, dashcam ? "sur" : "park");
                String pfx = dashcam ? "sur_" : "park_";
                long segStart = System.currentTimeMillis();
                String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date(segStart));
                SurfaceRecorder[] recs = new SurfaceRecorder[cams.length];
                boolean bound = false;
                long lastRepair = System.currentTimeMillis();
                segEventCam = null;
                segEventMs = 0;
                // Kanal basina onarim sayaci + parca dosya adi -> baslangic zamani.
                // Onarimlar ayni _r.mp4 adini ezmesin diye _r1, _r2... kullanilir.
                int[] repairNo = new int[cams.length];
                final java.util.Map<String, Long> partStart = new java.util.HashMap<>();
                for (int ch = 1; ch <= cams.length; ch++) {
                    try {
                        File f = new File(dir, pfx + cams[ch - 1] + "_" + stamp + ".mp4");
                        SurfaceRecorder r = newRec(f);
                        if (r == null) {
                            log("kanal " + ch + " encoder baslamadi");
                            continue;
                        }
                        boolean ok = Cam.avm().addTexture(r.texture(), ch);
                        log("kanal " + ch + " addTexture=" + ok);
                        if (ok) {
                            recs[ch - 1] = r;
                            partStart.put(f.getName(), segStart);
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
                    if (!dashcam) { // surus kaydinda hareket algilama + canli kanit yok
                    // Her kameradan gercek (ekransiz GL) JPEG al + hareket algila
                    for (int ch = 1; ch <= cams.length; ch++) {
                        if (recs[ch - 1] == null) continue;
                        File jf = new File(dir, "tmp_motion.jpg");
                        boolean okj = recs[ch - 1].snapshot(jf, 2500);
                        log("foto " + cams[ch - 1] + "=" + okj
                                + (jf.exists() ? (" " + (jf.length() / 1024) + "KB") : ""));
                        if (okj) {
                            try {
                                checkMotion(ch, cams[ch - 1], jf, dir, stamp);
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
                    } // !dashcam (hareket + canli kanit)
                }
                int motionIdx = 0;
                long lastMotionMs = 0;
                long lastMcuMs = System.currentTimeMillis();
                int liveIdx = 0;
                long lastLiveMs = 0;
                while (running && (System.currentTimeMillis() - segStart) < SEG_MS) {
                    try {
                        long nowMs = System.currentTimeMillis();
                        if (nowMs - lastMcuMs > 10000) {
                            lastMcuMs = nowMs;
                            Mcu.ensureAwake(this);
                        }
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
                                    repairNo[i]++;
                                    String rname = pfx + cams[i] + "_" + stamp + "_r" + repairNo[i] + ".mp4";
                                    File f2 = new File(dir, rname);
                                    recs[i].stop();
                                    File f = new File(dir, pfx + cams[i] + "_" + stamp + ".mp4");
                                    if (f.exists() && f.length() < 64 * 1024) f.delete();
                                    long rStarted = System.currentTimeMillis();
                                    SurfaceRecorder r = newRec(f2);
                                    if (r != null && Cam.avm().addTexture(r.texture(), i + 1)) {
                                        recs[i] = r;
                                        partStart.put(rname, rStarted);
                                        repaired = true;
                                    } else {
                                        if (r != null) r.stop();
                                        recs[i] = null;
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                            if (repaired) Cam.avm().startPreview();
                        }
                        // Segment ici surekli hareket kontrolu: siradaki kamerayi tara.
                        // Boylece segmentin ortasinda gelen kisi de yakalanir.
                        if (!dashcam && nowMs - lastMotionMs > 1500) {
                            lastMotionMs = nowMs;
                            for (int k = 0; k < cams.length; k++) {
                                motionIdx = (motionIdx + 1) % cams.length;
                                if (recs[motionIdx] != null) break;
                            }
                            if (recs[motionIdx] != null) {
                                File mj = new File(dir, "tmp_motion.jpg");
                                if (recs[motionIdx].snapshot(mj, 1500)) {
                                    try {
                                        checkMotion(motionIdx + 1, cams[motionIdx], mj, dir, stamp);
                                    } catch (Throwable ignored) {
                                    }
                                }
                            }
                        }
                        // Canli akis (telefondan 'live' komutu): 3 sn'de bir kare gonder
                        if (liveUntilMs > 0 && nowMs < liveUntilMs && nowMs - lastLiveMs > 3000) {
                            lastLiveMs = nowMs;
                            int lch = -1;
                            if (liveCam != null && !"all".equals(liveCam)) {
                                String want = normCam(liveCam);
                                for (int i = 0; i < cams.length; i++) if (normCam(cams[i]).equals(want)) lch = i;
                            }
                            if (lch < 0 || recs[lch] == null) {
                                for (int k = 0; k < cams.length; k++) {
                                    liveIdx = (liveIdx + 1) % cams.length;
                                    if (recs[liveIdx] != null) {
                                        lch = liveIdx;
                                        break;
                                    }
                                }
                            }
                            if (lch >= 0 && recs[lch] != null) {
                                File lj = new File(dir, "tmp_live.jpg");
                                if (recs[lch].snapshot(lj, 2000)) {
                                    pushPhoto(lj, cams[lch] + " canli", cams[lch], "canli akis", false, 3);
                                    lj.delete();
                                }
                            }
                        }
                        if (liveUntilMs > 0 && nowMs >= liveUntilMs) liveUntilMs = 0;
                        Thread.sleep(400);
                    } catch (InterruptedException e) {
                        break;
                    }
                }
                int recOk = 0, recTotal = 0;
                for (int i = 0; i < recs.length; i++) {
                    if (recs[i] == null) continue;
                    recTotal++;
                    if (recs[i].stop()) recOk++;
                }
                AppState.lastRecResult = recOk > 0
                        ? RecOutcome.result(true, recOk + "/" + recTotal + " kanal " + pfx, "")
                        : RecOutcome.result(false, "", "park kaydi tamamlanmadi (" + recTotal + " kanal)");
                Diag.event(this, "rec", recOk > 0 ? "info" : "warn", recOk > 0 ? "SEGMENT_OK" : "SEGMENT_FAIL",
                        recOk + "/" + recTotal);
                StringBuilder sizes = new StringBuilder("boyutlar:");
                for (int ch = 1; ch <= cams.length; ch++) {
                    String camName = cams[ch - 1];
                    String pref = pfx + camName + "_" + stamp;
                    long total = 0;
                    int parts = 0;
                    File[] list = dir.listFiles();
                    if (list != null) {
                        for (File f : list) {
                            String n = f.getName();
                            if (n.startsWith(pref) && n.endsWith(".mp4") && !n.contains("_klip")) {
                                total += f.length();
                                parts++;
                            }
                        }
                    }
                    sizes.append(' ').append(camName).append('=');
                    if (total > 0) {
                        sizes.append(total / 1024).append("KB");
                        if (parts > 1) sizes.append("(").append(parts).append("parca)");
                    } else {
                        sizes.append("yok");
                    }
                }
                log(sizes.toString());
                Store.trim(dir);
                // Olay olduysa segment kapaninca kisa video kilibini yolla (foto aninda gitti).
                if (!dashcam && segEventCam != null) {
                    final String evCam = segEventCam;
                    final String evStamp = stamp;
                    final File evDir = dir;
                    final String evPfx = pfx;
                    final long evAbsMs = segEventMs;
                    final java.util.Map<String, Long> evParts = new java.util.HashMap<>(partStart);
                    segEventCam = null;
                    segEventMs = 0;
                    new Thread(() -> sendEventVideo(evDir, evPfx, evCam, evStamp, evAbsMs, evParts), "ev-vid").start();
                }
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

    /** Hassasiyet ayarina gore esik (0.04 cok duyarli .. 0.16 gevsek). */
    private double motionThreshold() {
        int p = getSharedPreferences("ayar", Context.MODE_PRIVATE).getInt("sens", 25);
        return 0.16 - (p / 100.0) * 0.12;
    }

    /**
     * Kayitci olusturur: hq ayari aciksa once 720p dener; encoder acilmazsa
     * 640x360'a duser (bazi cihazlarda yuksek cozunurluk encoder yok).
     */
    private SurfaceRecorder newRec(File f) {
        if (getSharedPreferences("ayar", Context.MODE_PRIVATE).getBoolean("hq", true)) {
            SurfaceRecorder r = new SurfaceRecorder(f, 1280, 720, 15, 2_000_000);
            if (r.start() != null) return r;
            try {
                r.stop();
            } catch (Throwable ignored) {
            }
            log("720p encoder acilmadi, 360p'e dusuluyor");
        }
        SurfaceRecorder r = new SurfaceRecorder(f, W, H, FPS, BITRATE);
        return r.start() != null ? r : null;
    }

    /**
     * Olayin oldugu anin cevresini (~5 sn once + ~15 sn sonra) segmentten
     * kesip telefona MP4 eki olarak yollar. Foto aninda gider; video segment
     * kapaninca (en gec ~1 dk sonra) duser. Kesme basarisizsa ve dosya
     * kucukse tum segment gonderilir (ntfy.sh eki siniri ~15MB).
     */
    private void sendEventVideo(File dir, String pfx, String cam, String stamp, long evAbsMs,
                                java.util.Map<String, Long> partStart) {
        try {
            // Onarilmis kanalda ana dosya yoktur; olayin zamanina denk gelen parcayi
            // (_r1, _r2...) sec ve kirpmayi o parcanin baslangicina gore hesapla.
            String pref = pfx + cam + "_" + stamp;
            File seg = null;
            long segStart = 0;
            File[] list = dir.listFiles();
            if (list != null) {
                long bestStart = Long.MIN_VALUE;
                File first = null;
                long firstStart = Long.MAX_VALUE;
                for (File f : list) {
                    String n = f.getName();
                    if (!n.startsWith(pref) || !n.endsWith(".mp4") || n.contains("_klip")) continue;
                    Long st = partStart.get(n);
                    long t = st != null ? st : 0L;
                    if (first == null || t < firstStart) {
                        first = f;
                        firstStart = t;
                    }
                    if (t <= evAbsMs && t >= bestStart && f.length() > 0) {
                        bestStart = t;
                        seg = f;
                        segStart = t;
                    }
                }
                if (seg == null && first != null) {
                    seg = first;
                    segStart = firstStart == Long.MAX_VALUE ? 0L : firstStart;
                }
            }
            if (seg == null || !seg.exists() || seg.length() < 64 * 1024) {
                log("olay video: segment yok/kucuk " + cam);
                return;
            }
            long evOffsetMs = Math.max(0, evAbsMs - segStart);
            long from = Math.max(0, evOffsetMs - 5000);
            long to = evOffsetMs + 15000;
            File clip = new File(dir, "olay_" + cam + "_" + stamp + "_klip.mp4");
            if (clip.exists()) clip.delete();
            boolean ok = false;
            try {
                ok = Mp4.clip(seg, clip, from, to);
            } catch (Throwable t) {
                log("olay video kesme hata: " + t);
            }
            File send = null;
            if (ok && clip.exists() && clip.length() > 32 * 1024) {
                send = clip;
            } else {
                if (clip.exists()) clip.delete();
                if (seg.length() <= 14L * 1024 * 1024) send = seg;
            }
            if (send == null) {
                log("olay video: gonderilebilir boyut yok, atlandi");
                return;
            }
            SharedPreferences p = getSharedPreferences("ayar", Context.MODE_PRIVATE);
            String topic = p.getString("ntfy_topic", Ntfy.DEFAULT_TOPIC);
            if (topic == null || topic.trim().isEmpty()) return;
            String server = Ntfy.fromPrefs(p);
            String when = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
            String r = null;
            for (int attempt = 0; attempt < 3; attempt++) {
                if (attempt > 0) {
                    try {
                        Thread.sleep(8000L);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                try {
                    Ntfy n = new Ntfy(server, topic);
                    r = n.sendVideo(send, cam + " hareket videosu",
                            cam + " | olay aninin cevresi ~20 sn | " + (send.length() / 1024) + "KB | " + when, 4);
                } catch (Throwable t) {
                    r = "hata: " + t;
                }
                log("olay video " + cam + " (" + (send.length() / 1024) + "KB): " + r);
                if (r != null && r.startsWith("ok")) break;
                if (attempt < 2) log("olay video " + cam + " tekrar deniyor");
            }
        } catch (Throwable t) {
            log("olay video hata: " + t);
        }
    }

    /**
     * Gercek JPEG karesinden hareket algilar; tetiklenirse dosyayi olay olarak
     * isimlendirip telefona gonderir (ag gec gelirse tekrar dener), degilse
     * gecici dosyayi siler (park dizini cop fotografla dolmasin).
     */
    private void checkMotion(int ch, String cam, File jpg, File dir, String stamp) {
        Bitmap tiny;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = 8;
            tiny = BitmapFactory.decodeFile(jpg.getAbsolutePath(), o);
        } catch (Throwable t) {
            jpg.delete();
            return;
        }
        if (tiny == null) {
            jpg.delete();
            return;
        }
        Bitmap prev = prevSnap[ch - 1];
        prevSnap[ch - 1] = tiny;
        if (prev == null) {
            jpg.delete();
            return;
        }

        double d = Motion.diffZoned(prev, tiny, Motion.zoneMask(this));
        long now = System.currentTimeMillis();
        double nf = Motion.nightOn(this) ? Motion.nightFactor(Motion.meanLuma(tiny)) : 1.0;
        double th = motionThreshold() * nf;
        String reason = "skor=" + String.format(Locale.US, "%.3f", d)
                + "/esik=" + String.format(Locale.US, "%.3f", th)
                + (nf > 1.05 ? " gece" : "");
        log("hareket " + cam + " " + reason);
        if (d > th && now - lastPushMs > 60000) {
            lastPushMs = now;
            segEventCam = cam;
            segEventMs = now;
            File olay = new File(dir, "olay_" + cam + "_" + stamp + "_" + now + ".jpg");
            if (!jpg.renameTo(olay)) olay = jpg;
            // AI insan/arac filtresi: hedef yoksa bildirim + alarm + olay videosu bastirilir;
            // kanit fotografi yine diskte kalir. Model yuklenemezse (null) filtre uygulanmaz.
            boolean allow = true;
            try {
                if (Ai.enabled(this)) {
                    String v = Ai.verdict(this, olay);
                    if (v != null) {
                        if (v.isEmpty()) {
                            allow = false;
                            log("AI: insan/arac yok, bildirim bastirildi (" + cam + ")");
                        } else {
                            log("AI: " + v + " (" + cam + ")");
                        }
                    }
                }
            } catch (Throwable t) {
                android.util.Log.d("Sentinel", "ai filtre hata: " + t);
            }
            if (!allow) {
                segEventCam = null;
                segEventMs = 0;
                return;
            }
            pushPhoto(olay, cam, reason, true);
            try {
                SharedPreferences ap = getSharedPreferences("ayar", Context.MODE_PRIVATE);
                if (ap.getBoolean("alarm", false)) {
                    final Context ac = getApplicationContext();
                    new Thread(() -> {
                        try {
                            Byd.command(ac, "find_car");
                        } catch (Throwable t) {
                            android.util.Log.d("Sentinel", "byd alarm hata: " + t);
                        }
                    }).start();
                }
            } catch (Throwable t) {
                android.util.Log.d("Sentinel", "byd alarm hata: " + t);
            }
        } else {
            jpg.delete();
        }
    }

    private void pushPhoto(File jpg, String cam, String reason) {
        pushPhoto(jpg, cam + " hareket", cam, reason, false, 4);
    }

    private void pushPhoto(File jpg, String cam, String reason, boolean retry) {
        pushPhoto(jpg, cam + " hareket", cam, reason, retry, 4);
    }

    /** retry=true ise ag hatasinda 5 sn bekle + 1 kez daha dene (arac Wi-Fi'i gec acilir). */
    private void pushPhoto(File jpg, String title, String cam, String reason, boolean retry, int prio) {
        SharedPreferences p = getSharedPreferences("ayar", Context.MODE_PRIVATE);
        String topic = p.getString("ntfy_topic", Ntfy.DEFAULT_TOPIC);
        if (topic == null || topic.trim().isEmpty()) return;
        String server = Ntfy.fromPrefs(p);
        int attempts = retry ? 4 : 1;
        long[] backoffMs = {5000L, 15000L, 30000L};
        for (int attempt = 0; attempt < attempts; attempt++) {
            if (attempt > 0) {
                try {
                    Thread.sleep(backoffMs[Math.min(attempt - 1, backoffMs.length - 1)]);
                } catch (InterruptedException e) {
                    return;
                }
                log("ntfy " + cam + " tekrar deniyor (" + attempt + "/" + (attempts - 1) + ")");
            }
            try {
                Ntfy n = new Ntfy(server, topic);
                String when = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
                String r = n.sendPhoto(jpg, title, cam + " | " + reason + " | " + when, prio);
                log("ntfy " + cam + ": " + r);
                if (r != null && r.startsWith("ok")) return;
            } catch (Throwable t) {
                log("ntfy hata: " + t);
            }
        }
    }

    /** Aku koruma uyarisi: telefona mesaj gonder (yerel bildirim park kanalinda zaten gorunur). */
    private void warnAku(double v) {
        try {
            SharedPreferences p = getSharedPreferences("ayar", Context.MODE_PRIVATE);
            String topic = p.getString("ntfy_topic", Ntfy.DEFAULT_TOPIC);
            if (topic == null || topic.trim().isEmpty()) return;
            String server = Ntfy.fromPrefs(p);
            final String msg = "12V aku " + String.format(Locale.US, "%.1fV", v)
                    + " (esik " + AKU_LOW_V + "V). Park kaydi duraklatildi; akuyu korumak icin."
                    + " Voltaj " + AKU_RESUME_V + "V ustune cikinca otomatik devam eder.";
            new Thread(() -> {
                try {
                    Ntfy.sendRaw(server, topic, "AKU KORUMA", msg);
                } catch (Throwable ignored) {
                }
            }).start();
        } catch (Throwable ignored) {
        }
    }

    /** Kamera adini karsilastirmak icin sadeleştirir: 'Ön' -> 'on', 'Sağ' -> 'sag'. */
    private static String normCam(String s) {
        if (s == null) return "";
        String v = s.trim().toLowerCase(Locale.US);
        v = v.replace('\u00f6', 'o').replace('\u00fc', 'u').replace('\u015f', 's')
                .replace('\u011f', 'g').replace('\u0131', 'i').replace('\u00e7', 'c');
        return v;
    }

    private void log(String s) {        try {
            File dir = Store.sub(this, dashcam ? "sur" : "park");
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
                .setContentTitle(dashcam ? "Surus kaydi aliyor" : "Park nobeti kayit aliyor")
                .setContentText(dashcam
                        ? "4 kamera surekli kayitta (dashcam)"
                        : "Arac kapali olsa da kameralar kayitta")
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
        Trace.log(this, "park", "servis yok edildi running=" + running);
        running = false;
        // NOT: PREF_AUTO burada yazilmaz. Kullanici durdurmasi (togglePark) pref'i
        // kendisi yazar; sistem oldururse watchdog PREF_AUTO ile servisi geri getirir.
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
