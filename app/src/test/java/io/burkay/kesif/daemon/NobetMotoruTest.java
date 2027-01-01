package io.burkay.kesif.daemon;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class NobetMotoruTest {

    static final class Stub implements NobetMotoru.NesneTespit {
        boolean hazir = true;
        String durum = "hazir";
        List<NobetMotoru.Tespit> sonuc = new ArrayList<NobetMotoru.Tespit>();
        int cagri;

        @Override
        public String modelAdi() {
            return "stub-model";
        }

        @Override
        public String sha256() {
            return "";
        }

        @Override
        public String durum() {
            return hazir ? "hazir" : durum;
        }

        @Override
        public boolean hazir() {
            return hazir;
        }

        @Override
        public List<NobetMotoru.Tespit> tespitEt(DaemonFrame f, long nowMs) {
            cagri++;
            return sonuc;
        }
    }

    private static DaemonFrame kare(int[] luma, int w, int h) {
        return new DaemonFrame(new byte[]{1, 2, 3}, 8, 8, luma, w, h, 10L, "test");
    }

    private static NobetAyarlari ayar(String... kv) {
        Map<String, String> m = new HashMap<String, String>();
        m.put("nobet/acik", "true");
        m.put("nobet/kare_ms", "200");
        m.put("nobet/hassasiyet", "100");
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return NobetAyarlari.fromMap(m);
    }

    private static int[] duz(int w, int h, int v) {
        int[] a = new int[w * h];
        for (int i = 0; i < a.length; i++) a[i] = v;
        return a;
    }

    private static int[] degisen(int w, int h, int v, int x0, int x1) {
        int[] a = duz(w, h, v);
        for (int y = 0; y < h; y++) {
            for (int x = x0; x < x1 && x < w; x++) a[y * w + x] = v + 120;
        }
        return a;
    }

    @Test
    public void kapaliykenHicbirSeyCalismaz() {
        Stub st = new Stub();
        st.sonuc.add(new NobetMotoru.Tespit("kisi", 0.9, 0, 0, 4, 4));
        NobetMotoru m = new NobetMotoru(NobetAyarlari.defaults(), st, null);
        NobetMotoru.Sonuc s = m.isle(kare(degisen(8, 8, 10, 0, 8), 8, 8), 1000L);
        assertEquals(NobetAyarlari.KAPALI, s.durum);
        assertFalse(s.tetik);
        assertEquals(0, st.cagri);
        assertEquals(NobetAyarlari.KAPALI, m.durum());
    }

    @Test
    public void onElemeTetiklemezseModelCalismaz() {
        Stub st = new Stub();
        st.sonuc.add(new NobetMotoru.Tespit("kisi", 0.9, 0, 0, 4, 4));
        NobetMotoru m = new NobetMotoru(ayar(), st, null);
        NobetMotoru.Sonuc s1 = m.isle(kare(duz(8, 8, 10), 8, 8), 1000L);
        assertEquals(NobetAyarlari.OGRENIYOR, s1.durum);
        NobetMotoru.Sonuc s2 = m.isle(kare(duz(8, 8, 10), 8, 8), 2000L);
        assertEquals(NobetAyarlari.IZLIYOR, s2.durum);
        assertFalse(s2.tetik);
        assertEquals(0, st.cagri);
    }

    @Test
    public void degisimdeModelCalisirVeTetikUretir() {
        Stub st = new Stub();
        st.sonuc.add(new NobetMotoru.Tespit("kisi", 0.90, 0, 0, 2, 8));
        st.sonuc.add(new NobetMotoru.Tespit("kisi", 0.90, 0, 0, 2, 8));
        NobetMotoru m = new NobetMotoru(ayar(), st, null);
        m.isle(kare(duz(8, 8, 10), 8, 8), 1000L);
        NobetMotoru.Sonuc s = m.isle(kare(degisen(8, 8, 10, 0, 2), 8, 8), 2000L);
        assertTrue(s.tetik);
        assertEquals(NobetAyarlari.ALGILAMA, s.durum);
        assertEquals("kisi", s.sinif);
        assertEquals("sol", s.yon);
        assertEquals(1, st.cagri);
        assertEquals(1, m.olaySayisi());
        assertEquals(2000L, m.sonOlayMs());

        // ayni olay penceresinde ikinci tetik yok (OLAY_ARALIK_MS)
        NobetMotoru.Sonuc s2 = m.isle(kare(duz(8, 8, 10), 8, 8), 3000L);
        NobetMotoru.Sonuc s3 = m.isle(kare(degisen(8, 8, 10, 0, 2), 8, 8), 4000L);
        assertFalse(s2.tetik);
        assertFalse(s3.tetik);
        assertEquals(1, m.olaySayisi());
        assertEquals(1, m.sonOlayMs() / 2000L);

        // cooldown sonrasi tekrar tetik: once referans kare (tespit yok), sonra degisen kare
        st.sonuc.clear();
        m.isle(kare(duz(8, 8, 10), 8, 8), 2000L + NobetMotoru.OLAY_ARALIK_MS + 1000L);
        st.sonuc.add(new NobetMotoru.Tespit("kisi", 0.90, 0, 0, 2, 8));
        NobetMotoru.Sonuc s4 = m.isle(kare(degisen(8, 8, 10, 0, 2), 8, 8), 2000L + NobetMotoru.OLAY_ARALIK_MS + 2000L);
        assertTrue(s4.tetik);
        assertEquals(2, m.olaySayisi());
        assertTrue(m.durumJson().contains("\"durum\":\"algilama\""));
        assertTrue(m.durumJson().contains("\"kaynak\":\"avm:5\""));
        assertTrue(m.durumJson().contains("\"model\":\"stub-model\""));
    }

    @Test
    public void istenmeyenSinifTetiklemez() {
        Stub st = new Stub();
        st.sonuc.add(new NobetMotoru.Tespit("arac", 0.9, 0, 0, 4, 4));
        NobetMotoru m = new NobetMotoru(ayar("nobet/nesne", "kisi"), st, null);
        m.isle(kare(duz(8, 8, 10), 8, 8), 1000L);
        NobetMotoru.Sonuc s = m.isle(kare(degisen(8, 8, 10, 0, 8), 8, 8), 2000L);
        assertFalse(s.tetik);
        assertEquals(NobetAyarlari.IZLIYOR, s.durum);
        assertEquals(0, m.olaySayisi());
    }

    @Test
    public void modelYoksaDurumModelYokDoner() {
        Stub st = new Stub();
        st.hazir = false;
        st.durum = NobetAyarlari.MODEL_YOK;
        NobetMotoru m = new NobetMotoru(ayar(), st, null);
        m.isle(kare(duz(8, 8, 10), 8, 8), 1000L);
        NobetMotoru.Sonuc s = m.isle(kare(degisen(8, 8, 10, 0, 8), 8, 8), 2000L);
        assertFalse(s.tetik);
        assertEquals(NobetAyarlari.MODEL_YOK, s.durum);
    }

    @Test
    public void isikEngeliModeliCalistirmaz() {
        Stub st = new Stub();
        st.sonuc.add(new NobetMotoru.Tespit("kisi", 0.9, 0, 0, 4, 4));
        NobetMotoru m = new NobetMotoru(ayar("nobet/isik", "true"), st, null);
        m.isle(kare(duz(8, 8, 10), 8, 8), 1000L);
        NobetMotoru.Sonuc s = m.isle(kare(duz(8, 8, 80), 8, 8), 2000L);
        assertEquals(NobetAyarlari.IZLIYOR, s.durum);
        assertEquals("isikEngel", s.tespit);
        assertEquals(0, st.cagri);
    }

    @Test
    public void maskeDisiBolgeDegisimiTetiklemez() {
        Stub st = new Stub();
        st.sonuc.add(new NobetMotoru.Tespit("kisi", 0.9, 0, 0, 4, 4));
        // yalniz bolge 0 (sol ust) izlenir; sag alt degisir
        NobetMotoru m = new NobetMotoru(ayar("nobet/maske", "0"), st, null);
        m.isle(kare(duz(8, 8, 10), 8, 8), 1000L);
        int[] deg = duz(8, 8, 10);
        for (int y = 4; y < 8; y++) for (int x = 4; x < 8; x++) deg[y * 8 + x] = 150;
        NobetMotoru.Sonuc s = m.isle(kare(deg, 8, 8), 2000L);
        assertFalse(s.tetik);
        assertEquals(0, st.cagri);
    }

    @Test
    public void yonVeYardimcilar() {
        assertEquals("sol", NobetMotoru.yonBul(new NobetMotoru.Tespit("kisi", 0.9, 0, 0, 2, 4), 8, 8, "avm:5"));
        assertEquals("on", NobetMotoru.yonBul(new NobetMotoru.Tespit("kisi", 0.9, 3, 0, 2, 4), 8, 8, "avm:5"));
        assertEquals("sag", NobetMotoru.yonBul(new NobetMotoru.Tespit("kisi", 0.9, 6, 0, 2, 4), 8, 8, "avm:5"));
        assertEquals("sol", NobetMotoru.yonBul(new NobetMotoru.Tespit("kisi", 0.9, 0, 0, 3, 4), 8, 8, "sl7:mozaik"));
        assertEquals("sag", NobetMotoru.yonBul(new NobetMotoru.Tespit("kisi", 0.9, 5, 0, 3, 4), 8, 8, "sl7:mozaik"));
        assertEquals("kisi", NobetMotoru.turSinifi("person"));
        assertEquals("arac", NobetMotoru.turSinifi("kamyon"));
        assertEquals("hayvan", NobetMotoru.turSinifi("kedi"));
        assertEquals(0.02, NobetMotoru.onElemeEsigi(100), 1e-9);
        assertEquals(0.10, NobetMotoru.onElemeEsigi(0), 1e-9);
        assertEquals(0.0, NobetMotoru.bolgeSkoru(duz(8, 8, 10), duz(8, 8, 10), 8, 8, null), 1e-9);
        assertTrue(NobetMotoru.bolgeSkoru(duz(8, 8, 10), duz(8, 8, 200), 8, 8, null) > 0.5);
        assertFalse(NobetMotoru.isikEngeli(duz(8, 8, 10), duz(8, 8, 10), 8, 8));
        assertTrue(NobetMotoru.isikEngeli(duz(8, 8, 10), duz(8, 8, 80), 8, 8));
    }

    @Test
    public void ayarDegisinceOnElemeSifirlanir() {
        Stub st = new Stub();
        NobetMotoru m = new NobetMotoru(NobetAyarlari.defaults(), st, null);
        m.ayarlariGuncelle(ayar());
        assertEquals(NobetAyarlari.BEKLIYOR, m.durum());
        NobetMotoru.Sonuc s = m.isle(kare(duz(8, 8, 10), 8, 8), 1000L);
        assertEquals(NobetAyarlari.OGRENIYOR, s.durum);
        m.ayarlariGuncelle(NobetAyarlari.defaults());
        assertEquals(NobetAyarlari.KAPALI, m.durum());
        assertFalse(m.isle(kare(duz(8, 8, 10), 8, 8), 2000L).tetik);
    }
}
