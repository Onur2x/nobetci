package io.burkay.kesif;

import android.content.Context;
import android.content.SharedPreferences;

import io.burkay.kesif.daemon.LauncherStatus;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/**
 * ADB YARDIMCISI (Yoldas yardimcisinin esdegeri).
 * Araçta "Wireless adb debug" acik ve bir kez "Her zaman izin ver" verildikten
 * sonra sunlari yapar:
 *  - Erisilebilirlik (koruma) servisini menuye girmeden acar
 *  - APK'yi sessizce kurar (pm install -r)
 *  - Uygulama olduruyse yeniden baslatir (ayri surecte, AdbHelperService)
 */
public final class AdbHelper {

    static final String PKG = "io.burkay.kesif";
    private static final int T = 6000;

    /** Son calisan ADB adresi ("host:port") — hizli yol icin kaydedilir. */
    static final String PREF_ENDPOINT = "adb_endpoint";
    /**
     * true iken arka plandaki ADB izleyicisi (AdbHelperService) baglanti denemez.
     * Aracta "ADB'ye izin ver / bu cihaza guven" penceresi her baglanti
     * denemesinde acildigi icin, onay beklenmeye baslandiginda otomatik denemeler
     * duraklatilir; kullanici menuden "Baglan + kur (ADB)" deyince temizlenir.
     */
    static final String PREF_HOLD = "adb_hold";
    /** Onay penceresi beklenmeye baslandigi an (hold suresi icin). */
    static final String PREF_HOLD_MS = "adb_hold_ms";
    /**
     * Onay beklenirken arka plan denemeleri bu sure boyunca duraklatilir; sure
     * dolunca bir kez yeniden denenir (kullanici araç ekraninda onaylamis olabilir).
     * Boylece hold sonsuza kadar kalip ADB yolunu kilitlemez.
     */
    /** Onay penceresi sonrasi arka plan ADB denemelerinin duraklatilma suresi. */
    static final long HOLD_RETRY_MS = 30 * 60 * 1000L;

    /** Durum JSON'u / tani icin ADB bekleme ve RSA otomasyon alanlari. */
    static final String PREF_WAIT_REASON = "adb_wait_reason";
    static final String PREF_PROMPT_DETECTED = "adb_prompt_detected";
    static final String PREF_PROMPT_APPROVED = "adb_prompt_approved";
    static final String PREF_PROMPT_PENDING = "adb_prompt_pending";
    static final String PREF_DIAG_LOCAL = "diag_local_complete";
    static final String PREF_DIAG_ADB = "diag_adb_complete";
    static final String PREF_DIAG_ADB_PENDING = "diag_adb_pending";
    static final String PREF_DIAG_ADB_START = "diag_adb_start_ms";
    static final String DAEMON_ERR = "/data/local/tmp/nobetci_daemon.err";

    static boolean onHold(Context c) {
        android.content.SharedPreferences p = prefs(c);
        if (p == null || !p.getBoolean(PREF_HOLD, false)) return false;
        long ms = p.getLong(PREF_HOLD_MS, 0L);
        if (ms > 0L && System.currentTimeMillis() - ms >= HOLD_RETRY_MS) return false;
        return true;
    }

    /** Kalan hold suresi (ms); hold yoksa 0. */
    static long holdRemainingMs(Context c) {
        android.content.SharedPreferences p = prefs(c);
        if (p == null || !p.getBoolean(PREF_HOLD, false)) return 0L;
        long ms = p.getLong(PREF_HOLD_MS, 0L);
        if (ms <= 0L) return HOLD_RETRY_MS;
        long left = HOLD_RETRY_MS - (System.currentTimeMillis() - ms);
        return Math.max(0L, left);
    }

    static void setHold(Context c, boolean hold) {
        android.content.SharedPreferences p = prefs(c);
        if (p == null) return;
        if (hold) p.edit().putBoolean(PREF_HOLD, true).putLong(PREF_HOLD_MS, System.currentTimeMillis()).apply();
        else p.edit().putBoolean(PREF_HOLD, false).remove(PREF_HOLD_MS).apply();
    }

    /** Onay beklenirken bekleme nedenini kisa metinle dondurur. */
    static String holdLabel(Context c) {
        long left = holdRemainingMs(c);
        if (!onHold(c)) return "";
        return "onay bekleniyor (" + Math.max(1, left / 60000L) + "dk)";
    }

    /** ADB'nin neden beklemede oldugunu kisa metinle dondurur (durum JSON'u icin). */
    static String waitReason(Context c) {
        if (onHold(c)) return holdLabel(c);
        android.content.SharedPreferences p = prefs(c);
        String w = p == null ? null : p.getString(PREF_WAIT_REASON, "");
        if (w != null && !w.trim().isEmpty()) return w.trim();
        if (lastAdbStatus != null && !lastAdbStatus.startsWith("bagli")) return lastAdbStatus;
        return "";
    }

    static boolean promptDetected(Context c) {
        android.content.SharedPreferences p = prefs(c);
        return p != null && p.getBoolean(PREF_PROMPT_DETECTED, false);
    }

    static boolean promptApproved(Context c) {
        android.content.SharedPreferences p = prefs(c);
        return p != null && p.getBoolean(PREF_PROMPT_APPROVED, false);
    }

    private static AdbClient client;
    private static volatile String lastAdbStatus = "baglanti yok";
    private static boolean pendingApproval;
    private static String bestStatus;
    private static final java.util.concurrent.atomic.AtomicBoolean DIAG_ADB_RUNNING =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private AdbHelper() {
    }

    private static android.content.SharedPreferences prefs(Context c) {
        if (c == null) return null;
        return c.getApplicationContext()
                .getSharedPreferences("ayar", android.content.Context.MODE_PRIVATE);
    }

    public static String accessibilityComponent() {
        return PKG + "/" + KeepAccessibility.class.getName();
    }

    /** Kayitli son calisan ADB adresi ("host:port"); yoksa bos. */
    public static String endpoint(Context c) {
        android.content.SharedPreferences p = prefs(c);
        String e = p == null ? null : p.getString(PREF_ENDPOINT, "");
        return e == null ? "" : e;
    }

    /**
     * Baglanti kurar. Strateji (hizli -> yavas):
     *  1. Son calisan adres (kayitli) - genelde 1 sn icinde biter.
     *  2. Bilinen adresler x 5555.
     *  3. Bilinen adresler x diger bilinen ADB portlari.
     *  4. LISTEN eden az sayida ek port.
     * "Onay bekleniyor" durumunda diger adreslere gecilmez: aractaki onay
     * penceresi acik kalir, baska adresi taramak onu oldurur.
     */
    public static AdbClient conn(Context c) {
        return conn(c, AdbClient.APPROVAL_WAIT_MS);
    }

    /**
     * Arka plan (servis / tani) icin: RSA onay penceresi acilirsa 2 dk beklemeden
     * kisa surede "onay bekleniyor" durumuyla doner. Boylece servis, watchdog ve
     * kontrol dongusu bloke olmaz.
     */
    public static AdbClient connQuick(Context c) {
        return conn(c, AdbClient.APPROVAL_WAIT_QUICK_MS);
    }

