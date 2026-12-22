package io.burkay.kesif;

import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Telefonla komut anahtari eslestirme (kisa kod + ntfy).
 *
 * Arac uygulamasi 8 karakterlik tek kullanimlik bir eslestirme kodu uretir,
 * komut anahtarini bu koddan PBKDF2-HMAC-SHA256 ile turetilen anahtarla
 * AES-256-GCM kullanarak sifreler ve ntfy konusuna "ESLESTIRME" basligiyla
 * koyar. Telefondaki PWA ayni kodu girer, sifreyi acar ve anahtari kendi
 * deposuna yazar. Boylece 32 karakterlik anahtar telefonda elle yazilmaz;
 * ntfy uzerinde anahtar duz metin olarak gorunmez.
 *
 * Guvenlik: kodu bilmeyen (ntfy konusunu dinleyen) biri sifreli metni cozemez;
 * 40 bitlik kod + 120000 PBKDF2 iterasyonu cevrimdisi denemeyi pahali kilar.
 * Eslestirme mesaji 15 dakika gecerlidir. Imzasiz komut kabulu degismez:
 * bu sinif yalnizca anahtarin telefona guvenli tasinmasini saglar.
 *
 * Bicim: "P1.<b64(tuz)>.<b64(iv)>.<b64(sifreli)>"; acilan JSON: {v,k,tp,ts}.
 */
public final class Pairing {

    public static final String TITLE = "ESLESTIRME";
    public static final String PREFIX = "P1";
    public static final String AAD = "nobetci-pair-v1";
    public static final int ITER = 120000;
    public static final int CODE_LEN = 8;
    public static final long MAX_AGE_SEC = 900;
    /** Crockford base32: karistirilabilen I, L, O, U harfleri kullanilmaz. */
    private static final String ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
    private static final SecureRandom RNG = new SecureRandom();

    private Pairing() {
    }

    /** 8 karakterlik tek kullanimlik eslestirme kodu (40 bit). */
    public static String generateCode() {
        StringBuilder sb = new StringBuilder(CODE_LEN);
        for (int i = 0; i < CODE_LEN; i++) sb.append(ALPHABET.charAt(RNG.nextInt(ALPHABET.length())));
        return sb.toString();
    }

    /** Kodu tekil hale getirir: buyuk harf, bosluk/tire at, O->0, I/L->1, U->V. */
    public static String normalizeCode(String code) {
        if (code == null) return "";
        String s = code.trim().toUpperCase(java.util.Locale.US);
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == 'O') ch = '0';
            else if (ch == 'I' || ch == 'L') ch = '1';
            else if (ch == 'U') ch = 'V';
            if ((ch >= '0' && ch <= '9') || (ch >= 'A' && ch <= 'Z')) sb.append(ch);
        }
        return sb.toString();
    }

    /** Anahtari kodla sifreleyip "P1.<tuz>.<iv>.<sifreli>" metnini uretir. */
    public static String encode(String code, String key, String topic, long tsSec) throws Exception {
        String c = normalizeCode(code);
        if (c.length() != CODE_LEN) throw new IllegalArgumentException("eslestirme kodu 8 karakter olmali");
        if (key == null || key.trim().length() < 16) {
            throw new IllegalArgumentException("komut anahtari en az 16 karakter olmali");
        }
        JSONObject o = new JSONObject();
        o.put("v", 1);
        o.put("k", key.trim());
        o.put("tp", topic == null ? "" : topic.trim());
        o.put("ts", tsSec);
        byte[] salt = new byte[16];
        byte[] iv = new byte[12];
        RNG.nextBytes(salt);
        RNG.nextBytes(iv);
        byte[] ct = crypt(Cipher.ENCRYPT_MODE, c, salt, iv, o.toString().getBytes(StandardCharsets.UTF_8));
        Base64.Encoder b64 = Base64.getEncoder();
        return PREFIX + "." + b64.encodeToString(salt) + "." + b64.encodeToString(iv) + "."
                + b64.encodeToString(ct);
    }

    /** Telefon (PWA) tarafinin cozme isleminin Java karsiligi; test/dogrulama icin. */
    public static String decode(String code, String blob) throws Exception {
        String c = normalizeCode(code);
        if (c.length() != CODE_LEN) throw new IllegalArgumentException("eslestirme kodu 8 karakter olmali");
        String[] p = blob == null ? new String[0] : blob.trim().split("\\.");
        if (p.length != 4 || !PREFIX.equals(p[0])) {
            throw new IllegalArgumentException("eslesme verisi gecersiz");
        }
        Base64.Decoder d = Base64.getDecoder();
        byte[] salt = d.decode(p[1]);
        byte[] iv = d.decode(p[2]);
        byte[] ct = d.decode(p[3]);
        if (salt.length < 16 || iv.length != 12) throw new IllegalArgumentException("eslesme verisi gecersiz");
        byte[] pt = crypt(Cipher.DECRYPT_MODE, c, salt, iv, ct);
        return new String(pt, StandardCharsets.UTF_8);
    }

    private static byte[] crypt(int mode, String code, byte[] salt, byte[] iv, byte[] input)
            throws Exception {
        SecretKeyFactory kf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
        SecretKey sk = kf.generateSecret(new PBEKeySpec(code.toCharArray(), salt, ITER, 256));
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, new SecretKeySpec(sk.getEncoded(), "AES"), new GCMParameterSpec(128, iv));
        cipher.updateAAD(AAD.getBytes(StandardCharsets.UTF_8));
        return cipher.doFinal(input);
    }
}
