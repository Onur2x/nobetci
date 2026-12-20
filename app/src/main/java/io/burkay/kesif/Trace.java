package io.burkay.kesif;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Sistem olaylarini (ekran, watchdog, akis hatalari) park/log.txt dosyasina yazar.
 * TANI komutu bu dosyanin sonunu gonderdigi icin arac kapanirken ne oldugu
 * sonraki acilista gorulebilir.
 */
final class Trace {

    private static final Object LOCK = new Object();

    private Trace() {
    }

    static void log(Context c, String tag, String msg) {
        if (c == null) return;
        try {
            synchronized (LOCK) {
                File dir = Store.sub(c, "park");
                File f = new File(dir, "log.txt");
                if (f.length() > 256 * 1024) {
                    // Eski logu silmek yerine log_eski.txt'ye tasi; arac kapanma
                    // anindaki kayit yeni dosya dolmadan once kaybolmasin.
                    File old = new File(dir, "log_eski.txt");
                    if (old.exists()) old.delete();
                    if (!f.renameTo(old)) f.delete();
                }
                FileOutputStream fos = new FileOutputStream(f, true);
                String line = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date())
                        + "  [" + tag + "] " + msg + "\n";
                fos.write(line.getBytes("UTF-8"));
                fos.close();
            }
        } catch (Throwable ignored) {
        }
        try {
            Log.d("Nobetci/" + tag, msg);
        } catch (Throwable ignored) {
        }
    }
}
