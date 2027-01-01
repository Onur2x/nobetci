package io.burkay.kesif;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Uygulama <-> shell daemon dosya koprusu (BYDMate daemon conf/app beacon/
 * diagnostics handoff/command IPC karsiligi).
 *
 *  - nobetci_daemon.conf.app : uygulama ayarlarindan uretilen daemon yapilandirmasi;
 *    launcher bunu /data/local/tmp/nobetci_daemon.conf'a kopyalar.
 *  - diagnostics/daemon_log.request -> daemon_log.txt : ADB olmadan daemon tani aktarimi.
 *  - nobetci_daemon.cmd -> nobetci_daemon.result : PWA'dan tetiklenen kamera/durum komutu.
 *  - nobetci_camera_lease : daemon kare alirken yazar (yeni epoch ms); uygulama
 *    ayni anda AVM acmasin diye Cam.ensureOpen bunu kontrol eder.
 */
public final class DaemonBridge {

    public static final String CONF_APP = "nobetci_daemon.conf.app";
    public static final String CMD_FILE = "nobetci_daemon.cmd";
    public static final String RESULT_FILE = "nobetci_daemon.result";
    public static final String LEASE_FILE = "nobetci_camera_lease";
    public static final String DIAG_DIR = "diagnostics";
    public static final String DIAG_REQ = "daemon_log.request";
    public static final String DIAG_OUT = "daemon_log.txt";
    public static final long LEASE_TTL_MS = 15000L;

    private DaemonBridge() {
    }

    public static File root(Context c) {
        return c == null ? null : c.getExternalFilesDir(null);
    }

    public static File confFile(Context c) {
        return new File(root(c), CONF_APP);
    }

    public static File diagDir(Context c) {
        File d = new File(root(c), DIAG_DIR);
        if (!d.isDirectory()) d.mkdirs();
        return d;
    }

    public static File leaseFile(Context c) {
        return new File(root(c), LEASE_FILE);
    }

    /** Uygulama ayarlarindan daemon conf metni uretir (12V guvenli sinirlar). */
    public static String buildConf(Context c) {
        SharedPreferences p = c.getSharedPreferences("ayar", Context.MODE_PRIVATE);
        boolean wake = p.getBoolean("daemon_wake_lock", true);
        boolean net = p.getBoolean("daemon_net", true);
        boolean wifi = p.getBoolean("daemon_wifi_keepalive", false);
        boolean motion = p.getBoolean("daemon_motion", true);
        boolean sup = p.getBoolean("daemon_supervisor", true);
        long park = p.getInt("daemon_park_dk", 30) * 60000L;
        if (park < 60000L) park = 60000L;
        if (park > 1800000L) park = 1800000L; // asla sinirsiz wake lock yok
        long camMs = p.getInt("daemon_cam_ms", 4000);
        if (camMs < 1000L) camMs = 1000L;
        int sens = p.getInt("sens", 25);
        int zones = Motion.zoneMask(c);
        String srv = Ntfy.fromPrefs(p);
        String tp = p.getString("ntfy_topic", Ntfy.DEFAULT_TOPIC);
        if (tp == null || tp.trim().isEmpty()) tp = Ntfy.DEFAULT_TOPIC;
        int pre = 2;
        int post = 3;
        String sb = "# Nobetci shell daemon yapilandirmasi (uygulama tarafindan uretildi)\n"
                + "wake_lock=" + (wake ? 1 : 0) + "\n"
                + "park_wake_window_ms=" + park + "\n"
                + "net_monitor=" + (net ? 1 : 0) + "\n"
                + "net_interval_ms=60000\n"
                + "wifi_keepalive=" + (wifi ? 1 : 0) + "\n"
                + "motion_enabled=" + (motion ? 1 : 0) + "\n"
                + "camera_interval_ms=" + camMs + "\n"
                + "motion_sens=" + Math.max(0, Math.min(100, sens)) + "\n"
                + "zone_mask=" + zones + "\n"
                + "night_adapt=" + (p.getBoolean("night_adapt", true) ? 1 : 0) + "\n"
                + "pre_frames=" + pre + "\n"
                + "post_frames=" + post + "\n"
                + "jpeg_quality=85\n"
                + "camera_timeout_ms=6000\n"
                + "app_alive_ttl_ms=20000\n"
                + "app_live_ttl_ms=5000\n"
                + "app_stale_ttl_ms=120000\n"
                + "app_supervisor=" + (sup ? 1 : 0) + "\n"
                + "app_supervisor_interval_ms=30000\n"
                + "app_supervisor_cooldown_ms=60000\n"
                + "app_pkg=" + AdbHelper.PKG + "\n"
                + "ntfy_server=" + srv + "\n"
                + "ntfy_topic=" + tp.trim() + "\n"
                + "app_ver=" + cleanConf(Diag.appVersion(c)) + "\n"
                // Uygulama kapaliyken daemon kontrol konusundaki imzali komutlari dogrular.
                // Not: conf /data/local/tmp'de shell UID tarafindan okunur; bu anahtar
                // cihaz uzerinde root olmayan diger uygulamalara kapali olmali (SECURITY.md).
                + "cmd_key=" + cleanConf(CmdAuth.key(c)) + "\n";
        return sb;
    }

    /** Conf satir degeri: satir sonu/CR temizlenir. */
    private static String cleanConf(String s) {
        if (s == null) return "";
        return s.replace("\r", "").replace("\n", "").trim();
    }

