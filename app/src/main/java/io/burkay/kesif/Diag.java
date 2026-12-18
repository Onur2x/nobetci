package io.burkay.kesif;

import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Yapilandirilmis tani olaylari (JSON satirlari): park/events.log.
 * Alanlar: id (olay kimligi), ts (epoch ms), dev (kuruluma ozel rastgele cihaz
 * kimligi), ver (uygulama surumu), comp, sev, res, why.
 * Kimlik bilgileri, PIN, komut anahtari ve ozel token ASLA yazilmaz.
 */
public final class Diag {

    private static final Object LOCK = new Object();
    private static final long MAX_BYTES = 256 * 1024;
    private static volatile String devId;

    private Diag() {
    }

    /** Kuruluma ozel rastgele cihaz kimligi (donanim kimligi degil; prefs: diag_dev). */
    public static String deviceId(Context c) {
        String d = devId;
        if (d != null && !d.isEmpty()) return d;
        try {
            SharedPreferences p = c.getSharedPreferences("ayar", Context.MODE_PRIVATE);
            d = p.getString("diag_dev", "");
            if (d == null || d.length() < 8) {
                byte[] b = new byte[8];
                new SecureRandom().nextBytes(b);
                StringBuilder sb = new StringBuilder();
                for (byte x : b) sb.append(String.format("%02x", x & 0xff));
                d = sb.toString();
                p.edit().putString("diag_dev", d).apply();
            }
            devId = d;
            return d;
        } catch (Throwable t) {
            return "";
        }
    }

    /** Benzersiz olay kimligi: zaman + rastgele (tahmin edilemez). */
    public static String newEventId() {
        byte[] b = new byte[6];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x & 0xff));
        return Long.toString(System.currentTimeMillis(), 36) + "-" + sb;
    }

    public static String appVersion(Context c) {
        try {
            String v = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
            return v == null ? "" : v;
        } catch (Throwable t) {
            return "";
        }
    }

    /** Güvenli kisaltma: satir sonu ve kontrol karakterlerini temizler, uzunlugu sinirlar. */
    static String clean(String s) {
        if (s == null) return "";
        String x = s.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ').trim();
        if (x.length() > 160) x = x.substring(0, 160);
        return x;
    }

    public static void event(Context c, String comp, String sev, String res, String why) {
        if (c == null) return;
        try {
            JSONObject o = new JSONObject();
            o.put("id", newEventId());
            o.put("ts", System.currentTimeMillis());
            o.put("dev", deviceId(c));
            o.put("ver", appVersion(c));
            o.put("comp", clean(comp));
            o.put("sev", clean(sev));
            o.put("res", clean(res));
            if (why != null && !why.isEmpty()) o.put("why", clean(why));
            final String line = o.toString() + "\n";
            synchronized (LOCK) {
                File dir = Store.sub(c, "park");
                File f = new File(dir, "events.log");
                if (f.length() > MAX_BYTES) {
                    File old = new File(dir, "events.log.1");
                    if (old.exists()) old.delete();
                    f.renameTo(old);
                }
                FileOutputStream fos = new FileOutputStream(f, true);
                fos.write(line.getBytes("UTF-8"));
                fos.close();
            }
        } catch (Throwable t) {
            try {
                Log.d("Nobetci/diag", "olay yazilamadi: " + t.getClass().getSimpleName());
            } catch (Throwable ignored) {
            }
        }
    }

    /** Son N olayi okur (TANI icin); yoksa bos metin. */
    public static String tail(Context c, int maxChars) {
        try {
            File f = new File(Store.sub(c, "park"), "events.log");
            if (!f.exists()) return "";
            java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r");
            long len = raf.length();
            long from = Math.max(0, len - maxChars);
            raf.seek(from);
            byte[] b = new byte[(int) (len - from)];
            raf.readFully(b);
            raf.close();
            return new String(b, "UTF-8");
        } catch (Throwable t) {
            return "";
        }
    }

    /** Test/teshis icin hash yardimcisi (secret loglamada kullanilmaz). */
    static String sha256Hex(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] out = md.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte x : out) sb.append(String.format("%02x", x & 0xff));
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    @SuppressWarnings("unused")
    private static String now() {
        return new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(new Date());
    }
}
