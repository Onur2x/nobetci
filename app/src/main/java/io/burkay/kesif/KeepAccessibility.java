package io.burkay.kesif;

import android.accessibilityservice.AccessibilityService;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;

/**
 * KORUMA SERVISI (Yoldas yontemi).
 * Android, erisilebilirlik servislerini kullanici kapatmadikca OLDURMEZ ve
 * surec canli tutulur. Bu, uygulamanin arac kapaninca olmesini engeller.
 * Kullanici Ayarlar > Erisilebilirlik > "Nobetci koruma" acmalidir (bir kez).
 */
public class KeepAccessibility extends AccessibilityService {

    @Override
    public void onServiceConnected() {
        super.onServiceConnected();
        Log.d("KeepAccess", "baglandi");
        try {
            ServiceWatchdog.restart(this, "erisim");
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
    }

    @Override
    public void onInterrupt() {
    }
}
