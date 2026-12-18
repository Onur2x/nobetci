package io.burkay.kesif;

/** Activity ve servislerin paylastigi canli durum (telefona yayin icin). */
public final class AppState {

    public static volatile long startMs = System.currentTimeMillis();
    public static volatile boolean sentryOn = false;
    public static volatile boolean recording = false;
    public static volatile String recCam = "";
    public static volatile int liveCams = 0;
    public static volatile boolean activityVisible = false;
    /** Son kayit sonucu: "ok <dosya>" / "hata: <neden>" (yarim/bozuk dosya asla "ok" olmaz). */
    public static volatile String lastRecResult = "";

    private AppState() {
    }

    public static void resetStart() {
        startMs = System.currentTimeMillis();
    }
}
