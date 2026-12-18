package io.burkay.kesif;

import android.content.Context;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

/**
 * BYD yerel SDK'sindan arac verisi (batarya %, 12V aku, menzil, sarj) okur.
 * Desen: android.hardware.bydauto.<cihaz>.<Sinif>Device.getInstance(ctx) + getXxx().
 *
 * Plan4 Asama 1: Izin taklidi (BydPermissionContext) KALDIRILDI. Cagrilar
 * gercek uygulama Context'i ile yapilir. getInstance imzasi BydHalDiscovery
 * tarafindan kesfedilir (Context'li veya parametresiz). Izin reddi, servis
 * yoklugu veya gecersiz deger sessizce -1 (bilinmiyor) doner; asla 0 degil.
 * Basarisiz servis kalici olarak onbelleklenmez; belirli bir sure sonra
 * yeniden denenir (servis sonradan hazir olabilir).
 */
public final class Vehicle {

    private static final long RETRY_DENIED_MS = 60_000;
    private static final long RETRY_FAIL_MS = 15_000;

    private static final class Entry {
        final Object obj;
        final String status;
        final long retryAt;

        Entry(Object obj, String status, long retryAt) {
            this.obj = obj;
            this.status = status;
            this.retryAt = retryAt;
        }
    }

    private static final Map<String, Entry> CACHE = new HashMap<>();
    private static final Map<String, Method> METHODS = new HashMap<>();

    private Vehicle() {
    }

    /** Aday sinif adlari: cihaz kisa adindan uretilir. */
    private static String[] classCandidates(String dev) {
        String cap = cap(dev);
        return new String[]{
                "android.hardware.bydauto." + dev + ".BYDAuto" + cap + "Device",
                "android.hardware.bydauto." + dev + ".BydAuto" + cap + "Device",
                "android.hardware.bydauto." + dev + "." + cap + "Device",
        };
    }