    /** Conf dosyasini atomik yazar; launcher /data/local/tmp'ye kopyalar. */
    public static boolean writeConf(Context c) {
        try {
            File f = confFile(c);
            if (f == null) return false;
            byte[] data = buildConf(c).getBytes(StandardCharsets.UTF_8);
            File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
            FileOutputStream fos = new FileOutputStream(tmp, false);
            try {
                fos.write(data);
                fos.flush();
            } finally {
                fos.close();
            }
            if (!tmp.renameTo(f)) {
                f.delete();
                tmp.renameTo(f);
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Tanim istegi birakir (daemon bir sonraki turda daemon_log.txt yazar). */
    public static boolean requestDiag(Context c) {
        try {
            File d = diagDir(c);
            File req = new File(d, DIAG_REQ);
            FileOutputStream fos = new FileOutputStream(req, false);
            try {
                fos.write(String.valueOf(System.currentTimeMillis()).getBytes(StandardCharsets.UTF_8));
            } finally {
                fos.close();
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** ADB olmadan daemon tanisini oku (daemon_log.txt son hali). */
    public static String readDiag(Context c) {
        try {
            File f = new File(diagDir(c), DIAG_OUT);
            if (!f.isFile()) return "";
            long len = f.length();
            FileInputStream in = new FileInputStream(f);
            try {
                long max = 30000L;
                long skip = Math.max(0L, len - max);
                long skipped = 0;
                while (skipped < skip) {
                    long n = in.skip(skip - skipped);
                    if (n <= 0) break;
                    skipped += n;
                }
                byte[] buf = new byte[(int) Math.min(max, Math.max(0L, len - skipped))];
                int off = 0;
                while (off < buf.length) {
                    int n = in.read(buf, off, buf.length - off);
                    if (n < 0) break;
                    off += n;
                }
                String s = new String(buf, 0, off, StandardCharsets.UTF_8);
                return s.trim();
            } finally {
                in.close();
            }
        } catch (Throwable t) {
            return "";
        }
    }

    /** Daemon komut dosyasina komut yazar ("foto", "durum"). */
    public static boolean sendCommand(Context c, String cmd) {
        try {
            File f = new File(root(c), CMD_FILE);
            File tmp = new File(root(c), CMD_FILE + ".tmp");
            String line = (cmd == null ? "" : cmd.trim()) + "\n" + System.currentTimeMillis() + "\n";
            FileOutputStream fos = new FileOutputStream(tmp, false);
            try {
                fos.write(line.getBytes(StandardCharsets.UTF_8));
                fos.flush();
            } finally {
                fos.close();
            }
            if (!tmp.renameTo(f)) {
                f.delete();
                tmp.renameTo(f);
            }
            return f.isFile();
        } catch (Throwable t) {
            return false;
        }
    }

    /** Daemon komut sonucunu okur (yoksa ""). */
    public static String readResult(Context c) {
        try {
            File f = new File(root(c), RESULT_FILE);
            if (!f.isFile()) return "";
            long len = f.length();
            if (len > 8000L) len = 8000L;
            byte[] buf = new byte[(int) len];
            FileInputStream in = new FileInputStream(f);
            try {
                int off = 0;
                while (off < buf.length) {
                    int n = in.read(buf, off, buf.length - off);
                    if (n < 0) break;
                    off += n;
                }
                return new String(buf, 0, off, StandardCharsets.UTF_8).trim();
            } finally {
                in.close();
            }
        } catch (Throwable t) {
            return "";
        }
    }

    /** Daemon su anda kare aliyor mu? (lease tazeyse true; uygulama kamerayi acmaz) */
    public static boolean cameraLeaseActive(Context c) {
        try {
            File f = leaseFile(c);
            if (!f.isFile()) return false;
            long len = f.length();
            if (len <= 0 || len > 64) return false;
            byte[] buf = new byte[(int) len];
            FileInputStream in = new FileInputStream(f);
            try {
                int n = in.read(buf);
                if (n <= 0) return false;
                String s = new String(buf, 0, n, StandardCharsets.UTF_8).trim();
                int nl = s.indexOf('\n');
                if (nl >= 0) s = s.substring(0, nl).trim();
                long ts = Long.parseLong(s);
                long age = System.currentTimeMillis() - ts;
                return age >= 0 && age < LEASE_TTL_MS;
            } finally {
                in.close();
            }
        } catch (Throwable t) {
            return false;
        }
    }

    /** Tani ozeti (durum JSON'u ve rapor icin). */
    public static String summary(Context c) {
        String r = readResult(c);
        String d = readDiag(c);
        String sb = "conf=" + (confFile(c).isFile() ? "var" : "yok")
                + " lease=" + (cameraLeaseActive(c) ? "daemon" : "bos")
                + " son_komut=" + Diag.clean(r.isEmpty() ? "-" : r.replace('\n', ' '));
        if (!d.isEmpty()) {
            String[] lines = d.split("\r?\n");
            int n = Math.min(lines.length, 6);
            StringBuilder tail = new StringBuilder();
            for (int i = lines.length - n; i < lines.length; i++) {
                if (i >= 0) tail.append(lines[i]).append(' ');
            }
            sb += " handoff=" + Diag.clean(tail.toString());
        }
        return String.format(Locale.US, "%s", sb);
    }
}
