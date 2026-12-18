package io.burkay.kesif;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.util.Base64;

import org.junit.Test;

import java.nio.charset.StandardCharsets;

/** SecretBox fail-secure, sifreleme dogrulama ve eski duz kayit migrasyonu testleri. */
public class SecretBoxTest {

    /** Test codec: "enc1:" + base64(ters metin). */
    private static final SecretBox.Codec GOOD = new SecretBox.Codec() {
        @Override
        public String enc(String plain) {
            return SecretBox.PREFIX + java.util.Base64.getEncoder()
                    .encodeToString(plain.getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public String dec(String cipher) {
            return new String(java.util.Base64.getDecoder()
                    .decode(cipher.substring(SecretBox.PREFIX.length())), StandardCharsets.UTF_8);
        }
    };

    private static final SecretBox.Codec FAIL_ENC = new SecretBox.Codec() {
        @Override
        public String enc(String plain) throws Exception {
            throw new Exception("keystore yok");
        }

        @Override
        public String dec(String cipher) {
            return cipher;
        }
    };

    private static final SecretBox.Codec PLAIN_ENC = new SecretBox.Codec() {
        @Override
        public String enc(String plain) {
            return plain; // bicim hatasi: enc1: oneki yok
        }

        @Override
        public String dec(String cipher) {
            return cipher;
        }
    };

    private static final SecretBox.Codec MISMATCH_DEC = new SecretBox.Codec() {
        @Override
        public String enc(String plain) {
            return SecretBox.PREFIX + java.util.Base64.getEncoder()
                    .encodeToString(plain.getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public String dec(String cipher) {
            return "baska deger";
        }
    };

    @Test
    public void encryptionFailureNeverReturnsPlaintext() {
        assertNull(SecretBox.encryptWith(FAIL_ENC, "gizli-parola"));
        assertNull(SecretBox.encryptWith(PLAIN_ENC, "gizli-parola"));
        assertEquals("", SecretBox.encryptWith(FAIL_ENC, ""));
        // zaten sifreli deger aynen korunur
        String enc = SecretBox.encryptWith(GOOD, "gizli");
        assertEquals(enc, SecretBox.encryptWith(FAIL_ENC, enc));
    }

    @Test
    public void saveRejectsWhenEncryptionOrVerificationFails() {
        final boolean[] called = {false};
        SecretBox.Store store = (keys, encs) -> {
            called[0] = true;
            return true;
        };
        String err = SecretBox.saveAllWith(FAIL_ENC,
                new String[]{"byd_user", "byd_pass"}, new String[]{"a@b.c", "sifre"}, store);
        assertNotNull(err);
        assertFalse("hata halinde yazma yapilmamali", called[0]);

        String err2 = SecretBox.saveAllWith(PLAIN_ENC,
                new String[]{"byd_user", "byd_pass"}, new String[]{"a@b.c", "sifre"}, store);
        assertNotNull(err2);
        assertFalse(called[0]);

        String err3 = SecretBox.saveAllWith(MISMATCH_DEC,
                new String[]{"byd_user"}, new String[]{"a@b.c"}, store);
        assertNotNull(err3);
        assertFalse("cozup dogrulama uyusmazsa yazma yapilmamali", called[0]);
    }

    @Test
    public void saveWritesOnlyEncryptedVerifiedValues() {
        final String[][] written = {null};
        SecretBox.Store store = (keys, encs) -> {
            written[0] = encs.clone();
            return true;
        };
        String err = SecretBox.saveAllWith(GOOD,
                new String[]{"byd_user", "byd_pass"}, new String[]{"a@b.c", "sifre"}, store);
        assertNull(err);
        assertNotNull(written[0]);
        for (String e : written[0]) {
            assertTrue(e.startsWith(SecretBox.PREFIX));
            assertFalse(e.contains("sifre"));
            assertFalse(e.contains("a@b.c"));
        }
        assertEquals("sifre", SecretBox.decryptWith(GOOD, written[0][1]));
    }

    @Test
    public void storeCommitFailureReported() {
        String err = SecretBox.saveAllWith(GOOD, new String[]{"byd_user"}, new String[]{"a@b.c"},
                (keys, encs) -> false);
        assertNotNull(err);
    }

    @Test
    public void migrationPreservesOldValueOnFailure() {
        assertEquals("duz-parola", SecretBox.migrateValue(FAIL_ENC, "duz-parola"));
        assertEquals("duz-parola", SecretBox.migrateValue(PLAIN_ENC, "duz-parola"));
        assertEquals("duz-parola", SecretBox.migrateValue(MISMATCH_DEC, "duz-parola"));
        assertEquals("", SecretBox.migrateValue(FAIL_ENC, ""));
    }

    @Test
    public void migrationEncryptsPlaintextAndKeepsEncrypted() {
        String enc = SecretBox.migrateValue(GOOD, "duz-parola");
        assertTrue(enc.startsWith(SecretBox.PREFIX));
        assertFalse(enc.equals("duz-parola"));
        assertEquals("duz-parola", SecretBox.decryptWith(GOOD, enc));
        // zaten sifreli olan aynen kalir (yeniden sifrelenmez)
        assertEquals(enc, SecretBox.migrateValue(GOOD, enc));
        // eski kayit bozuksa null doner, bos degil
        assertNull(SecretBox.decryptWith(GOOD, SecretBox.PREFIX + "!!bozuk!!"));
        assertEquals("eski-duz", SecretBox.decryptWith(GOOD, "eski-duz"));
    }
}
