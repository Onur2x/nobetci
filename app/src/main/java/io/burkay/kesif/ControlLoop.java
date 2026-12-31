package io.burkay.kesif;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONObject;

/**
 * Telefonla iletisim (ntfy) - Activity'den bagimsiz.
 * Yoklama yerine TEK uzun omurlu akis kullanir; boylece ntfy hiz limitine takilmaz.
 * Baglanti kopunca artan bekleme ile yeniden baglanir.
 */
public final class ControlLoop {

    public static final String CMD_FOTO = "io.burkay.kesif.CMD_FOTO";
    public static final String CMD_REC = "io.burkay.kesif.CMD_REC";
    public static final String CMD_LIVE = "io.burkay.kesif.CMD_LIVE";

    private static volatile long sinceSec = System.currentTimeMillis() / 1000;
    private static volatile Context app;
    private static volatile Thread streamThread;
    private static volatile Thread heartbeatThread;
    /** Akistan en son gelen satirin zamani (ntfy keepalive dahil). */
    private static volatile long lastStreamLineMs = 0;
    private static volatile long lastStatusOkMs = 0;
    private static volatile long lastStatusFailMs = 0;
    private static final Object STATUS_LOCK = new Object();

    private ControlLoop() {
    }

    private static Context ctx() {
        return app;
    }

    /** Akis ve heartbeat thread'lerini baslatir; zaten canliysa dokunmaz. */
    public static void start(Context c) {
        ensureRunning(c);
    }

    /**
     * Akis (komut) ve heartbeat thread'lerinin canli oldugunu garanti eder.
     * Olu olan thread'i yeniden baslatir ve hemen bir DURUM yayinlar.
     * Donus: en az bir thread yeniden baslatildiysa true.
     */
    public static boolean ensureRunning(Context c) {
        boolean launched = false;
        synchronized (ControlLoop.class) {
            if (c != null) app = c.getApplicationContext();
            if (app == null) return false;
            if (streamThread == null || !streamThread.isAlive()) {
                if (sinceSec <= 0) sinceSec = System.currentTimeMillis() / 1000;
                Thread t = new Thread(ControlLoop::loop, "control-stream");
                t.setDaemon(true);
                streamThread = t;
                t.start();
                launched = true;
            }
            if (heartbeatThread == null || !heartbeatThread.isAlive()) {
                Thread hb = new Thread(ControlLoop::heartbeat, "control-hb");
                hb.setDaemon(true);
                heartbeatThread = hb;
                hb.start();
                launched = true;
            }
        }
        if (launched) {
            Log.w("ControlLoop", "akis/heartbeat yeniden baslatildi");
            final Context cc = app;
            if (cc != null) {
                Trace.log(cc, "akis", "thread yeniden baslatildi");
                Thread init = new Thread(() -> {
                    sendStatus();
                    autoDiagTick();
                }, "control-init");
                init.setDaemon(true);
                init.start();
            }
        }
        return launched;
    }

    /** 10 dakikada bir durum yayinlar (telefon 'bagli' gorsun). */
    private static void heartbeat() {
        while (!Thread.currentThread().isInterrupted()) {
            if (!sleep(600000)) return;
            sendStatus();
            autoDiagTick();
        }
    }

    /** Otomatik daemon logu araligi (ms): ayni surecte en fazla 30 dk'da bir. */
    private static final long AUTO_DIAG_INTERVAL_MS = 30L * 60_000L;
    private static volatile long lastAutoDiagMs = 0L;
    private static final Object AUTO_DIAG_LOCK = new Object();

    private static final class DiagSendResult {
        final boolean ok;
        final String detail;

        DiagSendResult(boolean ok, String detail) {
            this.ok = ok;
            this.detail = detail;
        }
    }

    /** Tani parcalari arasi bekleme: ntfy hiz siniri (ayni saniyede 9 POST -> 429). */
    static final long DIAG_CHUNK_GAP_MS = 1300L;