    private static synchronized AdbClient conn(Context c, int approvalWaitMs) {
        if (client != null) {
            if (client.connected() && client.ping()) return client;
            client.close();
            client = null;
        }
        AdbKey key = AdbKey.get(c);
        if (key == null) {
            lastAdbStatus = "RSA anahtari uretilemedi";
            setWaitReason(c, lastAdbStatus);
            return null;
        }
        pendingApproval = false;
        bestStatus = null;
        lastAdbStatus = "baglanti yok";

        // 1) Son calisan adres.
        android.content.SharedPreferences p = prefs(c);
        String cached = p == null ? null : p.getString(PREF_ENDPOINT, null);
        if (cached != null) {
            int ci = cached.lastIndexOf(':');
            if (ci > 0) {
                AdbClient cl = tryConnect(c, key, cached.substring(0, ci),
                        cached.substring(ci + 1), 2500, approvalWaitMs);
                if (cl != null) return cl;
                if (pendingApproval) return finishFailed(c);
            }
        }

        java.util.List<String> hs = hosts(c);

        // 2) Bilinen adresler x 5555 (bilinen tek gercek ADB portlari).
        for (String host : hs) {
            AdbClient cl = tryConnect(c, key, host, "5555", 1500, approvalWaitMs);
            if (cl != null) return cl;
            if (pendingApproval) return finishFailed(c);
        }

        // 3) Bilinen adresler x diger bilinen portlar.
        for (int port : new int[]{5556, 5557, 5558, 5037}) {
            for (String host : hs) {
                AdbClient cl = tryConnect(c, key, host, String.valueOf(port), 1200, approvalWaitMs);
                if (cl != null) return cl;
                if (pendingApproval) return finishFailed(c);
            }
        }

        // 4) Son care: gercekten LISTEN eden az sayida ek port.
        for (int port : listeningPorts()) {
            if (port == 5555 || (port >= 5556 && port <= 5558) || port == 5037) continue;
            for (String host : hs) {
                AdbClient cl = tryConnect(c, key, host, String.valueOf(port), 800, approvalWaitMs);
                if (cl != null) return cl;
                if (pendingApproval) return finishFailed(c);
            }
        }
        return finishFailed(c);
    }

    private static void setWaitReason(Context c, String reason) {
        android.content.SharedPreferences p = prefs(c);
        if (p != null) p.edit().putString(PREF_WAIT_REASON, reason == null ? "" : reason).apply();
    }

    private static AdbClient finishFailed(Context c) {
        if (bestStatus != null) lastAdbStatus = bestStatus;
        setWaitReason(c, lastAdbStatus);
        return null;
    }

    /** Tek adres dener; basarirsa istemciyi ve adresi kaydeder. */
    private static AdbClient tryConnect(Context c, AdbKey key,
                                        String host, String portStr, int timeoutMs,
                                        int approvalWaitMs) {
        int port;
        try {
            port = Integer.parseInt(portStr.trim());
        } catch (Throwable t) {
            return null;
        }
        AdbClient cl = new AdbClient();
        if (cl.connect(key, host, port, timeoutMs, approvalWaitMs)) {
            client = cl;
            lastAdbStatus = "bagli " + host + ":" + port;
            // Onay bir kez verildiyse bekleyen hold bayatlamistir; temizle.
            setHold(c, false);
            try {
                android.content.SharedPreferences p = prefs(c);
                if (p != null) {
                    boolean wasPending = p.getBoolean(PREF_PROMPT_PENDING, false)
                            || p.getBoolean(PREF_PROMPT_DETECTED, false);
                    p.edit().putString(PREF_ENDPOINT, host + ":" + port)
                            .putString(PREF_WAIT_REASON, "")
                            .putBoolean(PREF_PROMPT_PENDING, false)
                            .putBoolean(PREF_PROMPT_APPROVED,
                                    wasPending || p.getBoolean(PREF_PROMPT_APPROVED, false))
                            .apply();
                }
            } catch (Throwable ignored) {
            }
            maybeAdbDiagOnConnect(c);
            return cl;
        }
        String s = cl.status();
        cl.close();
        if (s != null && (s.contains("onay") || s.contains("izin"))) {
            pendingApproval = true;
            bestStatus = s + " (" + host + ":" + port + ")";
            android.content.SharedPreferences p = prefs(c);
            if (p != null) {
                p.edit().putString(PREF_WAIT_REASON, bestStatus)
                        .putBoolean(PREF_PROMPT_DETECTED, true)
                        .putBoolean(PREF_PROMPT_APPROVED, false)
                        .putBoolean(PREF_PROMPT_PENDING, true).apply();
            }
            if (!onHold(c)) {
                Trace.log(c, "adb", "onay bekleniyor; arka plan ADB denemeleri duraklatildi "
                        + "(menuden 'Baglan + kur (ADB)' ile yeniden denenir)");
            }
            setHold(c, true);
        } else if (s != null && (preferStatus(s) || bestStatus == null)) {
            bestStatus = s;
        }
        return null;
    }

    /** ADB baglantisi kurulduysa bekleyen arka plan uyku tanisini tamamla. */
    private static void maybeAdbDiagOnConnect(Context c) {
        try {
            android.content.SharedPreferences p = prefs(c);
            if (p == null || !p.getBoolean(PREF_DIAG_ADB_PENDING, false)) return;
            long started = p.getLong(PREF_DIAG_ADB_START, 0L);
            if (started <= 0L || System.currentTimeMillis() - started < 15000L) return;
            sleepDiagAdbInBackground(c);
        } catch (Throwable ignored) {
        }
    }

    /** Denenecek adresler (aracin Wi-Fi IP'si, yerel IP'ler, loopback). */
    static java.util.List<String> hosts(Context c) {
        java.util.List<String> hosts = new java.util.ArrayList<>();
        // 1) Aracin gercek Wi-Fi IP'si (adbd burada dinler; 192.168.10.10)
        String wifi = c == null ? null : wifiIp(c);
        if (wifi != null) hosts.add(wifi);
        // 2) Loopback (bazi surumlerde burada da dinler)
        if (!hosts.contains("127.0.0.1")) hosts.add("127.0.0.1");
        // 3) Bilinen arac IP'si (wlan0'a atanmamis olsa da dene)
        if (!hosts.contains("192.168.10.10")) hosts.add("192.168.10.10");
        // 4) Tum yerel IPv4'ler
        for (String ip : localIps()) if (!hosts.contains(ip)) hosts.add(ip);
        return hosts;
    }

    /** Denenecek portlar (tarama/tani icin): bilinenler once, sonra LISTEN edenler. */
    static java.util.List<Integer> ports() {
        java.util.LinkedHashSet<Integer> ports = new java.util.LinkedHashSet<>();
        ports.add(5555);
        ports.add(5037);
        ports.add(5556);
        ports.add(5557);
        ports.add(5558);
        ports.addAll(listeningPorts());
        return new java.util.ArrayList<>(ports);
    }

