package io.burkay.kesif;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Uyku tanisi: arac kilitlendikten sonra uygulamanin neden sustugunu anlamak
 * icin tek tusla ADB uzerinden salt-okunur komutlar calistirir.
 *
 * Uc olasilik ayirt edilir:
 *  - SUSPEND: cihaz RAM'e askiya alinmis (uptime sayaci durur, logda
 *    STR_SUSPENDING / nativeForceSuspend gorulur),
 *  - REBOOT: head unit gucu kesilip yeniden acilmis (boot_id / uptime degisir,
 *    logda carpower / SYSTEM_BOOT gorulur),
 *  - OLDURULDU: surec servis listeden dusmus (autostart / pil kisitlamasi).
 *
 * Hicbir ayar degistirmez; yalnizca okur. Android'e bagimli degildir.
 */
public final class SleepDiag {

    /** ADB shell komutunu calistirir; baglanti yoksa/yanit yoksa null dondurur. */
    public interface Shell {
        String run(String command);
    }

    static final String CMD_ECHO = "echo adb_ok";

    /** Etiket -> komut ciftleri. Sira raporun okunus sirasidir. */
    static final String[][] CMDS = {
            {"saat", "date"},
            {"uptime (/proc/uptime)", "cat /proc/uptime"},
            {"acilis kimligi", "cat /proc/sys/kernel/random/boot_id"},
            {"acilis nedeni", "getprop sys.boot.reason; getprop ro.boot.bootreason"},
            {"uyaniklik (power)", "dumpsys power | grep -E 'mWakefulness|mWakefulnessChanging|mStayOn|mHolding|mScreenOn'"},
            {"wake lock'lar", "dumpsys power | grep -i -E -A2 'burkay|Wake Locks'"},
            {"deviceidle", "dumpsys deviceidle | grep -E 'mState=|mLightState=|mDeepEnabled|mScreenOn|mCharging'"},
            {"pil muafiyeti (whitelist)", "dumpsys deviceidle whitelist | grep -i burkay"},
            {"stay_on_while_plugged_in", "settings get global stay_on_while_plugged_in"},
            {"erisilebilirlik", "settings get secure enabled_accessibility_services"},
            {"appops arka plan", "cmd appops get io.burkay.kesif RUN_IN_BACKGROUND; cmd appops get io.burkay.kesif RUN_ANY_IN_BACKGROUND"},
            {"servisler", "dumpsys activity services io.burkay.kesif | grep -E 'ServiceRecord|intent=|createdFrom|app=|processName|startRequested|isForeground|foregroundId|restartCount|crashCount|stopped'"},
            {"surecler", "ps -A | grep -i burkay"},
            {"alarmlar", "dumpsys alarm | grep -i -E 'burkay|kesif'"},
            {"pil", "dumpsys battery | grep -E 'level|voltage|temperature|status'"},
            {"autostart paketleri", "pm list packages | grep -i -E 'appstart|autostart|byddevelopment'"},
            {"uyku/reboot loglari", "logcat -b all -d -v time | grep -i -E 'SHUTDOWN_PREPARE|STR_SUSPENDING|nativeForceSuspend|carpower|DEEP_SLEEP_ENTRY|bootreason|burkay:watchdog|burkay:keep|burkay:park' | tail -n 120"},
            {"acilis gecmisi (dropbox)", "dumpsys dropbox --print SYSTEM_BOOT | grep -i -E 'time=|bootreason|shutdown|reboot' | tail -n 30"}
    };

    private SleepDiag() {
    }

    public static List<String> commands() {
        List<String> out = new ArrayList<>();
        for (String[] c : CMDS) out.add(c[0]);
        return out;
    }

    /**
     * @param shell ADB shell; null ise "ADB yok" raporu doner.
     * @param prevBootId onceki olcumdeki boot_id (yoksa null/"").
     */
    public static String collect(Shell shell, String prevBootId) {
        StringBuilder sb = new StringBuilder();
        if (shell == null) {
            return "UYKU TANISI: ADB YOK\n\nADB baglantisi kurulamadi. Once 'ADB bagla + kur (tek tus)' dugmesine bas; "
                    + "arac ekranindaki izin penceresini onayla.\n";
        }
        String ok;
        try {
            ok = shell.run(CMD_ECHO);
        } catch (Throwable t) {
            return "UYKU TANISI: ADB HATA (" + t.getClass().getSimpleName() + ")\n";
        }
        if (ok == null || !ok.contains("adb_ok")) {
            return "UYKU TANISI: ADB kopuk (shell yanit vermedi)\n";
        }
        sb.append("UYKU TANISI (salt okunur)\n");
        sb.append("==========================\n");
        String bootId = null;
        String logText = "";
        for (String[] c : CMDS) {
            String r = run(shell, c[1]);
            if ("acilis kimligi".equals(c[0])) bootId = r;
            if ("uyku/reboot loglari".equals(c[0])) logText = r;
            sb.append("--- ").append(c[0]).append(" ---\n");
            sb.append(r).append('\n');
        }
        sb.append("\n--- OZET / YORUM ---\n");
        sb.append(summary(bootId, prevBootId, logText, sb.toString()));
        return sb.toString();
    }

