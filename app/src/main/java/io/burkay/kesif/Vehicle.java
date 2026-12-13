package io.burkay.kesif;

import android.content.Context;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

/**
 * BYD yerel SDK'sindan arac verisi (batarya %, 12V aku, menzil, sarj) okur.
 * Desen: android.hardware.bydauto.<cihaz>.<Sinif>Device.getInstance(ctx) + getXxx().
 * getInstance, BydPermissionContext ile cagrilir (izin gecirme).
 * Hicbiri yoksa sessizce -1/0 doner.
 */
public final class Vehicle {

    private static final Map<String, Object> CACHE = new HashMap<>();
    private static final Map<String, Method> METHODS = new HashMap<>();
    private static Context permCtx = null;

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

    private static synchronized Object device(Context c, String dev) {
        if (CACHE.containsKey(dev)) return CACHE.get(dev);
        if (permCtx == null) permCtx = new BydPermissionContext(c.getApplicationContext());
        Object found = null;
        for (String cls : classCandidates(dev)) {
            try {
                Class<?> k = Class.forName(cls);
                Method gi = k.getMethod("getInstance", Context.class);
                Object o = gi.invoke(null, permCtx);
                if (o != null) {
                    found = o;
                    break;
                }
            } catch (Throwable ignored) {
            }
        }
        CACHE.put(dev, found);
        return found;
    }

    /** Cihaz uzerinde int donen getXxx() metodunu cagirir; yoksa Long.MIN_VALUE. */
    private static long readInt(Context c, String dev, String method) {
        Object obj = device(c, dev);
        if (obj == null) return Long.MIN_VALUE;
        String key = dev + "#" + method;
        try {
            Method m = METHODS.get(key);
            if (m == null) {
                m = obj.getClass().getMethod(method);
                METHODS.put(key, m);
            }
            Object r = m.invoke(obj);
            if (r instanceof Number) return ((Number) r).longValue();
        } catch (Throwable ignored) {
        }
        return Long.MIN_VALUE;
    }

    /** Batarya doluluk yuzdesi (0-100), yoksa -1. */
    public static int soc(Context c) {
        long v = readInt(c, "statistic", "getElecPercentageValue");
        if (v == Long.MIN_VALUE) v = readInt(c, "energy", "getElecPercentageValue");
        if (v == Long.MIN_VALUE) return -1;
        if (v > 100 && v <= 1000) return (int) (v / 10);
        return (int) Math.max(0, Math.min(100, v));
    }

    /** 12V aku voltaji (V, 1 ondalik), yoksa -1. */
    public static double auxVolt(Context c) {
        long v = readInt(c, "ota", "getBatteryPowerVoltage");
        if (v == Long.MIN_VALUE) v = readInt(c, "power", "getBatteryPowerVoltage");
        if (v == Long.MIN_VALUE) return -1;
        if (v > 1000) return v / 1000.0;
        if (v > 100) return v / 10.0;
        return v;
    }

    /** Gosterilen menzil (km), yoksa -1. */
    public static int range(Context c) {
        long v = readInt(c, "statistic", "getElecDrivingRangeValue");
        if (v == Long.MIN_VALUE) return -1;
        if (v > 10000) return (int) (v / 10);
        return (int) v;
    }

    /** Sarj kalan sure (dk), yoksa -1. */
    public static int chargeRestMin(Context c) {
        long v = readInt(c, "charging", "getChargingRestTime");
        if (v == Long.MIN_VALUE) return -1;
        return (int) v;
    }

    /** Hangi cihaz siniflari var (tani icin). */
    public static String probe(Context c) {
        StringBuilder sb = new StringBuilder();
        for (String dev : new String[]{"statistic", "energy", "ota", "power", "charging", "ac", "bodywork"}) {
            Object o = device(c, dev);
            sb.append(dev).append('=').append(o != null ? "var" : "yok").append(' ');
        }
        return sb.toString().trim();
    }

    public static void clearCache() {
        CACHE.clear();
        METHODS.clear();
        permCtx = null;
    }
}
