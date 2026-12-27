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
import java.util.Date;
import java.util.Locale;

/**
 * Nobetci shell UID daemon (Asama 1: yasam testi, wake lock YOK).
 *
 * ADB shell uzerinden APK icindeki bu sinif app_process ile calistirilir:
 *   CLASSPATH=<apk> app_process /system/bin --nice-name=nobetci_shell_daemon \
 *       io.burkay.kesif.daemon.NobetciDaemon
 *
 * Amac: uygulama paketinden (UID) bagimsiz yasamak; BYD uygulamayi force-stop etse
 * ve ADB baglantisi kopsa bile surecin devam ettigini kanitlamak. Bu asamada
 * yalnizca 5 saniyede bir heartbeat sayaci, durum dosyasi, log siniri, tek kopya
 * kilidi ve kontrollu durdurma (SIGTERM veya nobetci_daemon.stop dosyasi) vardir.
 * Kamera, internet, guc Binder cagrisi yoktur.
 *
 * Saf Java'dir (android.* kullanmaz); boylece hem app_process icinde hem de
 * masaustu JVM'de (--dir/--pid ile) calisip test edilebilir.
 */
public final class NobetciDaemon {

    public static final String VERSION = "1";
    public static final String NAME = "nobetci_shell_daemon";
    public static final long HEARTBEAT_MS = 5000L;
    public static final long MAX_LOG_BYTES = 512L * 1024L;
    /** Kac heartbeat'te bir log boyutu denetlenir (120 * 5 sn = 10 dk). */
    static final int ROTATE_EVERY = 120;

    private static final String DEFAULT_DIR = "/data/local/tmp";

    private final File dir;
    private final File logFile;
    private final File logOld;
    private final File pidFile;
    private final File stateFile;
    private final File stopFile;
    private final String pid;
    private final String uid;
    private final String procName;
    private final String wrapperPid;
    private final long startedMs;
    private PrintWriter out;
    private long beats;
    private volatile boolean stop;

    private NobetciDaemon(String dirPath, String pidOverride, String uidOverride,
                          String nameOverride, String wrapperPidOverride) {
        this.dir = new File(dirPath == null || dirPath.isEmpty() ? DEFAULT_DIR : dirPath);
        this.logFile = new File(dir, "nobetci_daemon.log");
        this.logOld = new File(dir, "nobetci_daemon.log.1");
        this.pidFile = new File(dir, "nobetci_daemon.pid");
        this.stateFile = new File(dir, "nobetci_daemon.state");
        this.stopFile = new File(dir, "nobetci_daemon.stop");
        this.pid = pidOverride != null ? pidOverride : selfPid();
        this.uid = uidOverride != null ? uidOverride : selfUid();
        this.procName = nameOverride != null ? nameOverride : selfName();
        this.wrapperPid = wrapperPidOverride != null ? wrapperPidOverride : "";
        this.startedMs = System.currentTimeMillis();
    }

    public static void main(String[] args) {
        String dirPath = null;
        String pidArg = null;
        String uidArg = null;
        String nameArg = null;
        String wrapperArg = null;
        if (args != null) {
            for (String a : args) {
                if (a == null) continue;
                if (a.startsWith("--dir=")) dirPath = a.substring(6);
                else if (a.startsWith("--pid=")) pidArg = a.substring(6);
                else if (a.startsWith("--uid=")) uidArg = a.substring(6);
                else if (a.startsWith("--name=")) nameArg = a.substring(7);
                else if (a.startsWith("--wrapper=")) wrapperArg = a.substring(10);
            }
        }
        NobetciDaemon d = new NobetciDaemon(dirPath, pidArg, uidArg, nameArg, wrapperArg);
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
        } catch (Throwable t) {
            System.err.println("baslatma hatasi: " + t);
            return 3;
        }
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            stop = true;
            logLine("kapaniyor (sinyal/sistem): pid=" + pid);
            cleanup();
        }, "nobetci-shutdown"));

        logLine("BASLADI pid=" + pid + " uid=" + uid + " ad=" + procName
                + " ver=" + VERSION + " wrapper=" + (wrapperPid.isEmpty() ? "-" : wrapperPid)
                + " baslangic=" + iso(startedMs));
        writeState(0, System.currentTimeMillis());

        while (!stop) {
            try {
                Thread.sleep(HEARTBEAT_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            if (stop) break;
            // Kontrollu durdurma: nobetci_daemon.stop dosyasi.
            if (stopFile.exists()) {
                logLine("kapaniyor (stop dosyasi): pid=" + pid);
                break;
            }
            beats++;
            long now = System.currentTimeMillis();
            try {
                writeState(beats, now);
                logLine("hb n=" + beats + " pid=" + pid + " uid=" + uid
                        + " up=" + ((now - startedMs) / 1000L) + "s ver=" + VERSION);
                if (beats % ROTATE_EVERY == 0) rotateIfNeeded();
            } catch (Throwable t) {
                // Tek heartbeat hatasi sureci oldurmesin.
                System.err.println("hb hata: " + t);
            }
        }
        cleanup();
        return 0;
    }

    private void cleanup() {
        try {
            String cur = readTrim(pidFile);
            if (cur == null || cur.isEmpty() || cur.equals(pid)) pidFile.delete();
        } catch (Throwable ignored) {
        }
        // STATE bilincli olarak silinmez: son heartbeat/olum kaniti korunur.
        closeLog();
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

    private void writeState(long hb, long now) {
        try {
            AtomicFiles.write(stateFile, stateText(pid, uid, VERSION, hb, now, startedMs, wrapperPid));
        } catch (Throwable ignored) {
        }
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
            File tmp = new File(target.getParentFile(), target.getName() + ".tmp");
            FileOutputStream fos = new FileOutputStream(tmp, false);
            try {
                fos.write(content.getBytes(StandardCharsets.UTF_8));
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
                        raf.write(content.getBytes(StandardCharsets.UTF_8));
                    } finally {
                        raf.close();
                    }
                    tmp.delete();
                }
            }
        }
    }
}
