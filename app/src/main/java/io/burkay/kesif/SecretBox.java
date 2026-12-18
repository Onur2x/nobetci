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
 * Kayit bicimi: "enc1:" + base64(iv[12] || sifreli metin || tag).
 *
 * Fail-secure: sifreleme BASARISIZ olursa duz metin KAYDEDILMEZ; yazma reddedilir
 * ve eski deger korunur. Sifreleme sonrasi cozup dogrulama yapilmadan kayit
 * degistirilmez. Duz metin geri donus yolu yoktur (eski duz kayitlar bir kez
 * migrate() ile sifrelenir; migrate basarisizsa eski kayda dokunulmaz).
 */
public final class SecretBox {

    private static final String TAG = "SecretBox";
    private static final String ALIAS = "nobetci_creds_v1";
    static final String PREFIX = "enc1:";
    private static final String[] KEYS = {"byd_user", "byd_pass", "byd_pin"};

    /** Testler icin soyutlanmis sifreleme saglayicisi. */
    interface Codec {
        String enc(String plain) throws Exception;

        String dec(String cipher) throws Exception;
    }

    /** Atomik yazma hedefi (testler icin soyutlanmis; gercekte SharedPreferences commit). */
    interface Store {
        boolean commit(String[] keys, String[] encs);
    }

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

    private static final Codec KEYSTORE_CODEC = new Codec() {
        @Override
        public String enc(String plain) throws Exception {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key());
            byte[] iv = c.getIV();
            byte[] ct = c.doFinal(plain.getBytes("UTF-8"));
            byte[] out = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(ct, 0, out, iv.length, ct.length);
            return PREFIX + Base64.encodeToString(out, Base64.NO_WRAP);
        }

