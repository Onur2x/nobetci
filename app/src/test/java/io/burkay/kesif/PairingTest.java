package io.burkay.kesif;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.json.JSONObject;
import org.junit.Test;

/** Eslestirme sifreleme testleri: tur, kod normalizasyonu, yanlis kod, kurcalama. */
public class PairingTest {

    private static final String KEY = "0123456789abcdef0123456789abcdef";
    private static final String TOPIC = "nobetci-brky-8k3v7q";
    private static final long NOW = 1_800_000_000L;

    @Test
    public void roundTripReturnsKeyAndTopic() throws Exception {
        String code = Pairing.generateCode();
        String blob = Pairing.encode(code, KEY, TOPIC, NOW);
        assertTrue(blob.startsWith("P1."));
        assertEquals(4, blob.split("\\.").length);
        JSONObject o = new JSONObject(Pairing.decode(code, blob));
        assertEquals(1, o.getInt("v"));
        assertEquals(KEY, o.getString("k"));
        assertEquals(TOPIC, o.getString("tp"));
        assertEquals(NOW, o.getLong("ts"));
    }

    @Test
    public void codeNormalizationAcceptsHumanTypos() throws Exception {
        String code = "AB12CD34";
        String blob = Pairing.encode(code, KEY, TOPIC, NOW);
        // kucuk harf, tire/bosluk ve karistirilabilen harfler (0/O, 1/I/L, V/U)
        assertEquals(Pairing.decode("ab12-cd34", blob), Pairing.decode("AB12CD34", blob));
        assertEquals("001112VV", Pairing.normalizeCode("0o1il2uv"));
        assertEquals("", Pairing.normalizeCode(null));
    }

    @Test
    public void wrongCodeFails() throws Exception {
        String blob = Pairing.encode("AB12CD34", KEY, TOPIC, NOW);
        try {
            Pairing.decode("ZZ99ZZ99", blob);
            fail("yanlis kodla cozulmemeli");
        } catch (Exception expected) {
            // AEADBadTagException beklenir
        }
    }

    @Test
    public void tamperedBlobFails() throws Exception {
        String blob = Pairing.encode("AB12CD34", KEY, TOPIC, NOW);
        String[] p = blob.split("\\.");
        char[] ct = p[3].toCharArray();
        ct[0] = ct[0] == 'A' ? 'B' : 'A';
        String bad = p[0] + "." + p[1] + "." + p[2] + "." + new String(ct);
        try {
            Pairing.decode("AB12CD34", bad);
            fail("degistirilmis sifreli metin acilmamali");
        } catch (Exception expected) {
            // AEADBadTagException beklenir
        }
    }

    @Test
    public void invalidInputsRejected() {
        try {
            Pairing.encode("KISA", KEY, TOPIC, NOW);
            fail("kisa kod kabul edilmemeli");
        } catch (Exception expected) {
            assertTrue(expected instanceof IllegalArgumentException);
        }
        try {
            Pairing.encode("AB12CD34", "kisa", TOPIC, NOW);
            fail("kisa anahtar kabul edilmemeli");
        } catch (Exception expected) {
            assertTrue(expected instanceof IllegalArgumentException);
        }
        try {
            Pairing.decode("AB12CD34", "XY.abc.def.ghi");
            fail("gecersiz onek kabul edilmemeli");
        } catch (Exception expected) {
            assertTrue(expected instanceof IllegalArgumentException);
        }
    }

    @Test
    public void generatedCodesAreEightCharsFromAlphabet() {
        for (int i = 0; i < 50; i++) {
            String c = Pairing.generateCode();
            assertEquals(Pairing.CODE_LEN, c.length());
            assertTrue(c.matches("[0-9A-HJKMNP-TV-Z]{8}"));
            assertFalse(c.contains("I") || c.contains("L") || c.contains("O") || c.contains("U"));
        }
    }

    @Test
    public void sameKeyWithDifferentSaltGivesDifferentBlobs() throws Exception {
        String a = Pairing.encode("AB12CD34", KEY, TOPIC, NOW);
        String b = Pairing.encode("AB12CD34", KEY, TOPIC, NOW);
        assertFalse(a.equals(b));
    }
}
