package io.burkay.kesif.daemon;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/**
 * Nobetci shell UID daemon (BYDMate / VoltFlow Mate CommandDaemon mimarisine uyarlanmis).
 *
 * ADB shell uzerinden APK icindeki bu sinif app_process ile calistirilir:
 *   CLASSPATH=<apk> app_process /system/bin --nice-name=nobetci_shell_daemon \
 *       io.burkay.kesif.daemon.NobetciDaemon --wrapper=<pid>
 *
 * Amac: uygulama paketinden (UID 2000 shell) bagimsiz yasamak; BYD uygulamayi
 * force-stop etse ve ADB baglantisi kopsa bile surecin devam etmesi, uygulama
 * olunce kameradan goruntu alip hareket algilamasi, olaylari yerel arsive ve
 * (internet varsa) ntfy'ye gondermesi, yoksa kuyruga almasi.
 *
 * Yetenekler (hepsi yapilandirilabilir, /data/local/tmp/nobetci_daemon.conf):
 *  - App-alive beacon: uygulama canliyken kamera/hareket uygulamada kalir
 *    (ayni kamerayi iki surec acmaz); beacon bayatlarsa daemon devralir.
 *  - AppSupervisor: uygulama sureci olmus/bayatlamissa periyodik yeniden baslatma.
 *  - IPowerManager Binder wake lock (reflection, imza dogrulamali) + en fazla
 *    30 dk park penceresi (sinirsiz wake lock YOK) + gercek suspend olcumu.
 *  - Ag: gercek HTTP testi + Wi-Fi/LTE ayri izleme + ussel backoff; opt-in
 *    Wi-Fi keepalive en fazla 60 sn'de bir.
 *  - AVMCamera (bmmcamera.jar) surround NV21 -> 2x2 grid JPEG + luma indisi ile
 *    hareket algilama, olay oncesi/sonrasi kare arsivi, cevrimdisi kuyruk.
 *  - Diagnostics handoff: uygulamanin biraktigi istek uzerine log/tani kopyasi.
 *
 * Saf Java'dir (android.* yalniz reflection ile); masaustu JVM testlerinde
 * --dir/--pid/--uid ve sahte PowerControl/CameraSource ile calisir.
 */
public final class NobetciDaemon {

    private static final String VERSION = "2";
    public static final String NAME = "nobetci_shell_daemon";
    public static final long HEARTBEAT_MS = 5000L;
    public static final long MAX_LOG_BYTES = 512L * 1024L;
    /** Kac heartbeat'te bir log boyutu denetlenir (120 * 5 sn = 10 dk). */
    static final int ROTATE_EVERY = 120;
    static final long LOOP_MS = 1000L;
    static final long LIVE_FAST_MS = 180_000L;
    static final long APK_UPDATE_GRACE = 1;

    private static final String DEFAULT_DIR = "/data/local/tmp";

    private final File dir;
    private final File logFile;
    private final File logOld;
    private final File errFile;
    private final File lifeFile;
    private final File stateFile;
    private final File pidFile;
    private final File stopFile;
    private final File wlFile;
    private final File confFile;
    private final String pid;
    private final String uid;
    private final String procName;
    private final String wrapperPid;
    private final long startedMs;
    private final PowerControl power;
    private final CameraSource camera;
    private final boolean injected;

    private PrintWriter out;
    private PrintWriter wlOut;
    private long beats;
    private volatile boolean stop;

    // yapilandirma / calisma durumu
    private volatile DaemonConfig cfg = DaemonConfig.defaults();
    private NobetciKontrol kontrol;
    private long confModified;
    private long confLength = -1;
    private int cfgReloads;
    private File storeDir;

    // guc / wake lock
    private boolean wlHeld;
    private long wlAcquiredAtMs;
    private long wlHeldTotalMs;
    private int prevPower = -1;
    private long parkedUntilMs;
    private long liveFastUntilMs;
    private long prevSuspendedMs;
    private long suspendedReportedMs;
    private int suspendReports;
    private boolean interactiveKnown;

    // beacon / devir
    private File appBeaconFile;
    private File userClosedFile;
    private boolean userClosedSeen;
    private volatile boolean appAlive;
    private long appBeaconAge = -1;
    private boolean tookOver;
    private int handoffs;

    // kamera / hareket
    private EventStore store;
    private final MotionDetector motion = new MotionDetector();
    private final ArrayDeque<byte[]> preRing = new ArrayDeque<>();
    private long nextCamMs;
    private int camFails;
    private boolean camOk;
    private String camState = "kapali";
    /** Son kamera hata metni (state'e yazilir; handoff/DURUM'da gorunur). */
    private String camLastErr = "";
    /** Ekran yetenek probe JSON'u (bilgi amacli; ekrani degistirmez). */
    private String ekranProbe = "";
    // nobet (Yoldas "Gece Nobeti" modu; nobet/acik=false iken hicbir yolu calismaz)
    private NobetMotoru nobet;
    private long nobetNextMs;
    private String nobetNotlarSon = "";
    private boolean nobetAcikLoglandi;
    private long camFrames;
    private long camLastBytes;
    private long camLastMs;
    private long camLastCaptureMs;
    private long camLastOkWall;
    private long motionTriggers;
    private File activeEventDir;
    private long activeEventTs;
    private int activePostLeft;
    private int activePostTotal;
    private String activeEventReason = "";

    // ag
    private long nextNetMs;
    private int netFails;
    private String netHttp = "?";
    private boolean netWifi;
    private String netLte = "?";
    private boolean wifiKeepaliveOn;
    private long lastWifiMs;
    private long nextQueueMs;
    private int queueFails;
    private long queueSent;
    private long queueLastBytes;

    // supervisor
    private final AppSupervisor supervisor = new AppSupervisor();
    private boolean supAvailable = true;

    // uygulama komut koprusu (foto / durum / sync)
    private File cmdFile;
    private File resultFile;
    private File leaseFile;
    private long lastCmdStamp = -1L;
    private String lastCmdBody = "";
    private int appCmdCount;

    private NobetciDaemon(String dirPath, String pidOverride, String uidOverride,
                          String nameOverride, String wrapperPidOverride,
                          PowerControl powerOverride, CameraSource cameraOverride) {
        this(dirPath, pidOverride, uidOverride, nameOverride, wrapperPidOverride, null,
                powerOverride, cameraOverride);
    }

    NobetciDaemon(String dirPath, String pidOverride, String uidOverride,
                  String nameOverride, String wrapperPidOverride, String confPath,
                  PowerControl powerOverride, CameraSource cameraOverride) {
        this.dir = new File(dirPath == null || dirPath.isEmpty() ? DEFAULT_DIR : dirPath);
        this.logFile = new File(dir, "nobetci_daemon.log");
        this.logOld = new File(dir, "nobetci_daemon.log.1");
        this.errFile = new File(dir, "nobetci_daemon.err");
        this.lifeFile = new File(dir, "nobetci_daemon.life");
        this.wlFile = new File(dir, "nobetci_daemon.wakelock");
        this.pidFile = new File(dir, "nobetci_daemon.pid");
        this.stateFile = new File(dir, "nobetci_daemon.state");
        this.stopFile = new File(dir, "nobetci_daemon.stop");
        this.confFile = confPath != null && !confPath.isEmpty()
                ? new File(confPath) : new File(dir, "nobetci_daemon.conf");
        this.pid = pidOverride != null ? pidOverride : selfPid();
        this.uid = uidOverride != null ? uidOverride : selfUid();
        this.procName = nameOverride != null ? nameOverride : selfName();
        this.wrapperPid = wrapperPidOverride != null ? wrapperPidOverride : "";
        this.startedMs = System.currentTimeMillis();
        this.injected = powerOverride != null || cameraOverride != null;
        this.power = powerOverride != null ? powerOverride : new PowerWakeLock(new PowerWakeLock.LogSink() {
            @Override
            public void log(String msg) {
                logWl(msg);
            }
        });
        this.camera = cameraOverride != null ? cameraOverride
                : (injected ? null : new AvmCameraGrabber(new PowerWakeLock.LogSink() {
                    @Override
                    public void log(String msg) {
                        // DIKKAT: burada ciplak "log(msg)" bu anonim metodun kendisini cagirir
                        // (sonsuz ozyineleme -> StackOverflowError; AvmCameraGrabber.logNote bunu
                        // yutunca 'camera direct:' satirlari hic yazilmazdi). Dis sinifa acikca git.
                        NobetciDaemon.this.logLine(msg);
                    }
                }));
    }

