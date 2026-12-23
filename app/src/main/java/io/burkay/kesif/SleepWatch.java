package io.burkay.kesif;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;

import java.io.File;
import java.io.FileInputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Arac kilitlendikten sonra uygulamanin neden sustugunu uygulama icinden ayirt eder:
 *  - SUSPEND: uygulama ayni surecte uyanir; elapsedRealtime() ile uptimeMillis() arasindaki
 *    fark (derin uyku) buyur. Head unit RAM'e askiya alinmis, surec oldurulmemis.
 *  - REBOOT: /proc/sys/kernel/random/boot_id degismis. Head unit gucu kesilip yeniden acilmis.
 *  - OLDUURULDU / YENIDEN BASLADI: ayni acilista surec yeniden olusmus; son canli tur ile
 *    yeni surec baslangici arasindaki fark kadar bosluk var.
 *
 * Her durumda park/log.txt'ye ve events.log'a yazilir; ntfy'ye "UYKU" baslikli mesaj
 * gonderilir ve hemen bir DURUM yayinlanir. Boylece telefon, arac uyanir uyanmaz ne
 * oldugunu gorur. Hicbir ayari degistirmez.
 */
public final class SleepWatch {

    private static final String P = "ayar";
    private static final long TICK_MS = 5000L;
    /** En az bu kadar (ms) derin uyku gercek bir suspend sayilir (kucuk gecikmeleri sayma). */
    static final long MIN_GAP_MS = 15000L;
    /** Surec yeniden basladi sayilmasi icin son canli turdan en az bu kadar (ms) gecmeli. */
    static final long MIN_PROC_GAP_MS = 60000L;

    private static volatile boolean started = false;

    private SleepWatch() {
    }

    /** KeepAliveService baslarken cagirir; bir kez calisir. */
    public static void start(Context c) {
        if (c == null || started) return;
        started = true;
        final Context app = c.getApplicationContext();
        Thread t = new Thread(() -> {
            try {
                onProcessStart(app);
                checkBoot(app);
                // Ilk tur yalnizca taban degerleri kaydeder: onceki surec uyku
                // sirasinda olduyse aradaki fark "ayni surecte uyandi" diye
                // yanlis raporlanmasin (onProcessStart zaten surec kaydini yazar).
                tick(app, true);
                while (!Thread.currentThread().isInterrupted()) {
                    try {
                        Thread.sleep(TICK_MS);
                    } catch (InterruptedException e) {
                        return;
                    }
                    tick(app, false);
                }
            } catch (Throwable ignored) {
            }
        }, "sleep-watch");
        t.setDaemon(true);
        t.start();
    }

    /** Derin uyku suresi (ms): elapsedRealtime suspend'i sayar, uptimeMillis saymaz. */
    public static long deepSleepMs() {
        try {
            return Math.max(0L, SystemClock.elapsedRealtime() - SystemClock.uptimeMillis());
        } catch (Throwable t) {
            return 0L;
        }
    }

