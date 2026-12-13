package io.burkay.kesif;

import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.provider.Settings;

/**
 * Erisilebilirlik servisini programatik olarak acar (WRITE_SECURE_SETTINGS ile).
 * BYD'de Ayarlar > Erisilebilirlik menusu gizli olsa bile bu yol calisir.
 */
public final class Protection {

    private Protection() {
    }

    private static String flat(Context c) {
        return new ComponentName(c.getPackageName(),
                KeepAccessibility.class.getName()).flattenToString();
    }

    public static boolean isEnabled(Context c) {
        try {
            ContentResolver cr = c.getContentResolver();
            int on = Settings.Secure.getInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 0);
            String list = Settings.Secure.getString(cr,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            return on == 1 && list != null && list.contains(flat(c));
        } catch (Throwable t) {
            return false;
        }
    }

    /** Kod ile acmayi dener. Basarili=true ise ayarlara gerek yok. */
    public static boolean enable(Context c) {
        try {
            ContentResolver cr = c.getContentResolver();
            String f = flat(c);
            String cur = Settings.Secure.getString(cr,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (cur == null) cur = "";
            if (!cur.contains(f)) {
                String neu = cur.isEmpty() ? f : (cur.endsWith(":") ? cur + f : cur + ":" + f);
                Settings.Secure.putString(cr,
                        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, neu);
            }
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1);
            return isEnabled(c);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Erisilebilirlik ayar ekranini birden cok yoldan acmayi dener.
     * BYD'de menu gizli olabildigi icin farkli paket/aktivite adlari denenir.
     * @return acilabildiyse true
     */
    public static boolean openAccessibilitySettings(Context c) {
        String[][] targets = {
                {"com.android.settings", "com.android.settings.Settings$AccessibilitySettingsActivity"},
                {"com.android.settings", "com.android.settings.accessibility.AccessibilitySettings"},
                {"com.android.car.settings", "com.android.car.settings.accessibility.AccessibilitySettingsActivity"},
                {"com.byd.systemsettings", "com.byd.systemsettings.accessibility.AccessibilityActivity"},
                {"com.byd.systemsettings", "com.byd.systemsettings.Settings$AccessibilitySettingsActivity"},
                {"com.byd.carsettings", "com.byd.carsettings.accessibility.AccessibilityActivity"},
                {"com.ts.appservice.settings", "com.ts.appservice.settings.Settings$AccessibilitySettingsActivity"},
        };
        for (String[] t : targets) {
            try {
                android.content.Intent i = new android.content.Intent();
                i.setComponent(new ComponentName(t[0], t[1]));
                i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                if (c.getPackageManager().resolveActivity(i, 0) != null) {
                    c.startActivity(i);
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            android.content.Intent i = new android.content.Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            if (c.getPackageManager().resolveActivity(i, 0) != null) {
                c.startActivity(i);
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** Cihazda yerel ADB portu (5555) dinleniyor mu? (tani icin) */
    public static boolean localAdbOpen() {
        try (java.net.Socket s = new java.net.Socket()) {
            s.connect(new java.net.InetSocketAddress("127.0.0.1", 5555), 700);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