    public static void main(String[] args) {
        String dirPath = null;
        String pidArg = null;
        String uidArg = null;
        String nameArg = null;
        String wrapperArg = null;
        String confArg = null;
        if (args != null) {
            for (String a : args) {
                if (a == null) continue;
                if (a.startsWith("--dir=")) dirPath = a.substring(6);
                else if (a.startsWith("--pid=")) pidArg = a.substring(6);
                else if (a.startsWith("--uid=")) uidArg = a.substring(6);
                else if (a.startsWith("--name=")) nameArg = a.substring(7);
                else if (a.startsWith("--wrapper=")) wrapperArg = a.substring(10);
                else if (a.startsWith("--conf=")) confArg = a.substring(7);
            }
        }
        NobetciDaemon d = new NobetciDaemon(dirPath, pidArg, uidArg, nameArg, wrapperArg, confArg, null, null);
        int code = d.run();
        System.exit(code);
    }

    int run() {
        try {
            if (!dir.isDirectory() && !dir.mkdirs()) {
                System.err.println("dizin olusturulamadi: " + dir);
                return 2;
            }
        } catch (Throwable t) {
            System.err.println("dizin hatasi: " + t);
            return 2;
        }
        // 1) Tek kopya: mevcut gecerli PID baska bir canli daemon'a aitse cik.
        String old = readTrim(pidFile);
        if (old != null && !old.isEmpty() && !old.equals(pid) && isDaemonProcess(old)) {
            logLine("zaten calisiyor: pid=" + old + " (bu kopya pid=" + pid + " cikiyor)");
            closeLog();
            return 0;
        }
        // Bozuk/bayat PID dosyasina guvenme: dogrulanmadiysa temizle.
        if (old != null && !old.isEmpty()) {
            pidFile.delete();
        }
        try {
            stopFile.delete();
            writePid();
            openLog();
            wlOut = new PrintWriter(new OutputStreamWriter(new FileOutputStream(wlFile, true),
                    StandardCharsets.UTF_8), true);
        } catch (Throwable t) {
            System.err.println("baslatma hatasi: " + t);
            return 3;
        }
        Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
            @Override
            public void run() {
                stop = true;
                try {
                    logLine("kapaniyor (sinyal/sistem): pid=" + pid);
                    releaseWakeLock("kapanis");
                } catch (Throwable ignored) {
                }
                cleanup();
            }
        }, "nobetci-shutdown"));

        logLine("BASLADI pid=" + pid + " uid=" + uid + " ad=" + procName
                + " ver=" + VERSION + " wrapper=" + (wrapperPid.isEmpty() ? "-" : wrapperPid)
                + " baslangic=" + iso(startedMs));
        initRuntime();
        writeState(0, System.currentTimeMillis());
        // Uygulama kapaliyken kontrol konusunu (&lt;topic&gt;-c) dinleyen thread.
        // appAlive=true iken komut islemez; cevabi uygulamadaki ControlLoop verir.
        try {
            kontrol = new NobetciKontrol(this, new File(dir, "nobetci_daemon.nonces"));
            kontrol.baslat();
        } catch (Throwable t) {
            logLine("kontrol dinleyici baslatilamadi: " + t.getClass().getSimpleName());
        }
        long lastHbMs = System.currentTimeMillis();

        try {
            while (!stop) {
                long t0 = System.currentTimeMillis();
                try {
                    if (stopFile.exists()) {
                        logLine("kapaniyor (stop dosyasi): pid=" + pid);
                        break;
                    }
                    reloadConfigIfChanged();
                    tick(t0);
                    long now = System.currentTimeMillis();
                    // Uygulama "kullanici kapatti" kararini buna bakar (taze = daemon canli).
                    writeDaemonHb(now);
                    if (now - lastHbMs >= HEARTBEAT_MS) {
                        lastHbMs = now;
                        beats++;
                        writeState(beats, now);
                        logLine("hb n=" + beats + " pid=" + pid + " uid=" + uid
                                + " up=" + ((now - startedMs) / 1000L) + "s ver=" + VERSION
                                + " wl=" + (wlHeld ? "1" : "0") + " app=" + (appAlive ? "canli" : "yok")
                                + " cam=" + camState + " kuyruk=" + (store == null ? 0 : store.pendingCount()));
                        if (beats % ROTATE_EVERY == 0) rotateIfNeeded();
                    }
                } catch (Throwable t) {
                    // Tek tur hatasi sureci oldurmesin.
                    logLine("tur hata: " + t.getClass().getSimpleName() + ": " + t.getMessage());
                }
                sleepTo(t0 + LOOP_MS);
            }
        } finally {
            if (kontrol != null) kontrol.durdur();
            releaseWakeLock("cikis");
            writeState(beats, System.currentTimeMillis());
            cleanup();
        }
        return 0;
    }

    private void sleepTo(long targetMs) {
        while (!stop) {
            long left = targetMs - System.currentTimeMillis();
            if (left <= 0) break;
            try {
                Thread.sleep(Math.min(left, 250L));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                stop = true;
                break;
            }
        }
    }

    // ------------------------------------------------------------------ kurulum

    private void initRuntime() {
        reloadConfigIfChanged();
        if (!cfg.wakeLockEnabled) {
            logLine("wake lock ayari kapali");
        } else {
            boolean ok = power.available() || (power instanceof PowerWakeLock && ((PowerWakeLock) power).init());
            logLine("wake lock: " + (ok ? "hazir" : "kullanilamaz") + " | " + power.diagnostics()
                    + " | park penceresi=" + (cfg.parkWindowMs / 60000L) + "dk (sinirsiz YOK)");
        }
        try {
            storeDir = new File(dir, "nobetci_store");
            store = new EventStore(storeDir);
        } catch (Throwable t) {
            logLine("olay deposu acilamadi: " + t);
        }
        appBeaconFile = new File(cfg.appBeaconPath());
        userClosedFile = new File(cfg.appDir(), "nobetci_user_closed");
        cmdFile = cfg.cmdFile();
        resultFile = cfg.resultFile();
        leaseFile = cfg.leaseFile();
        logLine("yapilandirma: " + confFile.getAbsolutePath() + (confFile.isFile() ? "" : " (yok, varsayilanlar)")
                + " | app_alive_ttl_ms=" + cfg.appAliveTtlMs + " app_live_ttl_ms=" + cfg.appLiveTtlMs
                + " app_stale_ttl_ms=" + cfg.appStaleTtlMs + " park_window_ms=" + cfg.parkWindowMs
                + " net_monitor=" + cfg.netEnabled + " net_interval_ms=" + cfg.netIntervalMs
                + " wifi_keepalive=" + cfg.wifiKeepalive + " motion_enabled=" + cfg.motionEnabled
                + " camera_interval_ms=" + cfg.cameraIntervalMs + " sens=" + cfg.motionSens
                + " zone_mask=" + cfg.zoneMask + " night_adapt=" + cfg.nightAdapt
                + " pre=" + cfg.preFrames + " post=" + cfg.postFrames
                + " event_max=" + cfg.eventMax + " jpeg_quality=" + cfg.jpegQuality
                + " app_supervisor=" + cfg.supervisorEnabled + " app_pkg=" + cfg.appPkg
                + " beacon=" + appBeaconFile.getAbsolutePath());
        logLine("kamera: " + (camera == null ? "yok (enjekte/test)" : camera.describe()));
        try {
            ekranProbe = EkranNobeti.probe(new PowerWakeLock.LogSink() {
                @Override
                public void log(String msg) {
                    logLine(msg);
                }
            });
        } catch (Throwable t) {
            ekranProbe = "{\"hata\":\"" + t.getClass().getSimpleName() + "\"}";
            logLine("ekran probe hata: " + t.getClass().getSimpleName());
        }
        try {
            nobet = new NobetMotoru(cfg.nobet, new File(dir, "nobet"), new PowerWakeLock.LogSink() {
                @Override
                public void log(String msg) {
                    NobetciDaemon.this.logLine(msg);
                }
            });
            nobetAcikLoglandi = cfg.nobet.acik;
            logLine(nobetAcikLoglandi
                    ? "nobet: ACIK kaynak=" + cfg.nobet.kaynak + " izleme=" + cfg.nobet.izlemeDk + "dk nesne="
                    + cfg.nobet.nesne + " hassasiyet=" + cfg.nobet.hassasiyet + " isik=" + cfg.nobet.isik
                    + " kare_ms=" + cfg.nobet.kareMs + " maske=" + (cfg.nobet.maske.isEmpty() ? "-" : cfg.nobet.maske)
                    : "nobet: kapali (nobet/acik=false)");
            if (!cfg.nobet.notlar.isEmpty()) {
                nobetNotlarSon = cfg.nobet.notlar.toString();
                logLine("nobet ayar notlari: " + nobetNotlarSon);
            }
        } catch (Throwable t) {
            nobet = null;
            logLine("nobet motoru acilamadi: " + t.getClass().getSimpleName());
        }
        long er = elapsedRealtime();
        long up = uptimeMillis();
        if (er > 0 && up > 0) prevSuspendedMs = ParkWakePolicy.deepSleepMs(er, up);
        nextNetMs = System.currentTimeMillis() + (cfg.netEnabled ? 3000L : Long.MAX_VALUE / 4);
        nextCamMs = System.currentTimeMillis() + 1500L;
    }

    private void reloadConfigIfChanged() {
        try {
            boolean exists = confFile.isFile();
            long mod = exists ? confFile.lastModified() : 0L;
            long len = exists ? confFile.length() : -1L;
            if (mod == confModified && len == confLength && cfgReloads > 0) return;
            if (cfgReloads == 0 && !exists) {
                confModified = mod;
                confLength = len;
                cfgReloads = 1;
                return;
            }
            confModified = mod;
            confLength = len;
            DaemonConfig nc = DaemonConfig.load(confFile);
            boolean first = cfgReloads <= 1;
            cfg = nc;
            cfgReloads++;
            if (appBeaconFile != null) appBeaconFile = new File(cfg.appBeaconPath());
            cmdFile = cfg.cmdFile();
            resultFile = cfg.resultFile();
            leaseFile = cfg.leaseFile();
            if (!first) {
                logLine("yapilandirma yeniden yuklendi: wake_lock=" + cfg.wakeLockEnabled
                        + " park_window_ms=" + cfg.parkWindowMs + " net_monitor=" + cfg.netEnabled
                        + " wifi_keepalive=" + cfg.wifiKeepalive + " motion_enabled=" + cfg.motionEnabled
                        + " camera_interval_ms=" + cfg.cameraIntervalMs
                        + " app_alive_ttl_ms=" + cfg.appAliveTtlMs);
                if (motionTriggers > 0 && !cfg.motionEnabled) {
                    // hareket kapatildi: yeni tetikleme olmaz, ring temizlenir
                    preRing.clear();
                }
                if (nobet != null) {
                    nobet.ayarlariGuncelle(cfg.nobet);
                    if (nobetAcikLoglandi != cfg.nobet.acik) {
                        nobetAcikLoglandi = cfg.nobet.acik;
                        logLine("nobet: " + (cfg.nobet.acik ? "ACIK" : "kapali"));
                    }
                }
                if (!cfg.nobet.notlar.isEmpty() && !cfg.nobet.notlar.toString().equals(nobetNotlarSon)) {
                    nobetNotlarSon = cfg.nobet.notlar.toString();
                    logLine("nobet ayar notlari: " + nobetNotlarSon);
                }
            }
        } catch (Throwable t) {
            logLine("yapilandirma okuma hata: " + t);
        }
    }

    // ------------------------------------------------------------------ tur

    private void tick(long now) {
        // 1) Gercek suspend olcumu (elapsedRealtime - uptime): cihaz gercekten uyudu mu?
        long er = elapsedRealtime();
        long up = uptimeMillis();
        if (er > 0 && up > 0) {
            long susp = ParkWakePolicy.deepSleepMs(er, up);
            long delta = ParkWakePolicy.suspendedSinceLast(prevSuspendedMs, susp);
            prevSuspendedMs = susp;
            if (delta >= ParkWakePolicy.SUSPEND_REPORT_THRESHOLD_MS) {
                suspendReports++;
                suspendedReportedMs += delta;
                logLine("platform suspend: loop frozen " + (delta / 1000L) + "s (wakelock held=" + wlHeld
                        + " backend=" + wlBackend() + " toplam=" + (susp / 1000L) + "s)");
            }
        }

        // 2) Ekran/guc gecisi: park penceresi (en fazla 30 dk) + wake lock karari
        Integer inter = power.isInteractive();
        if (inter == null && (now / 1000L) % 10L == 0L) {
            inter = interactiveFromShell();
        }
        int curPower;
        if (inter != null) {
            curPower = inter.intValue() > 0 ? 1 : 0;
            interactiveKnown = true;
            parkedUntilMs = ParkWakePolicy.nextParkedUntil(now, prevPower, curPower,
                    parkedUntilMs, cfg.parkWindowMs);
            if (prevPower == 1 && curPower == 0) {
                logLine("ekran kapandi: park uyaniklik penceresi " + (cfg.parkWindowMs / 60000L)
                        + "dk (bitis=" + iso(parkedUntilMs) + ")");
            } else if (prevPower == 0 && curPower == 1) {
                logLine("ekran acildi: park penceresi sifirlandi");
            }
            prevPower = curPower;
        } else {
            curPower = prevPower;
        }
        boolean shouldHold = cfg.wakeLockEnabled
                && ParkWakePolicy.shouldHoldWakeLock(now, liveFastUntilMs, null, parkedUntilMs);
        if (shouldHold != wlHeld) {
            if (shouldHold) acquireWakeLock(now);
            else releaseWakeLock("pencere bitti");
        }

        // 3) Uygulama canliligi (beacon) + devir
        appBeaconAge = AppBeacon.ageMs(appBeaconFile, now);
        appAlive = AppBeacon.isFresh(appBeaconAge, cfg.appAliveTtlMs);
        boolean appLive = AppBeacon.isFresh(appBeaconAge, cfg.appLiveTtlMs);
        // Kullanici uygulamayi son kullanicilardan kapatinca biraktigi isaret:
        // supervisor uygulamayi GERI ACMAZ; daemon kamerayi/hareketi hemen devralir.
        boolean userClosed = userClosedFile != null && userClosedFile.isFile();
        if (userClosed != userClosedSeen) {
            userClosedSeen = userClosed;
            logLine(userClosed
                    ? "kullanici kapatma isareti: uygulama supervisor relaunch DURDURULDU, devir acik"
                    : "kullanici kapatma isareti kalkti (uygulama acildi); supervisor normal");
        }
        if (userClosed) {
            appAlive = false;
            appLive = false;
        }

        // 4) Uygulama supervisord: surec yok/bayat -> yeniden baslat (cooldown'li)
        if (cfg.supervisorEnabled && supAvailable && !userClosed) {
            try {
                String sup = supervisor.tick(now, appBeaconFile, cfg.appStaleTtlMs,
                        cfg.supervisorIntervalMs, cfg.supervisorCooldownMs, cfg.appPkg,
                        new AppSupervisor.ShellRunner() {
                            @Override
                            public Shell.Out run(String cmd, long timeoutMs) {
                                return Shell.run(cmd, timeoutMs);
                            }
                        }, new AppSupervisor.LogSink() {
                            @Override
                            public void log(String msg) {
                                logLine(msg);
                            }
                        });
                if (sup.startsWith("yeniden")) liveFastUntilMs = now + LIVE_FAST_MS;
            } catch (Throwable t) {
                logLine("supervisor hata: " + t);
            }
        }

        // 5) Diagnostics handoff: uygulama istegi varsa log/tani kopyasi
        try {
            File hd = new File(cfg.handoffDir);
            File[] appTrace = DiagHandoff.appTraceSources(cfg.appDir(), cfg.appPkg);
            if (DiagHandoff.serve(hd, now, logFile, appTrace[0], appTrace[1],
                    errFile, wlFile, stateFile, lifeFile, logOld)) {
                handoffs++;
                logLine("diagnostics: daemon log handed to app (" + hd.getAbsolutePath() + ")");
            }
        } catch (Throwable t) {
            logLine("handoff hata: " + t);
        }

        // 6) Wi-Fi keepalive (opt-in; en fazla 60 sn'de bir)
        if (wifiKeepaliveOn != cfg.wifiKeepalive) {
            wifiKeepaliveOn = cfg.wifiKeepalive;
            logLine("wifi keepalive: " + (wifiKeepaliveOn ? "ACIK (60sn'de bir svc wifi enable)" : "kapali"));
        }
        if (ParkWakePolicy.shouldRefreshWifiKeepalive(now, lastWifiMs, cfg.wifiKeepalive,
                cfg.wifiKeepaliveIntervalMs)) {
            lastWifiMs = now;
            logLine("wifi keepalive: " + NetMonitor.refreshWifiKeepalive());
        }

        // 7) Ag izleme: gercek HTTP testi + Wi-Fi/LTE ayri + ussel backoff
        if (cfg.netEnabled && now >= nextNetMs) {
            String http = NetMonitor.httpCheck(cfg.ntfyServer, (int) cfg.httpTimeoutMs);
            boolean ok = http.startsWith("ok");
            boolean wifi = NetMonitor.wifiOn();
            String lte = NetMonitor.cellState();
            boolean changed = !http.equals(netHttp) || wifi != netWifi || !lte.equals(netLte);
            netHttp = http;
            netWifi = wifi;
            netLte = lte;
            if (ok) {
                if (netFails > 0) logLine("ag: baglanti geri geldi (http=" + http + ")");
                netFails = 0;
            } else {
                netFails++;
            }
            long wait = ok ? cfg.netIntervalMs
                    : ParkWakePolicy.backoffMs(netFails, cfg.netBaseBackoffMs, cfg.netMaxBackoffMs);
            nextNetMs = now + wait;
            if (changed || netFails == 1) {
                logLine("ag: http=" + http + " wifi=" + (wifi ? "acik" : "kapali") + " lte=" + lte
                        + " aralik=" + (wait / 1000L) + "sn" + (netFails > 1 ? " (ust uste hata=" + netFails + ")" : ""));
            }
        }

        // 7b) Uygulamadan dosya tabanli komut (foto/durum/sync)
        handleAppCommand(now);

        // 8) Kamera + hareket: uygulama canliyken uygulamada kalir; bayatsa daemon devralir
        if (camera != null && cfg.motionEnabled) {
            boolean wantTakeover = !appAlive;
            if (!wantTakeover) {
                if (tookOver) {
                    tookOver = false;
                    camState = appLive ? "uygulamada" : "beklemede";
                    motion.reset();
                    preRing.clear();
                    logLine("uygulama canli (beacon=" + describeBeacon() + "): kamera/hareket uygulamaya birakildi");
                }
                if (camFrames == 0) camState = "uygulamada";
            } else {
                if (!tookOver) {
                    tookOver = true;
                    liveFastUntilMs = now + LIVE_FAST_MS;
                    logLine("devralma: uygulama beacon " + describeBeacon()
                            + " -> kamera/hareket daemon'da (canli pencere " + (LIVE_FAST_MS / 1000L) + "sn)");
                }
                if (now >= nextCamMs) {
                    captureTick(now);
                }
            }
        } else if (camera != null) {
            camState = "kapali";
        }

        // 9) Kuyruk: bekleyen olay fotograflarini gonder (backoff'lu)
        if (store != null && now >= nextQueueMs) {
            drainQueue(now);
        }
    }

    private String describeBeacon() {
        return appBeaconAge < 0 ? "yok" : (appBeaconAge / 1000L + "sn");
    }

    private void captureTick(long now) {
        long t0 = System.currentTimeMillis();
        DaemonFrame f = null;
        boolean exc = false;
        try {
            f = camera.capture(cfg.cameraTimeoutMs, cfg.jpegQuality);
        } catch (Throwable t) {
            exc = true;
            logCamFail("kamera istisna: " + AvmCameraGrabber.brief(t));
        }
        if (f == null || f.jpeg == null || f.jpeg.length == 0) {
            if (!exc && camFails == 0) logCamFail("kare yok (timeout/izin/kamera kapali)");
            camFails++;
            camState = "hata";
            long back = Math.min(30000L, cfg.cameraIntervalMs * (1 + Math.min(camFails, 6)));
            nextCamMs = now + back;
            if (!appAlive && camFails % 10 == 0) {
                logLine("kamera: ardisik hata=" + camFails + " (" + back / 1000L + "sn sonra tekrar)");
            }
            return;
        }
        long capMs = System.currentTimeMillis() - t0;
        if (camFails > 0) logLine("kamera: tekrar calisiyor (hata=" + camFails + " giderildi)");
        camFails = 0;
        camLastErr = "";
        camOk = true;
        camState = "ok";
        camFrames++;
        camLastBytes = f.jpeg.length;
        camLastMs = System.currentTimeMillis();
        camLastCaptureMs = f.captureMs > 0 ? f.captureMs : capMs;
        nextCamMs = now + cfg.cameraIntervalMs;

        if (cfg.nobet.acik && nobet != null && (nobetNextMs == 0 || now >= nobetNextMs)) {
            nobetNextMs = now + cfg.nobet.kareMs;
            try {
                nobetTick(now, f);
            } catch (Throwable t) {
                logLine("nobet istisna: " + AvmCameraGrabber.brief(t));
            }
        }

        MotionDetector.Result mr = motion.evaluate(f.luma, f.lw, f.lh, now, cfg);
        boolean trigger = mr.trigger;

        // Post-frame: aktif olayin cevresine kare ekle
        if (activeEventDir != null && activePostLeft > 0) {
            int idx = activePostTotal - activePostLeft + 1;
            EventStore.saveFrame(activeEventDir, "sonra_" + idx + ".jpg", f.jpeg);
            activePostLeft--;
            if (activePostLeft == 0) {
                EventStore.saveMeta(activeEventDir, "created=" + activeEventTs
                        + "\nolay=tetik\nreason=" + activeEventReason
                        + "\nkare=" + (cfg.preFrames + 1 + activePostTotal)
                        + "\ncamera=" + f.note + "\njpeg_bytes=" + f.jpeg.length + "\n");
                long dirBytes = EventStore.dirBytes(activeEventDir);
                logLine("olay tamam: " + activeEventDir.getName() + " kare=" + (cfg.preFrames + 1 + activePostTotal)
                        + " boyut=" + (dirBytes / 1024L) + "KB");
                activeEventDir = null;
                activePostLeft = 0;
            }
        }

        if (trigger && activeEventDir == null) {
            motionTriggers++;
            long ts = now;
            File ev = store.newEventDir(ts);
            int n = 0;
            for (byte[] old : preRing) {
                n++;
                EventStore.saveFrame(ev, "once_" + n + ".jpg", old);
            }
            File cur = EventStore.saveFrame(ev, "olay.jpg", f.jpeg);
            activeEventDir = ev;
            activeEventTs = ts;
            activePostTotal = cfg.postFrames;
            activePostLeft = cfg.postFrames;
            activeEventReason = mr.reason();
            if (cfg.postFrames == 0) {
                EventStore.saveMeta(ev, "created=" + ts + "\nolay=tetik\nreason=" + mr.reason()
                        + "\nkare=" + (n + 1) + "\ncamera=" + f.note + "\njpeg_bytes=" + f.jpeg.length + "\n");
                activeEventDir = null;
            }
            String when = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(ts));
            String title = "Nobetci: hareket";
            String msg = mr.reason() + " | " + (f.jpeg.length / 1024L) + "KB | " + f.note + " | " + when;
            String evId = ev.getName();
            if (cur != null) {
                EventStore.Item it = store.enqueue(cur, title, msg, 4, "hareket", evId, ts);
                if (it != null) nextQueueMs = System.currentTimeMillis();
            }
            int evTrim = store.trimEvents(cfg.eventMax, cfg.eventMaxBytes);
            int qTrim = store.trimQueue(cfg.eventMax, cfg.eventMaxBytes);
            logLine("HAREKET TETIK: " + mr.reason() + " kare=" + f.jpegW + "x" + f.jpegH
                    + " jpeg=" + f.jpeg.length + "B sure=" + camLastCaptureMs + "ms olay=" + evId
                    + " kuyruk=" + store.pendingCount()
                    + (evTrim > 0 ? " arsiv_atilan=" + evTrim : "") + (qTrim > 0 ? " kuyruk_atilan=" + qTrim : ""));
        } else if (trigger) {
            // Onceki olayin kuyrugu kapanmadiysa yalnizca logla; ayni anda ikinci olay acilmaz.
            logLine("hareket TETIK (onceki olay cevresi kapanmadi): " + mr.reason());
        } else {
            if (cfg.preFrames > 0) {
                preRing.addLast(f.jpeg);
                while (preRing.size() > cfg.preFrames) preRing.removeFirst();
            }
            if (motionTriggers == 0 && camFrames <= 3) {
                logLine("kare: " + f.note + " jpeg=" + f.jpeg.length + "B sure=" + camLastCaptureMs
                        + "ms hareket=" + mr.reason());
            } else if (motionTriggers > 0 && camFrames % 15 == 0) {
                logLine("kare: " + f.jpegW + "x" + f.jpegH + " jpeg=" + f.jpeg.length + "B sure="
                        + camLastCaptureMs + "ms hareket=" + mr.reason());
            }
        }
    }

    /** Yoldas "Gece Nobeti" karesi: on eleme -> (tetikse) model -> tespit/olay/ekran gorevi. */
    private void nobetTick(long now, DaemonFrame f) {
        NobetMotoru.Sonuc s = nobet.isle(f, now);
        if (!s.tetik) {
            if (nobet.olaySayisi() == 0 && camFrames % 15 == 1) {
                logLine("nobet: durum=" + s.durum + " kare=" + s.kareMs + "ms islem=" + s.islemMs
                        + "ms kaynak=" + cfg.nobet.kaynak + " tespit=" + (s.tespit == null || s.tespit.isEmpty() ? "-" : s.tespit));
            }
            return;
        }
        long ts = System.currentTimeMillis();
        String kimlik = yeniKimlik();
        logLine("nobet.tespit: " + s.sinif + " skor=" + s.skor + " yon=" + s.yon + " durum=" + s.durum
                + " kare=" + s.kareMs + "ms islem=" + s.islemMs + "ms kaynak=" + cfg.nobet.kaynak);
        try {
            long sure = cfg.nobet.izlemeMs() + 12_000L;
            boolean ok = EkranNobeti.gorev(new PowerWakeLock.LogSink() {
                @Override
                public void log(String msg) {
                    NobetciDaemon.this.logLine(msg);
                }
            }, parseLong(pid, 0L), kimlik, sure, uptimeMillis(), new File(EkranNobeti.LEASE_FILE), new File(EkranNobeti.LOCK_FILE),
                    new File(EkranNobeti.DARK_STAMP), new File(EkranNobeti.EKRAN_LOG));
            logLine("nobet: ekran gorevi " + (ok ? "basladi" : "reddedildi") + " kimlik=" + kimlik
                    + " sure=" + (sure / 1000L) + "sn");
        } catch (Throwable t) {
            logLine("nobet: ekran gorevi hata: " + t.getClass().getSimpleName() + ": " + t.getMessage());
        }
        if (store != null) {
            File ev = store.newEventDir(ts);
            File cur = EventStore.saveFrame(ev, "olay.jpg", f.jpeg);
            String msg = "nobet tespit: " + s.sinif + " skor=" + s.skor + " yon=" + s.yon
                    + " kaynak=" + cfg.nobet.kaynak + " islem=" + s.islemMs + "ms";
            if (cur != null && !cfg.nobet.sessiz()) {
                EventStore.Item it = store.enqueue(cur, "Nobetci: nobet", msg, 4, "nobet", ev.getName(), ts);
                if (it != null) nextQueueMs = System.currentTimeMillis();
            }
            int evTrim = store.trimEvents(cfg.eventMax, cfg.eventMaxBytes);
            int qTrim = store.trimQueue(cfg.eventMax, cfg.eventMaxBytes);
            logLine("nobet.olay: " + ev.getName() + " sinif=" + s.sinif + " skor=" + s.skor + " yon=" + s.yon
                    + " sessiz=" + cfg.nobet.sessiz() + " kuyruk=" + store.pendingCount()
                    + (evTrim > 0 ? " arsiv_atilan=" + evTrim : "") + (qTrim > 0 ? " kuyruk_atilan=" + qTrim : ""));
        } else {
            logLine("nobet.olay: depo yok, kayit tutulamadi");
        }
    }

    /** 32 hex karakterlik rastgele olay kimligi (uyari ekrani nobetIs). */
    private static String yeniKimlik() {
        try {
            byte[] b = new byte[16];
            new java.security.SecureRandom().nextBytes(b);
            StringBuilder sb = new StringBuilder(32);
            for (byte x : b) sb.append(String.format("%02x", x & 0xff));
            return sb.toString();
        } catch (Throwable t) {
            return String.format("%032x", System.nanoTime());
        }
    }

    private void logCamFail(String why) {
        String s = oneLine(why);
        if (s.length() > 320) s = s.substring(0, 320);
        camLastErr = s;
        logLine("kamera: " + why);
    }

    /** Uygulamanin biraktigi komut dosyasini isler: "komut\n<epochMs>\n". */
    private void handleAppCommand(long now) {
        if (cmdFile == null || resultFile == null) return;
        try {
            if (!cmdFile.isFile()) return;
            String raw = readFile(cmdFile);
            if (raw == null) return;
            String[] lines = raw.split("\\r?\\n");
            if (lines.length == 0) return;
            String cmd = lines[0].trim();
            long stamp = lines.length > 1 ? parseLong(lines[1].trim(), 0L) : 0L;
            if (stamp <= lastCmdStamp && cmd.equals(lastCmdBody)) return;
            lastCmdStamp = stamp > 0 ? stamp : now;
            lastCmdBody = cmd;
            appCmdCount++;
            String res;
            if ("durum".equals(cmd)) {
                res = "ok durum alindi";
            } else if ("foto".equals(cmd)) {
                res = daemonPhoto(now);
            } else {
                res = "hata: bilinmeyen komut " + cmd;
            }
            try {
                AtomicFiles.write(resultFile, (lastCmdStamp + "\n" + res + "\n").getBytes(StandardCharsets.UTF_8));
            } catch (Throwable ignored) {
            }
            logLine("uygulama komutu: " + cmd + " -> " + oneLine(res));
        } catch (Throwable t) {
            logLine("uygulama komutu hata: " + t.getClass().getSimpleName() + ": " + t.getMessage());
        }
    }

    // ---- kontrol dinleyicisi (NobetciKontrol) erisimcileri

    DaemonConfig config() {
        return cfg;
    }

    boolean isStopping() {
        return stop;
    }

    boolean isAppAlive() {
        return appAlive;
    }

    void daemonLog(String msg) {
        logLine(msg);
    }

    /** stateText + extraState (tek anlik goruntu); kontrol DURUM'u bunu kullanir. */
    String durumMetni(long now) {
        String base = stateText(pid, uid, VERSION, beats, now, startedMs, wrapperPid);
        StringBuilder sb = new StringBuilder(base);
        if (!base.endsWith("\n")) sb.append('\n');
        sb.append(extraState(now));
        return sb.toString();
    }

    File[] diagKaynaklari() {
        File[] appTrace = DiagHandoff.appTraceSources(cfg.appDir(), cfg.appPkg);
        return new File[]{logFile, appTrace[0], appTrace[1], errFile, wlFile, stateFile, lifeFile, logOld};
    }

    String daemonPhotoKontrol(long now) {
        if (appAlive) return "hata: uygulama canli (kamera uygulamada)";
        return daemonPhoto(now);
    }

    private synchronized String daemonPhoto(long now) {
        if (appAlive) return "hata: uygulama canli (kamera uygulamada)";
        if (camera == null) return "hata: kamera yok";
        DaemonFrame f;
        try {
            f = camera.capture(cfg.cameraTimeoutMs, cfg.jpegQuality);
        } catch (Throwable t) {
            return "hata: kamera istisna " + t.getClass().getSimpleName();
        }
        if (f == null || f.jpeg == null || f.jpeg.length == 0) {
            return "hata: kare alinamadi";
        }
        try {
            if (leaseFile != null) AtomicFiles.write(leaseFile, (String.valueOf(now) + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
        }
        File tmp = new File(dir, "nobetci_cmd_foto.jpg");
        String ntfyRes;
        try {
            AtomicFiles.write(tmp, f.jpeg);
            String when = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(now));
            ntfyRes = DaemonNtfy.sendPhoto(cfg.ntfyServer, cfg.ntfyTopic, tmp,
                    "Nobetci: daemon fotosu",
                    "uygulama kapali | " + (f.jpeg.length / 1024L) + "KB | " + f.note + " | " + when,
                    4, (int) cfg.httpTimeoutMs);
            if (!ntfyRes.startsWith("ok") && store != null) {
                store.enqueue(tmp, "Nobetci: daemon fotosu", f.note + " | " + when, 4, "daemon", "cmd_" + now, now);
                nextQueueMs = System.currentTimeMillis();
            }
        } catch (Throwable t) {
            ntfyRes = "hata: " + t.getClass().getSimpleName();
        }
        camOk = true;
        camFrames++;
        camLastBytes = f.jpeg.length;
        camLastMs = System.currentTimeMillis();
        camLastCaptureMs = f.captureMs;
        return "ok foto " + f.jpegW + "x" + f.jpegH + " " + f.jpeg.length + "B sure="
                + f.captureMs + "ms ntfy=" + ntfyRes;
    }

    private static long parseLong(String s, long def) {
        try {
            return Long.parseLong(s);
        } catch (Throwable t) {
            return def;
        }
    }

    private void drainQueue(long now) {
        try {
            if (store.pendingCount() > 0) store.trimQueue(cfg.eventMax, cfg.eventMaxBytes);
            java.util.List<EventStore.Item> items = store.pending();
            if (items.isEmpty()) {
                queueFails = 0;
                nextQueueMs = now + 2000L;
                return;
            }
            int sentNow = 0;
            for (EventStore.Item it : items) {
                if (stop || sentNow >= 3) break;
                String res = DaemonNtfy.sendPhoto(cfg.ntfyServer, cfg.ntfyTopic, it.jpg,
                        it.title, it.message, it.priority, (int) cfg.httpTimeoutMs);
                if (res.startsWith("ok")) {
                    store.markSent(it);
                    queueSent++;
                    queueLastBytes = it.jpg.length();
                    sentNow++;
                    queueFails = 0;
                    logLine("kuyruk gonderildi: " + it.kind + " " + (it.jpg.length() / 1024L) + "KB "
                            + res + " kalan=" + store.pendingCount());
                } else {
                    queueFails++;
                    long back = ParkWakePolicy.backoffMs(queueFails, cfg.netBaseBackoffMs, cfg.netMaxBackoffMs);
                    nextQueueMs = now + back;
                    if (queueFails == 1 || queueFails % 5 == 0) {
                        logLine("kuyruk gonderilemedi: " + res + " kalan=" + store.pendingCount()
                                + " ardisik=" + queueFails + " sonraki=" + (back / 1000L) + "sn");
                    }
                    return;
                }
            }
            nextQueueMs = now + (store.pendingCount() > 0 ? 1500L : 5000L);
        } catch (Throwable t) {
            logLine("kuyruk hata: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            nextQueueMs = now + 5000L;
        }
    }

    // ------------------------------------------------------------------ wake lock

    private String wlBackend() {
        if (!wlHeld) return "none";
        String d = power.diagnostics();
        int i = d.indexOf("backend=");
        if (i < 0) return "?";
        int e = d.indexOf(' ', i);
        String b = e > 0 ? d.substring(i + 8, e) : d.substring(i + 8);
        return b.isEmpty() ? "?" : b;
    }

    private void acquireWakeLock(long now) {
        boolean ok;
        try {
            ok = power.acquire();
        } catch (Throwable t) {
            ok = false;
            logWl("wakelock acquire istisna: " + t.getClass().getSimpleName() + ": " + t.getMessage());
        }
        wlHeld = ok;
        if (ok) {
            wlAcquiredAtMs = now;
            logWl("wakelock alindi: sure=belirsiz (park penceresi bitis=" + iso(parkedUntilMs)
                    + ", simdi=" + iso(now) + ") | " + power.diagnostics());
        } else {
            logWl("wakelock ALINAMADI: " + power.diagnostics() + " (AP uyanikligi garanti DEGIL)");
        }
        logLine("wake lock: " + (ok ? "ACIK" : "KAPALI (alinamadi)") + " | " + power.diagnostics());
    }

    private void releaseWakeLock(String why) {
        if (!wlHeld) return;
        long held = wlAcquiredAtMs > 0 ? Math.max(0L, System.currentTimeMillis() - wlAcquiredAtMs) : 0L;
        wlHeldTotalMs += held;
        boolean ok;
        try {
            ok = power.release();
        } catch (Throwable t) {
            ok = false;
            logWl("wakelock release istisna: " + t.getClass().getSimpleName() + ": " + t.getMessage());
        }
        wlHeld = false;
        logWl("wakelock birakildi (" + why + "): sure=" + (held / 1000L) + "sn sonuc=" + (ok ? "OK" : "BASARISIZ")
                + " | " + power.diagnostics());
        logLine("wake lock birakildi: " + why + " sure=" + (held / 1000L) + "sn sonuc=" + (ok ? "OK" : "BASARISIZ"));
        wlAcquiredAtMs = 0L;
    }

    private Integer interactiveFromShell() {
        try {
            Shell.Out o = Shell.run("dumpsys power 2>/dev/null | grep -m1 -E 'mWakefulness=|mInteractive='", 2500);
            String t = o.text;
            if (t.contains("mWakefulness=Awake") || t.contains("mInteractive=true")) return 1;
            if (t.contains("mWakefulness=") || t.contains("mInteractive=false")) return 0;
        } catch (Throwable ignored) {
        }
        return null;
    }

    // ------------------------------------------------------------------ durum / log

    private void cleanup() {
        try {
            String cur = readTrim(pidFile);
            if (cur == null || cur.isEmpty() || cur.equals(pid)) pidFile.delete();
        } catch (Throwable ignored) {
        }
        // STATE bilincli olarak silinmez: son heartbeat/olum kaniti korunur.
        closeLog();
        try {
            if (wlOut != null) {
                wlOut.flush();
                wlOut.close();
                wlOut = null;
            }
        } catch (Throwable ignored) {
        }
    }

    private void writePid() throws IOException {
        AtomicFiles.write(pidFile, pid + "\n");
    }

    private synchronized void openLog() {
        closeLog();
        try {
            rotateIfNeeded();
            out = new PrintWriter(new OutputStreamWriter(
                    new FileOutputStream(logFile, true), StandardCharsets.UTF_8), true);
        } catch (Throwable t) {
            out = null;
        }
    }

    private synchronized void closeLog() {
        if (out != null) {
            try {
                out.flush();
                out.close();
            } catch (Throwable ignored) {
            }
            out = null;
        }
    }

    /** Log MAX_LOG_BYTES'i gecerse .1'e dondurur (asla truncate etmez). */
    synchronized void rotateIfNeeded() {
        try {
            if (logFile.isFile() && logFile.length() > MAX_LOG_BYTES) {
                boolean wasOpen = out != null;
                if (wasOpen) {
                    out.flush();
                    out.close();
                    out = null;
                }
                logOld.delete();
                logFile.renameTo(logOld);
                if (wasOpen) {
                    out = new PrintWriter(new OutputStreamWriter(
                            new FileOutputStream(logFile, true), StandardCharsets.UTF_8), true);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private synchronized void logLine(String msg) {
        String line = "[" + iso(System.currentTimeMillis()) + "] " + msg;
        if (out != null) {
            out.println(line);
            out.flush();
        } else {
            System.out.println(line);
            System.out.flush();
        }
    }

    private synchronized void logWl(String msg) {
        String line = "[" + iso(System.currentTimeMillis()) + "] " + msg;
        if (wlOut != null) {
            wlOut.println(line);
            wlOut.flush();
        } else {
            logLine("WL " + msg);
        }
    }

    private void writeDaemonHb(long now) {
        try {
            File f = new File(cfg.appDir(), "nobetci_daemon.hb");
            AtomicFiles.write(f, String.valueOf(now));
        } catch (Throwable ignored) {
        }
    }

    private void writeState(long hb, long now) {
        try {
            String base = stateText(pid, uid, VERSION, hb, now, startedMs, wrapperPid);
            StringBuilder sb = new StringBuilder(base);
            if (!base.endsWith("\n")) sb.append('\n');
            sb.append(extraState(now));
            AtomicFiles.write(stateFile, sb.toString());
        } catch (Throwable ignored) {
        }
    }

    /** Daemon durum dosyasindaki ek alanlar (key=value; uygulama/tani okur). */
    String extraState(long now) {
        long raw = now - startedMs;
        long sec = raw < 0 ? 0 : raw / 1000L;
        long min = sec / 60L;
        long hr = min / 60L;
        StringBuilder sb = new StringBuilder();
        sb.append("up_sec=").append(raw < 0 ? 0 : sec).append('\n');
        sb.append("up_text=").append(hr).append("sa").append(min % 60L).append("dk").append(sec % 60L).append("sn").append('\n');
        sb.append("wake_lock=").append(wlHeld ? 1 : 0).append('\n');
        sb.append("wl_backend=").append(wlHeld ? wlBackend() : "none").append('\n');
        sb.append("wl_acquired_ms=").append(wlAcquiredAtMs).append('\n');
        sb.append("wl_held_ms=").append(wlHeld && wlAcquiredAtMs > 0 ? Math.max(0L, now - wlAcquiredAtMs) : 0L).append('\n');
        sb.append("wl_total_ms=").append(wlHeldTotalMs).append('\n');
        sb.append("wl_tag=").append(PowerWakeLock.WAKE_LOCK_TAG).append('\n');
        sb.append("park_until=").append(parkedUntilMs).append('\n');
        sb.append("park_remaining_sec=").append(ParkWakePolicy.parkRemainingSec(now, parkedUntilMs)).append('\n');
        sb.append("live_fast_until=").append(liveFastUntilMs).append('\n');
        sb.append("interactive=").append(interactiveKnown ? String.valueOf(prevPower) : "?").append('\n');
        sb.append("suspended_ms=").append(prevSuspendedMs).append('\n');
        sb.append("suspended_frozen_ms=").append(suspendedReportedMs).append('\n');
        sb.append("suspend_reports=").append(suspendReports).append('\n');
        sb.append("app_beacon_age=").append(appBeaconAge).append('\n');
        sb.append("app_alive=").append(appAlive ? 1 : 0).append('\n');
        sb.append("user_closed=").append(userClosedSeen && userClosedFile != null && userClosedFile.isFile() ? 1 : 0).append('\n');
        sb.append("takeover=").append(tookOver ? 1 : 0).append('\n');
        sb.append("camera=").append(camState).append('\n');
        sb.append("camera_frames=").append(camFrames).append('\n');
        sb.append("camera_fails=").append(camFails).append('\n');
        sb.append("camera_last_bytes=").append(camLastBytes).append('\n');
        sb.append("camera_last_ms=").append(camLastMs).append('\n');
        sb.append("camera_last_capture_ms=").append(camLastCaptureMs).append('\n');
        sb.append("camera_last_err=").append(camLastErr).append('\n');
        sb.append("ekran_probe=").append(oneLine(ekranProbe)).append('\n');
        if (nobet != null) {
            sb.append("nobet=").append(cfg.nobet.acik ? 1 : 0).append('\n');
            sb.append("nobet_durum=").append(nobet.durum()).append('\n');
            sb.append("nobet_kaynak=").append(nobet.kaynak()).append('\n');
            sb.append("nobet_tespit=").append(oneLine(nobet.sonTespit())).append('\n');
            sb.append("nobet_olay=").append(nobet.olaySayisi()).append('\n');
            sb.append("nobet_kare_ms=").append(nobet.kareMs()).append('\n');
            sb.append("nobet_islem_ms=").append(nobet.islemMs()).append('\n');
            sb.append("nobet_son_yon=").append(nobet.sonYon()).append('\n');
            sb.append("nobet_son_olay_ms=").append(nobet.sonOlayMs()).append('\n');
            sb.append("nobet_model=").append(nobet.modelAdi()).append('\n');
            sb.append("nobet_durum_json=").append(oneLine(nobet.durumJson())).append('\n');
        }
        sb.append("motion_triggers=").append(motionTriggers).append('\n');
        sb.append("events=").append(store == null ? 0 : store.eventCount()).append('\n');
        sb.append("queued=").append(store == null ? 0 : store.pendingCount()).append('\n');
        sb.append("queue_sent=").append(queueSent).append('\n');
        sb.append("queue_last_bytes=").append(queueLastBytes).append('\n');
        sb.append("net_http=").append(netHttp).append('\n');
        sb.append("net_wifi=").append(netWifi ? 1 : 0).append('\n');
        sb.append("net_lte=").append(netLte).append('\n');
        sb.append("net_fails=").append(netFails).append('\n');
        sb.append("net_next_ms=").append(nextNetMs).append('\n');
        sb.append("wifi_keepalive=").append(cfg.wifiKeepalive ? 1 : 0).append('\n');
        sb.append("wifi_keepalive_last_ms=").append(lastWifiMs).append('\n');
        sb.append("relaunch=").append(supervisor.relaunchCount()).append('\n');
        sb.append("relaunch_last=").append(supervisor.lastAction()).append('\n');
        sb.append("supervisor=").append(cfg.supervisorEnabled ? 1 : 0).append('\n');
        sb.append("handoffs=").append(handoffs).append('\n');
        sb.append("cfg_reloads=").append(cfgReloads).append('\n');
        sb.append("wl_diag=").append(oneLine(power.diagnostics())).append('\n');
        sb.append("app_cmd=").append(oneLine(lastCmdBody)).append('\n');
        sb.append("app_cmd_count=").append(appCmdCount).append('\n');
        return sb.toString();
    }

    private static String oneLine(String s) {
        return s == null ? "" : s.replace('\n', ' ').replace('\r', ' ');
    }

    /** Durum dosyasi icerigi (uygulama/script key=value okur). */
    public static String stateText(String pid, String uid, String ver, long hb, long epochMs, long startedMs) {
        return stateText(pid, uid, ver, hb, epochMs, startedMs, "");
    }

    /** Wrapper PID'si de eklenen durum icerigi; wrapper yoksa satir eklenmez. */
    public static String stateText(String pid, String uid, String ver, long hb, long epochMs,
                                   long startedMs, String wrapperPid) {
        return "pid=" + pid + "\n"
                + "uid=" + uid + "\n"
                + "ver=" + ver + "\n"
                + "hb=" + hb + "\n"
                + "epoch=" + epochMs + "\n"
                + "started=" + startedMs + "\n"
                + "up=" + Math.max(0L, (epochMs - startedMs) / 1000L) + "\n"
                + (wrapperPid != null && !wrapperPid.isEmpty() ? "wrapper=" + wrapperPid + "\n" : "");
    }

    // ------------------------------------------------------------------ saat / proc

    /** android.os.SystemClock.elapsedRealtime (reflection); JVM'de -1. */
    private static long elapsedRealtime() {
        return systemClock("elapsedRealtime");
    }

    private static long uptimeMillis() {
        return systemClock("uptimeMillis");
    }

    private static long systemClock(String method) {
        try {
            Object r = Class.forName("android.os.SystemClock").getMethod(method).invoke(null);
            if (r instanceof Number) return ((Number) r).longValue();
        } catch (Throwable ignored) {
        }
        return -1L;
    }

    /** /proc/<pid>/cmdline beklenen daemon surecine mi ait? Bozuk PID'ye guvenmeyiz. */
    static boolean isDaemonProcess(String pid) {
        if (pid == null || pid.isEmpty()) return false;
        try {
            String cmd = readFile(new File("/proc/" + pid + "/cmdline"));
            if (cmd == null) return false;
            // cmdline NUL ile ayrilmis olabilir.
            cmd = cmd.replace('\0', ' ');
            return cmd.contains(NAME) || cmd.contains("NobetciDaemon");
        } catch (Throwable t) {
            return false;
        }
    }

    static String selfPid() {
        try {
            File f = new File("/proc/self");
            String p = f.getCanonicalPath();
            if (p != null) {
                int i = p.lastIndexOf('/');
                String tail = i >= 0 ? p.substring(i + 1) : p;
                if (isDigits(tail)) return tail;
            }
        } catch (Throwable ignored) {
        }
        return "0";
    }

    static String selfUid() {
        try {
            BufferedReader r = new BufferedReader(new FileReader("/proc/self/status"));
            try {
                String line;
                while ((line = r.readLine()) != null) {
                    if (line.startsWith("Uid:")) {
                        String[] p = line.substring(4).trim().split("\\s+");
                        if (p.length > 0) return p[0];
                    }
                }
            } finally {
                r.close();
            }
        } catch (Throwable ignored) {
        }
        return "?";
    }

    static String selfName() {
        try {
            String cmd = readFile(new File("/proc/self/cmdline"));
            if (cmd != null) {
                int z = cmd.indexOf('\0');
                String n = z >= 0 ? cmd.substring(0, z) : cmd;
                if (!n.isEmpty()) return n;
            }
        } catch (Throwable ignored) {
        }
        return NAME;
    }

    private static boolean isDigits(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) < '0' || s.charAt(i) > '9') return false;
        }
        return true;
    }

    private static String iso(long ms) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date(ms));
    }

    private static String readTrim(File f) {
        try {
            String s = readFile(f);
            return s == null ? null : s.trim();
        } catch (Throwable t) {
            return null;
        }
    }

    private static String readFile(File f) {
        if (f == null || !f.isFile()) return null;
        try {
            StringBuilder sb = new StringBuilder();
            BufferedReader r = new BufferedReader(new InputStreamReader(
                    new FileInputStream(f), StandardCharsets.UTF_8));
            try {
                char[] buf = new char[512];
                int n;
                while ((n = r.read(buf)) > 0) sb.append(buf, 0, n);
            } finally {
                r.close();
            }
            return sb.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    /** tmp dosyaya yaz + rename; okuyan yarim icerik gormesin. */
    static final class AtomicFiles {
        private AtomicFiles() {
        }

        static void write(File target, String content) throws IOException {
            write(target, content.getBytes(StandardCharsets.UTF_8));
        }

        static void write(File target, byte[] content) throws IOException {
            File parent = target.getParentFile();
            if (parent != null && !parent.isDirectory()) parent.mkdirs();
            File tmp = new File(parent, target.getName() + ".tmp");
            FileOutputStream fos = new FileOutputStream(tmp, false);
            try {
                fos.write(content);
                fos.flush();
                try {
                    fos.getFD().sync();
                } catch (Throwable ignored) {
                }
            } finally {
                fos.close();
            }
            if (!tmp.renameTo(target)) {
                target.delete();
                if (!tmp.renameTo(target)) {
                    // Son care: dogrudan yaz.
                    RandomAccessFile raf = new RandomAccessFile(target, "rw");
                    try {
                        raf.setLength(0);
                        raf.write(content);
                    } finally {
                        raf.close();
                    }
                    tmp.delete();
                }
            }
        }
    }
}