    private static String cap(String s) {
        if (s == null || s.isEmpty()) return s;
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static Context realContext(Context c) {
        if (c == null) return null;
        try {
            Context app = c.getApplicationContext();
            return app != null ? app : c;
        } catch (Throwable t) {
            return c;
        }
    }

    private static synchronized Entry deviceEntry(Context c, String dev) {
        long now = System.currentTimeMillis();
        Entry e = CACHE.get(dev);
        if (e != null && (e.obj != null || now < e.retryAt)) return e;
        String status = "yok";
        Object found = null;
        Context ctx = realContext(c);
        boolean sawClass = false;
        outer:
        for (String cls : classCandidates(dev)) {
            Class<?> k;
            try {
                k = Class.forName(cls);
            } catch (Throwable t) {
                continue;
            }
            sawClass = true;
            Method gi = BydHalDiscovery.findGetInstance(k);
            if (gi == null) {
                status = "imza_yok";
                continue;
            }
            boolean useContext = BydHalDiscovery.getInstanceUsesContext(gi);
            try {
                if (useContext && ctx == null) throw new IllegalStateException("Context yok");
                Object o = useContext ? gi.invoke(null, ctx) : gi.invoke(null);
                if (o != null) {
                    found = o;
                    status = "var";
                    break;
                }
                status = "servis_yok";
            } catch (Throwable t) {
                Throwable cause = t instanceof InvocationTargetException && t.getCause() != null ? t.getCause() : t;
                if (cause instanceof SecurityException) {
                    status = "izin_yok";
                    break outer;
                } else if (isBinder(cause)) {
                    status = "binder";
                    break;
                } else {
                    status = "hata";
                }
            }
        }
        if (!sawClass) status = "yok";
        long retry = found != null ? 0 : now + ("izin_yok".equals(status) ? RETRY_DENIED_MS : RETRY_FAIL_MS);
        Entry ne = new Entry(found, status, retry);
        CACHE.put(dev, ne);
        return ne;
    }

    private static boolean isBinder(Throwable t) {
        String n = t.getClass().getName();
        return n.contains("DeadObject") || n.contains("RemoteException")
                || n.contains("TransactionTooLarge") || n.contains("Binder");
    }

    /** Cihaz uzerindeki parametresiz getXxx() metodunu cagirir; yoksa NaN. */
    private static synchronized double readRaw(Context c, String dev, String method) {
        Entry e = deviceEntry(c, dev);
        Object obj = e.obj;
        if (obj == null) return Double.NaN;
        String key = dev + "#" + method + "#" + obj.getClass().getName();
        try {
            Method m = METHODS.get(key);
            if (m == null) {
                m = obj.getClass().getMethod(method);
                METHODS.put(key, m);
            }
            Object r = m.invoke(obj);
            if (r instanceof Number) return ((Number) r).doubleValue();
        } catch (Throwable ignored) {
        }
        return Double.NaN;
    }

    /** Batarya doluluk yuzdesi (0-100), bilinmiyorsa -1. */
    public static int soc(Context c) {
        double raw = readRaw(c, "statistic", "getElecPercentageValue");
        if (!Double.isFinite(raw)) raw = readRaw(c, "energy", "getElecPercentageValue");
        if (!Double.isFinite(raw)) return -1;
        double scale;
        if (raw >= 0 && raw <= 100) scale = 1.0;
        else if (raw > 100 && raw <= 1000) scale = 0.1;
        else return -1;
        HalSignal s = HalSignal.scaled("soc", raw, scale, "%", HalSignal.SOURCE_LOCAL,
                System.currentTimeMillis(), 0.0, 100.0, 60_000, System.currentTimeMillis());
        return s.valid ? (int) Math.round(s.value) : -1;
    }

    /** 12V aku voltaji (V), bilinmiyorsa -1. */
    public static double auxVolt(Context c) {
        double raw = readRaw(c, "ota", "getBatteryPowerVoltage");
        if (!Double.isFinite(raw)) raw = readRaw(c, "power", "getBatteryPowerVoltage");
        if (!Double.isFinite(raw)) return -1;
        double scale;
        if (raw > 1000) scale = 0.001;
        else if (raw > 100) scale = 0.1;
        else scale = 1.0;
        long now = System.currentTimeMillis();
        HalSignal s = HalSignal.scaled("aux_volt", raw, scale, "V", HalSignal.SOURCE_LOCAL,
                now, 5.0, 30.0, 60_000, now);
        return s.valid ? s.value : -1;
    }

    /** Gosterilen menzil (km), bilinmiyorsa -1. */
    public static int range(Context c) {
        double raw = readRaw(c, "statistic", "getElecDrivingRangeValue");
        if (!Double.isFinite(raw)) return -1;
        double scale = raw > 10000 ? 0.1 : 1.0;
        long now = System.currentTimeMillis();
        HalSignal s = HalSignal.scaled("range", raw, scale, "km", HalSignal.SOURCE_LOCAL,
                now, 0.0, 2000.0, 60_000, now);
        return s.valid ? (int) Math.round(s.value) : -1;
    }

    /** Sarj kalan sure (dk), bilinmiyorsa -1. */
    public static int chargeRestMin(Context c) {
        double raw = readRaw(c, "charging", "getChargingRestTime");
        if (!Double.isFinite(raw)) return -1;
        long now = System.currentTimeMillis();
        HalSignal s = HalSignal.scaled("charge_rest_min", raw, 1.0, "dk", HalSignal.SOURCE_LOCAL,
                now, 0.0, 10080.0, 3_600_000, now);
        return s.valid ? (int) Math.round(s.value) : -1;
    }

    /** Hangi cihaz siniflari var (tani icin). Deger: var/izin_yok/servis_yok/imza_yok/binder/hata/yok. */
    public static String probe(Context c) {
        StringBuilder sb = new StringBuilder();
        for (String dev : new String[]{"statistic", "energy", "ota", "power", "charging", "ac", "bodywork"}) {
            Entry e = deviceEntry(c, dev);
            sb.append(dev).append('=').append(e.obj != null ? "var" : e.status).append(' ');
        }
        return sb.toString().trim();
    }

    public static synchronized void clearCache() {
        CACHE.clear();
        METHODS.clear();
    }
}
