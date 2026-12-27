package io.burkay.kesif.daemon;

/** Guc/wake lock denetimi soyutlamasi (masaustu testlerde sahte uygulama icin). */
public interface PowerControl {

    /** IPowerManager Binder erisilebilir mi? (imza dogrulamasi dahil) */
    boolean available();

    /** PARTIAL_WAKE_LOCK edinir; basariliysa true. */
    boolean acquire();

    /** Edinilmis wake lock'u birakir; basariliysa true. */
    boolean release();

    /** Tani satiri: backend, imza, arguman sayisi, son hata. */
    String diagnostics();

    /** Ekran etkilesimli mi (1) / degil (0) / okunamadi (null). */
    Integer isInteractive();
}
