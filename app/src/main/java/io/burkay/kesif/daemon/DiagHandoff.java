package io.burkay.kesif.daemon;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;

/**
 * BYDMate DiagnosticsHandoff.kt'nin Java karsiligi: uygulama kendi dis
 * klasorune "daemon_log.request" birakir; daemon bir sonraki turda log,
 * stderr, life ve state dosyalarinin kuyrugunu "daemon_log.txt" olarak yazar
 * ve istegi siler. Boylece ADB baglantisi olmadan da uygulama daemon
 * tanisini PWA'ya tasiyabilir.
 */
public final class DiagHandoff {

    public static final String REQUEST = "daemon_log.request";
    public static final String OUTPUT = "daemon_log.txt";
    public static final int MAX_CURRENT_BYTES = 200_000;
    /** Ilk kaynak (daemon logu) icin kuyruk: kamera/relaunch hata satirlari gorunsun. */
    public static final int MAX_LOG_BYTES = 32_000;
    /** Diger kaynaklardan alinan kuyruk (err, wakelock, state, life, eski log). */
    public static final int MAX_SOURCE_BYTES = 2_000;
    /** Toplam handoff siniri: ~9-10 ntfy mesaji (3500 baytlik parcalar, 1.3 sn arayla). */
    public static final int MAX_TOTAL_BYTES = 40_000;

    private DiagHandoff() {
    }

    /** Kaynaklardan handoff metnini uretir (dosyaya yazmaz; daemon dlog komutu da kullanir). */
    public static synchronized String build(long nowMs, File... sources) {
        StringBuilder sb = new StringBuilder();
        sb.append("daemon handoff at ").append(nowMs).append('\n');
        if (sources != null) {
            int budget = MAX_TOTAL_BYTES;
            int idx = 0;
            for (File f : sources) {
                if (f == null) continue;
                int perSource = idx == 0 ? MAX_LOG_BYTES : MAX_SOURCE_BYTES;
                idx++;
                String head = "=== " + f.getAbsolutePath() + " ("
                        + (f.isFile() ? f.length() : 0) + " bytes) ===\n";
                int room = budget - head.length();
                if (room < 120) {
                    sb.append("... (tani boyut siniri: diger kaynaklar atlandi)\n");
                    break;
                }
                int cap = Math.min(perSource, room);
                String body = tailText(f, cap);
                sb.append(head);
                if (body == null || body.isEmpty()) sb.append("(yok/bos)\n");
                else sb.append(body).append('\n');
                budget -= head.length() + (body == null ? 0 : body.length()) + 2;
            }
        }
        return sb.toString();
    }

    /** Istek varsa handoff dosyasini yazar; yazdiysa true. Hata asla firlatmaz. */
    public static synchronized boolean serve(File dir, long nowMs, File... sources) {
        if (dir == null) return false;
        try {
            File req = new File(dir, REQUEST);
            if (!req.isFile()) return false;
            if (!dir.isDirectory()) dir.mkdirs();
            byte[] data = build(nowMs, sources).getBytes(StandardCharsets.UTF_8);
            File out = new File(dir, OUTPUT);
            File tmp = new File(dir, OUTPUT + ".tmp");
            if (!writeFile(tmp, data)) {
                writeFile(out, data);
                tmp.delete();
            } else if (!tmp.renameTo(out)) {
                writeFile(out, data);
                tmp.delete();
            }
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            try {
                new File(dir, REQUEST).delete();
            } catch (Throwable ignored) {
            }
        }
    }

    private static boolean writeFile(File f, byte[] data) {
        try {
            java.io.FileOutputStream fos = new java.io.FileOutputStream(f, false);
            try {
                fos.write(data);
                fos.flush();
            } finally {
                fos.close();
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Uygulamanin Trace loglarini (park/log.txt ve log_eski.txt) bulur: once
     * appFilesDir altinda, sonra /storage/* uzerindeki (SD karti UUID'li birim)
     * Android/data/&lt;pkg&gt;/files/kayit/park klasorlerinde arar. Uygulama sureci
     * neden oldu (crash/watchdog/bellek) tani handoff'unda gorunsun diye.
     */
    public static File[] appTraceSources(File appFilesDir, String pkg) {
        File[] out = new File[2];
        try {
            java.util.List<File> dirs = new java.util.ArrayList<File>();
            if (appFilesDir != null) dirs.add(new File(appFilesDir, "kayit/park"));
            if (pkg != null && !pkg.trim().isEmpty()) {
                String p = pkg.trim();
                File storage = new File("/storage");
                File[] roots = storage.listFiles();
                if (roots != null) {
                    for (File r : roots) {
                        if (r == null || !r.isDirectory()) continue;
                        File d = new File(r, "Android/data/" + p + "/files/kayit/park");
                        if (!dirs.contains(d)) dirs.add(d);
                    }
                }
            }
            for (File d : dirs) {
                File log = new File(d, "log.txt");
                if (!log.isFile()) continue;
                out[0] = log;
                File old = new File(d, "log_eski.txt");
                if (old.isFile()) out[1] = old;
                return out;
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** Dosyanin son maxBytes'lik kismi (ilk yarim satir atilir); yoksa null. */
    public static String tailText(File f, int maxBytes) {
        if (f == null || !f.isFile()) return null;
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(f, "r");
            long len = raf.length();
            long start = Math.max(0L, len - Math.max(1, maxBytes));
            raf.seek(start);
            byte[] buf = new byte[(int) (len - start)];
            raf.readFully(buf);
            String s = new String(buf, StandardCharsets.UTF_8);
            if (start > 0) {
                int nl = s.indexOf('\n');
                if (nl >= 0) s = s.substring(nl + 1);
            }
            return s;
        } catch (Throwable t) {
            return null;
        } finally {
            if (raf != null) {
                try {
                    raf.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
