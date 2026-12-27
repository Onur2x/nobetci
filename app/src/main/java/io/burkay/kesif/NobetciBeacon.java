package io.burkay.kesif;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Uygulama canli sinyali (BYDMate TrackingService.writeAppAliveHeartbeat karsiligi).
 *
 * Uygulama sureci ayakta oldugu surece external files dizinindeki
 * "nobetci_heartbeat" dosyasina 1 sn'de bir epoch ms yazar. Shell daemon bu
 * dosyanin yasina bakarak kamerayi/hareketi uygulamaya birakir (ayni kamerayi
 * iki surec acmaz) veya uygulama force-stop olunca (dosya bayatlar) devralir.
 * Beacon yazilamiyorsa daemon tarafi "yok" sayar ve devralir; bu guvenlidir.
 */
public final class NobetciBeacon {

    public static final String FILE_NAME = "nobetci_heartbeat";
    private static volatile boolean started = false;

    private NobetciBeacon() {
    }

    public static File file(Context c) {
        File d = c.getExternalFilesDir(null);
        return d == null ? null : new File(d, FILE_NAME);
    }

    /** Uygulama sureci baslarken bir kez cagrilir; kalan surede 1 sn'de bir yazar. */
    public static synchronized void start(final Context c) {
        if (started || c == null) return;
        started = true;
        final Context app = c.getApplicationContext();
        Thread t = new Thread(() -> {
            while (true) {
                try {
                    writeNow(app);
                } catch (Throwable ignored) {
                }
                try {
                    Thread.sleep(1000L);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "nobetci-beacon");
        t.setDaemon(true);
        t.start();
    }

    /** Atomik yazim (tmp + rename): daemon yarim sayi okumasin. */
    public static boolean writeNow(Context c) {
        File f = file(c);
        if (f == null) return false;
        try {
            File d = f.getParentFile();
            if (d != null && !d.isDirectory()) d.mkdirs();
            File tmp = new File(d, f.getName() + ".tmp");
            String s = String.valueOf(System.currentTimeMillis());
            FileOutputStream fos = new FileOutputStream(tmp, false);
            try {
                fos.write(s.getBytes(StandardCharsets.UTF_8));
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
}
