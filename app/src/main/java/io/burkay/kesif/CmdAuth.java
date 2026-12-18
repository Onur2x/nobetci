package io.burkay.kesif;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.security.SecureRandom;
import java.util.Iterator;
import java.util.TreeSet;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Telefon komutlari icin zorunlu imza dogrulama.
 *
 * PWA her komuta cid + ts + nonce + HMAC-SHA256 ekler. Arac tarafinda cmd_key
 * tanimli degilse, zayifsa, imza yoksa, zaman asimi varsa veya nonce daha once
 * kullanildiysa komut reddedilir. Imzasiz kabul (eski davranis) YOKTUR.
 *
 * Anahtar ayarlardan "uret" ile rastgele olusturulur (32 hex = 128 bit) veya
 * en az 16 karakterlik guclu bir deger girilir. Anahtar degistirmek (rotation)
 * eski anahtari aninda gecersiz kilar ve nonce defterini temizler.
 *
 * Not: HMAC komutun butunlugunu ve kaynagini korur; ele gecirilmis tarayiciyi
 * veya cihazi korumaz (bkz. SECURITY.md).
 */
public final class CmdAuth {

    public static final long WINDOW_SEC = 300;
    public static final int MIN_KEY_LEN = 16;
    private static final int MAX_NONCES = 400;
    private static final String PREFS = "ayar";
    private static final Object LOCK = new Object();
    private static final String[] WEAK = {
            "12345678", "1234567890", "password", "qwertyuiop",
            "komutanahtari", "changeme", "admin123456", "nobetci"
    };

    private CmdAuth() {
    }

    /** Kalici nonce defteri (testler icin soyutlanmis). */
    public interface NonceStore {
        /** "nonce:ts,nonce:ts,..." bicimini dondurur. */
        String load();

        /** Yeni defteri kalici olarak yazar; basariliysa true. */
        boolean save(String value);
    }

    /** Anahtar zayif mi (kisa, tek karakter tekrari veya bilinen zayif deger)? */
    public static boolean weak(String key) {
        if (key == null) return true;
        String k = key.trim();
        if (k.length() < MIN_KEY_LEN) return true;
        boolean allSame = true;
        for (int i = 1; i < k.length(); i++) {
            if (k.charAt(i) != k.charAt(0)) {
                allSame = false;
                break;
            }
        }
        if (allSame) return true;
        String low = k.toLowerCase(java.util.Locale.US);
        for (String w : WEAK) {
            if (low.equals(w) || low.startsWith(w)) return true;
        }
        return false;
    }

    public static String key(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String k = p.getString("cmd_key", "");
        return k == null ? "" : k.trim();
    }

    /** Komutlar her zaman imzali olmak zorundadir; arayuzde durum gostergesi icin. */
    public static boolean required(Context c) {
        return true;
    }

    /** Anahtar tanimli ve guclu mu? (Status.json "cmdKey" alani) */
    public static boolean provisioned(Context c) {
        String k = key(c);
        return !k.isEmpty() && !weak(k);
    }

