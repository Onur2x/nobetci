package io.burkay.kesif.daemon;

/** Shell daemon kamera kaynagi soyutlamasi (AVMCamera veya testte sahte). */
public interface CameraSource {

    /** Tek kare: JPEG baytlari + luma indisi (hareket algilama) veya null (hata/zaman asimi). */
    DaemonFrame capture(long timeoutMs, int jpegQuality);

    /** Kaynak tanimlayici (tanı icin). */
    String describe();
}