    /** Her 5 sn: derin uyku farki olustuysa suspend kaydi cikarir. */
    static void tick(Context c, boolean first) {
        try {
            SharedPreferences pr = c.getSharedPreferences(P, Context.MODE_PRIVATE);
            long ds = deepSleepMs();
            long up = SystemClock.uptimeMillis();
            long el = SystemClock.elapsedRealtime();
            long prev = pr.getLong("sleep_ds_prev", -1L);
            pr.edit().putLong("sleep_ds_prev", ds).putLong("alive_up", up)
                    .putLong("alive_el", el).apply();
            if (prev < 0 || first) return;
            long gap = SleepDiag.gapMs(prev, ds, MIN_GAP_MS);
            if (gap <= 0) return;
            long gapSec = gap / 1000;
            long now = System.currentTimeMillis();
            int cnt = pr.getInt("sleep_cnt", 0) + 1;
            pr.edit().putInt("sleep_cnt", cnt)
                    .putLong("sleep_last_gap_s", gapSec)
                    .putLong("sleep_last_wake_ms", now).apply();
            String when = new SimpleDateFormat("dd.MM HH:mm:ss", Locale.US).format(new Date(now));
            String msg = "Araç uykudan uyandı (" + when + "). Derin uyku: " + SleepDiag.fmtDur(gapSec)
                    + ", toplam: " + SleepDiag.fmtDur(ds / 1000)
                    + ", uyku sayısı: " + cnt
                    + ". Uygulama aynı süreçte uyandı (suspended; öldürülmedi).";
            Trace.log(c, "uyku", msg);
            Diag.event(c, "uyku", "info", "WAKE", "gap=" + gapSec + "sn toplam=" + (ds / 1000) + "sn");
            send(c, "UYKU", msg);
            ControlLoop.sendStatusAsync(c);
        } catch (Throwable ignored) {
        }
    }

    /** boot_id degismis mi? Degistiyse reboot/guc kesme kaydi cikarir. */
    static void checkBoot(Context c) {
        try {
            SharedPreferences pr = c.getSharedPreferences(P, Context.MODE_PRIVATE);
            String id = readBootId();
            if (id.isEmpty()) return;
            String prev = pr.getString("boot_id", "");
            if (!prev.isEmpty() && !prev.equals(id)) {
                long now = System.currentTimeMillis();
                int cnt = pr.getInt("boot_cnt", 0) + 1;
                pr.edit().putInt("boot_cnt", cnt).putLong("boot_last_ms", now)
                        .putString("boot_prev_id", prev).apply();
                String when = new SimpleDateFormat("dd.MM HH:mm:ss", Locale.US).format(new Date(now));
                String msg = "Araç yeniden başladı (" + when + "): head unit reboot / güç kesme (carpower) olabilir. "
                        + "Önceki boot " + shortId(prev) + ", yeni " + shortId(id) + ".";
                Trace.log(c, "uyku", msg);
                Diag.event(c, "uyku", "warn", "REBOOT", "boot_id degisti");
                send(c, "UYKU", msg);
            }
            pr.edit().putString("boot_id", id).apply();
        } catch (Throwable ignored) {
        }
    }

    /** Surec baslarken: ayni acilista son canli turdan uzun bosluk varsa surec yeniden baslamis demektir. */
    static void onProcessStart(Context c) {
        try {
            SharedPreferences pr = c.getSharedPreferences(P, Context.MODE_PRIVATE);
            long nowUp = SystemClock.uptimeMillis();
            long nowEl = SystemClock.elapsedRealtime();
            long lastAlive = pr.getLong("alive_up", -1L);
            long lastEl = pr.getLong("alive_el", -1L);
            String curBoot = readBootId();
            String storedBoot = pr.getString("boot_id", "");
            pr.edit().putLong("alive_up", nowUp).putLong("alive_el", nowEl).apply();
            long gap = (lastEl > 0 && nowEl > lastEl) ? (nowEl - lastEl)
                    : (lastAlive > 0 && nowUp > lastAlive ? (nowUp - lastAlive) : -1L);
            if (gap < 0 || gap < MIN_PROC_GAP_MS) return;
            if (!storedBoot.isEmpty() && !curBoot.isEmpty() && !storedBoot.equals(curBoot)) return; // reboot: checkBoot yazar
            long gapSec = gap / 1000;
            // elapsedRealtime uykuyu da sayar; uptimeMillis saymaz. Ikisinin farki
            // (kabaca) surec yokken cihazin derin uykuda gecirdigi suredir.
            long awakeMs = (lastAlive > 0 && nowUp > lastAlive) ? (nowUp - lastAlive) : 0L;
            long dsSec = Math.max(0L, (gap - awakeMs) / 1000);
            long now = System.currentTimeMillis();
            int cnt = pr.getInt("proc_restart_cnt", 0) + 1;
            pr.edit().putInt("proc_restart_cnt", cnt).putLong("proc_gap_s", gapSec)
                    .putLong("proc_ds_s", dsSec).putLong("proc_restart_ms", now).apply();
            String when = new SimpleDateFormat("dd.MM HH:mm:ss", Locale.US).format(new Date(now));
            String msg = "Uygulama süreci yeniden başladı (" + when + "): önceki süreç " + SleepDiag.fmtDur(gapSec)
                    + " önce çalışıyordu" + (dsSec >= 15 ? " (bunun " + SleepDiag.fmtDur(dsSec) + " kadarı derin uyku)" : "")
                    + "; cihaz aynı açılışta (reboot yok). Sistem uygulamayı durdurmuş ya da "
                    + "uyku sırasında öldürmüş olabilir (Auto-start / pil).";
            Trace.log(c, "uyku", msg);
            Diag.event(c, "uyku", "warn", "PROC_RESTART", "gap=" + gapSec + "sn uyku=" + dsSec + "sn");
            send(c, "UYKU", msg);
        } catch (Throwable ignored) {
        }
    }

