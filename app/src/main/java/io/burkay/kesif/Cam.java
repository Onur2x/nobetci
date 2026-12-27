package io.burkay.kesif;

import android.content.Context;

/** Activity ve servislerin paylastigi tek AVM kamera ornegi. */
public final class Cam {

    private static final BydAvm AVM = new BydAvm();
    private static boolean inited = false;
    private static volatile Context appContext;

    private Cam() {
    }

    /** Uygulama baglami (daemon kamera lease kontrolu icin; NobetciApp cagirir). */
    public static void init(Context c) {
        if (c != null) appContext = c.getApplicationContext();
    }

    public static BydAvm avm() {
        return AVM;
    }

    public static synchronized boolean ensureOpen() {
        // Shell daemon su anda kare aliyorsa ayni kamerayi iki surec acmasin.
        Context c = appContext;
        if (c != null && DaemonBridge.cameraLeaseActive(c)) return false;
        if (!inited) {
            try {
                BydAvm.init();
            } catch (Throwable ignored) {
            }
            inited = true;
        }
        if (!BydAvm.ready()) return false;
        try {
            return AVM.openFirst();
        } catch (Throwable t) {
            return false;
        }
    }
}
