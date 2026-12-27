package io.burkay.kesif.daemon;

/**
 * BYDMate CommandDaemon guc politikasinin saf Java karsiligi (birim testli):
 *  - Park penceresi: ekran/uyku gecisi gozlendiginde en fazla 30 dk wake lock;
 *    ekran acilirsa sifirlanir; sinirsiz wake lock YOKTUR.
 *  - Sarj gunu takiliyken (gunState 2..5) veya "canli hizli" pencerede tutulur.
 *  - SYSFS/Binder API basarisi tek basina uyaniklik kaniti degildir; gercek
 *    suspend olcumu ayrica yapilir (suspendedMs).
 *  - Wi-Fi keepalive en fazla 60 sn'de bir; ag backoff ussel ve sinirli.
 */
public final class ParkWakePolicy {

    public static final long PARKED_WAKE_WINDOW_MS = 30L * 60_000L;
    public static final long SUSPEND_REPORT_THRESHOLD_MS = 30_000L;
    public static final long WIFI_KEEPALIVE_INTERVAL_MS = 60_000L;

    private ParkWakePolicy() {
    }

    /**
     * Park penceresi bitis zamani. curPower>=1 (ekran/acik) -> 0; 1'den 0'a
     * gecis (kapanma gozlendi) -> now + window; aksi halde mevcut deger korunur.
     * In-memory: daemon yeniden baslarsa yeni butce olusmaz (gecis gozlenmez).
     */
    public static long nextParkedUntil(long nowMs, int prevPower, int curPower,
                                       long existingUntilMs, long windowMs) {
        if (curPower >= 1) return 0L;
        if (prevPower >= 1 && curPower < 1) return nowMs + Math.max(0L, windowMs);
        return existingUntilMs;
    }

    /** Wake lock tutulmali mi? */
    public static boolean shouldHoldWakeLock(long nowMs, long liveFastUntilMs,
                                             Integer gunState, long parkedWakeUntilMs) {
        if (nowMs < liveFastUntilMs) return true;
        if (nowMs < parkedWakeUntilMs) return true;
        return gunState != null && gunState >= 2 && gunState <= 5;
    }

    /** Wi-Fi keepalive zamani geldi mi? (opt-in + en fazla 60 sn'de bir) */
    public static boolean shouldRefreshWifiKeepalive(long nowMs, long lastAttemptAtMs,
                                                     boolean enabled, long intervalMs) {
        if (!enabled) return false;
        long iv = Math.max(WIFI_KEEPALIVE_INTERVAL_MS, intervalMs);
        return lastAttemptAtMs <= 0L || nowMs - lastAttemptAtMs >= iv;
    }

    /** Cekirdek uyku suresi (ms): elapsedRealtime - uptime. */
    public static long deepSleepMs(long elapsedRealtimeMs, long uptimeMs) {
        return Math.max(0L, elapsedRealtimeMs - uptimeMs);
    }

    /** Iki tur arasindaki uyku artisi (ms). */
    public static long suspendedSinceLast(long prevSuspendedMs, long curSuspendedMs) {
        return Math.max(0L, curSuspendedMs - prevSuspendedMs);
    }

    /** Ussel backoff: base * 2^(fails-1), max ile sinirli. */
    public static long backoffMs(int consecutiveFails, long baseMs, long maxMs) {
        if (consecutiveFails <= 0) return 0L;
        long v = Math.max(1L, baseMs);
        for (int i = 1; i < consecutiveFails && v < maxMs; i++) {
            v = v > maxMs / 2 ? maxMs : v * 2;
        }
        return Math.min(v, Math.max(baseMs, maxMs));
    }

    /** Park penceresi bitisinden kalan sure (sn); yoksa 0. */
    public static long parkRemainingSec(long nowMs, long parkedUntilMs) {
        if (parkedUntilMs <= nowMs) return 0L;
        return (parkedUntilMs - nowMs) / 1000L;
    }
}
