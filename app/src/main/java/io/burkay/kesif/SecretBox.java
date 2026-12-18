package io.burkay.kesif;

import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import android.util.Log;

import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Hassas ayarlari (BYD hesabi) Android Keystore icindeki AES-256-GCM anahtariyla sifreler.
 * Keystore kullanilamazsa (bazi eski/ozel ROM'lar) duz metne duser; uygulama calismaya devam eder.
 * Kayit bicimi: "enc1:" + base64(iv[12] || sifreli metin || tag).
 */
public final class SecretBox {

    private static final String TAG = "SecretBox";
    private static final String ALIAS = "nobetci_creds_v1";
    private static final String PREFIX = "enc1:";
    private static final String[] KEYS = {"byd_user", "byd_pass", "byd_pin"};

    private SecretBox() {
    }

    private static synchronized SecretKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        KeyStore.Entry e = ks.getEntry(ALIAS, null);
        if (e instanceof KeyStore.SecretKeyEntry) return ((KeyStore.SecretKeyEntry) e).getSecretKey();
        KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        kg.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return kg.generateKey();
    }

    public static String encrypt(String plain) {
        if (plain == null || plain.isEmpty() || plain.startsWith(PREFIX)) return plain;
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key());
            byte[] iv = c.getIV();
            byte[] ct = c.doFinal(plain.getBytes("UTF-8"));
            byte[] out = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(ct, 0, out, iv.length, ct.length);
            return PREFIX + Base64.encodeToString(out, Base64.NO_WRAP);
        } catch (Throwable t) {
            Log.w(TAG, "encrypt hata: " + t);
            return plain;
        }
    }

    public static String decrypt(String v) {
        if (v == null || v.isEmpty()) return "";
        if (!v.startsWith(PREFIX)) return v;
        try {
            byte[] all = Base64.decode(v.substring(PREFIX.length()), Base64.NO_WRAP);
            int ivLen = 12;
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, all, 0, ivLen));
            byte[] pt = c.doFinal(all, ivLen, all.length - ivLen);
            return new String(pt, "UTF-8");
        } catch (Throwable t) {
            Log.w(TAG, "decrypt hata: " + t);
            return "";
        }
    }

    public static String get(SharedPreferences p, String key) {
        return decrypt(p.getString(key, ""));
    }

    public static void put(SharedPreferences.Editor ed, String key, String plain) {
        ed.putString(key, encrypt(plain));
    }

    /** Eski duz kayitlari sifreli hale getirir; basarisiz olan kayda dokunmaz. */
    public static synchronized void migrate(SharedPreferences p) {
        try {
            SharedPreferences.Editor ed = p.edit();
            boolean dirty = false;
            for (String k : KEYS) {
                String v = p.getString(k, "");
                if (v != null && !v.isEmpty() && !v.startsWith(PREFIX)) {
                    String enc = encrypt(v);
                    if (enc != null && enc.startsWith(PREFIX)) {
                        ed.putString(k, enc);
                        dirty = true;
                    }
                }
            }
            if (dirty) ed.apply();
        } catch (Throwable t) {
            Log.w(TAG, "migrate hata: " + t);
        }
    }

    public static boolean isEncrypted(SharedPreferences p, String key) {
        String v = p.getString(key, "");
        return v != null && v.startsWith(PREFIX);
    }
}
