package io.burkay.kesif.daemon;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.io.BufferedReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

import io.burkay.kesif.CmdAuth;
import io.burkay.kesif.DiagText;

/**
 * Uygulama KAPALIYKEN (veya sureci olmusken) daemon'in kontrol konusunu
 * (&lt;ntfy_topic&gt;-c) dinleyip PWA'dan gelen imzali komutlari isler.
 *
 * Uygulama canliyken (beacon taze) komutlar islenmez: cevabi uygulamadaki
 * ControlLoop verir; cift cevap/yaris olmaz. Kullanici uygulamayi kapatinca
 * (UserClose isareti) appAlive=false olur ve daemon devralir.
 *
 * Desteklenen komutlar (uygulamasiz): stat, dlog, dfoto.
 * Diger komutlar icin FAILED ACK gonderilir (uygulama gerektirir).
 *
 * Guvenlik: her komut CmdAuth.verifyPure ile dogrulanir (HMAC-SHA256, 300 sn
 * pencere, tek kullanimlik nonce). Nonce defteri shell UID'nin yazabildigi
 * dosyada (dir/nobetci_daemon.nonces) tutulur; app prefs'i shell UID'ye kapali.
 */
public final class NobetciKontrol implements Runnable {

    /** Ayni komutun yeniden tesliminde (stream reconnect) ikinci ACK gitmesin. */
    private static final int MAX_GORULEN = 200;
    private static final int STREAM_READ_TIMEOUT_MS = 75_000;
    private static final long PARCA_ARASI_MS = 1300L;

    private final NobetciDaemon host;
    private final File nonceFile;
    private final LinkedHashSet<String> gorulen = new LinkedHashSet<>();
    private volatile boolean calisiyor = true;
    private Thread thread;

    public NobetciKontrol(NobetciDaemon host, File nonceFile) {
        this.host = host;
        this.nonceFile = nonceFile;
    }

    public void baslat() {
        thread = new Thread(this, "nobetci-kontrol");
        thread.setDaemon(true);
        thread.start();
    }

    public void durdur() {
        calisiyor = false;
        Thread t = thread;
        if (t != null) t.interrupt();
    }

    @Override
    public void run() {
        long since = System.currentTimeMillis() / 1000L;
        int backoff = 5000;
        host.daemonLog("[kontrol] dinleyici basladi: konu=" + konuAdi(host.config()));
        while (calisiyor && !host.isStopping() && !Thread.currentThread().isInterrupted()) {
            DaemonConfig c = host.config();
            String key = c.cmdKey == null ? "" : c.cmdKey.trim();
            if (key.isEmpty() || CmdAuth.weak(key)) {
                // Anahtar yok/zayif: imzali komut dogrulanamaz; baglanma.
                uyu(5000);
                continue;
            }
            final long[] sinceRef = {since};
            final DaemonConfig cc = c;
            int r = DaemonNtfy.stream(c.ntfyServer, konuAdi(c), since, line -> {
                Mesaj m = parseLine(line);
                if (m == null) return;
                if (m.zaman > sinceRef[0]) sinceRef[0] = m.zaman;
                if (m.cj == null) return;
                // Uygulama canliysa cevabi ControlLoop verir; karismayiz.
                if (host.isAppAlive()) return;
                isle(m, cc, System.currentTimeMillis() / 1000L);
            }, STREAM_READ_TIMEOUT_MS);
            since = sinceRef[0];
            if (r == 0) {
                since = Math.max(since, System.currentTimeMillis() / 1000L + 1);
                uyu(3000);
                backoff = 5000;
            } else if (r == DaemonNtfy.STREAM_TIMEOUT) {
                // Sessiz akis: baglantiyi tazele (config degisikligi de alinir).
                since = Math.max(since, System.currentTimeMillis() / 1000L + 1);
                uyu(1000);
            } else if (r == 429) {
                host.daemonLog("[kontrol] ntfy 429: 180sn bekle");
                since = System.currentTimeMillis() / 1000L + 1;
                uyu(180_000);
            } else {
                if (calisiyor && !host.isStopping()) {
                    host.daemonLog("[kontrol] akis hata=" + r + " backoff=" + (backoff / 1000) + "sn");
                }
                uyu(backoff);
                backoff = Math.min(30_000, backoff * 2);
            }
        }
        host.daemonLog("[kontrol] dinleyici durdu");
    }

