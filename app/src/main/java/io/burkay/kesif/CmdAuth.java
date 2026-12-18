package io.burkay.kesif;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.util.Iterator;
import java.util.TreeSet;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Telefon komutlari icin imza dogrulama.
 * PWA, ayarlarda "komut anahtari" girildiyse her komuta ts + nonce + HMAC-SHA256 ekler.
 * Arac tarafinda da ayni anahtar (prefs: cmd_key) girildiyse imzasiz/eski/tekrar
 * komutlar reddedilir. Anahtar bos ise eski davranis surer (imzasiz kabul).
 */
public final class CmdAuth {

    public static final long WINDOW_SEC = 300;
    private static final int MAX_NONCES = 400;
    /** Devingen pencere: kabul edilen en buyuk ts farki (ileri/geri saat kaymasi). */
    private static final String PREFS = "ayar";

    private CmdAuth() {
    }

    /** cmd_key bos degilse true: komutlar imzali olmak zorunda. */
    public static boolean required(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String k = p.getString("cmd_key", "");
        return k != null && !k.trim().isEmpty();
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

    /**
     * Komutu dogrular. null = kabul; aksi halde red nedeni.
     * Anahtar bos ise (eski kurulum) dogrulama yapilmaz ve null doner.
     */
    public static String verify(Context c, JSONObject cj, long nowSec) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String key = p.getString("cmd_key", "");
        if (key == null || key.trim().isEmpty()) return null;
        key = key.trim();
        long ts = cj.optLong("ts", 0);
        String nonce = cj.optString("nonce", "");
        String sig = cj.optString("sig", "");
        if (ts <= 0 || nonce.length() < 8 || nonce.length() > 64 || sig.length() != 64) {
            return "imza yok";
        }
        if (Math.abs(nowSec - ts) > WINDOW_SEC) return "zaman asimi";
        String expect = hmacHex(key, ts + "|" + nonce + "|" + canonical(cj));
        if (!constantTimeEq(expect, sig.toLowerCase())) return "imza gecersiz";
        // Kalici nonce defteri (prefs): ayni nonce bir daha kabul edilmez.
        String seen = p.getString("cmd_nonces", "");
        long cutoff = nowSec - WINDOW_SEC * 2;
        StringBuilder keep = new StringBuilder();
        int count = 0;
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
            count++;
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
        p.edit().putString("cmd_nonces", trimmed.toString()).apply();
        return null;
    }
}
