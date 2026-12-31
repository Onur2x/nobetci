package io.burkay.kesif;

import android.app.ActivityManager;
import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Kullanici uygulamayi son kullanicilardan kaydirarak kapatinca yazilan sinyal.
 *
 * Eski davranis: uygulama her yoldan kendini geri getiriyordu (onTaskRemoved
 * restart, 5 sn alarm, 2 dk watchdog, JobScheduler, ayri surecte adb bekcisi
 * MainActivity'yi acma, daemon supervisor am start). Kullanici uygulamayi
 * kapatsa bile pencere tekrar tekrar aciliyordu ve shell daemon kamerayi
 * devralamiyordu (beacon hep taze).
 *
 * Yeni davranis: shell daemon canliyken (nobetci_daemon.hb taze) uygulama
 * kapatilirsa "kullanici kapatti" isareti yazilir; uygulama servisleri,
 * watchdog ve daemon supervisor relaunch YAPMAZ. Daemon kamerayi/hareketi
 * devralir. Kullanici uygulamayi yeniden acinca (MainActivity) isaret silinir.
 * Daemon canli degilse eski davranis korunur (uygulama izlemeyi birakmaz).
 */
public final class UserClose {

    /** App external files dizinindeki isaret (daemon da ayni yolu okur). */
    public static final String FILE_NAME = "nobetci_user_closed";
    /** Daemon'un her turda (<=5 sn) tazeledigi canlilik dosyasi. */
    public static final String DAEMON_HB_FILE = "nobetci_daemon.hb";
    public static final long DAEMON_FRESH_MS = 30000L;
    private static final String PREF = "user_closed";

    private UserClose() {
    }

    public static File marker(Context c) {
        File d = c == null ? null : c.getExternalFilesDir(null);
        return d == null ? null : new File(d, FILE_NAME);
    }

    public static File daemonHb(Context c) {
        File d = c == null ? null : c.getExternalFilesDir(null);
        return d == null ? null : new File(d, DAEMON_HB_FILE);
    }

    /** Daemon heartbeat dosyasinin yasi (ms) taze mi? (kucuk saat kaymasi tolere edilir) */
    public static boolean freshAge(long ageMs) {
        return ageMs >= -5000L && ageMs <= DAEMON_FRESH_MS;
    }

    /** Shell daemon canli mi? (heartbeat dosyasi taze ise) */
    public static boolean daemonAlive(Context c) {
        try {
            File f = daemonHb(c);
            if (f == null || !f.isFile()) return false;
            long age = System.currentTimeMillis() - f.lastModified();
            return freshAge(age);
        } catch (Throwable t) {
            return false;
        }
    }

    /** onTaskRemoved: daemon canliysa kapatma isaretini koyar ve true doner. */
    public static boolean handleTaskRemoved(Context c) {
        if (c == null) return false;
        if (!daemonAlive(c)) return false;
        mark(c);
        return true;
    }

    /**
     * Ana aktivite on plana gelince (onResume) cagrilir: "kullanici az once
     * uygulamayi gordu" zaman damgasi. DiLink bazi surumlerde kaydirarak
     * kapatmada onTaskRemoved gelmiyor; bu damga + bos gorev yigini geri
     * baslatma alarminda kaydirma tespiti icin kullanilir.
     */
    public static void noteVisible(Context c) {
        try {
            SharedPreferences p = c.getSharedPreferences("ayar", Context.MODE_PRIVATE);
            p.edit().putLong("ui_visible_ms", System.currentTimeMillis()).apply();
        } catch (Throwable ignored) {
        }
    }

    /** Uygulamanin recents'te gorevi var mi? Bilinmiyorsa true (yanlis isaret yok). */
    public static boolean hasAppTask(Context c) {
        try {
            ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return true;
            List<ActivityManager.AppTask> tasks = am.getAppTasks();
            return tasks != null && !tasks.isEmpty();
        } catch (Throwable t) {
            return true;
        }
    }

    /**
     * Kaydirarak kapatma tespiti (onTaskRemoved gelmediginde yedek): daemon
     * canli + son 30 dk icinde on plana gelmis + gorev yigini bos ise isaret koy.
     * Alarm/Job/ADB bekcisi yollarindan cagrilir; boot'ta cagrilmaz.
     */
    public static boolean markIfTaskGone(Context c) {
        if (c == null) return false;
        if (isClosed(c)) return true;
        try {
            if (!daemonAlive(c)) return false;
            long vis = c.getSharedPreferences("ayar", Context.MODE_PRIVATE).getLong("ui_visible_ms", 0L);
            long now = System.currentTimeMillis();
            if (vis <= 0L || now - vis > 30L * 60_000L) return false;
            if (hasAppTask(c)) return false;
            mark(c);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public static void mark(Context c) {
        if (c == null) return;
        try {
            File f = marker(c);
            if (f != null) {
                File d = f.getParentFile();
                if (d != null && !d.isDirectory()) d.mkdirs();
                File tmp = new File(d, f.getName() + ".tmp");
                FileOutputStream fos = new FileOutputStream(tmp, false);
                try {
                    fos.write(String.valueOf(System.currentTimeMillis()).getBytes(StandardCharsets.UTF_8));
                    fos.flush();
                } finally {
                    fos.close();
                }
                if (!tmp.renameTo(f)) {
                    f.delete();
                    tmp.renameTo(f);
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            SharedPreferences p = c.getSharedPreferences("ayar", Context.MODE_PRIVATE);
            p.edit().putBoolean(PREF, true).putLong(PREF + "_ms", System.currentTimeMillis()).apply();
        } catch (Throwable ignored) {
        }
    }

    public static void clear(Context c) {
        if (c == null) return;
        try {
            File f = marker(c);
            if (f != null) {
                File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
                if (f.exists()) f.delete();
                if (tmp.exists()) tmp.delete();
            }
        } catch (Throwable ignored) {
        }
        try {
            SharedPreferences p = c.getSharedPreferences("ayar", Context.MODE_PRIVATE);
            if (p.getBoolean(PREF, false)) {
                p.edit().putBoolean(PREF, false).putLong(PREF + "_ms", 0L).apply();
            }
        } catch (Throwable ignored) {
        }
    }

    /** Boot/guncelleme: kapatma isareti ve gorunurluk damgasi gecersiz. */
    public static void clearForBoot(Context c) {
        clear(c);
        try {
            c.getSharedPreferences("ayar", Context.MODE_PRIVATE).edit().putLong("ui_visible_ms", 0L).apply();
        } catch (Throwable ignored) {
        }
    }

    public static boolean isClosed(Context c) {
        if (c == null) return false;
        try {
            File f = marker(c);
            if (f != null && f.isFile()) return true;
        } catch (Throwable ignored) {
        }
        try {
            return c.getSharedPreferences("ayar", Context.MODE_PRIVATE).getBoolean(PREF, false);
        } catch (Throwable t) {
            return false;
        }
    }
}
