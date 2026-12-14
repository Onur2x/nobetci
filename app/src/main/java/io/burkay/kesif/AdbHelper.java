package io.burkay.kesif;

import android.content.Context;
import android.os.Environment;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/**
 * ADB YARDIMCISI (Yoldas yardimcisinin esdegeri).
 * Araçta "Wireless adb debug" acik ve bir kez "Her zaman izin ver" verildikten
 * sonra sunlari yapar:
 *  - Erisilebilirlik (koruma) servisini menuye girmeden acar
 *  - APK'yi sessizce kurar (pm install -r)
 *  - Uygulama olduruyse yeniden baslatir (periyodik)
 */
public final class AdbHelper {

    private static final String PKG = "io.burkay.kesif";
    private static final int T = 6000;

    private static AdbClient client;
    private static volatile boolean watcherRun = false;

    private AdbHelper() {
    }

    public static String accessibilityComponent() {
        return PKG + "/" + KeepAccessibility.class.getName();
    }

    public static synchronized AdbClient conn(Context c) {
        if (client != null && client.connected()) return client;
        AdbKey key = AdbKey.get(c);
        if (key == null) return null;

        // 1) adbd'nin dinledigi portlari bul
        java.util.List<Integer> ports = listeningPorts();
        // 2) Bu cihazin TUM yerel IP'leri (Wi-Fi 192.168.x.x dahil) + loopback
        java.util.List<String> hosts = new java.util.ArrayList<>();
        hosts.add("127.0.0.1");
        hosts.addAll(localIps());

        // Once: gercek dinlenen port x gercek IP kombinasyonlari
        for (String host : hosts) {
            for (int p : ports) {
                AdbClient cl = new AdbClient();
                if (cl.connect(key, host, p, 4000)) {
                    client = cl;
                    return cl;
                }
                lastAdbStatus = cl.status();
                cl.close();
            }
        }
        // Sonra: yaygin portlar (dinlenen port listesi bossa)
        for (String host : hosts) {
            for (int p : new int[]{5555, 5556, 5557, 5038}) {
                AdbClient cl = new AdbClient();
                if (cl.connect(key, host, p, 2000)) {
                    client = cl;
                    return cl;
                }
                lastAdbStatus = cl.status();
                cl.close();
            }
        }
        return null;
    }

    private static volatile String lastAdbStatus = "baglanti yok";

    public static String lastStatus() {
        return lastAdbStatus;
    }

