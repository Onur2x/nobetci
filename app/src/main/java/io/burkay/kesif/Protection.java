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
}