        @Override
        public String dec(String v) throws Exception {
            byte[] all = Base64.decode(v.substring(PREFIX.length()), Base64.NO_WRAP);
            if (all.length <= 12 + 16) throw new Exception("kisa sifreli kayit");
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, all, 0, 12));
            byte[] pt = c.doFinal(all, 12, all.length - 12);
            return new String(pt, "UTF-8");
        }
    };

    /**
     * Sifreler. Bos metin -> "" (saklanacak sifir yok). Zaten sifreli (enc1:) -> aynen.
     * Hata halinde null doner; ASLA duz metin dondurmez.
     */
    public static String encrypt(String plain) {
        return encryptWith(KEYSTORE_CODEC, plain);
    }

    static String encryptWith(Codec codec, String plain) {
        if (plain == null || plain.isEmpty()) return "";
        if (plain.startsWith(PREFIX)) return plain;
        try {
            String enc = codec.enc(plain);
            if (enc == null || !enc.startsWith(PREFIX)) {
                try { Log.w(TAG, "encrypt bicim hatasi"); } catch (Throwable ignored) {}
                return null;
            }
            return enc;
        } catch (Throwable t) {
            // Sirri veya anahtar malzemesini loglama; yalniz istisna sinifi.
            try { Log.w(TAG, "encrypt hata: " + t.getClass().getSimpleName()); } catch (Throwable ignored) {}
            return null;
        }
    }

    /** Bos/sifresiz degeri cozer. Cozulemezse "" doner; ayrim icin decryptOrNull kullanin. */
    public static String decrypt(String v) {
        String r = decryptOrNull(v);
        return r == null ? "" : r;
    }

    /**
     * null = cozulemedi (bozuk sifreli kayit veya Keystore anahtari kayip/gecersiz).
     * Sifreli olmayan eski duz kayit aynen doner (migrate once calisir).
     */
    public static String decryptOrNull(String v) {
        if (v == null || v.isEmpty()) return "";
        if (!v.startsWith(PREFIX)) return v;
        try {
            return KEYSTORE_CODEC.dec(v);
        } catch (Throwable t) {
            try { Log.w(TAG, "decrypt hata: " + t.getClass().getSimpleName()); } catch (Throwable ignored) {}
            return null;
        }
    }

    /** Codec ile cozer; bos/sifresiz aynen doner, hata halinde null. */
    static String decryptWith(Codec codec, String v) {
        if (v == null || v.isEmpty()) return "";
        if (!v.startsWith(PREFIX)) return v;
        try {
            return codec.dec(v);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Tek bir eski duz kaydi sifreli hale cevirir. Sifreleme veya dogrulama
     * basarisizsa ESKI DEGER AYNEN kalir (veri kaybi/duz metne dusme yok).
     */
    static String migrateValue(Codec codec, String v) {
        if (v == null || v.isEmpty() || v.startsWith(PREFIX)) return v;
        try {
            String enc = encryptWith(codec, v);
            if (enc == null || !enc.startsWith(PREFIX)) return v;
            String back = decryptWith(codec, enc);
            if (back == null || !back.equals(v)) return v;
            return enc;
        } catch (Throwable t) {
            return v;
        }
    }

    public static String get(SharedPreferences p, String key) {
        String r = decryptOrNull(p.getString(key, ""));
        return r == null ? "" : r;
    }

    /** Kayit var ama cozulemiyor mu? (Keystore anahtari kaybi / bozuk veri teshisi) */
    public static boolean broken(SharedPreferences p, String key) {
        String v = p.getString(key, "");
        return v != null && !v.isEmpty() && decryptOrNull(v) == null;
    }

    public static boolean present(SharedPreferences p, String key) {
        String v = p.getString(key, "");
        return v != null && !v.isEmpty();
    }

    /**
     * Tek bir degeri sifreleyip editore koyar. Sifreleme basarisizsa editore
     * DOKUNMAZ ve false doner (duz metin yazilmaz).
     */
    public static boolean put(SharedPreferences.Editor ed, String key, String plain) {
        String enc = encrypt(plain);
        if (enc == null) return false;
        ed.putString(key, enc);
        return true;
    }

    /**
     * Uc BYD alanini birlikte, atomik olarak kaydeder: hepsi once sifrelenir,
     * cozulup dogrulanir, sonra tek commit ile yazilir. Herhangi bir adim
     * basarisizsa mevcut kayitlar aynen korunur.
     * Donus: null = basarili, aksi halde kullaniciya gosterilecek hata.
     */
    public static synchronized String saveAll(final SharedPreferences p, final String[] keys, String[] plains) {
        return saveAllWith(KEYSTORE_CODEC, keys, plains, new Store() {
            @Override
            public boolean commit(String[] ks, String[] encs) {
                SharedPreferences.Editor ed = p.edit();
                for (int i = 0; i < ks.length; i++) ed.putString(ks[i], encs[i]);
                return ed.commit();
            }
        });
    }

    /** Saf kaydetme akisi: hepsi sifrelenir+dogrulanir; hata halinde Store HIC cagrilmaz. */
    static String saveAllWith(Codec codec, String[] keys, String[] plains, Store store) {
        if (keys == null || plains == null || keys.length != plains.length) return "gecersiz kayit";
        String[] encs = new String[keys.length];
        for (int i = 0; i < keys.length; i++) {
            String plain = plains[i] == null ? "" : plains[i];
            String enc = encryptWith(codec, plain);
            if (enc == null) {
                return "sifreleme basarisiz: anahtar deposu kullanilamiyor; eski bilgiler korundu";
            }
            String back = decryptWith(codec, enc);
            if (back == null || !back.equals(plain)) {
                return "sifreleme dogrulanamadi; eski bilgiler korundu";
            }
            encs[i] = enc;
        }
        if (!store.commit(keys, encs)) return "kayit yazilamadi; eski bilgiler korundu";
        return null;
    }

    /**
     * Eski duz kayitlari sifreli hale getirir. Her alan icin once sifrele,
     * sonra cozup eski degerle karsilastir; eslesmezse o alana DOKUNMA.
     */
    public static synchronized void migrate(SharedPreferences p) {
        try {
            SharedPreferences.Editor ed = null;
            for (String k : KEYS) {
                String v = p.getString(k, "");
                if (v == null || v.isEmpty() || v.startsWith(PREFIX)) continue;
                String enc = migrateValue(KEYSTORE_CODEC, v);
                if (enc == null || !enc.startsWith(PREFIX) || enc.equals(v)) continue;
                if (ed == null) ed = p.edit();
                ed.putString(k, enc);
            }
            if (ed != null) ed.commit();
        } catch (Throwable t) {
            try { Log.w(TAG, "migrate hata: " + t.getClass().getSimpleName()); } catch (Throwable ignored) {}
        }
    }

    public static boolean isEncrypted(SharedPreferences p, String key) {
        String v = p.getString(key, "");
        return v != null && v.startsWith(PREFIX);
    }
}
