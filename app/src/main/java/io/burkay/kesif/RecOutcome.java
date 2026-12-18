package io.burkay.kesif;

/**
 * Kayit yayinlama karari (saf Java; birim testleri icin Android'siz).
 *
 * Bir kayit ancak stop akisi tamamlandiysa, encoder/muxer hatasiz kapandiysa,
 * drain (EOS) zaman asimina ugramadiysa, yeterli kare/boyut varsa VE dosya
 * gercekten okunabilir bir MP4 ise yayinlanir. Aksi halde .part dosyasi
 * silinir, yarim kayit "ok" sayilmaz.
 */
public final class RecOutcome {

    public static final long MIN_BYTES = 1024;
    public static final String OK_PREFIX = "ok ";
    public static final String ERR_PREFIX = "hata: ";

    private RecOutcome() {
    }

    public static boolean canPublish(boolean stopOk, boolean muxerOk, boolean drainDone,
                                     long frames, long bytes, boolean mp4Ok) {
        return stopOk && muxerOk && drainDone && frames > 0 && bytes > MIN_BYTES && mp4Ok;
    }

    /** Yayinlanamama nedeni (kullaniciya/taniya gosterilecek kisa metin). */
    public static String failReason(boolean stopOk, boolean muxerOk, boolean drainDone,
                                    long frames, long bytes, boolean mp4Ok) {
        if (!stopOk) return "kayit duzgun kapatilamadi";
        if (!drainDone) return "encoder zaman asimi (drain tamamlanmadi)";
        if (!muxerOk) return "muxer kapatilamadi";
        if (frames <= 0) return "kare uretilmedi";
        if (bytes <= MIN_BYTES) return "dosya cok kucuk";
        if (!mp4Ok) return "MP4 okunamadi (bozuk/yarim dosya)";
        return "kayit tamamlanmadi";
    }

    /** Dosya adi/klasor sizdirmadan kisa sonuc metni. */
    public static String result(boolean published, String fileName, String why) {
        if (published) return OK_PREFIX + (fileName == null ? "" : fileName);
        return ERR_PREFIX + (why == null || why.isEmpty() ? "kayit tamamlanmadi" : why);
    }

    public static boolean saved(String result) {
        return result != null && result.startsWith(OK_PREFIX);
    }
}