    /**
     * Her adres/port icin ne oldugunu tek tek yazar: TCP acik mi, el sikisma oldu mu,
     * onay mi bekleniyor. "Baglanmiyor" durumunda nedeni dogrudan bu tablo verir.
     * Tarama sinirlidir: once son calisan adres, sonra bilinen kombinasyonlar.
     */
    public static String probeTable(Context c) {
        setHold(c, false);
        StringBuilder sb = new StringBuilder();
        AdbKey key = AdbKey.get(c);
        if (key == null) return "RSA anahtari uretilemedi";
        sb.append("wifi=").append(wifiIp(c)).append("  sdk=")
                .append(android.os.Build.VERSION.SDK_INT).append('\n');
        sb.append("adbd 5555: ")
                .append(DeviceInfo.adbPortOpen() ? "DINLIYOR" : "kapali").append('\n');
        android.content.SharedPreferences p = prefs(c);
        if (p != null) {
            String ep = p.getString(PREF_ENDPOINT, null);
            if (ep != null) sb.append("son adres: ").append(ep).append('\n');
        }
        sb.append('\n');

        // Sinirli kombinasyon listesi: cached + hosts x bilinen portlar.
        java.util.LinkedHashSet<String> combos = new java.util.LinkedHashSet<>();
        if (p != null) {
            String ep = p.getString(PREF_ENDPOINT, null);
            if (ep != null) combos.add(ep);
        }
        java.util.List<Integer> ps = new java.util.ArrayList<>();
        ps.add(5555);
        ps.add(5556);
        ps.add(5557);
        ps.add(5558);
        ps.add(5037);
        for (String host : hosts(c)) {
            for (int port : ps) combos.add(host + ":" + port);
        }

        int open = 0;
        int probed = 0;
        int maxProbes = 30;
        for (String combo : combos) {
            if (probed >= maxProbes) break;
            probed++;
            int ci = combo.lastIndexOf(':');
            String host = combo.substring(0, ci);
            int port = Integer.parseInt(combo.substring(ci + 1));
            String tcp;
            boolean tcpOk = false;
            long t0 = System.currentTimeMillis();
            try (java.net.Socket s = new java.net.Socket()) {
                s.connect(new java.net.InetSocketAddress(host, port), 400);
                tcpOk = true;
                tcp = "TCP acik";
            } catch (Throwable e) {
                tcp = "TCP yok (" + e.getClass().getSimpleName() + ")";
            }
            long dt = System.currentTimeMillis() - t0;
            String hans = "-";
            if (tcpOk) {
                open++;
                AdbClient cl = new AdbClient();
                boolean ok = cl.connect(key, host, port, 4000);
                hans = ok ? "BAGLANDI" : cl.status();
                cl.close();
            }
            sb.append(host).append(':').append(port).append("  ")
                    .append(tcp).append(" (").append(dt).append("ms)  ")
                    .append(hans).append('\n');
        }
        if (open == 0) {
            sb.append("\nHicbir port acik degil. TestTools'ta 'Wireless adb debug switch' ")
                    .append("acik degil ya da adbd durmus olabilir.");
        }
        return sb.toString();
    }

    /** "onay bekleniyor" gibi kullaniciya anlamli durumlari one cikar. */
    private static boolean preferStatus(String s) {
        return s != null && (s.contains("onay") || s.contains("izin"));
    }

    public static String lastStatus() {
        return lastAdbStatus;
    }