    /** Tani metnini ntfy'ye duz mesaj(lar) olarak gonderir (dosya eki kullanmaz). */
    private static DiagSendResult sendDiagText(Context cc, String d) {
        java.util.List<String> parts = DiagText.split(d, DiagText.NTFY_CHUNK_BYTES);
        if (parts.isEmpty()) return new DiagSendResult(false, "tani bos");
        String lastErr = "";
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0 && !sleep(DIAG_CHUNK_GAP_MS)) return new DiagSendResult(false, "tani iptal edildi");
            String body = parts.get(i);
            if (parts.size() > 1) body = "(" + (i + 1) + "/" + parts.size() + ")\n" + body;
            String how = Ntfy.sendRaw(server(cc), topic(cc), "DAEMON LOG", body);
            if (how != null && how.contains("429")) {
                // Gunluk/hiz limiti doldu: kalan parcalari zorlamak kotayi yakmaz,
                // Ntfy kapisi bekleme suresi koydu; tekrar sonraki turda denenir.
                return new DiagSendResult(false, "tani gonderilemedi 429 (ntfy limit; sonra denenecek)");
            }
            if (how == null || !how.startsWith("ok")) lastErr = String.valueOf(how);
        }
        if (!lastErr.isEmpty()) {
            return new DiagSendResult(false, "tani gonderilemedi " + lastErr);
        }
        return new DiagSendResult(true, "tani gonderildi (" + parts.size() + " parca)");
    }

    private static void markAutoDiag(Context cc, long nextMs) {
        lastAutoDiagMs = nextMs;
        try {
            cc.getSharedPreferences("ayar", Context.MODE_PRIVATE).edit()
                    .putLong("auto_diag_ms", nextMs).apply();
        } catch (Throwable ignored) {
        }
    }

    /**
     * Daemon tanisini otomatik olarak ntfy'ye duz mesaj olarak iter. Kullanici
     * dugmeye basmadan log gelir: surec baslar baslamaz ve sonra 30 dk'da bir.
     * Daemon canli degilse (handoff tazelenmezse) eski tanim tekrar gonderilmez.
     */
    public static void autoDiagTick() {
        final Context cc = ctx();
        if (cc == null) return;
        Thread t = new Thread(() -> {
            synchronized (AUTO_DIAG_LOCK) {
                long now = System.currentTimeMillis();
                // Surec her yeniden basladiginda log yeniden gitmesin: son gonderim
                // zamani prefs'te kalici (eski surec 134 DAEMON LOG mesaji uretti).
                if (lastAutoDiagMs <= 0) {
                    lastAutoDiagMs = cc.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                            .getLong("auto_diag_ms", 0L);
                }
                if (lastAutoDiagMs > 0 && now - lastAutoDiagMs < AUTO_DIAG_INTERVAL_MS) return;
                if (Ntfy.rateLimited()) return;
                try {
                    java.io.File f = new java.io.File(DaemonBridge.diagDir(cc), DaemonBridge.DIAG_OUT);
                    long beforeMod = f.isFile() ? f.lastModified() : 0L;
                    String beforeStamped = firstStamp(f);
                    DaemonBridge.requestDiag(cc);
                    String d = "";
                    for (int i = 0; i < 12; i++) {
                        if (!sleep(400)) return;
                        if (!f.isFile()) continue;
                        if (f.lastModified() == beforeMod && beforeMod != 0L) continue;
                        d = DaemonBridge.readDiag(cc);
                        if (!d.isEmpty() && !firstStampOf(d).equals(beforeStamped)) break;
                        d = "";
                    }
                    if (d.isEmpty()) {
                        // Daemon cevap vermedi (kapali olabilir): 10 dk sonra tekrar dene, spam yok.
                        markAutoDiag(cc, now - AUTO_DIAG_INTERVAL_MS + 10 * 60_000L);
                        return;
                    }
                    DiagSendResult sr = sendDiagText(cc, d);
                    if (sr.ok) {
                        markAutoDiag(cc, System.currentTimeMillis());
                    } else {
                        // Gonderilemedi (orn. 429): 10 dk sonra tekrar dene (2 dk degil).
                        markAutoDiag(cc, now - AUTO_DIAG_INTERVAL_MS + 10 * 60_000L);
                    }
                } catch (Throwable ignored) {
                }
            }
        }, "control-diag");
        t.setDaemon(true);
        t.start();
    }

    private static String firstStamp(java.io.File f) {
        try {
            if (f == null || !f.isFile()) return "";
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(
                    new java.io.FileInputStream(f), java.nio.charset.StandardCharsets.UTF_8));
            try {
                String line = r.readLine();
                return line == null ? "" : line;
            } finally {
                try { r.close(); } catch (Throwable ignored) {}
            }
        } catch (Throwable t) {
            return "";
        }
    }

    private static String firstStampOf(String s) {
        if (s == null || s.isEmpty()) return "";
        int nl = s.indexOf('\n');
        return nl < 0 ? s : s.substring(0, nl);
    }

    private static void loop() {
        int backoff = 5;
        while (!Thread.currentThread().isInterrupted()) {
            try {
                Context c = ctx();
                if (c == null) {
                    if (!sleep(3000)) return;
                    continue;
                }
                String topic = c.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                        .getString("ntfy_topic", Ntfy.DEFAULT_TOPIC);
                String server = Ntfy.fromPrefs(c.getSharedPreferences("ayar", Context.MODE_PRIVATE));
                if (topic == null || topic.trim().isEmpty()) {
                    if (!sleep(20000)) return;
                    continue;
                }
                final long from = sinceSec;
                long startedAt = System.currentTimeMillis();
                int res = Ntfy.stream(server, topic + "-c", from, line -> {
                    lastStreamLineMs = System.currentTimeMillis();
                    try {
                        handleLine(line);
                    } catch (Throwable ignored) {
                    }
                });
                if (res == 429) {
                    Log.d("ControlLoop", "429 -> geri cekiliyor");
                    SharedPreferences pr = c.getSharedPreferences("ayar", Context.MODE_PRIVATE);
                    pr.edit().putString("stream_last", "429").apply();
                    if (!sleep(180000)) return; // hiz limiti: 3 dk bekle
                    continue;
                }
                if (res != 0) {
                    // Baglanti hatasi: geri cekilmeyi artir, logla.
                    SharedPreferences pr = c.getSharedPreferences("ayar", Context.MODE_PRIVATE);
                    pr.edit().putString("stream_last", "hata " + res).apply();
                    // 5xx (ozellikle 504 gateway timeout) gecici olabilir; uzun
                    // bekleme akisi dakikalarca kopuk tutmasin: en fazla 30 sn ara.
                    boolean gateway = res < 0 || (res >= 500 && res < 600);
                    if (gateway) backoff = Math.max(2, Math.min(backoff, 15));
                    int maxBack = gateway ? 30 : 120;
                    Trace.log(c, "akis", "stream kapandi kod=" + res + " backoff=" + backoff + "sn");
                    if (!sleep(backoff * 1000L)) return;
                    backoff = Math.min(backoff * 2, maxBack);
                    continue;
                }
                // Akis normal kapandi (HTTP 200): geri cekilmeyi sifirla.
                backoff = 5;
                // akis kapandi (normal): yeni mesajlardan devam
                sinceSec = System.currentTimeMillis() / 1000;
                if (!sleep(3000)) return;
            } catch (Throwable t) {
                Log.w("ControlLoop", "loop hata: " + t);
                try {
                    Context c = ctx();
                    if (c != null) Trace.log(c, "akis", "loop hata: " + t);
                } catch (Throwable ignored) {
                }
                if (!sleep(backoff * 1000L)) return;
                backoff = Math.min(backoff * 2, 120);
            }
        }
    }

    private static boolean sleep(long ms) {
        try {
            Thread.sleep(ms);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * Watchdog turu: thread'leri garantiler, her turda park/log.txt'ye tek satir
     * yazar ve son basarili DURUM 9 dakikadan eskiyse yedek DURUM gonderir.
     * Agir is (thread baslatma + HTTP) cagiran receiver'i bloklamamak icin
     * ayri thread'de yapilir.
     */
    public static void watchdogTick(Context c) {
        if (c == null) return;
        app = c.getApplicationContext();
        final Context cc = app;
        Thread t = new Thread(() -> {
            try {
                boolean restarted = ensureRunning(cc);
                SharedPreferences pr = cc.getSharedPreferences("ayar", Context.MODE_PRIVATE);
                long last = Math.max(lastStatusOkMs, pr.getLong("status_ok_ms", 0));
                long now = System.currentTimeMillis();
                long ageSec = last <= 0 ? -1 : (now - last) / 1000;
                String ekran = screenOn(cc) ? "acik" : "kapali";
                Trace.log(cc, "watchdog", "ekran=" + ekran
                        + " akis=" + (streamAlive() ? "canli" : "YOK")
                        + " hb=" + (heartbeatAlive() ? "canli" : "YOK")
                        + " streamIdle=" + streamIdleSec() + "sn"
                        + " sonDurum=" + (ageSec < 0 ? "hic" : ageSec + "sn")
                        + (restarted ? " THREAD YENIDEN BASLADI" : ""));
                // ensureRunning() zaten hemen bir DURUM planladi; yoksa ve
                // basarili yayin 9 dakikadan eskiyse yedek gonder.
                if (!restarted && (last <= 0 || now - last >= 9 * 60 * 1000L)) {
                    sendStatus();
                }
            } catch (Throwable t2) {
                Trace.log(cc, "watchdog", "hata: " + t2);
            }
        }, "control-wd");
        t.setDaemon(true);
        t.start();
    }

    private static boolean screenOn(Context c) {
        try {
            android.os.PowerManager pm = (android.os.PowerManager)
                    c.getSystemService(Context.POWER_SERVICE);
            return pm == null || pm.isInteractive();
        } catch (Throwable t) {
            return true;
        }
    }

    public static boolean streamAlive() {
        Thread t = streamThread;
        return t != null && t.isAlive();
    }

    public static boolean heartbeatAlive() {
        Thread t = heartbeatThread;
        return t != null && t.isAlive();
    }

    /** Akistan son satir geleli kac saniye oldu; hic gelmediyse -1. */
    public static long streamIdleSec() {
        long x = lastStreamLineMs;
        return x <= 0 ? -1 : (System.currentTimeMillis() - x) / 1000;
    }

    public static long lastStatusOkMs() {
        return lastStatusOkMs;
    }

    private static String topic(Context c) {
        return c.getSharedPreferences("ayar", Context.MODE_PRIVATE).getString("ntfy_topic", Ntfy.DEFAULT_TOPIC);
    }

    private static String server(Context c) {
        return Ntfy.fromPrefs(c.getSharedPreferences("ayar", Context.MODE_PRIVATE));
    }

    private static void handleLine(String line) {
        Context c = ctx();
        if (c == null) return;
        JSONObject o;
        try {
            o = new JSONObject(line);
        } catch (Throwable t) {
            return;
        }
        if (!"message".equals(o.optString("event"))) {
            long t = o.optLong("time", 0);
            if (t > sinceSec) sinceSec = t;
            return;
        }
        long t = o.optLong("time", 0);
        if (t > sinceSec) sinceSec = t;
        String msg = o.optString("message", "");
        if (msg.trim().isEmpty()) return;
        JSONObject cj;
        try {
            cj = new JSONObject(msg);
        } catch (Throwable t2) {
            return;
        }
        String cmd = cj.optString("cmd", "");
        if (cmd.isEmpty()) return;
        // Komut kimligi: PWA'nin urettigi rastgele cid (yoksa ntfy mesaj kimligi).
        // Eski String.hashCode() tabanli tekrar kontrolu kaldirildi; tekrar korumasi
        // kalici nonce defteri (CmdAuth) tarafindan yapilir.
        final String cid = cj.optString("cid", o.optString("id", ""));
        Diag.event(c, "cmd", "info", "RECEIVED", cmd);
        String why = CmdAuth.verify(c, cj, System.currentTimeMillis() / 1000);
        if (why != null) {
            boolean expired = "zaman asimi".equals(why);
            String badState = expired ? "EXPIRED" : "FAILED";
            Trace.log(c, "komut", "reddedildi cmd=" + cmd + " neden=" + why);
            recordCmd(c, cmd, cid, badState, false, why);
            ack(c, cmd, cid, false, badState, why);
            return;
        }
        Diag.event(c, "cmd", "info", "AUTHENTICATED", cmd);
        Diag.event(c, "cmd", "info", "EXECUTING", cmd);
        if ("stat".equals(cmd)) {
            sendStatusForce();
        } else if ("diag".equals(cmd)) {
            sendDiag();
        } else if ("foto".equals(cmd)) {
            String cam = cj.optString("cam", "On");
            Intent i = new Intent(CMD_FOTO);
            i.setPackage(c.getPackageName());
            i.putExtra("cam", cam);
            c.sendBroadcast(i);
            accepted(c, cmd, cid);
            return;
        } else if ("dfoto".equals(cmd) || "dlog".equals(cmd)) {
            // Shell daemon komutlari (BYDMate CommandDaemon commandLoop karsiligi):
            // dfoto -> daemon AVMCamera'dan kare alip ntfy'ye koyar (uygulama kamerayi acmaz)
            // dlog  -> daemon diagnostics handoff (son log/tani kopyasi) ntfy'ye gonderilir.
            final String fcmd = cmd;
            final String fcid = cid;
            final Context cc = c;
            accepted(c, cmd, cid);
            Thread dt = new Thread(() -> {
                try {
                    if ("dlog".equals(fcmd)) {
                        DaemonBridge.requestDiag(cc);
                        String d = "";
                        for (int i = 0; i < 8; i++) {
                            Thread.sleep(800);
                            d = DaemonBridge.readDiag(cc);
                            if (!d.isEmpty()) break;
                        }
                        if (d.isEmpty()) {
                            Ntfy.sendRaw(server(cc), topic(cc), "DAEMON LOG",
                                    "daemon tanisi yok (daemon kapali veya istek islenmedi)");
                            finishAsync(cc, fcmd, fcid, false, "tani dosyasi yok");
                        } else {
                            // Dosya eki yok: tani metni ntfy mesaj sinirina sigacak
                            // parcalar halinde duz mesaj olarak gonderilir.
                            DiagSendResult sr = sendDiagText(cc, d);
                            finishAsync(cc, fcmd, fcid, sr.ok, sr.detail);
                        }
                    } else {
                        String before = DaemonBridge.readResult(cc);
                        boolean sent = DaemonBridge.sendCommand(cc, "foto");
                        String res = "";
                        if (sent) {
                            for (int i = 0; i < 14; i++) {
                                Thread.sleep(1000);
                                res = DaemonBridge.readResult(cc);
                                if (!res.isEmpty() && !res.equals(before)) break;
                            }
                        }
                        if (res.equals(before)) res = "";
                        Ntfy.sendRaw(server(cc), topic(cc), "DAEMON FOTO",
                                res.isEmpty() ? "daemon foto yaniti yok (kamera/daemon kapali veya uygulama canli)" : res);
                        finishAsync(cc, fcmd, fcid, res.contains("ok"), res.isEmpty() ? "yanit yok" : res);
                    }
                } catch (Throwable t2) {
                    finishAsync(cc, fcmd, fcid, false, t2.getClass().getSimpleName());
                }
            }, "daemon-cmd");
            dt.setDaemon(true);
            dt.start();
            return;
        } else if ("rec".equals(cmd)) {
            String cam = cj.optString("cam", "");
            int sec = cj.optInt("sec", 15);
            if (sec < 5) sec = 5;
            if (sec > 120) sec = 120;
            Intent i = new Intent(CMD_REC);
            i.setPackage(c.getPackageName());
            i.putExtra("cam", cam);
            i.putExtra("sec", sec);
            c.sendBroadcast(i);
            accepted(c, cmd, cid);
            return;
        } else if ("live".equals(cmd)) {
            // Canli akis: sec suresince ~3 sn'de bir kare (nobet aktifken)
            String cam = cj.optString("cam", "all");
            int sec = cj.optInt("sec", 30);
            // sec <= 0: canli akisi hemen durdur (PWA 'Durdur' dugmesi)
            if (sec > 0 && sec < 10) sec = 10;
            if (sec > 120) sec = 120;
            Intent i = new Intent(CMD_LIVE);
            i.setPackage(c.getPackageName());
            i.putExtra("cam", cam);
            i.putExtra("sec", sec);
            c.sendBroadcast(i);
            accepted(c, cmd, cid);
            return;
        } else if ("update".equals(cmd)) {
            Updater.checkAndInstall(c, null);
            accepted(c, cmd, cid);
            return;
        } else if ("setup".equals(cmd) || "adb".equals(cmd)) {
            // ADB yardimcisi: erisilebilirlik + izleyici + tani
            final String res;
            String adbSetup = AdbHelper.setup(c);
            if (adbSetup.startsWith("ADB YOK")) {
                // ADB yoksa yine de yerel yolları dene
                boolean local = Protection.isEnabled(c) || Protection.enable(c);
                res = adbSetup + " | yerel koruma=" + (local ? "ACIK" : "kapali")
                        + " | " + Vehicle.probe(c);
            } else {
                res = adbSetup + " | " + Vehicle.probe(c);
            }
            new Thread(() -> {
                try {
                    Ntfy.sendRaw(server(c), topic(c), "KURULUM", res);
                } catch (Throwable ignored) {
                }
            }).start();
            accepted(c, cmd, cid);
            return;
        } else if ("clear".equals(cmd)) {
            String what = cj.optString("what", "all");
            int hours = cj.optInt("hours", 0);
            final String res = Cleaner.clear(c, what, hours);
            new Thread(() -> {
                try {
                    Ntfy.sendRaw(server(c), topic(c), "TEMIZLENDI", res);
                } catch (Throwable ignored) {
                }
            }).start();
            accepted(c, cmd, cid);
            return;
        } else if ("park".equals(cmd)) {
            // Uzaktan park nobeti ac/kapa (PWA PARK sekmesi)
            boolean on = cj.optBoolean("on", false);
            SharedPreferences pr = c.getSharedPreferences("ayar", Context.MODE_PRIVATE);
            if (on) {
                SentinelService.dashcam = false;
                pr.edit().putBoolean(SentinelService.PREF_AUTO, true)
                        .putBoolean("dash_on", false).apply();
                SentinelService.start(c);
            } else {
                pr.edit().putBoolean(SentinelService.PREF_AUTO, false)
                        .putBoolean("dash_on", false).apply();
                SentinelService.stop(c);
            }
            sendStatus();
        } else if ("dash".equals(cmd)) {
            // Uzaktan surus kaydi ac/kapa (PWA)
            boolean on = cj.optBoolean("on", false);
            SharedPreferences pr = c.getSharedPreferences("ayar", Context.MODE_PRIVATE);
            if (on) {
                SentinelService.dashcam = true;
                pr.edit().putBoolean(SentinelService.PREF_AUTO, true)
                        .putBoolean("dash_on", true).apply();
                SentinelService.start(c);
            } else {
                SentinelService.dashcam = false;
                pr.edit().putBoolean(SentinelService.PREF_AUTO, false)
                        .putBoolean("dash_on", false).apply();
                SentinelService.stop(c);
            }
            sendStatus();
        } else if ("hal".equals(cmd)) {
            // Plan4 Asama 2: BYD HAL kesfi (salt-okunur). Izin taklidi yok.
            final Context hc = c;
            new Thread(() -> {
                String res;
                boolean okRes;
                String whyH = "";
                try {
                    BydHalDiscovery.Report r = AndroidHal.discover(hc);
                    String err = AndroidHal.saveReport(hc, r);
                    StringBuilder sb = new StringBuilder(r.summary);
                    if (!r.permissionAudit.isEmpty()) {
                        sb.append("\n--- izin denetimi ---");
                        for (String l : r.permissionAudit) sb.append('\n').append(l);
                    }
                    if (err != null) sb.append("\nrapor yazma: ").append(err);
                    res = sb.toString();
                    okRes = r.readVerifiedCount > 0;
                    if (!okRes) {
                        whyH = "READ_VERIFIED yok (bulunan=" + r.foundCount + ", servis_ok="
                                + r.serviceOkCount + ", izin_reddi=" + r.permissionDeniedCount + ")";
                    }
                } catch (Throwable ht) {
                    res = "hata: " + ht.getClass().getSimpleName();
                    okRes = false;
                    whyH = Diag.clean(res);
                }
                if (res.length() > 3500) res = res.substring(0, 3500) + "\n...(kisaltildi)";
                try {
                    Ntfy.sendRaw(server(hc), topic(hc), "HAL", res);
                } catch (Throwable ignored) {
                }
                // Tam JSON raporunu da telefon PWA'sina ek olarak gonder: mobil
                // uygulamada "Ek: hal_discovery.json" baglantisindan indirilir.
                try {
                    java.io.File hf = new java.io.File(AndroidHal.reportDir(hc), "hal_discovery.json");
                    if (hf.isFile()) {
                        String fr = new Ntfy(server(hc), topic(hc)).sendFile(hf,
                                "HAL RAPORU", "BYD HAL kesfi (salt okunur) tam JSON", 3,
                                "application/json");
                        Trace.log(hc, "hal", "rapor eki: " + (fr == null ? "?" : fr));
                    }
                } catch (Throwable ignored) {
                }
                finishAsync(hc, "hal", cid, okRes, whyH);
                sendStatus();
            }).start();
            accepted(c, cmd, cid);
            return;
        } else if ("adbdiag".equals(cmd)) {
            // Plan4 Asama 1: ADB shell tanisi (salt-okunur komutlar).
            final Context dc = c;
            new Thread(() -> {
                String res;
                boolean okRes;
                try {
                    res = AdbHelper.shellDiag(dc);
                    okRes = res != null && res.startsWith("ADB TANI: shell=OK");
                } catch (Throwable dt) {
                    res = "hata: " + dt.getClass().getSimpleName();
                    okRes = false;
                }
                if (res.length() > 3500) res = res.substring(0, 3500) + "\n...(kisaltildi)";
                try {
                    Ntfy.sendRaw(server(dc), topic(dc), "ADBTANI", res);
                } catch (Throwable ignored) {
                }
                finishAsync(dc, "adbdiag", cid, okRes, okRes ? "" : Diag.clean(res));
                sendStatus();
            }).start();
            accepted(c, cmd, cid);
            return;
        } else if ("uykudiag".equals(cmd)) {
            // PWA'dan uyku tanisi: once yerel rapor (ADB beklemeden) hemen gonderilir;
            // ADB tanisi arka planda kisa sureli denenir, RSA onayi bekleniyorsa
            // bildirilir ve ADB baglaninca ek rapor otomatik gonderilir. Ayarlari
            // degistirmez, imza zorunludur.
            final Context uc = c;
            new Thread(() -> {
                String res;
                boolean okRes;
                try {
                    res = AdbHelper.sleepDiagLocal(uc);
                    AdbHelper.sleepDiagAdbInBackground(uc);
                    okRes = res != null && !res.startsWith("hata:") && res.length() > 0;
                } catch (Throwable ut) {
                    res = "hata: " + ut.getClass().getSimpleName();
                    okRes = false;
                }
                String whyU = okRes ? "" : Diag.clean(res);
                if (okRes && res.contains("telefona gonderim: hata")) {
                    int p = res.indexOf("telefona gonderim: hata");
                    whyU = "rapor uretildi; " + res.substring(p);
                }
                finishAsync(uc, "uykudiag", cid, okRes, whyU);
                sendStatus();
            }).start();
            accepted(c, cmd, cid);
            return;
        } else if ("uykuengel".equals(cmd)) {
            // PWA'dan uyku engelleme: on=true acar (AP hold + HAL keep-awake), false birakir.
            // KeepAwake gercek Context kullanir; izin taklidi yoktur. Sonuc ozeti UYKU ENGEL
            // olarak telefona gider (setEnabled icinde), ACK ise tamamlaninca gonderilir.
            final boolean kaOn = cj.optBoolean("on", true);
            final Context kc = c;
            new Thread(() -> {
                String res;
                boolean okRes;
                try {
                    res = KeepAwake.setEnabled(kc, kaOn);
                    // ACK yalniz en az bir yol gercekten tutulduysa "ok"; ozet her durumda gider.
                    // (12V korumasi otomatik kapattiysa isActive false olur -> ACK hata + ayrinti.)
                    okRes = kaOn ? KeepAwake.isActive(kc) : res != null && !res.startsWith("hata:");
                } catch (Throwable kt) {
                    res = "hata: " + kt.getClass().getSimpleName();
                    okRes = false;
                    try {
                        Ntfy.sendRaw(server(kc), topic(kc), "UYKU ENGEL", res);
                    } catch (Throwable ignored) {
                    }
                }
                finishAsync(kc, "uykuengel", cid, okRes, okRes ? "" : Diag.clean(res));
                sendStatus();
            }, "uykuengel").start();
            accepted(c, cmd, cid);
            return;
        } else if ("byd".equals(cmd)) {
            // BYD bulut API: locate / lock / unlock / climate_on / climate_off / find_car / vin
            final String action = cj.optString("action", "");
            final Context cc = c;
            new Thread(() -> {
                String res;
                try {
                    if ("locate".equals(action)) {
                        res = Byd.locate(cc);
                    } else if ("vin".equals(action)) {
                        res = Byd.vin(cc);
                    } else {
                        res = Byd.command(cc, action);
                    }
                } catch (Throwable bt) {
                    res = "hata: " + bt;
                }
                try {
                    Ntfy.sendRaw(server(cc), topic(cc), "BYD", res);
                } catch (Throwable ignored) {
                }
                // ACK yalnizca kabul/ret degil, asenkron islemin gercek sonucunu da bildirir.
                boolean okRes = res != null && res.startsWith("ok");
                finishAsync(cc, "byd", cid, okRes, okRes ? "" : Diag.clean(res));
                sendStatus();
            }).start();
            accepted(c, cmd, cid);
            return;
        } else if ("set".equals(cmd)) {
            // Uzaktan ayar degistir: auto_park / aku_guard / night_adapt / hq / alarm
            String key = cj.optString("key", "");
            boolean val = cj.optBoolean("value", false);
            SharedPreferences pr = c.getSharedPreferences("ayar", Context.MODE_PRIVATE);
            if ("auto_park".equals(key)) {
                pr.edit().putBoolean("auto_park", val).apply();
            } else if ("alarm".equals(key)) {
                pr.edit().putBoolean("alarm", val).apply();
            } else if ("aku_guard".equals(key)) {
                pr.edit().putBoolean("aku_guard", val).apply();
                if (!val) {
                    // Korumayi kapat: voltaj bekleme durumu temizle, park varsa devam ettir
                    pr.edit().putBoolean("aku_low", false).apply();
                    if (pr.getBoolean(SentinelService.PREF_AUTO, false)
                            && !SentinelService.dashcam) {
                        SentinelService.start(c);
                    }
                }
            } else if ("night_adapt".equals(key)) {
                pr.edit().putBoolean("night_adapt", val).apply();
            } else if ("hq".equals(key)) {
                pr.edit().putBoolean("hq", val).apply();
            } else if ("ai_filter".equals(key)) {
                pr.edit().putBoolean("ai_filter", val).apply();
            }
            sendStatus();
        } else {
            Trace.log(c, "komut", "bilinmeyen cmd=" + cmd);
            recordCmd(c, cmd, cid, "FAILED", false, "bilinmeyen komut");
            ack(c, cmd, cid, false, "FAILED", "bilinmeyen komut");
            return;
        }
        recordCmd(c, cmd, cid, "COMPLETED", true, "");
        ack(c, cmd, cid, true, "COMPLETED", "");
    }

    /** Aninda donen komutlar icin: kabul edildi, islem suruyor (tamamlandi DEGIL). */
    private static void accepted(Context c, String cmd, String cid) {
        recordCmd(c, cmd, cid, "EXECUTING", true, "kabul edildi");
        ack(c, cmd, cid, true, "EXECUTING", "kabul edildi");
    }

    /** Asenkron islemin gercek sonucu (orn. BYD bulut yaniti) gelince ACK gonderir. */
    private static void finishAsync(Context c, String cmd, String cid, boolean ok, String why) {
        String state = ok ? "COMPLETED" : "FAILED";
        recordCmd(c, cmd, cid, state, ok, why);
        ack(c, cmd, cid, ok, state, why);
    }

    /** Son komut sonucunu prefs'e yazar (hassas veri olmadan; PWA tani ekrani okur). */
    private static void recordCmd(Context c, String cmd, String cid, String state, boolean ok, String why) {
        try {
            JSONObject j = new JSONObject();
            j.put("cmd", cmd == null ? "" : cmd);
            j.put("cid", cid == null ? "" : cid);
            j.put("state", state);
            j.put("ok", ok);
            if (why != null && !why.isEmpty()) j.put("why", Diag.clean(why));
            j.put("ts", System.currentTimeMillis());
            c.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                    .edit().putString("cmd_last", j.toString()).apply();
            Diag.event(c, "cmd", ok ? "info" : "warn", state, (cmd == null ? "" : cmd)
                    + (why == null || why.isEmpty() ? "" : ":" + why));
        } catch (Throwable ignored) {
        }
    }

    /**
     * Komut durumunu telefona bildirir. state: RECEIVED/AUTHENTICATED/EXECUTING/
     * COMPLETED/FAILED/EXPIRED. Asenkron islemler icin once EXECUTING gonderilir;
     * COMPLETED/FAILED ancak islem gercekten bitince gonderilir.
     */
    private static void ack(Context c, String cmd, String cid, boolean ok, String state, String why) {
        try {
            final String srv = server(c);
            final String tp = topic(c);
            JSONObject a = new JSONObject();
            a.put("t", "ack");
            a.put("cmd", cmd);
            a.put("cid", cid == null ? "" : cid);
            a.put("ok", ok);
            a.put("state", state == null ? "" : state);
            if (why != null && !why.isEmpty()) a.put("why", why);
            final String body = a.toString();
            Thread t = new Thread(() -> {
                try {
                    Ntfy.sendRaw(srv, tp, "ACK", body);
                } catch (Throwable ignored) {
                }
            }, "cmd-ack");
            t.setDaemon(true);
            t.start();
        } catch (Throwable ignored) {
        }
    }

    /** Otomatik DURUM'lar arasi en az sure: UI/olay firtinasi ntfy kotasini yakmasin. */
    static final long STATUS_MIN_GAP_MS = 30_000L;

    /** DURUM'u cagiran thread'i bloklamadan ayri bir thread'de gonderir. */
    public static void sendStatusAsync(Context c) {
        sendStatusAsync(c, false);
    }

    /** force=true (orn. PWA 'stat'): 30 sn kuralina bakmadan hemen gonderir. */
    public static void sendStatusAsync(Context c, boolean force) {
        if (c != null) app = c.getApplicationContext();
        final boolean f = force;
        Thread t = new Thread(() -> sendStatus(f), "control-status");
        t.setDaemon(true);
        t.start();
    }

    /** PWA stat istegi: kuraldan bagimsiz hemen DURUM. */
    public static void sendStatusForce() {
        sendStatus(true);
    }

    /**
     * DURUM yayinlar; sonucu (ok/hata) prefs'e ve park/log.txt'ye yazar.
     * Ayni anda birden fazla DURUM gitmemesi icin STATUS_LOCK ile siralanir.
     * Otomatik cagrilarda son basarili DURUM'dan 30 sn gecmeden tekrar gonderilmez.
     */
    public static void sendStatus() {
        sendStatus(false);
    }

    private static void sendStatus(boolean force) {
        Context c = ctx();
        if (c == null) return;
        synchronized (STATUS_LOCK) {
            try {
                SharedPreferences pr = c.getSharedPreferences("ayar", Context.MODE_PRIVATE);
                String topic = pr.getString("ntfy_topic", Ntfy.DEFAULT_TOPIC);
                if (topic == null || topic.trim().isEmpty()) return;
                long now = System.currentTimeMillis();
                long prevOk = Math.max(lastStatusOkMs, pr.getLong("status_ok_ms", 0));
                if (!force && prevOk > 0 && now - prevOk < STATUS_MIN_GAP_MS) return;
                if (Ntfy.rateLimited()) return;
                String server = Ntfy.fromPrefs(pr);
                String res = Ntfy.sendRaw(server, topic, "DURUM", Status.json(c));
                now = System.currentTimeMillis();
                boolean ok = res != null && res.startsWith("ok");
                if (ok) {
                    lastStatusOkMs = now;
                    pr.edit().putLong("status_ok_ms", now)
                            .putString("status_last", res).apply();
                } else {
                    lastStatusFailMs = now;
                    pr.edit().putLong("status_fail_ms", now)
                            .putString("status_last", String.valueOf(res)).apply();
                    Log.w("ControlLoop", "DURUM basarisiz: " + res);
                    Trace.log(c, "akis", "DURUM basarisiz: " + res);
                }
            } catch (Throwable t) {
                lastStatusFailMs = System.currentTimeMillis();
                Log.w("ControlLoop", "DURUM hata: " + t);
                Trace.log(c, "akis", "DURUM hata: " + t);
            }
        }
    }

    public static void sendDiag() {
        try {
            Context c = ctx();
            if (c == null) return;
            String topic = c.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                    .getString("ntfy_topic", Ntfy.DEFAULT_TOPIC);
            if (topic == null || topic.trim().isEmpty()) return;
            String server = Ntfy.fromPrefs(c.getSharedPreferences("ayar", Context.MODE_PRIVATE));
            String body = Status.diag(c);
            if (body.length() > 3500) {
                // Bas (uyku ozeti, ag/akis durumu) korunur; kuyruk da (log sonu) eklenir.
                body = body.substring(0, 1300) + "\n...(orta kisaltildi)...\n"
                        + body.substring(body.length() - 2000);
            }
            Ntfy.sendRaw(server, topic, "TANI", body);
        } catch (Throwable ignored) {
        }
    }
}