    static String summary(String bootId, String prevBootId, String logText, String all) {
        StringBuilder s = new StringBuilder();
        String b = bootId == null ? "" : bootId.trim();
        String pb = prevBootId == null ? "" : prevBootId.trim();
        boolean hasBoot = !b.isEmpty() && !b.startsWith("(");
        if (hasBoot && !pb.isEmpty() && !b.equals(pb)) {
            s.append("- REBOOT: boot_id degismis (onceki ").append(shortId(pb))
                    .append(", simdi ").append(shortId(b)).append("). Head unit yeniden baslamis olabilir; ")
                    .append("'carpower' veya gece reboot'u kontrol et.\n");
        } else if (hasBoot && !pb.isEmpty()) {
            s.append("- boot_id ayni: bu olcumde yeniden baslama yok.\n");
        }
        String l = logText == null ? "" : logText.toLowerCase(Locale.ROOT);
        if (l.contains("str_suspending") || l.contains("nativeforcesuspend")) {
            s.append("- SUSPEND izi: logda STR_SUSPENDING / nativeForceSuspend var. Cihaz askiya alinmis; ")
                    .append("Android wake lock'lari bunu engellemez.\n");
        }
        if (l.contains("carpower")) {
            s.append("- CARPOWER izi: logda carpower var. Arac head unit gucunu kesmis olabilir.\n");
        }
        if (l.contains("shutdown_prepare")) {
            s.append("- SHUTDOWN_PREPARE: arac guc yoneticisi kapanma/uyku hazirligi gondermis.\n");
        }
        String a = all == null ? "" : all.toLowerCase(Locale.ROOT);
        if (a.contains("servisler ---\n(yok)") || a.contains("servisler ---\n(yanit yok)")
                || a.contains("servisler ---\n(bos)")) {
            s.append("- SERVIS YOK: dumpsys activity services listesinde uygulama servisi gorunmuyor; ")
                    .append("surec oldurulmus ya da hic baslamamis olabilir (autostart/pil).\n");
        }
        int wIdx = a.indexOf("pil muafiyeti (whitelist) ---\n");
        if (wIdx >= 0) {
            int end = a.indexOf("\n--- ", wIdx + 10);
            String w = end > wIdx ? a.substring(wIdx, end) : a.substring(wIdx);
            if (w.contains("(bos)") || w.contains("(yanit yok)")) {
                s.append("- PIL MUAFIYETI YOK: uygulama deviceidle whitelist'te gorunmuyor. ")
                        .append("'ADB bagla + kur' ayarlari tazeler; pil optimizasyonu diyalogunu da kabul et.\n");
            } else {
                s.append("- Pil muafiyeti whitelist'te kayitli.\n");
            }
        }
        if (s.length() == 0) {
            s.append("- Belirgin bir suspend/reboot/oldurulme izi yok. Loglarin tamamina bak.\n");
        }
        s.append("\nNot: 'uyaniklik' Asleep/Dozing gosteriyorsa cihaz uyuyor; 'servisler' bos ise servis yok.\n");
        return s.toString();
    }

    /**
     * Iki olcum arasindaki derin uyku (elapsedRealtime - uptimeMillis) artisi
     * en az minGapMs ise farki, degilse 0 doner.
     */
    public static long gapMs(long prevDsMs, long nowDsMs, long minGapMs) {
        if (prevDsMs < 0 || nowDsMs <= prevDsMs) return 0L;
        long d = nowDsMs - prevDsMs;
        return d >= minGapMs ? d : 0L;
    }

    /** Saniyeyi "1s 20dk", "12dk 5sn", "45sn" gibi kisaltir. */
    public static String fmtDur(long sec) {
        if (sec < 0) sec = 0;
        long h = sec / 3600, m = (sec % 3600) / 60, s = sec % 60;
        if (h > 0) return h + "s " + m + "dk";
        if (m > 0) return m + "dk " + s + "sn";
        return s + "sn";
    }

    private static String shortId(String id) {
        return id.length() > 8 ? id.substring(0, 8) : id;
    }

    private static String run(Shell shell, String cmd) {
        try {
            String r = shell.run(cmd);
            if (r == null) return "(yanit yok)";
            String s = r.trim();
            if (s.length() > 6000) s = s.substring(0, 6000) + "\n...(kisaltildi)";
            return s.isEmpty() ? "(bos)" : s;
        } catch (Throwable t) {
            return "(hata: " + t.getClass().getSimpleName() + ")";
        }
    }
}
