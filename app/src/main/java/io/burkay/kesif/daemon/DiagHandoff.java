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
    /** Her kaynaktan alinan kuyruk: handoff kucuk kalir, ntfy mesajlarina sigar. */
    public static final int MAX_SOURCE_BYTES = 2_000;
    /** Toplam handoff siniri: en fazla ~2 ntfy mesaji (3500 baytlik parcalar). */
    public static final int MAX_TOTAL_BYTES = 6_000;

    private DiagHandoff() {
    }

    /** Istek varsa handoff dosyasini yazar; yazdiysa true. Hata asla firlatmaz. */
    public static boolean serve(File dir, long nowMs, File... sources) {
        if (dir == null) return false;
        try {
            File req = new File(dir, REQUEST);
            if (!req.isFile()) return false;
            if (!dir.isDirectory()) dir.mkdirs();
            StringBuilder sb = new StringBuilder();
            sb.append("daemon handoff at ").append(nowMs).append('\n');
            if (sources != null) {
                int budget = MAX_TOTAL_BYTES;
                for (File f : sources) {
                    if (f == null) continue;
                    String head = "=== " + f.getAbsolutePath() + " ("
                            + (f.isFile() ? f.length() : 0) + " bytes) ===\n";
                    int room = budget - head.length();
                    if (room < 120) {
                        sb.append("... (tani boyut siniri: diger kaynaklar atlandi)\n");
                        break;
                    }
                    int cap = Math.min(MAX_SOURCE_BYTES, room);
                    String body = tailText(f, cap);
                    sb.append(head);
                    if (body == null || body.isEmpty()) sb.append("(yok/bos)\n");
                    else sb.append(body).append('\n');
                    budget -= head.length() + (body == null ? 0 : body.length()) + 2;
                }
            }
            byte[] data = sb.toString().getBytes(StandardCharsets.UTF_8);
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