    /** Wi-Fi IP'si (WifiManager). */
    private static String wifiIp(Context c) {
        try {
            android.net.wifi.WifiManager wm =
                    (android.net.wifi.WifiManager) c.getApplicationContext()
                            .getSystemService(Context.WIFI_SERVICE);
            if (wm == null) return null;
            int ip = wm.getConnectionInfo().getIpAddress();
            if (ip == 0) return null;
            return (ip & 0xff) + "." + ((ip >> 8) & 0xff) + "."
                    + ((ip >> 16) & 0xff) + "." + ((ip >> 24) & 0xff);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Cihazin tum yerel IPv4 adresleri (wlan0 vb.). */
    private static java.util.List<String> localIps() {
        java.util.List<String> out = new java.util.ArrayList<>();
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
        return probeInfo(null);
    }

    public static String probeInfo(Context c) {
        StringBuilder sb = new StringBuilder();
        String wifi = c == null ? null : wifiIp(c);
        if (wifi != null) sb.append("wifi=").append(wifi).append(' ');
        sb.append("IP'ler: ");
        java.util.List<String> ips = localIps();
        if (ips.isEmpty()) sb.append("(yok) ");
        for (String h : ips) sb.append(h).append(' ');
        sb.append("| portlar: ");
        java.util.List<Integer> ps = listeningPorts();
        // Android 10'da /proc/net/tcp uygulamalara kapali olabilir; bu adbd'nin
        // kapali oldugu anlamina gelmez. Asil olcut asagidaki 5555 TCP denemesidir.
        if (ps.isEmpty()) sb.append("(okunamadi; Android 10'da normal) ");
        for (int p : ps) sb.append(p).append(' ');
        return sb.toString().trim();
    }

    /**
     * /proc/net/tcp{,6}'den LISTEN eden portlari okur.
     * Adres filtresi YOK: adbd 0.0.0.0, 127.0.0.1 veya dogrudan wlan IP'sinde
     * dinleyebilir; hangisi olursa olsun portu denemek gerekir.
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
                    try {
                        int port = Integer.parseInt(ap[1], 16);
                        if (port > 1024 && port != 5037 && !out.contains(port)) out.add(port);
                    } catch (Throwable ignored) {
                    }
                }
                r.close();
            } catch (Throwable ignored) {
                // Android 10+ bazi surumlerde /proc/net/tcp kapali olabilir.
            }
        }
        return out;
    }

    public static synchronized String status(Context c) {
        AdbClient cl = conn(c);
        if (cl == null) return "ADB: baglanti yok (" + lastAdbStatus + ")";
        String who = cl.shellLine("echo ok", T);
        return "ADB: bagli " + cl.host() + ":" + cl.port() + (who != null ? "" : " (yanit yok)");
    }

    /**
     * Acik bir ADB baglantisi uzerinden kalici ayarlari tazeler:
     * erisilebilirlik servisi + pil optimizasyonu muafiyeti (deviceidle whitelist).
     * Yoldas yardimcisinin "erisilebilirlik + pil muafiyeti" bakiminin esdegeri.
     */
    public static boolean enforceKeepAlive(AdbClient cl) {
        if (cl == null) return false;
        try {
            String comp = accessibilityComponent();
            String cur = cl.shellLine("settings get secure enabled_accessibility_services", T);
            if (cur == null || "null".equals(cur.trim())) cur = "";
            cur = cur.trim();
            if (!cur.contains(comp)) {
                String neu = cur.isEmpty() ? comp : (cur.endsWith(":") ? cur + comp : cur + ":" + comp);
                cl.shell("settings put secure enabled_accessibility_services '" + neu + "'", T);
            }
            cl.shell("settings put secure accessibility_enabled 1", T);
            cl.shell("dumpsys deviceidle whitelist +" + PKG, T);
            // Uygulamanin arka planda calismasina izin ver. Arac kendi LTE
            // internetini kullaniyor; Wi-Fi ayarlarina dokunulmaz.
            cl.shell("cmd appops set " + PKG + " RUN_IN_BACKGROUND allow", T);
            cl.shell("cmd appops set " + PKG + " RUN_ANY_IN_BACKGROUND allow", T);
            // Arac kapaninca head unit uykuya geciyor (ekran kapanmadan proses
            // olduruluyor, alarm calismiyor). Sarjdayken ekrani/CPU'yu acik tut:
            // Yoldas yardimcisinin "CPU ve Wi-Fi destegi"nin ADB karsiligi.
            // Kullanici ADB baglantisini kesince/geri alinca ayar tekrar yazilir.
            cl.shell("settings put global stay_on_while_plugged_in 7", T);
            cl.shell("svc power stayon true", T);
            String list = cl.shellLine("settings get secure enabled_accessibility_services", T);
            return list != null && list.contains(KeepAccessibility.class.getName());
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Erisilebilirligi ADB ile acar. Basariliysa true. */
    public static boolean enableAccessibility(Context c) {
        return enforceKeepAlive(conn(c));
    }

    /** Paket kurulu mu / surum kodu. */
    public static int installedVersion(Context c) {
        AdbClient cl = conn(c);
        if (cl == null) return -1;
        String out = cl.shellLine("dumpsys package " + PKG + " | grep -m1 versionCode", T);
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
     * APK'yi sessizce kurar.
     *
     * Once /data/local/tmp'ye ikili-guvenli "exec:" ile aktarilir (adb install
     * gibi). Bu yol erisim izni gerektirmez ve FUSE kisitlarindan etkilenmez.
     * Aktarim olmazsa uygulamanin dis klasorune (sdcard) dusulur.
     */
    public static String installApk(Context c, File apk) {
        if (apk == null || !apk.exists()) return "APK yok";
        AdbClient cl = conn(c);
        if (cl == null) return "ADB baglanti yok";

        String remote = "/data/local/tmp/nobetci_update.apk";
        cl.shell("rm -f " + remote, T);
        boolean pushed = cl.push(apk, remote, 180000);

        if (!pushed) {
            // Yedek yol: uygulama dis klasoru (WRITE_EXTERNAL_STORAGE gerekmez).
            try {
                File dir = c.getExternalFilesDir(null);
                if (dir != null) {
                    File dst = new File(dir, "nobetci_update.apk");
                    copy(apk, dst);
                    cl.shell("chmod 644 '" + dst.getAbsolutePath() + "'", T);
                    remote = dst.getAbsolutePath();
                    pushed = true;
                }
            } catch (Throwable ignored) {
            }
        }
        if (!pushed) return "APK aktarilamadi (push basarisiz)";

        String out = cl.shell("pm install -r -t '" + remote + "'", 240000);
        cl.shell("rm -f '" + remote + "'", T);
        String res = out == null ? "yanit yok" : out.trim();
        if (res.contains("Success")) {
            return "Kurulum basarili (sessiz)";
        }
        if (res.isEmpty()) res = "bos yanit";
        return "Kurulum: " + (res.length() > 200 ? res.substring(0, 200) : res);
    }

    /** Ana surec (io.burkay.kesif), yardimci surec (:adb) HARIC calisiyor mu? */
    public static boolean mainRunning(AdbClient cl) {
        if (cl == null) return false;
        String p = cl.shellLine("ps -A -o NAME | grep -x " + PKG, T);
        return p != null && !p.trim().isEmpty();
    }

    public static boolean running(Context c) {
        return mainRunning(conn(c));
    }

    /**
     * Ekran/arac uykudaysa ADB shell uzerinden uyandirmayi dener (Yoldas'in
     * "arac internetsiz kalinca uyandirma" davranisinin karsiligi). Ekran
     * zaten aciksa dokunmaz; sonucu true/false dondurur.
     */
    public static boolean wakeVehicle(AdbClient cl) {
        if (cl == null) return false;
        try {
            String w = cl.shellLine("dumpsys power | grep -m1 'mWakefulness='", T);
            if (w != null && w.contains("Awake")) return false;
            cl.shell("input keyevent KEYCODE_WAKEUP", T);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Uygulamayi ARKA PLANDA baslatir (UI/ekran acmaz). Eskiden burada
     * "am start -n <pkg>/.MainActivity" vardi; ADB bekcisi 45 sn'de bir
     * calistirinca uygulama/ekran kendiliginden aciliyordu. Artik yalnizca
     * DaemonStartReceiver'a yayin gider; UserClose isareti varsa receiver
     * hicbir sey baslatmaz.
     */
    public static boolean startApp(Context c) {
        AdbClient cl = conn(c);
        if (cl == null) return false;
        cl.shell("am broadcast -a " + DaemonStartReceiver.ACTION
                + " -n " + PKG + "/.DaemonStartReceiver", T);
        return true;
    }

    /**
     * Ayri surecte calisan izleyiciyi baslatir. Boylece ana surec oldurulse bile
     * (Yoldas yardimcisi gibi) uygulamayi yeniden baslatabilir.
     */
    public static void startWatcher(Context c) {
        try {
            c.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                    .edit().putBoolean("adb_helper", true).apply();
        } catch (Throwable ignored) {
        }
        AdbHelperService.start(c);
        // Erisilebilirlik ve pil muafiyeti (bir kez)
        final Context app = c.getApplicationContext();
        new Thread(() -> {
            try {
                enableAccessibility(app);
                AdbClient cl = conn(app);
                if (cl != null) cl.shell("dumpsys deviceidle whitelist +" + PKG, T);
            } catch (Throwable ignored) {
            }
        }, "adb-setup").start();
    }

    // ---------- Shell UID daemon (Asama 1) ----------
    static final String DAEMON_SCRIPT = "/data/local/tmp/nobetci_daemon.sh";
    static final String DAEMON_LOG = "/data/local/tmp/nobetci_daemon.log";
    static final String DAEMON_CONF = "/data/local/tmp/nobetci_daemon.conf";

    /** APK icindeki nobetci_daemon.sh betigini /data/local/tmp'ye birakir (shell uid). */
    public static String daemonDeploy(Context c, AdbClient cl) {
        if (c == null || cl == null) return "ADB yok";
        try {
            File tmp = new File(c.getCacheDir(), "nobetci_daemon.sh");
            java.io.InputStream is = c.getAssets().open("nobetci_daemon.sh");
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            try {
                byte[] b = new byte[4096];
                int n;
                while ((n = is.read(b)) > 0) bos.write(b, 0, n);
            } finally {
                try {
                    is.close();
                } catch (Throwable ignored) {
                }
            }
            // Windows checkout CRLF uretirse sh "\\r" satir sonlarinda bozulur; LF'e cevir.
            String script = new String(bos.toByteArray(), java.nio.charset.StandardCharsets.UTF_8)
                    .replace("\r\n", "\n").replace('\r', '\n');
            FileOutputStream fos = new FileOutputStream(tmp);
            try {
                fos.write(script.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            } finally {
                fos.close();
            }
            if (!cl.push(tmp, DAEMON_SCRIPT, 30000)) return "script aktarilamadi";
            cl.shell("chmod 755 " + DAEMON_SCRIPT, T);
            // Guncel yapilandirma (ayarlar) daemon'a tasinir (BYDMate conf akisi).
            try {
                DaemonBridge.writeConf(c);
                File cf = DaemonBridge.confFile(c);
                if (cf != null && cf.isFile() && cl.push(cf, DAEMON_CONF, 15000)) {
                    cl.shell("chmod 600 " + DAEMON_CONF, T);
                }
            } catch (Throwable ignored) {
            }
            return "ok";
        } catch (Throwable t) {
            return "hata: " + t.getClass().getSimpleName();
        }
    }

    /** Betigi tazeler ve daemon'u tek kopya olarak baslatir (wrapper hemen doner). */
    public static String daemonStart(Context c, AdbClient cl) {
        if (cl == null) return "ADB yok";
        String dep = daemonDeploy(c, cl);
        if (!dep.startsWith("ok")) return "daemon baslatilamadi: " + dep;
        String out = cl.shell("setsid sh " + DAEMON_SCRIPT + " start", 15000);
        return out == null ? "yanit yok" : out.trim();
    }

    /** Kontrollu durdurma: stop isareti + SIGTERM. */
    public static String daemonStop(AdbClient cl) {
        if (cl == null) return "ADB yok";
        String out = cl.shell("sh " + DAEMON_SCRIPT + " stop", 25000);
        return out == null ? "yanit yok" : out.trim();
    }

    private static String daemonKv(String text, String key) {
        if (text == null || key == null) return null;
        String[] lines = text.split("\\r?\\n");
        for (String l : lines) {
            String t = l.trim();
            if (t.startsWith(key + "=")) {
                return t.substring(key.length() + 1).trim();
            }
        }
        return null;
    }

    /**
     * Daemon durumunu ADB shell uzerinden okur, prefs'e yazar (durum JSON'u icin)
     * ve insan okur ozet dondurur.
     */
    private static String daemonKvAny(String text, String... keys) {
        if (keys != null) {
            for (String k : keys) {
                String v = daemonKv(text, k);
                if (v != null && !v.isEmpty()) return v;
            }
        }
        return "";
    }

    private static long daemonLong(String text, String key, long def) {
        try {
            String v = daemonKv(text, key);
            if (v != null && !v.isEmpty()) return Long.parseLong(v);
        } catch (Throwable ignored) {
        }
        return def;
    }

    private static String clipTail(String raw, int max) {
        String t = raw == null ? "" : raw.trim().replace('\n', ' ');
        t = Diag.clean(t);
        return t.length() > max ? t.substring(t.length() - max) : t;
    }

    /**
     * Daemon durumunu ADB shell uzerinden okur, prefs'e yazar (durum JSON'u icin)
     * ve insan okur ozet dondurur. Wrapper/PID/UID/heartbeat/cikis nedeni/restart
     * sayaci ayri alanlar olarak saklanir; olum sonrasi .state/.err dosyalari
     * silinmedigi icin son degerler kaybolmaz.
     */
    public static String daemonQuery(Context c, AdbClient cl) {
        if (c == null || cl == null) return "ADB yok";
        String st = cl.shell("sh " + DAEMON_SCRIPT + " status 2>/dev/null", T);
        String tail = cl.shell("tail -n 3 " + DAEMON_LOG + " 2>/dev/null", T);
        String errTail = cl.shell("tail -n 4 " + DAEMON_ERR + " 2>/dev/null", T);
        boolean alive = st != null && st.contains("alive=1");
        String ver = daemonKvAny(st, "ver", "last_ver");
        String uid = daemonKvAny(st, "uid", "last_uid");
        int pid = (int) daemonLong(st, "pid", daemonLong(st, "last_pid", 0));
        long hb = daemonLong(st, "hb", daemonLong(st, "last_hb", 0));
        long ep = daemonLong(st, "epoch", daemonLong(st, "last_hb_epoch", 0));
        int wpid = (int) daemonLong(st, "wrapper", daemonLong(st, "wrapper_pid", 0));
        int exitCode = (int) daemonLong(st, "exit_code", -1);
        String exitReason = daemonKvAny(st, "exit_reason");
        int restarts = (int) daemonLong(st, "restarts", 0);
        String lifeState = daemonKvAny(st, "life_state");
        String apk = daemonKvAny(st, "apk");
        long exitAt = daemonLong(st, "exit_at", 0);
        boolean hasExit = st != null && daemonKv(st, "exit_code") != null;
        // PID var ama state epoch'u bayat -> surec donmus (hb ilerlemiyor).
        long stateAgeMs = LauncherStatus.epochAgeMs(st, System.currentTimeMillis());
        boolean frozen = LauncherStatus.stale(st, System.currentTimeMillis(), LauncherStatus.STALE_MS);
        // BYDMate CommandDaemon durum alanlari (guc/kamera/ag/kuyruk/supervisor).
        String ws = daemonKvAny(st, "wake_lock");
        String wlBackend = daemonKvAny(st, "wl_backend");
        String parkRem = daemonKvAny(st, "park_remaining_sec");
        String suspMs = daemonKvAny(st, "suspended_ms");
        String suspFrozen = daemonKvAny(st, "suspended_frozen_ms");
        String suspRep = daemonKvAny(st, "suspend_reports");
        String appAlive = daemonKvAny(st, "app_alive");
        String beaconAge = daemonKvAny(st, "app_beacon_age");
        String takeover = daemonKvAny(st, "takeover");
        String camState = daemonKvAny(st, "camera");
        String camFrames = daemonKvAny(st, "camera_frames");
        String camFails = daemonKvAny(st, "camera_fails");
        String camBytes = daemonKvAny(st, "camera_last_bytes");
        String camCapMs = daemonKvAny(st, "camera_last_capture_ms");
        String camErr = daemonKvAny(st, "camera_last_err");
        String ekranProbe = daemonKvAny(st, "ekran_probe");
        String nobet = daemonKvAny(st, "nobet");
        String nobetDurum = daemonKvAny(st, "nobet_durum");
        String nobetKaynak = daemonKvAny(st, "nobet_kaynak");
        String nobetTespit = daemonKvAny(st, "nobet_tespit");
        String nobetOlay = daemonKvAny(st, "nobet_olay");
        String nobetKareMs = daemonKvAny(st, "nobet_kare_ms");
        String nobetIslemMs = daemonKvAny(st, "nobet_islem_ms");
        String nobetSonYon = daemonKvAny(st, "nobet_son_yon");
        String nobetModel = daemonKvAny(st, "nobet_model");
        String nobetDurumJson = daemonKvAny(st, "nobet_durum_json");
        String motionTrig = daemonKvAny(st, "motion_triggers");
        String events = daemonKvAny(st, "events");
        String queued = daemonKvAny(st, "queued");
        String queueSent = daemonKvAny(st, "queue_sent");
        String netHttp = daemonKvAny(st, "net_http");
        String netWifi = daemonKvAny(st, "net_wifi");
        String netLte = daemonKvAny(st, "net_lte");
        String netFails = daemonKvAny(st, "net_fails");
        String relaunch = daemonKvAny(st, "relaunch");
        String handoffs = daemonKvAny(st, "handoffs");
        String appCmd = daemonKvAny(st, "app_cmd");
        String userClosed = daemonKvAny(st, "user_closed");
        SharedPreferences pr = prefs(c);
        if (pr != null) {
            SharedPreferences.Editor e = pr.edit();
            e.putBoolean("dm_alive", alive);
            e.putBoolean("dm_frozen", frozen);
            e.putLong("dm_state_age_ms", stateAgeMs);
            e.putString("dm_ver", ver);
            e.putString("dm_uid", uid);
            e.putInt("dm_pid", pid);
            e.putLong("dm_hb", hb);
            e.putLong("dm_epoch_ms", ep);
            e.putLong("dm_query_ms", System.currentTimeMillis());
            e.putString("dm_tail", clipTail(tail, 220));
            e.putInt("dm_wrapper_pid", wpid);
            e.putInt("dm_process_pid", pid);
            e.putString("dm_process_uid", uid);
            e.putInt("dm_exit_code", exitCode);
            e.putString("dm_exit_reason", Diag.clean(exitReason == null ? "" : exitReason));
            e.putInt("dm_restart_count", restarts);
            e.putString("dm_life_state", lifeState);
            e.putString("dm_apk", apk);
            e.putLong("dm_exit_at", exitAt);
            e.putString("dm_err_tail", clipTail(errTail, 220));
            e.putString("dm_wake_lock", ws);
            e.putString("dm_wl_backend", wlBackend);
            e.putString("dm_park_remaining_sec", parkRem);
            e.putString("dm_suspended_ms", suspMs);
            e.putString("dm_suspended_frozen_ms", suspFrozen);
            e.putString("dm_suspend_reports", suspRep);
            e.putString("dm_app_alive", appAlive);
            e.putString("dm_app_beacon_age", beaconAge);
            e.putString("dm_takeover", takeover);
            e.putString("dm_camera_state", camState);
            e.putString("dm_camera_frames", camFrames);
            e.putString("dm_camera_fails", camFails);
            e.putString("dm_camera_last_bytes", camBytes);
            e.putString("dm_camera_last_capture_ms", camCapMs);
            e.putString("dm_cam_err", camErr);
            e.putString("dm_ekran_probe", ekranProbe);
            e.putString("dm_nobet", nobet);
            e.putString("dm_nobet_durum", nobetDurum);
            e.putString("dm_nobet_kaynak", nobetKaynak);
            e.putString("dm_nobet_tespit", nobetTespit);
            e.putString("dm_nobet_olay", nobetOlay);
            e.putString("dm_nobet_kare_ms", nobetKareMs);
            e.putString("dm_nobet_islem_ms", nobetIslemMs);
            e.putString("dm_nobet_son_yon", nobetSonYon);
            e.putString("dm_nobet_model", nobetModel);
            e.putString("dm_nobet_durum_json", nobetDurumJson);
            e.putString("dm_motion_triggers", motionTrig);
            e.putString("dm_events", events);
            e.putString("dm_queued", queued);
            e.putString("dm_queue_sent", queueSent);
            e.putString("dm_net_http", netHttp);
            e.putString("dm_net_wifi", netWifi);
            e.putString("dm_net_lte", netLte);
            e.putString("dm_net_fails", netFails);
            e.putString("dm_relaunch", relaunch);
            e.putString("dm_handoffs", handoffs);
            e.putString("dm_app_cmd", appCmd);
            e.putString("dm_user_closed", userClosed);
            e.putBoolean("dm_daemon_hb_fresh", UserClose.daemonAlive(c));
            e.apply();
        }
        StringBuilder sb = new StringBuilder();
        if (alive) {
            sb.append(frozen ? "Shell daemon DONMUS (hb ilerlemiyor): pid=" : "Shell daemon CALISIYOR: pid=").append(pid)
                    .append(" uid=").append(uid)
                    .append(" hb=").append(hb)
                    .append(" up=").append(daemonKv(st, "up")).append("s")
                    .append(" ver=").append(ver)
                    .append(" wrapper=").append(wpid);
            if (frozen) sb.append(" stateYas=").append(stateAgeMs / 1000L).append("sn");
        } else {
            sb.append("Shell daemon KAPALI (veya durum okunamadi)");
            if (hasExit) {
                sb.append(" son cikis rc=").append(exitCode)
                        .append(" neden=").append(exitReason.isEmpty() ? "?" : exitReason)
                        .append(" restart=").append(restarts)
                        .append(" life=").append(lifeState.isEmpty() ? "?" : lifeState);
            }
        }
        sb.append("\nGuc: wl=").append(ws.isEmpty() ? "?" : ws)
                .append(" backend=").append(wlBackend.isEmpty() ? "?" : wlBackend)
                .append(" parkKalan=").append(parkRem.isEmpty() ? "?" : parkRem).append("sn")
                .append(" suspend=").append(suspMs.isEmpty() ? "?" : suspMs).append("ms")
                .append(" donma=").append(suspFrozen.isEmpty() ? "?" : suspFrozen).append("ms")
                .append(" app=").append(appAlive.isEmpty() ? "?" : appAlive)
                .append(" devir=").append(takeover.isEmpty() ? "?" : takeover)
                .append(" kamera=").append(camState.isEmpty() ? "?" : camState)
                .append("/").append(camFrames.isEmpty() ? "0" : camFrames)
                .append(" kare=").append(camBytes.isEmpty() ? "0" : camBytes).append("B")
                .append(" sure=").append(camCapMs.isEmpty() ? "?" : camCapMs).append("ms")
                .append(" hareket=").append(motionTrig.isEmpty() ? "0" : motionTrig)
                .append(" olay=").append(events.isEmpty() ? "0" : events)
                .append(" kuyruk=").append(queued.isEmpty() ? "0" : queued)
                .append(" net=").append(netHttp.isEmpty() ? "?" : netHttp)
                .append(" wifi=").append(netWifi.isEmpty() ? "?" : netWifi)
                .append(" lte=").append(netLte.isEmpty() ? "?" : netLte)
                .append(" relaunch=").append(relaunch.isEmpty() ? "0" : relaunch)
                .append(" handoff=").append(handoffs.isEmpty() ? "0" : handoffs);
        if (tail != null && !tail.trim().isEmpty()) {
            sb.append("\nSon log:\n").append(tail.trim());
        }
        if (errTail != null && !errTail.trim().isEmpty()) {
            sb.append("\nSon stderr:\n").append(errTail.trim());
        }
        return sb.toString();
    }

    /** Daemon calismiyorsa betigi tazeler + baslatir, sonra durumu okur. */
    public static String daemonEnsure(Context c, AdbClient cl) {
        if (c == null || cl == null) return "ADB yok";
        String st = null;
        try {
            st = cl.shell("sh " + DAEMON_SCRIPT + " status 2>/dev/null", T);
        } catch (Throwable ignored) {
        }
        long nowMs = System.currentTimeMillis();
        boolean alive = LauncherStatus.alive(st);
        boolean frozen = LauncherStatus.stale(st, nowMs, LauncherStatus.STALE_MS);
        if (!alive) {
            String startOut = daemonStart(c, cl);
            Trace.log(c, "daemon", "baslatma: " + startOut);
            try {
                Thread.sleep(1500);
            } catch (InterruptedException ignored) {
            }
        } else if (frozen) {
            // Proses var ama heartbeat ilerlemiyor (uyku sirasinda donmus olabilir):
            // en fazla 5 dk'da bir otomatik durdur + baslat (donguye girmesin).
            SharedPreferences pr = prefs(c);
            long lastAuto = pr == null ? 0L : pr.getLong("dm_auto_restart_ms", 0L);
            if (pr != null && nowMs - lastAuto >= AUTO_RESTART_COOLDOWN_MS) {
                long ageSec = LauncherStatus.epochAgeMs(st, nowMs) / 1000L;
                Trace.log(c, "daemon", "donmus daemon otomatik yeniden baslatiliyor (state yasi " + ageSec + "sn)");
                try {
                    daemonStop(cl);
                } catch (Throwable ignored) {
                }
                try {
                    Thread.sleep(2500);
                } catch (InterruptedException ignored) {
                }
                String startOut = daemonStart(c, cl);
                Trace.log(c, "daemon", "otomatik baslatma: " + startOut);
                pr.edit().putLong("dm_auto_restart_ms", nowMs).apply();
                try {
                    Thread.sleep(1500);
                } catch (InterruptedException ignored) {
                }
            }
        }
        return daemonQuery(c, cl);
    }

    /** Donmus daemon'u otomatik yeniden baslatmalar arasi en az sure. */
    static final long AUTO_RESTART_COOLDOWN_MS = 300_000L;

    /** Tek tusla tum kurulum: ADB + erisilebilirlik + izleyici. */
    public static String setup(Context c) {
        setHold(c, false);
        AdbClient cl = conn(c);
        if (cl == null) {
            Trace.log(c, "adb", "kurulum basarisiz: " + lastAdbStatus);
            StringBuilder sb = new StringBuilder("ADB YOK: ");
            sb.append(lastAdbStatus).append('\n');
            if (!DeviceInfo.adbPortOpen()) {
                sb.append("adbd 5555 KAPALI: arac ekraninda TestTools > ")
                        .append("'Wireless adb debug switch' acilmali ")
                        .append("(reboot'tan sonra kapanabilir).\n")
                        .append("TestTools sifresi IMEI son 6 hane DEGILDIR: ")
                        .append("telefondan electro.app.br/usb > SIFRE URETICI'ye ")
                        .append("IMEI son 6 hane girip cikan sifreyi araca yaz ")
                        .append("(USB kurulum sifresi ayri: BYD6125F).\n");
            }
            sb.append(probeInfo(c));
            return sb.toString();
        }
        boolean acc = enableAccessibility(c);
        cl.shell("dumpsys deviceidle whitelist +" + PKG, T);
        startWatcher(c);
        try {
            KeepAwake.autoEnable(c);
        } catch (Throwable ignored) {
        }
        String dm;
        try {
            dm = daemonEnsure(c, cl);
        } catch (Throwable t) {
            dm = "denenemedi";
        }
        String ver = cl.shellLine("getprop ro.build.version.sdk", T);
        String stay = cl.shellLine("settings get global stay_on_while_plugged_in", T);
        Trace.log(c, "adb", "bagli " + cl.host() + ":" + cl.port()
                + " erisilebilirlik=" + (acc ? "ACIK" : "kapali")
                + " stay_on=" + (stay == null ? "?" : stay.trim()));
        return "ADB BAGLI " + cl.host() + ":" + cl.port()
                + " sdk=" + (ver == null ? "?" : ver)
                + " erisilebilirlik=" + (acc ? "ACIK" : "kapali")
                + " stay_on=" + (stay == null ? "?" : stay.trim())
                + " izleyici=ACIK\n" + dm;
    }

    /** Cihazda dogrulama icin ayrintili tani ciktisi. */
    public static String diag(Context c) {
        StringBuilder sb = new StringBuilder();
        sb.append("probe: ").append(probeInfo(c)).append('\n');
        AdbClient cl = conn(c);
        if (cl == null) {
            sb.append("baglanti: YOK -> ").append(lastAdbStatus);
            return sb.toString();
        }
        sb.append("baglanti: ").append(cl.host()).append(':').append(cl.port()).append('\n');
        sb.append("id: ").append(cl.shellLine("id", T)).append('\n');
        sb.append("sdk: ").append(cl.shellLine("getprop ro.build.version.sdk", T)).append('\n');
        sb.append("marka: ").append(cl.shellLine("getprop ro.product.brand", T))
                .append(' ').append(cl.shellLine("getprop ro.product.model", T)).append('\n');
        sb.append("erisilebilirlik: ").append(
                cl.shellLine("settings get secure enabled_accessibility_services", T)).append('\n');
        sb.append("ana surec: ").append(mainRunning(cl) ? "CALISIYOR" : "YOK").append('\n');
        sb.append("surum: ").append(installedVersion(c)).append('\n');
        sb.append("--- ADB TANI (salt okunur) ---\n");
        sb.append(AdbDiagnostics.collect(cmd -> cl.shellLine(cmd, T)).toText());
        return sb.toString();
    }

    /**
     * Uyku tanisi: arac kilitlendikten sonra neden sustugunu ayirt etmek icin
     * tek tusla salt-okunur ADB komutlarini calistirir (Suspend / Reboot /
     * Olduruldu). Onceki boot_id prefs'te saklanir; degismisse reboot raporlanir.
     */
    /** Uyku tanisi raporunun yazildigi ve telefona ek olarak gonderilen dosya. */
    public static File sleepDiagFile(Context c) {
        return new File(AndroidHal.reportDir(c), "uyku_tanisi.txt");
    }

    /**
     * Yerel uyku tanisi: ADB'ye HIC dokunmadan yerel SleepDiag + SleepWatch
     * raporunu hemen uretir, dosyaya yazar ve telefona gonderir. Boylece PWA'dan
     * gelen uyku tanisi ADB/RSA onayi icin beklemez.
     */
    public static String sleepDiagLocal(Context c) {
        android.content.SharedPreferences pr = prefs(c);
        if (pr != null) {
            pr.edit().putBoolean(PREF_DIAG_LOCAL, false)
                    .putBoolean(PREF_DIAG_ADB, false)
                    .putBoolean(PREF_DIAG_ADB_PENDING, false).apply();
        }
        StringBuilder nb = new StringBuilder(SleepDiag.collect(null, null));
        nb.append("\nson baglanti durumu: ").append(lastAdbStatus);
        String wr = waitReason(c);
        if (wr != null && !wr.isEmpty()) nb.append("\nADB bekleme nedeni: ").append(wr);
        if (!DeviceInfo.adbPortOpen()) {
            nb.append("\nNOT: adbd 5555 KAPALI (dinlemiyor). Arac ekraninda TestTools > ")
                    .append("'Wireless adb debug switch' acilmali (reboot'tan sonra kapanabilir). ")
                    .append("TestTools sifresi (IMEI son 6 hane DEGIL, electro.app.br/usb > "
                            + "SIFRE URETICI): ")
                    .append(DeviceInfo.testToolsPasswordHint(c));
        }
        nb.append("\n--- UYGULAMA UYKU GUNLUGU ---\n").append(SleepWatch.summary(c))
                .append("\nbaglanti: yok")
                .append("\nrapor: yerel (ADB arka planda deneniyor)");
        String rep = nb.toString();
        String send = saveAndSendSleep(c, rep, "UYKU TANISI", "UYKU RAPORU");
        if (send != null && send.contains("gonderildi") && pr != null) {
            pr.edit().putBoolean(PREF_DIAG_LOCAL, true).apply();
        }
        return rep + "\n" + send;
    }

    private static String collectAdbSleep(Context c, AdbClient cl) {
        final String[] boot = {null};
        SleepDiag.Shell sh = cmd -> {
            String r = cl.shell(cmd, 8000);
            if (cmd.startsWith("cat /proc/sys/kernel/random/boot_id") && r != null && !r.trim().isEmpty()) {
                boot[0] = r.trim();
            }
            return r;
        };
        String prev = null;
        try {
            prev = c.getSharedPreferences("ayar", Context.MODE_PRIVATE).getString("sleepdiag_boot_id", null);
        } catch (Throwable ignored) {
        }
        String rep = SleepDiag.collect(sh, prev);
        try {
            if (boot[0] != null && !boot[0].isEmpty()) {
                c.getSharedPreferences("ayar", Context.MODE_PRIVATE).edit()
                        .putString("sleepdiag_boot_id", boot[0]).apply();
            }
        } catch (Throwable ignored) {
        }
        return rep + "\n--- UYGULAMA UYKU GUNLUGU ---\n" + SleepWatch.summary(c)
                + "\nbaglanti: " + cl.host() + ":" + cl.port()
                + "\nrapor: ADB tam";
    }

    /** ADB bagliyken tam uyku tanisi; raporu gonderir ve diag_adb_complete bayragini yazar. */
    private static String sleepDiagAdb(Context c, AdbClient cl) {
        String rep = collectAdbSleep(c, cl);
        String send = saveAndSendSleep(c, rep, "UYKU TANISI (ADB)", "UYKU RAPORU (ADB)");
        boolean ok = send != null && send.contains("gonderildi");
        android.content.SharedPreferences pr = prefs(c);
        if (pr != null) {
            pr.edit().putBoolean(PREF_DIAG_ADB, ok)
                    .putBoolean(PREF_DIAG_ADB_PENDING, !ok).apply();
        }
        return rep + "\n" + send;
    }

    /**
     * Eski senkron giris noktasi (uygulama ici dugme). Artik ADB'yi en fazla
     * kisa sure dener (connQuick); baglanamazsa yerel raporu hemen gonderir.
     */
    public static String sleepDiag(Context c) {
        if (onHold(c)) return sleepDiagLocal(c);
        AdbClient cl = connQuick(c);
        if (cl == null) return sleepDiagLocal(c);
        return sleepDiagAdb(c, cl);
    }

    /**
     * ADB tanisini arka planda dener: kisa sureli deneme, RSA onay penceresi
     * acilirsa beklemeden "onay bekleniyor" olarak bildirir; ADB sonradan
     * baglaninca (tryConnect -> maybeAdbDiagOnConnect) ek rapor gonderilir.
     */
    public static void sleepDiagAdbInBackground(Context c) {
        if (c == null) return;
        final Context app = c.getApplicationContext();
        if (!DIAG_ADB_RUNNING.compareAndSet(false, true)) return;
        android.content.SharedPreferences pr0 = prefs(app);
        if (pr0 != null) {
            pr0.edit().putBoolean(PREF_DIAG_ADB_PENDING, true)
                    .putLong(PREF_DIAG_ADB_START, System.currentTimeMillis()).apply();
        }
        Thread t = new Thread(() -> {
            try {
                android.content.SharedPreferences pr = prefs(app);
                if (onHold(app)) {
                    String why = holdLabel(app);
                    setWaitReason(app, why);
                    sendSleepNote(app, "UYKU ADB",
                            "ADB tanisi bekliyor: " + why + " (onay verilince ek rapor otomatik)");
                    return;
                }
                AdbClient cl = connQuick(app);
                if (cl == null) {
                    String why = waitReason(app);
                    if (why == null || why.isEmpty()) why = lastAdbStatus;
                    if (pr != null) {
                        SharedPreferences.Editor e = pr.edit()
                                .putBoolean(PREF_DIAG_ADB, false)
                                .putBoolean(PREF_DIAG_ADB_PENDING, true)
                                .putString(PREF_WAIT_REASON, why == null ? "" : why);
                        if (why != null && (why.contains("onay") || why.contains("izin"))) {
                            e.putBoolean(PREF_PROMPT_DETECTED, true)
                                    .putBoolean(PREF_PROMPT_APPROVED, false)
                                    .putBoolean(PREF_PROMPT_PENDING, true);
                        }
                        e.apply();
                    }
                    sendSleepNote(app, "UYKU ADB",
                            "ADB tanisi alinamadi: " + why
                                    + " (ADB baglaninca ek rapor otomatik gonderilir)");
                    return;
                }
                sleepDiagAdb(app, cl);
            } catch (Throwable err) {
                try {
                    sendSleepNote(app, "UYKU ADB",
                            "ADB tanisi hata: " + err.getClass().getSimpleName());
                } catch (Throwable ignored) {
                }
            } finally {
                DIAG_ADB_RUNNING.set(false);
            }
        }, "uyku-adb");
        t.setDaemon(true);
        t.start();
    }

    /** Kisa bilgilendirme mesaji (ntfy); rapor eki yok. */
    private static void sendSleepNote(Context c, String title, String msg) {
        try {
            android.content.SharedPreferences p = prefs(c);
            String tp = p == null ? null : p.getString("ntfy_topic", Ntfy.DEFAULT_TOPIC);
            if (tp == null || tp.trim().isEmpty()) return;
            String srv = Ntfy.fromPrefs(p);
            Ntfy.sendRaw(srv, tp, title, Diag.clean(msg));
        } catch (Throwable ignored) {
        }
    }

    /** Uyku tanisi raporunu diag/uyku_tanisi.txt'ye yazar; ntfy'ye ozet + ek olarak yollar. */
    private static String saveAndSendSleep(Context c, String full, String title, String fileTitle) {
        try {
            File f = sleepDiagFile(c);
            File dir = f.getParentFile();
            if (dir != null && !dir.exists()) dir.mkdirs();
            FileOutputStream out = new FileOutputStream(f);
            try {
                out.write(full.getBytes("UTF-8"));
            } finally {
                out.close();
            }
        } catch (Throwable t) {
            return "telefona gonderim: rapor dosyasi yazilamadi (" + t.getClass().getSimpleName() + ")";
        }
        try {
            android.content.SharedPreferences p = prefs(c);
            String tp = p == null ? null : p.getString("ntfy_topic", Ntfy.DEFAULT_TOPIC);
            if (tp == null || tp.trim().isEmpty()) return "telefona gonderim: ntfy konu adi bos (Ayarlar)";
            String srv = Ntfy.fromPrefs(p);
            String body = full.length() > 3500
                    ? full.substring(0, 3500) + "\n...(kisaltildi; tamami ekte)"
                    : full;
            String r1 = Ntfy.sendRaw(srv, tp, title, body);
            String r2 = new Ntfy(srv, tp).sendFile(sleepDiagFile(c), fileTitle,
                    "Nobetci uyku tanisi tam rapor (salt okunur)", 3, "text/plain");
            Trace.log(c, "uyku", "tani telefona (" + title + "): ozet=" + r1 + " ek=" + r2);
            boolean ok = r1 != null && r1.startsWith("ok") && r2 != null && r2.startsWith("ok");
            return "telefona gonderim: " + (ok ? "gonderildi" : "hata")
                    + " (ozet: " + r1 + ", ek: " + r2 + ")";
        } catch (Throwable t) {
            return "telefona gonderim: hata " + t.getClass().getSimpleName();
        }
    }

    /**
     * Plan4 Asama 1: ADB shell uzerinden yalnizca salt-okunur tani komutlari
     * calistirir (firmware, BYD servisleri/paketleri, uygulamanin BYDAUTO
     * izinleri). ADB yoksa 'ADB YOK' veya 'ADB TANI: shell=YOK' doner.
     */
    public static String shellDiag(Context c) {
        AdbClient cl = conn(c);
        if (cl == null) {
            return AdbDiagnostics.collect(null).toText() + "\nson baglanti durumu: " + lastAdbStatus;
        }
        AdbDiagnostics.Report r = AdbDiagnostics.collect(cmd -> cl.shellLine(cmd, T));
        return r.toText() + "\nbaglanti: " + cl.host() + ":" + cl.port();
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
