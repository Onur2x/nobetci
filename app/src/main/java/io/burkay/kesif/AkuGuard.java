package io.burkay.kesif;

/**
 * 12V aku koruma durum makinesi (saf Java; birim testleri icin Android'siz).
 *
 * Durumlar: UNKNOWN, LOW_HOLD, LOW, WARN, OK.
 * - Okunamayan, gecersiz (8..20 V disi) veya bayat (MAX_AGE_MS'den eski) okuma
 *   ASLA "OK/saglikli" sayilmaz: koruma yoksa UNKNOWN, koruma zaten aktifse LOW_HOLD.
 * - Tek bir dusuk okuma kaydi durdurmaz; iki ardisik gecerli dusuk okuma gerekir.
 * - Histerezis: LOW'a giriste esik 11.8 V, cikista 12.3 V ve iki ardisik teyit.
 */
public final class AkuGuard {

    public static final double LOW_V = 11.8;
    public static final double RESUME_V = 12.3;
    public static final double MIN_V = 8.0;
    public static final double MAX_V = 20.0;
    /** Okuma bu yasdan eskiyse bayat sayilir. */
    public static final long MAX_AGE_MS = 60_000;
    public static final int LOW_CONFIRM = 2;
    public static final int RESUME_CONFIRM = 2;

    public static final String UNKNOWN = "UNKNOWN";
    public static final String LOW_HOLD = "LOW_HOLD";
    public static final String LOW = "LOW";
    public static final String WARN = "WARN";
    public static final String OK = "OK";

    private AkuGuard() {
    }

    /** Voltaj birimi/aralik dogrulamasi: 8..20 V disi gecersiz (NaN dahil). */
    public static boolean valid(double v) {
        return !Double.isNaN(v) && !Double.isInfinite(v) && v >= MIN_V && v <= MAX_V;
    }

    public static boolean fresh(long ageMs) {
        return ageMs >= 0 && ageMs <= MAX_AGE_MS;
    }

    /** Devam (resume) icin tek okuma yeterli mi? */
    public static boolean canResume(double v) {
        return valid(v) && v >= RESUME_V;
    }

    /** Kalici durum (prefs: aku_low, aku_state, aku_resume). */
    public static final class State {
        public boolean low = false;
        public String state = UNKNOWN;
        public int lowCount = 0;
        public int resumeCount = 0;
    }

    /** Sonuc: yeni durum + bu turda park kaydi durdurulmali mi + uyari gerekli mi. */
    public static final class Result {
        public final State state;
        public final boolean stop;
        public final boolean warn;

        Result(State s, boolean stop, boolean warn) {
            this.state = s;
            this.stop = stop;
            this.warn = warn;
        }
    }

    /**
     * Bir okumayi isler. prev null ise yeni durum olusturulur.
     *
     * @param v     olculen voltaj (V); gecersizse -1/NaN
     * @param ageMs okumanin yasi (ms); taze degilse stop karari verilmez
     */
    public static Result evaluate(State prev, double v, long ageMs) {
        State s = new State();
        if (prev != null) {
            s.low = prev.low;
            s.state = prev.state == null ? UNKNOWN : prev.state;
            s.lowCount = prev.lowCount;
            s.resumeCount = prev.resumeCount;
        }
        boolean wasLow = s.low;
        if (!fresh(ageMs) || !valid(v)) {
            s.lowCount = 0;
            s.resumeCount = 0;
            s.state = wasLow ? LOW_HOLD : UNKNOWN;
            return new Result(s, wasLow, false);
        }
        if (wasLow) {
            if (v >= RESUME_V) {
                s.resumeCount++;
                if (s.resumeCount >= RESUME_CONFIRM) {
                    s.low = false;
                    s.resumeCount = 0;
                    s.lowCount = 0;
                    s.state = OK;
                    return new Result(s, false, false);
                }
                s.state = LOW_HOLD;
                return new Result(s, true, false);
            }
            // Histerezis: 12.3 V altinda kaldikca koruma devam eder.
            s.resumeCount = 0;
            s.state = v < LOW_V ? LOW : LOW_HOLD;
            return new Result(s, true, false);
        }
        if (v < LOW_V) {
            s.lowCount++;
            if (s.lowCount >= LOW_CONFIRM) {
                s.low = true;
                s.lowCount = 0;
                s.resumeCount = 0;
                s.state = LOW;
                return new Result(s, true, true);
            }
            // Tek dusuk okuma: uyari durumu, kayit durdurulmaz.
            s.state = WARN;
            return new Result(s, false, false);
        }
        s.lowCount = 0;
        s.state = v >= RESUME_V ? OK : WARN;
        return new Result(s, false, false);
    }
}