    /** 128 bit rastgele komut anahtari (32 hex karakter). */
    public static String generateKey() {
        byte[] b = new byte[16];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x & 0xff));
        return sb.toString();
    }

    /**
     * Anahtari kaydeder (provisioning / rotation). Zayif anahtar reddedilir.
     * Basarida nonce defteri temizlenir ve eski anahtar gecersiz olur.
     * Donus: null = basarili, aksi halde hata metni.
     */
    public static String setKey(Context c, String newKey) {
        String k = newKey == null ? "" : newKey.trim();
        if (k.isEmpty()) return "komut anahtari bos olamaz";
        if (weak(k)) return "komut anahtari zayif (en az " + MIN_KEY_LEN + " karakter, tahmin edilebilir olmamali)";
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        boolean ok = p.edit().putString("cmd_key", k).putString("cmd_nonces", "").commit();
        if (!ok) return "komut anahtari kaydedilemedi";
        Diag.event(c, "cmd", "info", "KEY_SET", "rotation");
        return null;
    }

    /** JS tarafiyla ayni kanonik JSON: anahtarlar sirali, sig alani haric, bosluksuz. */
    public static String canonical(JSONObject o) {
        TreeSet<String> keys = new TreeSet<>();
        Iterator<String> it = o.keys();
        while (it.hasNext()) {
            String k = it.next();
            if ("sig".equals(k)) continue;
            Object v = o.opt(k);
            if (v == null || v == JSONObject.NULL) continue;
            keys.add(k);
        }
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (String k : keys) {
            Object v = o.opt(k);
            if (!first) sb.append(',');
            first = false;
            sb.append(JSONObject.quote(k)).append(':');
            if (v instanceof String) {
                sb.append(JSONObject.quote((String) v));
            } else if (v instanceof Boolean) {
                sb.append(((Boolean) v) ? "true" : "false");
            } else if (v instanceof Number) {
                double d = ((Number) v).doubleValue();
                if (d == Math.rint(d) && !Double.isInfinite(d) && Math.abs(d) < 1e15) {
                    sb.append((long) d);
                } else {
                    sb.append(String.valueOf(v));
                }
            } else if (v instanceof JSONObject) {
                sb.append(canonical((JSONObject) v));
            } else {
                sb.append(JSONObject.quote(String.valueOf(v)));
            }
        }
        return sb.append('}').toString();
    }

    public static String hmacHex(String key, String msg) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes("UTF-8"), "HmacSHA256"));
            byte[] out = mac.doFinal(msg.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : out) sb.append(String.format("%02x", b & 0xff));
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    private static boolean constantTimeEq(String a, String b) {
        if (a == null || b == null || a.length() != b.length()) return false;
        int r = 0;
        for (int i = 0; i < a.length(); i++) r |= a.charAt(i) ^ b.charAt(i);
        return r == 0;
    }

    /** Arac prefs'indeki anahtar/defter ile dogrular. null = kabul; aksi halde red nedeni. */
    public static String verify(final Context c, JSONObject cj, long nowSec) {
        String k = key(c);
        if (k.isEmpty()) return "komut anahtari ayarlanmamis";
        if (weak(k)) return "komut anahtari zayif";
        final SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        synchronized (LOCK) {
            return verifyPure(k, cj, nowSec, new NonceStore() {
                @Override
                public String load() {
                    String s = p.getString("cmd_nonces", "");
                    return s == null ? "" : s;
                }

                @Override
                public boolean save(String value) {
                    // commit() = senkron ve kalici: komut calistirilmadan once nonce diske yazilir.
                    return p.edit().putString("cmd_nonces", value).commit();
                }
            });
        }
    }

    /**
     * Saf dogrulama cekirdegi (Android bagimsizligi icin test edilebilir).
     * Nonce, komut kabul edilmeden ONCE kalici olarak tuketilir; kaydedilemezse
     * komut reddedilir (fail-closed). Ayni anda gelen ayni nonce ikinci kez gecmez.
     */
    public static synchronized String verifyPure(String key, JSONObject cj, long nowSec, NonceStore store) {
        if (key == null || key.trim().isEmpty()) return "komut anahtari ayarlanmamis";
        String k = key.trim();
        if (weak(k)) return "komut anahtari zayif";
        long ts = cj.optLong("ts", 0);
        String nonce = cj.optString("nonce", "");
        String sig = cj.optString("sig", "");
        String cid = cj.optString("cid", "");
        if (cid.length() > 0 && (cid.length() < 8 || cid.length() > 64)) return "gecersiz komut kimligi";
        if (ts <= 0 || nonce.length() < 8 || nonce.length() > 64 || sig.length() != 64) {
            return "imza yok";
        }
        if (Math.abs(nowSec - ts) > WINDOW_SEC) return "zaman asimi";
        String expect = hmacHex(k, ts + "|" + nonce + "|" + canonical(cj));
        if (expect.isEmpty() || !constantTimeEq(expect, sig.toLowerCase(java.util.Locale.US))) {
            return "imza gecersiz";
        }
        String seen;
        try {
            seen = store.load();
        } catch (Throwable t) {
            return "nonce defteri okunamadi";
        }
        if (seen == null) seen = "";
        long cutoff = nowSec - WINDOW_SEC * 2;
        StringBuilder keep = new StringBuilder();
        for (String part : seen.split(",")) {
            int i = part.indexOf(':');
            if (i <= 0) continue;
            long t;
            try {
                t = Long.parseLong(part.substring(i + 1));
            } catch (Throwable e) {
                continue;
            }
            if (t < cutoff) continue;
            String n = part.substring(0, i);
            if (n.equals(nonce)) return "tekrar (replay)";
            keep.append(part).append(',');
        }
        keep.append(nonce).append(':').append(ts);
        String[] all = keep.toString().split(",");
        StringBuilder trimmed = new StringBuilder();
        int start = Math.max(0, all.length - MAX_NONCES);
        for (int i = start; i < all.length; i++) {
            if (all[i].isEmpty()) continue;
            if (trimmed.length() > 0) trimmed.append(',');
            trimmed.append(all[i]);
        }
        try {
            if (!store.save(trimmed.toString())) return "nonce kaydedilemedi";
        } catch (Throwable t) {
            return "nonce kaydedilemedi";
        }
        return null;
    }
}
