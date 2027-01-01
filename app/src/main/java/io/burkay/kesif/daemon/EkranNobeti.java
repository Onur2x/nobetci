package io.burkay.kesif.daemon;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.lang.reflect.Method;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.regex.Pattern;

/**
 * Yoldas "gece nobeti" ekran iscisinin Nöbetçi karsiligi (Faz 1).
 *
 * Bu sinif iki katmandir:
 *  - Saf Java yardimcilar (kira metni, sure karari, parktaKapali karari,
 *    damga yasi, probe JSON, uyari komutu/karari): Android'siz birim test edilir.
 *  - Android tarafi yalniz reflection kullanir (PowerManager/IPowerManager
 *    gizli metotlari ve ServiceManager); bilinmeyen imzalar cagrilmaz, "yok"
 *    olarak raporlanir. Sahte izin/imza yoktur.
 *
 * `nobet/acik=false` iken bu siniftan yalniz probe() cagrilir (bilgi amacli,
 * ekrani acmaz/degistirmez). gorev()/uyariyiAc() Faz 3'te nobet motorundan
 * cagrilacak; Faz 1'de hicbir yerden cagrilmaz.
 *
 * Cihaz testi yapilmadi: NOT_TESTED.
 */
public final class EkranNobeti {

    public static final String LEASE_FILE = "/data/local/tmp/nobetci-ekran.lease";
    public static final String LOCK_FILE = "/data/local/tmp/nobetci-ekran.lock";
    public static final String DARK_STAMP = "/data/local/tmp/nobetci-ekran.karartti";
    public static final String EKRAN_LOG = "/data/local/tmp/nobetci-ekran.log";

    /** Kira bitiminden sonra birakma gecikmesi (12..15 sn araligi). */
    public static final long RELEASE_MARGIN_MS = 13_000L;
    /** Kira/ekran tazeleme araligi. */
    public static final long REFRESH_MS = 500L;
    /** Karartti damgasi bu yastan sonra yenilenir. */
    public static final long STAMP_REFRESH_AGE_MS = 60L * 60_000L;
    /** Karartti damgasi bu yastan sonra acilista silinir. */
    public static final long STAMP_DROP_AGE_MS = 24L * 60L * 60_000L;
    public static final long EKRAN_LOG_MAX = 64L * 1024L;

    public static final String YONTEM_ISIK_AC = "TurnBacklightOn";
    public static final String YONTEM_ISIK_KAPAT = "TurnBacklightOff";
    public static final String YONTEM_UYANDIR = "wakeUp";
    public static final String YONTEM_KILITLI_ISIK = "TurnBacklightOnWithLock";
    public static final String UYANDIRMA_NEDENI = "ACC_ON";
    public static final String WAKE_TAG = "nobetci";

    private static final Pattern HATA = Pattern.compile("(?i)error|exception");
    private static final Pattern HEX32 = Pattern.compile("^[0-9a-f]{32}$");

    private EkranNobeti() {
    }

    // ---------------------------------------------------------------- saf Java

    /** Kira satiri: "pid:bitisElapsedRealtime". */
    public static String leaseLine(long pid, long bitisElapsedMs) {
        return pid + ":" + Math.max(0L, bitisElapsedMs);
    }

