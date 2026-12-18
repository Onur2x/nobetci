package io.burkay.kesif;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** CmdAuth saf dogrulama cekirdegi testleri: imza, replay, eszamanlilik, restart, nonce kaybi. */
public class CmdAuthTest {

    private static final String KEY = "0123456789abcdef0123456789abcdef";
    private static final long NOW = 1_800_000_000L;

    private static class MemStore implements CmdAuth.NonceStore {
        String value = "";
        boolean failSave = false;
        boolean failLoad = false;
        int saves = 0;

        @Override
        public synchronized String load() {
            if (failLoad) throw new RuntimeException("okuma hatasi");
            return value;
        }

        @Override
        public synchronized boolean save(String v) {
            if (failSave) return false;
            saves++;
            value = v;
            return true;
        }
    }

    private static JSONObject signed(String cmd, String nonce, long ts, String key) throws Exception {
        JSONObject o = new JSONObject();
        o.put("cmd", cmd);
        o.put("cid", "cid-0123456789abcdef");
        o.put("nonce", nonce);
        o.put("ts", ts);
        String msg = ts + "|" + nonce + "|" + CmdAuth.canonical(o);
        o.put("sig", CmdAuth.hmacHex(key, msg));
        return o;
    }

    @Test
    public void acceptsValidSignature() throws Exception {
        MemStore st = new MemStore();
        JSONObject o = signed("stat", "abcdef0123456789", NOW, KEY);
        assertNull(CmdAuth.verifyPure(KEY, o, NOW, st));
        assertEquals(1, st.saves);
    }

    @Test
    public void rejectsMissingKey() throws Exception {
        JSONObject o = signed("stat", "abcdef0123456789", NOW, KEY);
        assertNotNull(CmdAuth.verifyPure("", o, NOW, new MemStore()));
        assertNotNull(CmdAuth.verifyPure(null, o, NOW, new MemStore()));
    }

    @Test
    public void rejectsWeakKey() throws Exception {
        String weak = "aaaaaaaaaaaaaaaa";
        JSONObject o = signed("stat", "abcdef0123456789", NOW, weak);
        assertEquals("komut anahtari zayif", CmdAuth.verifyPure(weak, o, NOW, new MemStore()));
        JSONObject o2 = signed("stat", "abcdef0123456789", NOW, "password12345678");
        assertEquals("komut anahtari zayif", CmdAuth.verifyPure("password12345678", o2, NOW, new MemStore()));
        assertTrue(CmdAuth.weak("kisa"));
        assertTrue(CmdAuth.weak(""));
        assertTrue(!CmdAuth.weak(CmdAuth.generateKey()));
        assertEquals(32, CmdAuth.generateKey().length());
    }

    @Test
    public void rejectsUnsignedOrTampered() throws Exception {
        JSONObject o = signed("stat", "abcdef0123456789", NOW, KEY);
        o.remove("sig");
        assertNotNull(CmdAuth.verifyPure(KEY, o, NOW, new MemStore()));
        JSONObject o2 = signed("stat", "abcdef0123456789", NOW, KEY);
        o2.put("cmd", "byd"); // imzadan sonra degistirildi
        assertEquals("imza gecersiz", CmdAuth.verifyPure(KEY, o2, NOW, new MemStore()));
        JSONObject o3 = signed("stat", "abcdef0123456789", NOW, KEY);
        o3.put("sig", o3.getString("sig").replace('a', 'b').replace('0', '1'));
        assertNotNull(CmdAuth.verifyPure(KEY, o3, NOW, new MemStore()));
    }

