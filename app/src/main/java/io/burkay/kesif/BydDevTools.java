package io.burkay.kesif;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.provider.Settings;

/**
 * BYD gelistirici/test ekranlarini acma yardimcisi.
 *
 * Neden gerekli: TestTools / ADB ayarlari uygulama menusunde yok; gizli muehendislik
 * menusunden, IMEI'den turetilen bir sifreyle aciliyor. Bu sinif bilinen tum
 * giris noktalarini sirayla dener ve hangisinin gercekten acildigini bildirir.
 *
 * Kaynak: wheregoes/byd-dolphin-hacking (MIT) — BydDevelopmentTools manifesti:
 *   com.byd.byddevelopmenttools / .ADBSettingsActivity
 *       action android.byd.intent.action.ADB_SETTINGS
 *   com.byd.byddevelopmenttools / .DevelopmentSettingsActivity
 *       action android.byd.intent.action.DEVELOPMENT_SETTINGS
 */
public final class BydDevTools {

    private BydDevTools() {
    }

    /** package, activity, action (null = yok), label */
    private static final String[][] TARGETS = {
            {"com.byd.byddevelopmenttools", "com.byd.byddevelopmenttools.ADBSettingsActivity",
                    "android.byd.intent.action.ADB_SETTINGS", "TestTools / ADB ayarlari"},
            {"com.byd.byddevelopmenttools", "com.byd.byddevelopmenttools.DevelopmentSettingsActivity",
                    "android.byd.intent.action.DEVELOPMENT_SETTINGS", "Gelistirici ayarlari"},
            {"com.byd.byddevelopmenttools", "com.byd.byddevelopmenttools.VerificationActivity",
                    "android.byd.intent.action.INPUT_CODE_VERIFICATION", "Dogrulama (sifre) ekrani"},
            {"com.byd.byddevelopmenttools", "com.byd.byddevelopmenttools.JumpActivity",
                    "android.byd.intent.action.VERIFICATION", "Dogrulama girisi"},
            {"com.byd.byddevelopmenttools", "com.byd.byddevelopmenttools.MainActivity", null,
                    "BYD gelistirici araclari"},
    };

    /** Bilinen tum giris noktalarini dener; ilk acilanin adini dondurur. */
    public static String openAdbSettings(Context c) {
        StringBuilder log = new StringBuilder();
        // 1) BYD'ye ozel aktiviteler (menude gizli olan TestTools/ADB ekrani)
        for (String[] t : TARGETS) {
            String r = tryStart(c, t[0], t[1], t[2]);
            if (r == null) {
                markSeen(c, t[2]);
                return t[3] + " acildi";
            }
            log.append(t[3]).append(": ").append(r).append('\n');
        }
        // 2) Standart Android gelistirici secenekleri (USB hata ayiklama anahtari)
        String[] actions = {
                Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS,
                "android.settings.DEVICE_INFO_SETTINGS",
                Settings.ACTION_SETTINGS,
        };
        for (String a : actions) {
            try {
                Intent i = new Intent(a);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                c.startActivity(i);
                return "Android ayarlari acildi (" + a + ")";
            } catch (Throwable e) {
                log.append(a).append(": ").append(e.getClass().getSimpleName()).append('\n');
            }
        }
        // 3) Uygulama detay ekrani (izinler / otomatik baslatma)
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.parse("package:" + c.getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
            return "Uygulama ayarlari acildi";
        } catch (Throwable e) {
            log.append("app details: ").append(e.getClass().getSimpleName()).append('\n');
        }
        return "Hicbir ayar ekrani acilamadi:\n" + log;
    }