    /** Kira satirini cozer; gecersizse null. */
    public static long[] parseLease(String s) {
        if (s == null) return null;
        String t = s.trim();
        int i = t.indexOf(':');
        if (i <= 0 || i != t.lastIndexOf(':') || i == t.length() - 1) return null;
        try {
            long pid = Long.parseLong(t.substring(0, i).trim());
            long bitis = Long.parseLong(t.substring(i + 1).trim());
            if (pid <= 0 || bitis < 0) return null;
            return new long[]{pid, bitis};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Kira suresi doldu mu? (nowElapsed = SystemClock.elapsedRealtime) */
    public static boolean leaseBitti(long bitisElapsedMs, long nowElapsedMs) {
        return bitisElapsedMs <= 0 || nowElapsedMs >= bitisElapsedMs;
    }

    /** Kira gecerli mi: ayristirilabilir ve suresi dolmamis. */
    public static boolean leaseGecerli(String icerik, long nowElapsedMs) {
        long[] l = parseLease(icerik);
        return l != null && !leaseBitti(l[1], nowElapsedMs);
    }

    /** Kira bitiminden sonra ekranin ne zaman birakilacagi (sure + 12..15 sn). */
    public static long releaseDelayMs(long sureMs) {
        return Math.max(0L, sureMs) + RELEASE_MARGIN_MS;
    }

    /**
     * "parkta kapali" karari: BYD guc seviyesi 0 && vites auto mode 1.0 && hiz 0.
     * Degerlerden biri bilinmiyorsa (null) sonuc belirsizdir -> null.
     * Cihazda bu olcumler henuz dogrulanmadi (NOT_TESTED); istisna halinde
     * cagiran son bilinen/guvenli degeri kullanir.
     */
    public static Boolean parktaKapaliKarari(Double gucSeviyesi, Double vitesAutoMode, Double hiz) {
        if (gucSeviyesi == null || vitesAutoMode == null || hiz == null) return null;
        boolean gucKapali = gucSeviyesi == 0.0;
        boolean vitesPark = Math.abs(vitesAutoMode - 1.0) < 1e-9;
        boolean duruyor = Math.abs(hiz) < 1e-9;
        return gucKapali && vitesPark && duruyor;
    }

    /** Karartti damgasi yasi (ms) -> "sil" (>24sa), "yenile" (>1sa), "dokunma". */
    public static String damgaKarari(long yasMs) {
        if (yasMs >= STAMP_DROP_AGE_MS) return "sil";
        if (yasMs >= STAMP_REFRESH_AGE_MS) return "yenile";
        return "dokunma";
    }

    /** probe() JSON'u (elle uretilir; org.json bagimliligi yok). */
    public static String probeJson(boolean isikAc, boolean isikKapat, boolean uyandir,
                                   boolean kilitliIsik, boolean accServis, boolean bydApi,
                                   String servicesSha256, String not) {
        return "{"
                + "\"isikAc\":" + isikAc
                + ",\"isikKapat\":" + isikKapat
                + ",\"pmWakeUp\":" + uyandir
                + ",\"kilitliIsik\":" + kilitliIsik
                + ",\"accServis\":" + accServis
                + ",\"bydApi\":" + bydApi
                + ",\"servicesSha256\":\"" + esc(servicesSha256 == null ? "" : servicesSha256) + "\""
                + ",\"not\":\"" + esc(not == null ? "" : not) + "\""
                + "}";
    }

    /** Uyarı aktivitesini acan am komutu; nobetIs 32 hex degilse null. */
    public static String uyariKomutu(String pkg, String activity, String nobetIs) {
        if (pkg == null || pkg.isEmpty() || activity == null || activity.isEmpty()) return null;
        if (nobetIs == null || !HEX32.matcher(nobetIs).matches()) return null;
        return "/system/bin/am start -n " + pkg + "/" + activity + " --es nobetIs " + nobetIs;
    }

    /** am cikti karari: exit 0, zaman asimi yok ve Error/Exception izi yok. */
    public static boolean uyariBasarili(int code, String text, boolean timeout) {
        if (timeout || code != 0) return false;
        return text == null || !HATA.matcher(text).find();
    }

    // ------------------------------------------------------------- dosya/kira

    public static void writeLease(File leaseFile, long pid, long bitisElapsedMs) {
        writeText(leaseFile, leaseLine(pid, bitisElapsedMs));
    }

    public static long[] readLease(File leaseFile) {
        return parseLease(readText(leaseFile));
    }

    private static void writeText(File f, String s) {
        FileOutputStream out = null;
        try {
            File dir = f.getParentFile();
            if (dir != null && !dir.isDirectory()) dir.mkdirs();
            out = new FileOutputStream(f, false);
            out.write(s.getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
        } finally {
            if (out != null) try {
                out.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static String readText(File f) {
        if (f == null || !f.isFile()) return null;
        InputStream in = null;
        try {
            in = new FileInputStream(f);
            byte[] b = new byte[256];
            int n = in.read(b);
            if (n <= 0) return null;
            return new String(b, 0, n, StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void ekranLog(File logFile, String msg) {
        if (logFile == null) return;
        try {
            if (logFile.isFile() && logFile.length() > EKRAN_LOG_MAX) {
                File old = new File(logFile.getAbsolutePath() + ".1");
                if (old.isFile() && !old.delete()) {
                    // eski kopya silinemezse dosyayi bosaltmadan devam etme
                }
                if (!logFile.renameTo(old)) {
                    // rotasyon yapilamadi; yazmaya devam
                }
            }
            FileOutputStream out = new FileOutputStream(logFile, true);
            try {
                out.write(("[" + System.currentTimeMillis() + "] " + msg + "\n").getBytes(StandardCharsets.UTF_8));
            } finally {
                out.close();
            }
        } catch (Throwable ignored) {
        }
    }

    // ----------------------------------------------------------- Android probe

    /** Ekran yeteneklerini tespit eder (bilgi amacli; ekrani degistirmez). */
    public static String probe(PowerWakeLock.LogSink log) {
        return probe(log, new File("/system/framework/services.jar"));
    }

    static String probe(PowerWakeLock.LogSink log, File servicesJar) {
        String[] adlar = {YONTEM_ISIK_AC, YONTEM_ISIK_KAPAT, YONTEM_UYANDIR, YONTEM_KILITLI_ISIK};
        boolean[] bulunan = new boolean[4];
        String not = "";
        try {
            for (String sinifAdi : new String[]{"android.os.PowerManager", "android.os.IPowerManager"}) {
                try {
                    Class<?> c = Class.forName(sinifAdi);
                    for (Method m : c.getMethods()) {
                        for (int i = 0; i < adlar.length; i++) {
                            if (adlar[i].equals(m.getName())) bulunan[i] = true;
                        }
                    }
                } catch (Throwable t) {
                    not = "sinif yok: " + sinifAdi;
                }
            }
        } catch (Throwable t) {
            not = "PowerManager: " + t.getClass().getSimpleName();
        }
        boolean acc = false;
        try {
            Object b = Class.forName("android.os.ServiceManager")
                    .getMethod("checkService", String.class).invoke(null, "accanimation");
            acc = b != null;
        } catch (Throwable t) {
            if (not.isEmpty()) not = "accanimation: " + t.getClass().getSimpleName();
        }
        String sha = sha256(servicesJar);
        boolean byd = false; // BYD guc/vites/hiz servis adi bilinmiyor; tahmin edilmedi
        String json = probeJson(bulunan[0], bulunan[1], bulunan[2], bulunan[3], acc, byd, sha, not);
        if (log != null) log.log("ekran yetenek: " + json);
        return json;
    }

    static String sha256(File f) {
        if (f == null || !f.isFile()) return "";
        InputStream in = null;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            in = new FileInputStream(f);
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) md.update(b, 0, n);
            byte[] d = md.digest();
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte x : d) sb.append(Character.forDigit((x >> 4) & 0xf, 16)).append(Character.forDigit(x & 0xf, 16));
            return sb.toString();
        } catch (Throwable t) {
            return "";
        } finally {
            if (in != null) try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    // ------------------------------------------------------- ekran ac/kapat (reflection)

    private static Object powerBinder() {
        try {
            Object binder = Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String.class).invoke(null, "power");
            if (binder == null) return null;
            return Class.forName("android.os.IPowerManager$Stub")
                    .getMethod("asInterface", Class.forName("android.os.IBinder")).invoke(null, binder);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Method method(Object iface, String name, Class<?>... params) {
        try {
            return iface.getClass().getMethod(name, params);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Dogrulanmis imzalarla isigi acar; en az bir cagri hatasiz donduyse true. */
    static boolean ekranAc(PowerWakeLock.LogSink log, long uptimeMs) {
        Object p = powerBinder();
        if (p == null) {
            if (log != null) log.log("ekran ac: IPowerManager yok");
            return false;
        }
        boolean ok = false;
        try {
            Method m = method(p, YONTEM_ISIK_AC, long.class);
            if (m != null) {
                m.invoke(p, uptimeMs);
                ok = true;
            } else if (log != null) {
                log.log("ekran ac: " + YONTEM_ISIK_AC + "(long) yok");
            }
        } catch (Throwable t) {
            if (log != null) log.log("ekran ac: " + YONTEM_ISIK_AC + " hata " + t.getClass().getSimpleName());
        }
        try {
            Method m = method(p, YONTEM_UYANDIR, long.class, String.class, String.class);
            if (m != null) {
                m.invoke(p, uptimeMs, UYANDIRMA_NEDENI, WAKE_TAG);
                ok = true;
            } else if (log != null) {
                log.log("ekran ac: " + YONTEM_UYANDIR + "(long,String,String) yok");
            }
        } catch (Throwable t) {
            if (log != null) log.log("ekran ac: " + YONTEM_UYANDIR + " hata " + t.getClass().getSimpleName());
        }
        try {
            Method m = method(p, YONTEM_KILITLI_ISIK, int.class, String.class);
            if (m != null) {
                m.invoke(p, 0, WAKE_TAG);
                ok = true;
            }
        } catch (Throwable t) {
            if (log != null) log.log("ekran ac: " + YONTEM_KILITLI_ISIK + " hata " + t.getClass().getSimpleName());
        }
        return ok;
    }

    static boolean ekranKapat(PowerWakeLock.LogSink log) {
        Object p = powerBinder();
        if (p == null) return false;
        try {
            Method m = method(p, YONTEM_ISIK_KAPAT);
            if (m != null) {
                m.invoke(p);
                return true;
            }
            if (log != null) log.log("ekran kapat: " + YONTEM_ISIK_KAPAT + "() yok");
        } catch (Throwable t) {
            if (log != null) log.log("ekran kapat hata " + t.getClass().getSimpleName());
        }
        return false;
    }

    // ----------------------------------------------------------------- gorev

    /**
     * Ekran gorevi: kilidi alir, isigi acar, kirayi yazar ve 500 ms'de bir
     * tazeler; (sure + 13 sn) sonra ekrani kapatir, damgayi yazar, kirayi
     * siler. Faz 1'de cagrilmaz (nobet/acik=false). NOT_TESTED.
     */
    public static boolean gorev(PowerWakeLock.LogSink log, long pid, String kimlik,
                                long sureMs, long nowUptimeMs, File leaseFile,
                                File lockFile, File stampFile, File logFile) {
        RandomAccessFile raf = null;
        FileChannel ch = null;
        FileLock lock = null;
        boolean basladi = false;
        try {
            File dir = lockFile.getParentFile();
            if (dir != null && !dir.isDirectory()) dir.mkdirs();
            raf = new RandomAccessFile(lockFile, "rw");
            ch = raf.getChannel();
            lock = ch.tryLock();
            if (lock == null) {
                ekranLog(logFile, "gorev reddedildi: kilit baska surecte (" + kimlik + ")");
                return false;
            }
            long[] eski = readLease(leaseFile);
            if (eski != null && !leaseBitti(eski[1], nowUptimeMs)) {
                ekranLog(logFile, "gorev reddedildi: gecerli kira var pid=" + eski[0]
                        + " kalan=" + ((eski[1] - nowUptimeMs) / 1000L) + "sn");
                return false;
            }
            long bitis = nowUptimeMs + Math.max(0L, sureMs);
            boolean acildi = ekranAc(log, nowUptimeMs);
            writeLease(leaseFile, pid, bitis);
            ekranLog(logFile, "gorev basladi kimlik=" + kimlik + " pid=" + pid
                    + " sure=" + (sureMs / 1000L) + "sn isik=" + (acildi ? "acildi" : "yok"));
            if (log != null) log.log("ekran gorevi: kimlik=" + kimlik + " sure=" + (sureMs / 1000L)
                    + "sn isik=" + (acildi ? "acildi" : "yok"));
            final long bitisF = bitis;
            final long birakma = bitis + RELEASE_MARGIN_MS;
            final File leaseF = leaseFile;
            final File stampF = stampFile;
            final File logF = logFile;
            final long pidF = pid;
            final FileLock lockF = lock;
            final FileChannel chF = ch;
            final RandomAccessFile rafF = raf;
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    long sonYaz = 0L;
                    try {
                        while (!Thread.currentThread().isInterrupted()) {
                            long now = uptimeMsSafe();
                            if (now >= birakma || now <= 0L) break;
                            if (now - sonYaz >= REFRESH_MS) {
                                writeLease(leaseF, pidF, bitisF);
                                sonYaz = now;
                            }
                            Thread.sleep(Math.max(50L, REFRESH_MS / 2));
                        }
                    } catch (InterruptedException ignored) {
                    } catch (Throwable t2) {
                        ekranLog(logF, "tazeleme hata " + t2.getClass().getSimpleName());
                    }
                    boolean kapandi = ekranKapat(null);
                    writeText(stampF, String.valueOf(System.currentTimeMillis()));
                    try {
                        if (leaseF.isFile()) leaseF.delete();
                    } catch (Throwable ignored) {
                    }
                    ekranLog(logF, "gorev bitti kimlik=" + kimlik + " isik=" + (kapandi ? "kapandi" : "yok"));
                    kiraKapat(lockF, chF, rafF);
                }
            }, "nobetci-ekran");
            t.setDaemon(true);
            t.start();
            basladi = true;
            return true;
        } catch (Throwable t) {
            ekranLog(logFile, "gorev hata " + t.getClass().getSimpleName() + ": " + clip(t.getMessage(), 160));
            return false;
        } finally {
            if (!basladi) kiraKapat(lock, ch, raf);
        }
    }

    private static void kiraKapat(FileLock lock, FileChannel ch, RandomAccessFile raf) {
        if (lock != null) try {
            lock.release();
        } catch (Throwable ignored) {
        }
        if (ch != null) try {
            ch.close();
        } catch (Throwable ignored) {
        }
        if (raf != null) try {
            raf.close();
        } catch (Throwable ignored) {
        }
    }

    private static long uptimeMsSafe() {
        try {
            Object v = Class.forName("android.os.SystemClock").getMethod("uptimeMillis").invoke(null);
            return v instanceof Long ? (Long) v : 0L;
        } catch (Throwable t) {
            return 0L;
        }
    }

    private static String esc(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') sb.append('\\').append(c);
            else if (c == '\n') sb.append("\\n");
            else if (c == '\r') sb.append("\\r");
            else if (c < 0x20) sb.append(' ');
            else sb.append(c);
        }
        return sb.toString();
    }

    private static String clip(String s, int n) {
        if (s == null) return "";
        String t = s.replace('\n', ' ').replace('\r', ' ');
        return t.length() <= n ? t : t.substring(0, n);
    }
}
