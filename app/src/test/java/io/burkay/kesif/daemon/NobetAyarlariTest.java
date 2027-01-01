package io.burkay.kesif.daemon;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.io.FileWriter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class NobetAyarlariTest {

    @Test
    public void varsayilanlarKapaliVeGuvenli() {
        NobetAyarlari a = NobetAyarlari.defaults();
        assertFalse(a.acik);
        assertEquals("avm:5", a.kaynak);
        assertEquals(10, a.izlemeDk);
        assertEquals(600_000L, a.izlemeMs());
        assertEquals("kisi,arac,hayvan", a.nesne);
        assertFalse(a.isik);
        assertTrue(a.notlar.isEmpty());
        assertNull(a.maskeBolgeleri());
        assertTrue(a.maskeGecerli());
        assertFalse(a.sessiz());
        assertTrue(a.nesneler().contains("kisi"));
        assertTrue(a.nesneler().contains("arac"));
        assertTrue(a.nesneler().contains("hayvan"));
    }

    @Test
    public void gecersizDegerlerVarsayilanaDonerVeNotlanir() {
        Map<String, String> m = new HashMap<String, String>();
        m.put("nobet/acik", "true");
        m.put("nobet/hassasiyet", "999");
        m.put("nobet/kaynak", "bogus");
        m.put("nobet/nesne", "kisi,ejderha");
        m.put("nobet/izleme_dk", "abc");
        m.put("nobet/kare_ms", "10");
        m.put("nobet/islem_ms", "99999");
        NobetAyarlari a = NobetAyarlari.fromMap(m);
        assertTrue(a.acik);
        assertEquals(100, a.hassasiyet);
        assertEquals("avm:5", a.kaynak);
        assertEquals("kisi", a.nesne);
        assertEquals(10, a.izlemeDk);
        assertEquals(200, a.kareMs);
        assertEquals(5000, a.islemMs);
        assertTrue(a.notlar.size() >= 5);
    }

    @Test
    public void altCizgiOnekiVeBoolEsdegerleriKabulEdilir() {
        Map<String, String> m = new HashMap<String, String>();
        m.put("nobet_acik", "evet");
        m.put("nobet.izleme_dk", "45");
        m.put("nobet_isik", "1");
        m.put("nobet_kaynak", "SL7:mozaik");
        m.put("nobet/nesne", "kisi,sessiz");
        NobetAyarlari a = NobetAyarlari.fromMap(m);
        assertTrue(a.acik);
        assertEquals(45, a.izlemeDk);
        assertTrue(a.isik);
        assertEquals("sl7:mozaik", a.kaynak);
        assertTrue(a.sessiz());
        assertFalse(a.nesneler().contains("arac"));
    }

    @Test
    public void maskeBolgeleriOkunurVeGecersizMaskeBosaltilir() {
        Map<String, String> m = new HashMap<String, String>();
        m.put("nobet/maske", "0, 15, 7");
        NobetAyarlari a = NobetAyarlari.fromMap(m);
        List<Integer> b = a.maskeBolgeleri();
        assertNotNull(b);
        assertEquals(3, b.size());
        assertEquals(Integer.valueOf(15), b.get(1));

        Map<String, String> m2 = new HashMap<String, String>();
        m2.put("nobet/maske", "99");
        NobetAyarlari a2 = NobetAyarlari.fromMap(m2);
        assertEquals("", a2.maske);
        assertTrue(a2.maskeGecerli());
        assertTrue(a2.notlar.size() >= 1);
    }

    @Test
    public void bosNesneVarsayilanaDoner() {
        Map<String, String> m = new HashMap<String, String>();
        m.put("nobet/nesne", "ejderha");
        NobetAyarlari a = NobetAyarlari.fromMap(m);
        assertEquals("kisi,arac,hayvan", a.nesne);
        assertFalse(a.notlar.isEmpty());
    }

    @Test
    public void configDosyasindanNobetAyarlariOkunur() throws Exception {
        File f = File.createTempFile("nobetci-conf", ".conf");
        f.deleteOnExit();
        FileWriter w = new FileWriter(f);
        w.write("motion_enabled=true\n");
        w.write("nobet/acik=true\n");
        w.write("nobet/izleme_dk=20\n");
        w.write("nobet/nesne=kisi\n");
        w.close();
        DaemonConfig c = DaemonConfig.load(f);
        assertTrue(c.motionEnabled);
        assertTrue(c.nobet.acik);
        assertEquals(20, c.nobet.izlemeDk);
        assertEquals("kisi", c.nobet.nesne);
        DaemonConfig d = DaemonConfig.defaults();
        assertFalse(d.nobet.acik);
    }
}
