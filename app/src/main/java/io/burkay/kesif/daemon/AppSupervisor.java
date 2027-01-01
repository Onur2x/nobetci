package io.burkay.kesif.daemon;

import java.io.File;

/**
 * BYDMate AppSupervisor.kt'nin Java karsiligi: uygulama sureci olmus veya
 * heartbeat'i bayatlamissa (force-stop / cokme) uygulamayi yeniden baslatir.
 *  - pidof <pkg> bos -> "not running" -> ana aktivite
 *  - surec canli ama beacon > staleTtl -> "service stale (beacon age Ns)"
 *  - beacon yok ve surec canli -> kullanici/sistem durdurmus olabilir: DOKUNMA
 *  - ayni anda en fazla bir deneme / cooldown (varsayilan 60 sn)
 * Hata asla daemon'u oldurmez.
 */
public final class AppSupervisor {

    public static final String REASON_NOT_RUNNING = "not running";

    private long lastRelaunchSec;
    private String lastAction = "";
    private long lastTickMs;
    private int relaunchCount;

    /** pidof ciktisi canli surec gosteriyor mu? */
    public static boolean processAlive(String pidofOutput) {
        if (pidofOutput == null) return false;
        String t = pidofOutput.trim();
        if (t.isEmpty()) return false;
        for (int i = 0; i < t.length(); i++) {
            char ch = t.charAt(i);
            if (ch < '0' || ch > '9') return false;
        }
        return true;
    }

    /**
     * Yeniden baslatma nedeni; gerek yoksa null.
     * pidof <pkg> aracta bos donebiliyor (16 karakterlik paket adi /proc'da 15
     * karaktere kirpiliyor olabilir); bu yuzden TAZE beacon surecin canli oldugunu
     * kanitlar ve relaunch YAPILMAZ. Beacon yalnizca bayatsa veya hic yoksa
     * pidof'a guvenilir.
     */
    public static String relaunchReason(boolean alive, long beaconAgeMs, long staleTtlMs) {
        if (beaconAgeMs >= 0 && staleTtlMs > 0 && beaconAgeMs <= staleTtlMs) return null; // taze beacon: canli
        if (beaconAgeMs >= 0 && staleTtlMs > 0 && beaconAgeMs > staleTtlMs) {
            return "service stale (beacon age " + (beaconAgeMs / 1000L) + "s)";
        }
        if (!alive) return REASON_NOT_RUNNING;
        return null;
    }

    public static boolean cooldownElapsed(long nowSec, long lastSec, long cooldownSec) {
        return lastSec <= 0 || nowSec - lastSec >= Math.max(1L, cooldownSec);
    }

    /**
     * Komut: calisiyorsa dokunma; surec yok/bayat ise uygulamayi ARKA PLANDA
     * baslat. Eskiden burada "am start -n <pkg>/.MainActivity" vardi; her
     * relaunch MainActivity'yi ve ekrani aciyordu. Simdi yalnizca exported
     * DaemonStartReceiver'a yayin gider; aktivite acilmaz.
     */
    public static String activityCommand(String pkg) {
        return "am broadcast -a io.burkay.kesif.action.START_BACKGROUND -n "
                + pkg + "/.DaemonStartReceiver";
    }

    /**
     * Denetim turu (en fazla intervalMs'de bir calisir). Donus: yapilan islem
     * ozeti ("bekliyor" / "yeniden baslatildi: <neden>" / "cooldown").
     */
    public String tick(long nowMs, File beaconFile, long staleTtlMs, long intervalMs,
                       long cooldownMs, String pkg, ShellRunner runner, LogSink log) {
        if (nowMs - lastTickMs < Math.max(1000L, intervalMs)) return "";
        lastTickMs = nowMs;
        try {
            Shell.Out pid = runner.run("pidof " + pkg, 3000);
            boolean alive = processAlive(pid.text);
            long age = AppBeacon.ageMs(beaconFile, nowMs);
            String reason = relaunchReason(alive, age, staleTtlMs);
            if (reason == null) return "";
            long nowSec = nowMs / 1000L;
            if (!cooldownElapsed(nowSec, lastRelaunchSec, cooldownMs / 1000L)) {
                return "cooldown";
            }
            lastRelaunchSec = nowSec;
            relaunchCount++;
            lastAction = reason;
            log.log("relaunch: " + reason + " (pidof=" + pid.text.trim() + " beaconAge=" + age + "ms)");
            Shell.Out st = runner.run(activityCommand(pkg), 6000);
            if (st.code != 0) log.log("relaunch komutu cikis=" + st.code + " cikti=" + firstLine(st.text));
            return "yeniden baslatildi: " + reason;
        } catch (Throwable t) {
            log.log("relaunch denetimi hata: " + t);
            return "";
        }
    }

    public int relaunchCount() {
        return relaunchCount;
    }

    public String lastAction() {
        return lastAction;
    }

    private static String firstLine(String s) {
        if (s == null) return "";
        int i = s.indexOf('\n');
        String l = i >= 0 ? s.substring(0, i) : s;
        return l.length() > 120 ? l.substring(0, 120) : l;
    }

    public interface ShellRunner {
        Shell.Out run(String cmd, long timeoutMs);
    }

    public interface LogSink {
        void log(String msg);
    }
}