    @Test
    public void rejectsInvalidTimestamp() throws Exception {
        JSONObject old = signed("stat", "abcdef0123456789", NOW - CmdAuth.WINDOW_SEC - 1, KEY);
        assertEquals("zaman asimi", CmdAuth.verifyPure(KEY, old, NOW, new MemStore()));
        JSONObject future = signed("stat", "abcdef0123456789", NOW + CmdAuth.WINDOW_SEC + 1, KEY);
        assertEquals("zaman asimi", CmdAuth.verifyPure(KEY, future, NOW, new MemStore()));
        JSONObject zero = signed("stat", "abcdef0123456789", 0, KEY);
        assertNotNull(CmdAuth.verifyPure(KEY, zero, NOW, new MemStore()));
        JSONObject edge = signed("stat", "abcdef0123456789", NOW - CmdAuth.WINDOW_SEC, KEY);
        assertNull(CmdAuth.verifyPure(KEY, edge, NOW, new MemStore()));
    }

    @Test
    public void rejectsReplayAndSurvivesRestart() throws Exception {
        MemStore st = new MemStore();
        JSONObject o = signed("stat", "abcdef0123456789", NOW, KEY);
        assertNull(CmdAuth.verifyPure(KEY, o, NOW, st));
        // Ayni surec: tekrar
        assertEquals("tekrar (replay)", CmdAuth.verifyPure(KEY, o, NOW, st));
        // "Yeniden baslatma": yalniz kalici defter (st.value) korunur, yeni cagri
        assertEquals("tekrar (replay)", CmdAuth.verifyPure(KEY, o, NOW + 5, new MemStore() {{
            value = st.value;
        }}));
    }

    @Test
    public void concurrentDuplicateOnlyOnceAccepted() throws Exception {
        final MemStore st = new MemStore();
        final JSONObject o = signed("stat", "abcdef0123456789", NOW, KEY);
        ExecutorService ex = Executors.newFixedThreadPool(8);
        final CountDownLatch go = new CountDownLatch(1);
        Future<String>[] fs = new Future[8];
        for (int i = 0; i < fs.length; i++) {
            fs[i] = ex.submit(() -> {
                go.await();
                return CmdAuth.verifyPure(KEY, o, NOW, st);
            });
        }
        go.countDown();
        int accepted = 0, replay = 0;
        for (Future<String> f : fs) {
            String r = f.get();
            if (r == null) accepted++;
            else if ("tekrar (replay)".equals(r)) replay++;
        }
        ex.shutdownNow();
        assertEquals(1, accepted);
        assertEquals(7, replay);
        assertEquals(1, st.saves);
    }

    @Test
    public void noncePersistenceFailureRejectsCommand() throws Exception {
        MemStore st = new MemStore();
        st.failSave = true;
        JSONObject o = signed("stat", "abcdef0123456789", NOW, KEY);
        assertEquals("nonce kaydedilemedi", CmdAuth.verifyPure(KEY, o, NOW, st));
        assertEquals("", st.value);
        st.failSave = false;
        st.failLoad = true;
        assertNotNull(CmdAuth.verifyPure(KEY, o, NOW, st));
    }

    @Test
    public void nonceStoreIsBoundedAndExpires() throws Exception {
        MemStore st = new MemStore();
        for (int i = 0; i < 410; i++) {
            String nonce = String.format("nonce%011d", i);
            JSONObject o = signed("stat", nonce, NOW, KEY);
            assertNull(CmdAuth.verifyPure(KEY, o, NOW, st));
        }
        String[] parts = st.value.split(",");
        assertTrue("nonce defteri sinirli olmali: " + parts.length, parts.length <= 400);
        // Eski nonce (pencere disi) temizlenir; ayni nonce cok sonra yeniden kullanilamaz
        // cunku ts eski -> zaman asimi, yeni ts ise imzayi degistirir.
        MemStore st2 = new MemStore();
        st2.value = "oldnonce:" + (NOW - CmdAuth.WINDOW_SEC * 3);
        JSONObject o = signed("stat", "newnonce01234567", NOW, KEY);
        assertNull(CmdAuth.verifyPure(KEY, o, NOW, st2));
        assertTrue(!st2.value.contains("oldnonce"));
    }
}