    /** Cihazin tum yerel IPv4 adresleri (wlan0 vb.). */
    private static java.util.List<String> localIps() {
        java.util.List<String> out = new java.util.ArrayList<>();
        // /proc/net/fib_trie veya NetworkInterface ile
        try {
            java.util.Enumeration<java.net.NetworkInterface> en =
                    java.net.NetworkInterface.getNetworkInterfaces();
            while (en != null && en.hasMoreElements()) {
                java.net.NetworkInterface ni = en.nextElement();
                if (ni == null || !ni.isUp() || ni.isLoopback()) continue;
                java.util.Enumeration<java.net.InetAddress> as = ni.getInetAddresses();
                while (as.hasMoreElements()) {
                    java.net.InetAddress a = as.nextElement();
                    if (a instanceof java.net.Inet4Address) {
                        String ip = a.getHostAddress();
                        if (ip != null && !out.contains(ip)) out.add(ip);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** Test icin: hangi IP'ler ve portlar var. */
    public static String probeInfo() {
        StringBuilder sb = new StringBuilder();
        sb.append("IP'ler: ");
        for (String h : localIps()) sb.append(h).append(' ');
        if (sb.toString().endsWith(": ")) sb.append("(yok) ");
        sb.append("| portlar: ");
        for (int p : listeningPorts()) sb.append(p).append(' ');
        return sb.toString().trim();
    }

    /**
     * /proc/net/tcp{,6}'den 127.0.0.1 uzerinde LISTEN eden portlari okur.
     * adbd genelde bunlardan birinde olur.
     */
    private static java.util.List<Integer> listeningPorts() {
        java.util.List<Integer> out = new java.util.ArrayList<>();
        for (String path : new String[]{"/proc/net/tcp", "/proc/net/tcp6"}) {
            try {
                java.io.BufferedReader r = new java.io.BufferedReader(
                        new java.io.FileReader(path));
                String line;
                boolean header = true;
                while ((line = r.readLine()) != null) {
                    if (header) {
                        header = false;
                        continue;
                    }
                    String[] f = line.trim().split("\\s+");
                    if (f.length < 4) continue;
                    // f[1] = local hex addr:port, f[3] = state (0A = LISTEN)
                    if (!"0A".equalsIgnoreCase(f[3])) continue;
                    String[] ap = f[1].split(":");
                    if (ap.length != 2) continue;
                    String addr = ap[0].toUpperCase();
                    // 0100007F = 127.0.0.1, 00000000 = 0.0.0.0 (tum arayuzler),
                    // 00000000000000000000000001000000 = ::1, ...0000 = ::
                    boolean any = addr.equals("0100007F") || addr.equals("00000000")
                            || addr.equals("00000000000000000000000001000000")
                            || addr.equals("00000000000000000000000000000000");
                    if (!any) continue;
                    try {
                        int port = Integer.parseInt(ap[1], 16);
                        if (port > 1024 && !out.contains(port)) out.add(port);
                    } catch (Throwable ignored) {
                    }
                }
                r.close();
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    public static synchronized String status(Context c) {
        AdbClient cl = conn(c);
        if (cl == null) return "ADB: baglanti yok (aracta wireless adb acik mi?)";
        String who = cl.shellLine("echo ok", T);
        return "ADB: bagli" + (who != null ? "" : " (yanit yok)");
    }

    /** Erisilebilirligi ADB ile acar. Basariliysa true. */
    public static boolean enableAccessibility(Context c) {
        AdbClient cl = conn(c);
        if (cl == null) return false;
        String comp = accessibilityComponent();
        cl.shell("settings put secure enabled_accessibility_services " + comp, T);
        cl.shell("settings put secure accessibility_enabled 1", T);
        String list = cl.shellLine("settings get secure enabled_accessibility_services", T);
        return list != null && list.contains(KeepAccessibility.class.getName());
    }

    /** Paket kurulu mu / surum kodu. */
    public static int installedVersion(Context c) {
        AdbClient cl = conn(c);
        if (cl == null) return -1;
        String out = cl.shellLine("dumpsys package " + PKG + " | grep versionCode", T);
        if (out == null) return -1;
        int i = out.indexOf("versionCode=");
        if (i < 0) return -1;
        try {
            String s = out.substring(i + 12).trim();
            int sp = s.indexOf(' ');
            if (sp > 0) s = s.substring(0, sp);
            return Integer.parseInt(s);
        } catch (Throwable t) {
            return -1;
        }
    }

    /**
     * APK'yi sessizce kurar: /sdcard'a kopyalar, pm install -r calistirir.
     * Sistem yukleyici arayuzu GEREKMEZ.
     */
    public static String installApk(Context c, File apk) {
        if (apk == null || !apk.exists()) return "APK yok";
        AdbClient cl = conn(c);
        if (cl == null) return "ADB baglanti yok";

        File dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        File dst = new File(dl, "nobetci_update.apk");
        try {
            copy(apk, dst);
        } catch (Throwable t) {
            return "kopyalama hata: " + t.getClass().getSimpleName();
        }
        // shell uid bu yolu okuyabilir
        cl.shell("chmod 644 " + dst.getAbsolutePath(), T);
        String out = cl.shell("pm install -r \"" + dst.getAbsolutePath() + "\"", 90000);
        String res = out == null ? "yanit yok" : out.trim();
        if (res.contains("Success")) {
            try {
                dst.delete();
            } catch (Throwable ignored) {
            }
            return "Kurulum basarili (sessiz)";
        }
        return "Kurulum: " + (res.length() > 160 ? res.substring(0, 160) : res);
    }

    /** Uygulama calisiyor mu? */
    public static boolean running(Context c) {
        AdbClient cl = conn(c);
        if (cl == null) return false;
        String p = cl.shellLine("pidof " + PKG, T);
        return p != null && !p.trim().isEmpty();
    }

    /** Uygulamayi baslatir. */
    public static boolean startApp(Context c) {
        AdbClient cl = conn(c);
        if (cl == null) return false;
        cl.shell("am start -n " + PKG + "/.MainActivity", T);
        return true;
    }

    /**
     * Izleyici: uygulama olduyse yeniden baslatir (Yoldas yardimcisi gibi).
     * 10 dk icinde en fazla 6 deneme.
     */
    public static synchronized void startWatcher(Context c) {
        if (watcherRun) return;
        watcherRun = true;
        final Context app = c.getApplicationContext();
        Thread t = new Thread(() -> {
            int attempts = 0;
            long windowStart = System.currentTimeMillis();
            while (watcherRun) {
                try {
                    Thread.sleep(60000);
                } catch (InterruptedException e) {
                    break;
                }
                try {
                    if (conn(app) == null) continue;
                    if (System.currentTimeMillis() - windowStart > 600000) {
                        windowStart = System.currentTimeMillis();
                        attempts = 0;
                    }
                    if (!running(app) && attempts < 6) {
                        attempts++;
                        startApp(app);
                    }
                } catch (Throwable ignored) {
                }
            }
        }, "adb-watcher");
        t.setDaemon(true);
        t.start();
        // Erisilebilirlik ve pil muafiyeti (bir kez)
        new Thread(() -> {
            try {
                enableAccessibility(app);
            } catch (Throwable ignored) {
            }
        }).start();
    }

    /** Tek tusla tum kurulum: ADB + erisilebilirlik + izleyici. */
    public static String setup(Context c) {
        AdbClient cl = conn(c);
        if (cl == null) {
            return "ADB baglanti YOK (" + lastAdbStatus + ") | " + probeInfo()
                    + " | TestTools: Wireless adb + USB debug acik olmali; "
                    + "ilk baglantida aracta 'Her zaman izin ver'";
        }
        boolean acc = enableAccessibility(c);
        cl.shell("dumpsys deviceidle whitelist +" + PKG, T);
        startWatcher(c);
        String ver = cl.shellLine("getprop ro.build.version.sdk", T);
        return "ADB=BAGLI (sdk=" + (ver == null ? "?" : ver) + ")"
                + " erisilebilirlik=" + (acc ? "ACIK" : "kapali")
                + " izleyici=ACIK";
    }

    private static void copy(File src, File dst) throws Exception {
        File parent = dst.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        FileInputStream in = new FileInputStream(src);
        FileOutputStream out = new FileOutputStream(dst);
        byte[] b = new byte[32768];
        int n;
        while ((n = in.read(b)) > 0) out.write(b, 0, n);
        out.close();
        in.close();
    }
}
