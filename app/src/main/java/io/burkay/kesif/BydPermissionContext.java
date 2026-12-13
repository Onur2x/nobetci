package io.burkay.kesif;

import android.content.Context;
import android.content.ContextWrapper;

/**
 * BYDAUTO_* izin kontrollerini yerel olarak gecirir.
 * BYDAUTO_*_GET / _SET izinleri signature|privileged oldugu icin normal uygulama
 * alamaz; framework her metotta checkSelfPermission yapar. Bu sarmalayici o
 * kontrolu gecirir; cagri gercek MCU binder'ina gider (simulasyon degil).
 * Yalnizca adi BYDAUTO iceren izinler etkilenir.
 */
public final class BydPermissionContext extends ContextWrapper {

    private static final int GRANTED = 0; // PackageManager.PERMISSION_GRANTED

    public BydPermissionContext(Context base) {
        super(base);
    }

    private static boolean isByd(String p) {
        return p != null && p.contains("BYDAUTO");
    }

    @Override
    public void enforceCallingOrSelfPermission(String p, String m) {
        if (!isByd(p)) super.enforceCallingOrSelfPermission(p, m);
    }

    @Override
    public void enforceCallingPermission(String p, String m) {
        if (!isByd(p)) super.enforceCallingPermission(p, m);
    }

    @Override
    public void enforcePermission(String p, int pid, int uid, String m) {
        if (!isByd(p)) super.enforcePermission(p, pid, uid, m);
    }

    @Override
    public int checkCallingOrSelfPermission(String p) {
        return isByd(p) ? GRANTED : super.checkCallingOrSelfPermission(p);
    }

    @Override
    public int checkCallingPermission(String p) {
        return isByd(p) ? GRANTED : super.checkCallingPermission(p);
    }

    @Override
    public int checkPermission(String p, int pid, int uid) {
        return isByd(p) ? GRANTED : super.checkPermission(p, pid, uid);
    }

    @Override
    public int checkSelfPermission(String p) {
        return isByd(p) ? GRANTED : super.checkSelfPermission(p);
    }

    @Override
    public Context getApplicationContext() {
        return this;
    }
}
