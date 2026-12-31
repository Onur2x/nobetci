package io.burkay.kesif.daemon;

/**
 * Launcher `nobetci_daemon.sh status` ciktisi icin saf Java ayristiricilar.
 *
 * Status ciktisi soyle baslar:  alive=1|0  + daemon state dosyasi (pid=, hb=,
 * epoch=, ...) + wrapper/life alanlari (last_hb_epoch=, last_ver=, ...).
 * PID var olabilir ama surec uyku sirasinda donmus (heartbeat ilerlemiyor)
 * olabilir; bu ayrimi PID'e bakarak yapmak yanlis relaunch'a yol acmaz ama
 * donmus daemon'u da hic fark etmez. Bu sinif epoch yasina bakar.
 */
public final class LauncherStatus {

    /** State epoch'u bu kadar eskirse daemon donmus sayilir (hb 5 sn'de bir). */
    public static final long STALE_MS = 180_000L;

    private LauncherStatus() {
    }

    /** `key=value` satirinin degerini dondurur (ilk eslesme; yoksa ""). */
    public static String value(String text, String key) {
        if (text == null || key == null) return "";
        String[] lines = text.split("\\r?\\n");
        for (int i = 0; i < lines.length; i++) {
            String t = lines[i].trim();
            if (t.startsWith(key + "=")) return t.substring(key.length() + 1).trim();
        }
        return "";
    }

    public static long longValue(String text, String key, long def) {
        try {
            String v = value(text, key);
            if (!v.isEmpty()) return Long.parseLong(v);
        } catch (Throwable ignored) {
        }
        return def;
    }

    /** Launcher "alive=1" diyor mu (PID /proc'ta var ve cmdline dogru)? */
    public static boolean alive(String statusOut) {
        return "1".equals(value(statusOut, "alive"));
    }

    /** Daemon state epoch'u (yoksa .life last_hb_epoch, o da yoksa 0). */
    public static long epochMs(String statusOut) {
        long ep = longValue(statusOut, "epoch", 0L);
        if (ep <= 0) ep = longValue(statusOut, "last_hb_epoch", 0L);
        return ep;
    }

    /** Son state yazimindan bu yana gecen ms; epoch yoksa -1. */
    public static long epochAgeMs(String statusOut, long nowMs) {
        long ep = epochMs(statusOut);
        return ep > 0 ? Math.max(0L, nowMs - ep) : -1L;
    }

    /** Proses canli gorunuyor ama heartbeat/state `maxAgeMs`'ten eski mi? */
    public static boolean stale(String statusOut, long nowMs, long maxAgeMs) {
        if (!alive(statusOut)) return false;
        long age = epochAgeMs(statusOut, nowMs);
        return age >= 0 && age > maxAgeMs;
    }
}
