package io.burkay.kesif;

import org.json.JSONObject;

/**
 * Yerel/uzak arac sinyali icin tek bir okuma kaydi (Plan4 bolum 7).
 * Ham deger, sayisal deger, birim, kaynak (LOCAL/CLOUD/UNKNOWN), zaman ve
 * gecerlilik birlikte tasinir. Bilinmeyen deger 0 olarak GOSTERILMEZ:
 * valid=false ve status nedeni belirtir.
 */
public final class HalSignal {

    public static final String SOURCE_LOCAL = "LOCAL";
    public static final String SOURCE_CLOUD = "CLOUD";
    public static final String SOURCE_UNKNOWN = "UNKNOWN";

    public static final String STATUS_OK = "OK";
    public static final String STATUS_NO_DATA = "NO_DATA";
    public static final String STATUS_BAD_VALUE = "BAD_VALUE";
    public static final String STATUS_BAD_SCALE = "BAD_SCALE";
    public static final String STATUS_OUT_OF_RANGE = "OUT_OF_RANGE";
    public static final String STATUS_STALE = "STALE";
    public static final String STATUS_BAD_TYPE = "BAD_TYPE";
    public static final String STATUS_PERMISSION_DENIED = "PERMISSION_DENIED";
    public static final String STATUS_SERVICE_UNAVAILABLE = "SERVICE_UNAVAILABLE";

    public final String name;
    public final String raw;
    public final double value;
    public final String unit;
    public final String source;
    public final long tsMs;
    public final boolean valid;
    public final String status;

    private HalSignal(String name, String raw, double value, String unit, String source,
                      long tsMs, boolean valid, String status) {
        this.name = name == null ? "" : name;
        this.raw = raw;
        this.value = value;
        this.unit = unit == null ? "" : unit;
        this.source = source == null ? SOURCE_UNKNOWN : source;
        this.tsMs = tsMs;
        this.valid = valid;
        this.status = status == null ? STATUS_NO_DATA : status;
    }

    private static boolean finite(double v) {
        return !Double.isNaN(v) && !Double.isInfinite(v);
    }

    private static HalSignal invalid(String name, String raw, String source, String status, long tsMs) {
        return new HalSignal(name, raw, Double.NaN, "", source, tsMs, false, status);
    }

    /** Deger hic okunamadi / servis yok / izin yok. Sayisal deger NaN'dir (0 degil). */
    public static HalSignal unknown(String name, String source, String status, long tsMs) {
        return invalid(name, null, source, status == null ? STATUS_NO_DATA : status, tsMs);
    }

    public static HalSignal ofNumber(String name, String raw, double value, String unit,
                                     String source, long tsMs) {
        if (!finite(value)) return invalid(name, raw, source, STATUS_BAD_VALUE, tsMs);
        if (tsMs <= 0) return invalid(name, raw, source, STATUS_STALE, tsMs);
        return new HalSignal(name, raw, value, unit, source, tsMs, true, STATUS_OK);
    }

    /**
     * Refleksiyonla donen ham degeri (Boolean/Number/CharSequence) sinyale cevirir.
     * NaN/Inf, bos deger ve sayisal olmayan metin gecersiz sayilir; 0'a cevrilmez.
     */
    public static HalSignal ofRaw(String name, Object raw, String source, long tsMs) {
        if (raw == null) return unknown(name, source, STATUS_NO_DATA, tsMs);
        if (raw instanceof Boolean) {
            boolean b = (Boolean) raw;
            return ofNumber(name, String.valueOf(b), b ? 1.0 : 0.0, "bool", source, tsMs);
        }
        if (raw instanceof Number) {
            double d = ((Number) raw).doubleValue();
            if (!finite(d)) return invalid(name, String.valueOf(raw), source, STATUS_BAD_VALUE, tsMs);
            return ofNumber(name, String.valueOf(raw), d, "", source, tsMs);
        }
        if (raw instanceof CharSequence) {
            String s = raw.toString().trim();
            if (s.isEmpty()) return unknown(name, source, STATUS_NO_DATA, tsMs);
            try {
                double d = Double.parseDouble(s.replace(',', '.'));
                return ofNumber(name, s, d, "", source, tsMs);
            } catch (Throwable ignored) {
                return invalid(name, s, source, STATUS_BAD_TYPE, tsMs);
            }
        }
        return invalid(name, String.valueOf(raw), source, STATUS_BAD_TYPE, tsMs);
    }

    /**
     * Ham sayisal degeri olcekle carpip dogrular: NaN/Inf, sifir/gecersiz olcek,
     * aralik disi deger ve bayat (maxAgeMs) okumalar gecersizdir.
     */
    public static HalSignal scaled(String name, double rawValue, double scale, String unit,
                                   String source, long tsMs, double min, double max,
                                   long maxAgeMs, long nowMs) {
        String rawStr = String.valueOf(rawValue);
        if (!finite(rawValue)) return invalid(name, rawStr, source, STATUS_BAD_VALUE, tsMs);
        if (!finite(scale) || scale == 0.0) return invalid(name, rawStr, source, STATUS_BAD_SCALE, tsMs);
        if (!finite(min) || !finite(max) || min > max) {
            return invalid(name, rawStr, source, STATUS_BAD_SCALE, tsMs);
        }
        double v = rawValue * scale;
        if (!finite(v)) return invalid(name, rawStr, source, STATUS_BAD_SCALE, tsMs);
        if (v < min || v > max) return invalid(name, rawStr, source, STATUS_OUT_OF_RANGE, tsMs);
        if (!freshAt(tsMs, nowMs, maxAgeMs)) return invalid(name, rawStr, source, STATUS_STALE, tsMs);
        return new HalSignal(name, rawStr, v, unit, source, tsMs, true, STATUS_OK);
    }

    private static boolean freshAt(long tsMs, long nowMs, long maxAgeMs) {
        if (tsMs <= 0 || maxAgeMs <= 0) return false;
        if (nowMs < tsMs) return false;
        return nowMs - tsMs <= maxAgeMs;
    }

    public boolean fresh(long nowMs, long maxAgeMs) {
        return valid && freshAt(tsMs, nowMs, maxAgeMs);
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("name", name);
            o.put("raw", raw == null ? JSONObject.NULL : raw);
            o.put("value", valid ? (Object) value : JSONObject.NULL);
            o.put("unit", unit);
            o.put("source", source);
            o.put("ts", tsMs);
            o.put("valid", valid);
            o.put("status", status);
        } catch (Throwable ignored) {
        }
        return o;
    }
}