    private static String konuAdi(DaemonConfig c) {
        String tp = c.ntfyTopic == null ? "" : c.ntfyTopic.trim();
        if (tp.isEmpty()) tp = DaemonConfig.DEFAULT_TOPIC;
        return tp + "-c";
    }

    private void uyu(long ms) {
        long end = System.currentTimeMillis() + ms;
        while (calisiyor && !host.isStopping()) {
            long left = end - System.currentTimeMillis();
            if (left <= 0) return;
            try {
                Thread.sleep(Math.min(left, 250L));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /** Tek komutu dogrular ve isler (stream thread'inde sirali). */
    private void isle(Mesaj m, DaemonConfig c, long nowSec) {
        String cmd = m.cmd;
        String cid = m.cid;
        String nonce = m.cj.optString("nonce", "");
        if (nonce.length() >= 8 && gorulen.contains(nonce)) {
            // Ayni mesaj yeniden teslim edildi: sessizce yut (tekrar ACK yok).
            return;
        }
        String why = CmdAuth.verifyPure(c.cmdKey, m.cj, nowSec, new DosyaNonceDeposu(nonceFile));
        if (nonce.length() >= 8) {
            gorulen.add(nonce);
            while (gorulen.size() > MAX_GORULEN) {
                String eski = gorulen.iterator().next();
                gorulen.remove(eski);
            }
        }
        if (why != null) {
            host.daemonLog("[kontrol] reddedildi cmd=" + cmd + " why=" + why);
            gonderAck(c, ackJson(cmd, cid, false, redState(why), why));
            return;
        }
        if ("stat".equals(cmd)) {
            try {
                String body = statJson(host.durumMetni(System.currentTimeMillis()), c.appVer,
                        System.currentTimeMillis()).toString();
                String res = DaemonNtfy.sendMessage(c.ntfyServer, c.ntfyTopic, "DURUM", body, 3,
                        (int) c.httpTimeoutMs);
                boolean ok = res != null && res.startsWith("ok");
                host.daemonLog("[kontrol] stat -> " + res);
                gonderAck(c, ackJson(cmd, cid, ok, ok ? "COMPLETED" : "FAILED", ok ? "" : res));
            } catch (Throwable t) {
                gonderAck(c, ackJson(cmd, cid, false, "FAILED", t.getClass().getSimpleName()));
            }
        } else if ("dlog".equals(cmd)) {
            gonderAck(c, ackJson(cmd, cid, true, "EXECUTING", "kabul edildi"));
            String res = gonderDlog(c);
            boolean ok = res != null && res.startsWith("ok");
            host.daemonLog("[kontrol] dlog -> " + res);
            gonderAck(c, ackJson(cmd, cid, ok, ok ? "COMPLETED" : "FAILED", ok ? "" : res));
        } else if ("dfoto".equals(cmd)) {
            gonderAck(c, ackJson(cmd, cid, true, "EXECUTING", "kabul edildi"));
            String res;
            try {
                res = host.daemonPhotoKontrol(System.currentTimeMillis());
            } catch (Throwable t) {
                res = "hata: " + t.getClass().getSimpleName();
            }
            try {
                DaemonNtfy.sendMessage(c.ntfyServer, c.ntfyTopic, "DAEMON FOTO", res, 3, (int) c.httpTimeoutMs);
            } catch (Throwable ignored) {
            }
            boolean ok = res != null && res.startsWith("ok");
            host.daemonLog("[kontrol] dfoto -> " + res);
            gonderAck(c, ackJson(cmd, cid, ok, ok ? "COMPLETED" : "FAILED", ok ? "" : res));
        } else {
            String msg = "uygulama kapali; daemon yalnizca stat/dlog/dfoto destekler";
            host.daemonLog("[kontrol] desteklenmeyen cmd=" + cmd);
            gonderAck(c, ackJson(cmd, cid, false, "FAILED", msg));
        }
    }

    private String gonderDlog(DaemonConfig c) {
        try {
            File[] src = host.diagKaynaklari();
            String text = DiagHandoff.build(System.currentTimeMillis(), src);
            List<String> parts = DiagText.split(text, DiagText.NTFY_CHUNK_BYTES);
            if (parts.isEmpty()) parts.add("(bos)");
            int n = parts.size();
            for (int i = 0; i < n; i++) {
                if (!calisiyor || host.isStopping()) return "hata: daemon durdu";
                String body = (n > 1 ? "(" + (i + 1) + "/" + n + ")\n" : "") + parts.get(i);
                String res = DaemonNtfy.sendMessage(c.ntfyServer, c.ntfyTopic, "DAEMON LOG", body, 3,
                        (int) c.httpTimeoutMs);
                if (res == null || !res.startsWith("ok")) {
                    return "hata: parca " + (i + 1) + "/" + n + " " + res;
                }
                if (i + 1 < n) {
                    try {
                        Thread.sleep(PARCA_ARASI_MS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return "hata: kesildi";
                    }
                }
            }
            return "ok " + n + " parca";
        } catch (Throwable t) {
            return "hata: " + t.getClass().getSimpleName();
        }
    }

    private static void gonderAck(DaemonConfig c, JSONObject a) {
        try {
            DaemonNtfy.sendMessage(c.ntfyServer, c.ntfyTopic, "ACK", a.toString(), 3, (int) c.httpTimeoutMs);
        } catch (Throwable ignored) {
        }
    }

    // ---------------------------------------------------------------- saf yardimcilar (test)

    /** NDJSON satirindan komut mesajini cikarir; mesaj degilse cj=null. */
    static final class Mesaj {
        final long zaman;
        final String cmd;
        final String cid;
        final JSONObject cj;

        Mesaj(long zaman, String cmd, String cid, JSONObject cj) {
            this.zaman = zaman;
            this.cmd = cmd;
            this.cid = cid;
            this.cj = cj;
        }
    }

    static Mesaj parseLine(String line) {
        if (line == null || line.trim().isEmpty()) return null;
        try {
            JSONObject o = new JSONObject(line);
            long t = o.optLong("time", 0L);
            if (!"message".equals(o.optString("event", ""))) return new Mesaj(t, "", "", null);
            String msg = o.optString("message", "");
            if (msg.isEmpty()) return new Mesaj(t, "", "", null);
            JSONObject cj = new JSONObject(msg);
            String cmd = cj.optString("cmd", "").trim();
            if (cmd.isEmpty()) return new Mesaj(t, "", "", null);
            String cid = cj.optString("cid", "");
            if (cid.isEmpty()) cid = o.optString("id", "");
            return new Mesaj(t, cmd, cid, cj);
        } catch (Throwable e) {
            return null;
        }
    }

    static String redState(String why) {
        return "zaman asimi".equals(why) ? "EXPIRED" : "FAILED";
    }

    static JSONObject ackJson(String cmd, String cid, boolean ok, String state, String why) {
        JSONObject a = new JSONObject();
        try {
            a.put("t", "ack");
            a.put("cmd", cmd == null ? "" : cmd);
            a.put("cid", cid == null ? "" : cid);
            a.put("ok", ok);
            a.put("state", state == null ? "" : state);
            if (why != null && !why.isEmpty()) a.put("why", why);
        } catch (Throwable ignored) {
        }
        return a;
    }

    /**
     * Daemon state metninden (stateText + extraState) PWA'nin bekledigi DURUM
     * JSON'unu uretir. PWA "t":"st" ve baslik DURUM arar; baslik cagiran tarafta.
     */
    static JSONObject statJson(String snapshot, String appVer, long nowMs) {
        java.util.Map<String, String> m = new java.util.HashMap<>();
        if (snapshot != null) {
            for (String line : snapshot.split("\\r?\\n")) {
                int i = line.indexOf('=');
                if (i <= 0) continue;
                m.put(line.substring(0, i).trim(), line.substring(i + 1).trim());
            }
        }
        JSONObject o = new JSONObject();
        try {
            o.put("t", "st");
            o.put("daemonOnly", true);
            o.put("ver", appVer == null || appVer.isEmpty() ? m.get("ver") : appVer);
            o.put("up", num(m, "up", 0L));
            o.put("dmAlive", true);
            o.put("dmFrozen", false);
            o.put("dmDaemonHbFresh", true);
            o.put("dmPid", num(m, "pid", 0L));
            o.put("dmUid", m.get("uid"));
            o.put("dmVer", m.get("ver"));
            o.put("dmHb", num(m, "hb", 0L));
            o.put("dmWrapperPid", num(m, "wrapper", 0L));
            o.put("dmWakeLock", m.get("wake_lock"));
            o.put("dmWlBackend", m.get("wl_backend"));
            o.put("dmParkRemainingSec", m.get("park_remaining_sec"));
            o.put("dmSuspendedMs", m.get("suspended_ms"));
            o.put("dmSuspendedFrozenMs", m.get("suspended_frozen_ms"));
            o.put("dmSuspendReports", m.get("suspend_reports"));
            o.put("dmAppAlive", m.get("app_alive"));
            o.put("dmAppBeaconAge", m.get("app_beacon_age"));
            o.put("dmTakeover", m.get("takeover"));
            o.put("dmCameraState", m.get("camera"));
            o.put("dmCameraFrames", m.get("camera_frames"));
            o.put("dmCameraFails", m.get("camera_fails"));
            o.put("dmCameraLastBytes", m.get("camera_last_bytes"));
            o.put("dmCameraLastCaptureMs", m.get("camera_last_capture_ms"));
            o.put("dmCamErr", m.get("camera_last_err"));
            o.put("ekranProbe", m.get("ekran_probe"));
            o.put("nobet", m.get("nobet"));
            o.put("nobetDurum", m.get("nobet_durum"));
            o.put("nobetKaynak", m.get("nobet_kaynak"));
            o.put("nobetTespit", m.get("nobet_tespit"));
            o.put("nobetOlay", m.get("nobet_olay"));
            o.put("nobetKareMs", m.get("nobet_kare_ms"));
            o.put("nobetIslemMs", m.get("nobet_islem_ms"));
            o.put("nobetSonYon", m.get("nobet_son_yon"));
            o.put("nobetModel", m.get("nobet_model"));
            o.put("nobetDurumJson", m.get("nobet_durum_json"));
            o.put("dmMotionTriggers", m.get("motion_triggers"));
            o.put("dmEvents", m.get("events"));
            o.put("dmQueued", m.get("queued"));
            o.put("dmQueueSent", m.get("queue_sent"));
            o.put("dmNetHttp", m.get("net_http"));
            o.put("dmNetWifi", m.get("net_wifi"));
            o.put("dmNetLte", m.get("net_lte"));
            o.put("dmNetFails", m.get("net_fails"));
            o.put("dmRelaunch", m.get("relaunch"));
            o.put("dmHandoffs", m.get("handoffs"));
            o.put("dmAppCmd", m.get("app_cmd"));
            o.put("dmUserClosed", m.get("user_closed"));
            o.put("cmdKey", true);
            o.put("stream", true);
            o.put("hb", true);
            o.put("statAgo", 0);
            o.put("ts", nowMs);
        } catch (Throwable ignored) {
        }
        return o;
    }

    private static long num(java.util.Map<String, String> m, String k, long def) {
        String v = m.get(k);
        if (v == null || v.isEmpty()) return def;
        try {
            return Long.parseLong(v);
        } catch (Throwable t) {
            return def;
        }
    }

    /** CmdAuth.NonceStore: nonce defteri shell UID'nin yazabildigi dosyada. */
    public static final class DosyaNonceDeposu implements CmdAuth.NonceStore {
        private final File file;

        public DosyaNonceDeposu(File file) {
            this.file = file;
        }

        @Override
        public synchronized String load() {
            if (file == null || !file.isFile()) return "";
            BufferedReader r = null;
            try {
                r = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8));
                StringBuilder sb = new StringBuilder();
                char[] buf = new char[512];
                int n;
                while ((n = r.read(buf)) > 0) sb.append(buf, 0, n);
                return sb.toString().trim();
            } catch (Throwable t) {
                throw new RuntimeException("nonce defteri okunamadi");
            } finally {
                if (r != null) {
                    try {
                        r.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }

        @Override
        public synchronized boolean save(String value) {
            if (file == null) return false;
            try {
                NobetciDaemon.AtomicFiles.write(file, value == null ? "" : value);
                return true;
            } catch (Throwable t) {
                return false;
            }
        }
    }
}
