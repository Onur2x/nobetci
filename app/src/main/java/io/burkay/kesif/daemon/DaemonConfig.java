package io.burkay.kesif.daemon;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Shell daemon yapilandirmasi (saf Java). Dosya her turda yeniden okunur:
 * /data/local/tmp/nobetci_daemon.conf (key=value, # yorum). Dosya yoksa
 * asagidaki guvenli varsayilanlar kullanilir. Bilinmeyen/gecersiz degerler
 * varsayilana duser; araliklar 12V sagligi icin kirpilmaz, yalnizca alt
 * sinirlar uygulanir (0/negatif degerler varsayilana doner).
 */
public final class DaemonConfig {

    public static final String DEFAULT_SERVER = "https://ntfy.adminforge.de";
    public static final String DEFAULT_TOPIC = "nobetci-brky-8k3v7q";
    public static final String DEFAULT_PKG = "io.burkay.kesif";
    public static final String DEFAULT_HANDOFF_DIR =
            "/storage/emulated/0/Android/data/io.burkay.kesif/files/diagnostics";
    public static final String DEFAULT_BEACON =
            "/storage/emulated/0/Android/data/io.burkay.kesif/files/nobetci_heartbeat";

    /** Uygulama canli sayilma suresi: kamera/hareket bu sure icinde uygulamaya birakilir. */
    public long appAliveTtlMs = 20000L;
    /** "Canli hizli" mod: uygulama aktifken daemon is yapmaz (5 sn TTL). */
    public long appLiveTtlMs = 5000L;
    /** Uygulama heartbeat'i bu yastan eskiyse AppSupervisor yeniden baslatmayi dener. */
    public long appStaleTtlMs = 120000L;
    /** Park uyaniklik penceresi: ekran kapaninca en fazla bu kadar sure (30 dk). */
    public long parkWindowMs = 1800000L;
    public boolean wakeLockEnabled = true;

    public boolean netEnabled = true;
    public long netIntervalMs = 60000L;
    public long httpTimeoutMs = 5000L;
    public long netBaseBackoffMs = 5000L;
    public long netMaxBackoffMs = 300000L;
    /** Wi-Fi keepalive (svc wifi enable) varsayilan KAPALI; opt-in ve en fazla 60 sn'de bir. */
    public boolean wifiKeepalive = false;
    public long wifiKeepaliveIntervalMs = 60000L;

    public boolean motionEnabled = true;
    public long cameraIntervalMs = 4000L;
    public long motionCooldownMs = 60000L;
    public int motionSens = 25;
    public int zoneMask = 511;
    public boolean nightAdapt = true;
    public int preFrames = 2;
    public int postFrames = 3;
    public int eventMax = 200;
    public long eventMaxBytes = 64L * 1024L * 1024L;
    public int jpegQuality = 85;
    public long cameraTimeoutMs = 6000L;

    public boolean supervisorEnabled = true;
    public long supervisorIntervalMs = 30000L;
    public long supervisorCooldownMs = 60000L;

    public String ntfyServer = DEFAULT_SERVER;
    public String ntfyTopic = DEFAULT_TOPIC;
    /** Uygulamanin komut imza anahtari (ayar/cmd_key); bos/zayifsa daemon komut kabul etmez. */
    public String cmdKey = "";
    /** Uygulama surumu (DURUM cevabindaki ver alani icin; bilgi amacli). */
    public String appVer = "";
    public String appPkg = DEFAULT_PKG;
    public String handoffDir = DEFAULT_HANDOFF_DIR;
    public String beaconFile = DEFAULT_BEACON;

    /** Yoldas "Gece Nobeti" ayarlari: nobet/acik varsayilan false (regresyon yok). */
    public NobetAyarlari nobet = NobetAyarlari.defaults();

    public String appBeaconPath() {
        return beaconFile;
    }

    public static DaemonConfig defaults() {
        return new DaemonConfig();
    }

    /** key=value dosyasini okur; hata/eksikse varsayilan kalir. */
    public static DaemonConfig load(File f) {
        DaemonConfig c = new DaemonConfig();
        c.apply(parse(f));
        return c;
    }

    static Map<String, String> parse(File f) {
        Map<String, String> m = new HashMap<>();
        if (f == null || !f.isFile()) return m;
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(
                    new FileInputStream(f), StandardCharsets.UTF_8));
            try {
                String line;
                while ((line = r.readLine()) != null) {
                    String t = line.trim();
                    if (t.isEmpty() || t.startsWith("#")) continue;
                    int i = t.indexOf('=');
                    if (i <= 0) continue;
                    m.put(t.substring(0, i).trim(), t.substring(i + 1).trim());
                }
            } finally {
                r.close();
            }
        } catch (Throwable ignored) {
        }
        return m;
    }

    void apply(Map<String, String> m) {
        appAliveTtlMs = lng(m, "app_alive_ttl_ms", appAliveTtlMs, 1000L);
        appLiveTtlMs = lng(m, "app_live_ttl_ms", appLiveTtlMs, 1000L);
        appStaleTtlMs = lng(m, "app_stale_ttl_ms", appStaleTtlMs, 10000L);
        parkWindowMs = lng(m, "park_wake_window_ms", parkWindowMs, 60000L);
        wakeLockEnabled = bool(m, "wake_lock", wakeLockEnabled);
        netEnabled = bool(m, "net_monitor", netEnabled);
        netIntervalMs = lng(m, "net_interval_ms", netIntervalMs, 10000L);
        httpTimeoutMs = lng(m, "http_timeout_ms", httpTimeoutMs, 1000L);
        netBaseBackoffMs = lng(m, "net_base_backoff_ms", netBaseBackoffMs, 1000L);
        netMaxBackoffMs = lng(m, "net_max_backoff_ms", netMaxBackoffMs, netBaseBackoffMs);
        wifiKeepalive = bool(m, "wifi_keepalive", wifiKeepalive);
        wifiKeepaliveIntervalMs = lng(m, "wifi_keepalive_interval_ms", wifiKeepaliveIntervalMs, 60000L);
        motionEnabled = bool(m, "motion_enabled", motionEnabled);
        cameraIntervalMs = lng(m, "camera_interval_ms", cameraIntervalMs, 1000L);
        motionCooldownMs = lng(m, "motion_cooldown_ms", motionCooldownMs, 1000L);
        motionSens = (int) lng(m, "motion_sens", motionSens, 0L);
        if (motionSens > 100) motionSens = 100;
        zoneMask = (int) lng(m, "zone_mask", zoneMask, 0L) & 511;
        nightAdapt = bool(m, "night_adapt", nightAdapt);
        preFrames = (int) lng(m, "pre_frames", preFrames, 0L);
        if (preFrames > 10) preFrames = 10;
        postFrames = (int) lng(m, "post_frames", postFrames, 0L);
        if (postFrames > 20) postFrames = 20;
        eventMax = (int) lng(m, "event_max", eventMax, 1L);
        eventMaxBytes = lng(m, "event_max_bytes", eventMaxBytes, 1024L * 1024L);
        jpegQuality = (int) lng(m, "jpeg_quality", jpegQuality, 10L);
        if (jpegQuality > 100) jpegQuality = 100;
        cameraTimeoutMs = lng(m, "camera_timeout_ms", cameraTimeoutMs, 500L);
        supervisorEnabled = bool(m, "app_supervisor", supervisorEnabled);
        supervisorIntervalMs = lng(m, "app_supervisor_interval_ms", supervisorIntervalMs, 5000L);
        supervisorCooldownMs = lng(m, "app_supervisor_cooldown_ms", supervisorCooldownMs, 1000L);
        ntfyServer = str(m, "ntfy_server", ntfyServer);
        ntfyTopic = str(m, "ntfy_topic", ntfyTopic);
        cmdKey = str(m, "cmd_key", cmdKey);
        appVer = str(m, "app_ver", appVer);
        appPkg = str(m, "app_pkg", appPkg);
        handoffDir = str(m, "handoff_dir", handoffDir);
        beaconFile = str(m, "beacon_file", beaconFile);
        nobet = NobetAyarlari.fromMap(m);
    }

    private static long lng(Map<String, String> m, String k, long def, long min) {
        String v = m.get(k);
        if (v == null || v.isEmpty()) return def;
        try {
            long x = Long.parseLong(v);
            return x < min ? def : x;
        } catch (Throwable t) {
            return def;
        }
    }

    private static boolean bool(Map<String, String> m, String k, boolean def) {
        String v = m.get(k);
        if (v == null || v.isEmpty()) return def;
        if ("1".equals(v) || "true".equalsIgnoreCase(v) || "yes".equalsIgnoreCase(v)) return true;
        if ("0".equals(v) || "false".equalsIgnoreCase(v) || "no".equalsIgnoreCase(v)) return false;
        return def;
    }

    private static String str(Map<String, String> m, String k, String def) {
        String v = m.get(k);
        return v == null || v.isEmpty() ? def : v;
    }

    /** Hassasiyet (0..100) -> hareket esigi (Motion.java ile ayni: 0.16 - p/100*0.12). */
    public double motionThreshold() {
        return 0.16 - (motionSens / 100.0) * 0.12;
    }

    /** Uygulamanin dis dosya klasoru (Android/data/<pkg>/files). */
    public String appFilesDir() {
        String pkg = appPkg == null || appPkg.trim().isEmpty() ? DEFAULT_PKG : appPkg.trim();
        return "/storage/emulated/0/Android/data/" + pkg + "/files";
    }

    public File appDir() {
        return new File(appFilesDir());
    }

    public File cmdFile() {
        return new File(appDir(), "nobetci_daemon.cmd");
    }

    public File resultFile() {
        return new File(appDir(), "nobetci_daemon.result");
    }

    public File leaseFile() {
        return new File(appDir(), "nobetci_camera_lease");
    }

    public File beaconFile() {
        return new File(beaconFile != null ? beaconFile
                : new File(appDir(), "nobetci_heartbeat").getAbsolutePath());
    }
}
