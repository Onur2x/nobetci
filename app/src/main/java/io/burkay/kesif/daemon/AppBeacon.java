package io.burkay.kesif.daemon;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.io.BufferedReader;
import java.nio.charset.StandardCharsets;

/**
 * Uygulama <-> daemon "canli" sinyali (BYDMate AppSupervisor beacon mantigi).
 *
 * Uygulama sureci 1 sn'de bir kendi dis dosyasina epoch ms yazar
 * (NobetciBeacon.java). Daemon bu dosyanin yasina bakar:
 *   yas <= TTL  -> uygulama canli: kamera/hareket/is uygulamada kalir (daemon defer eder)
 *   yas >  TTL veya dosya yok -> uygulama olmus/force-stop: daemon devralir
 * Beacon yoksa daemon ASLA defer etmez (BYDMate kurali).
 */
public final class AppBeacon {

    private AppBeacon() {
    }

    /** Dosyadaki epoch ms; yoksa/bozuksa/gelecekteyse -1. */
    public static long readEpochMs(File f) {
        if (f == null || !f.isFile()) return -1L;
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(
                    new FileInputStream(f), StandardCharsets.UTF_8));
            try {
                String s = r.readLine();
                if (s == null) return -1L;
                s = s.trim();
                if (s.length() < 12 || s.length() > 18) return -1L;
                for (int i = 0; i < s.length(); i++) {
                    if (s.charAt(i) < '0' || s.charAt(i) > '9') return -1L;
                }
                return Long.parseLong(s);
            } finally {
                r.close();
            }
        } catch (Throwable t) {
            return -1L;
        }
    }

    /** Beacon yasi (ms); yoksa/bozuksa -1; hafif saat kaymasi 0'a kirpilir. */
    public static long ageMs(File f, long nowMs) {
        long e = readEpochMs(f);
        if (e < 0) return -1L;
        long age = nowMs - e;
        return age < 0 ? 0L : age;
    }

    /** Uygulama canli mi? (beacon tazeyse true; beacon yoksa false). */
    public static boolean isFresh(long ageMs, long ttlMs) {
        return ageMs >= 0 && ttlMs > 0 && ageMs <= ttlMs;
    }

    /** Durum metni: "canli" / "bayat" / "yok". */
    public static String describe(long ageMs, long ttlMs) {
        if (ageMs < 0) return "yok";
        return isFresh(ageMs, ttlMs) ? "canli" : "bayat";
    }
}