    /**
     * "Diğer uygulamaların üzerinde göster" (Display over other apps) listesini açar.
     * USB hata ayıklama onay penceresi açıkken başka bir uygulama ekranı kaplıyorsa
     * Android "Bir uygulama bir izin isteğinin anlaşılmasını engellediğinden, Ayarlar
     * yanıtınızı doğrulayamıyor" der ve İzin Ver dokunuşu geçmez; o uygulama bu
     * listeden kapatılmalıdır.
     */
    public static String openOverlaySettings(Context c) {
        String uyari = "Diğer uygulamaların üzerinde göster:\n"
                + "Listede AÇIK olan overlay uygulamasını (ekran yansıtma, balon, yardımcı, "
                + "navigasyon vb.) kapatın; Nobetci bu izni kullanmaz.\n"
                + "Sonra 'ADB bağla + kur (tek tuş)' düğmesine tekrar basın.\n\n";
        try {
            Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
            return uyari + "Overlay ayarları açıldı.";
        } catch (Throwable ignored) {
        }
        try {
            Intent i = new Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
            return uyari + "Uygulama ayarları açıldı (Diğer uygulamaların üzerinde göster'e girin).";
        } catch (Throwable ignored) {
        }
        return uyari + "Overlay ayarları açılamadı; Ayarlar > Uygulamalar > Özel erişim'den bakın.";
    }

    /** BYD otomatik baslatma yonetimi paketi (engelleme listesi, anahtarlar ters). */
    public static final String AUTOSTART_PKG = "com.byd.appstartmanagement";

    /**
     * BYD Auto-start Management ekranini acar. Bu ekran bir ENGELLEME listesidir:
     * satir ON = arka planda baslatma ENGELLI, OFF = izinli. Liste APK dizinine
     * gore tutulur; her guncellemeden sonra tekrar kontrol edilmelidir.
     */
    public static String openAutoStart(Context c) {
        String uyari = "BYD Auto-start Management:\n"
                + "Nobetci satiri OFF olmali (ON = engelli, OFF = izinli).\n"
                + "Guncellemeden sonra liste sifirlanabilecegi icin tekrar bak.\n\n";
        try {
            Intent i = c.getPackageManager().getLaunchIntentForPackage(AUTOSTART_PKG);
            if (i != null) {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                c.startActivity(i);
                return uyari + "Auto-start ekrani acildi.";
            }
        } catch (Throwable e) {
            // Asagidaki yedeklere dus.
        }
        // Yedek 1: ADB shell ile monkey (paket kuruluysa launcher aktivitesini acar).
        try {
            AdbClient cl = AdbHelper.conn(c);
            if (cl != null) {
                String out = cl.shell("monkey -p " + AUTOSTART_PKG + " -c android.intent.category.LAUNCHER 1", 6000);
                if (out != null && !out.contains("No activities found")) {
                    return uyari + "Auto-start ekrani ADB ile acildi.";
                }
            }
        } catch (Throwable ignored) {
        }
        // Yedek 2: uygulama ayarlari (izinler / pil).
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.parse("package:" + c.getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
            return uyari + "Auto-start ekrani bulunamadi; uygulama ayarlari acildi. "
                    + "Ayarlar > Uygulamalar > Auto-start Management'a elle bak.";
        } catch (Throwable ignored) {
        }
        return uyari + "Hicbir ekran acilamadi.";
    }

    /** Paket/aktivite kurulu mu? (menu ipucu icin) */
    public static boolean hasBydDevTools(Context c) {
        return installed(c, "com.byd.byddevelopmenttools");
    }

    private static boolean installed(Context c, String pkg) {
        try {
            c.getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** activity acilirsa null, acilmazsa hata metni dondurur. */
    private static String tryStart(Context c, String pkg, String cls, String action) {
        try {
            if (!installed(c, pkg)) return "paket yok";
            Intent i = new Intent();
            if (action != null) i.setAction(action);
            i.setComponent(new ComponentName(pkg, cls));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
            return null;
        } catch (Throwable e) {
            return e.getClass().getSimpleName()
                    + (e.getMessage() == null ? "" : ": " + shortMsg(e.getMessage()));
        }
    }

    private static String shortMsg(String m) {
        m = m.replace('\n', ' ');
        return m.length() > 60 ? m.substring(0, 60) : m;
    }

    /** Hangi giris noktasi denendi (tani icin saklanir). */
    private static void markSeen(Context c, String action) {
        try {
            c.getSharedPreferences("ayar", Context.MODE_PRIVATE).edit()
                    .putString("adb_open_action", String.valueOf(action)).apply();
        } catch (Throwable ignored) {
        }
    }
}