    /** TANI / Uyku tanisi raporu icin tek satir ozet. */
    public static String summary(Context c) {
        try {
            SharedPreferences pr = c.getSharedPreferences(P, Context.MODE_PRIVATE);
            long ds = deepSleepMs() / 1000;
            int cnt = pr.getInt("sleep_cnt", 0);
            long gap = pr.getLong("sleep_last_gap_s", 0);
            long wakeMs = pr.getLong("sleep_last_wake_ms", 0);
            long wakeAgo = wakeMs > 0 ? Math.max(0L, (System.currentTimeMillis() - wakeMs) / 1000) : -1;
            String son = cnt > 0
                    ? SleepDiag.fmtDur(gap) + (wakeAgo >= 0 ? " (" + SleepDiag.fmtDur(wakeAgo) + " once uyandi)" : "")
                    : "yok";
            return "derinUyku=" + SleepDiag.fmtDur(ds)
                    + " uykuSayisi=" + cnt
                    + " sonUyku=" + son
                    + " rebootSayisi=" + pr.getInt("boot_cnt", 0)
                    + " surecYeniden=" + pr.getInt("proc_restart_cnt", 0)
                    + (pr.getInt("proc_restart_cnt", 0) > 0 ? " (son bosluk " + SleepDiag.fmtDur(pr.getLong("proc_gap_s", 0)) + ")" : "");
        } catch (Throwable t) {
            return "uyku bilgisi okunamadi";
        }
    }

    static String readBootId() {
        FileInputStream in = null;
        try {
            File f = new File("/proc/sys/kernel/random/boot_id");
            if (!f.canRead()) return "";
            in = new FileInputStream(f);
            byte[] b = new byte[80];
            int n = in.read(b);
            if (n <= 0) return "";
            return new String(b, 0, n, "UTF-8").trim();
        } catch (Throwable t) {
            return "";
        } finally {
            try {
                if (in != null) in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static String shortId(String id) {
        if (id == null) return "?";
        String s = id.trim();
        return s.length() > 8 ? s.substring(0, 8) : s;
    }

    private static void send(Context c, String title, String msg) {
        try {
            SharedPreferences pr = c.getSharedPreferences(P, Context.MODE_PRIVATE);
            String topic = pr.getString("ntfy_topic", Ntfy.DEFAULT_TOPIC);
            if (topic == null || topic.trim().isEmpty()) return;
            final String srv = Ntfy.fromPrefs(pr);
            final String tp = topic;
            Thread t = new Thread(() -> {
                try {
                    Ntfy.sendRaw(srv, tp, title, msg);
                } catch (Throwable ignored) {
                }
            }, "sleep-send");
            t.setDaemon(true);
            t.start();
        } catch (Throwable ignored) {
        }
    }
}
