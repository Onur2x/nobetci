package io.burkay.kesif.daemon;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;

public class EkranNobetiTest {

    @Test
    public void kiraSatiriYazilirVeOkunur() {
        String s = EkranNobeti.leaseLine(24433L, 1798736449323L);
        assertEquals("24433:1798736449323", s);
        long[] l = EkranNobeti.parseLease(s + "\n");
        assertNotNull(l);
        assertEquals(24433L, l[0]);
        assertEquals(1798736449323L, l[1]);
    }

    @Test
    public void gecersizKiraNullDoner() {
        assertNull(EkranNobeti.parseLease(null));
        assertNull(EkranNobeti.parseLease(""));
        assertNull(EkranNobeti.parseLease("abc"));
        assertNull(EkranNobeti.parseLease("12:34:56"));
        assertNull(EkranNobeti.parseLease("0:100"));
        assertNull(EkranNobeti.parseLease("12:-5"));
        assertNull(EkranNobeti.parseLease("12:"));
    }

    @Test
    public void kiraSuresiDoluncaBiter() {
        assertFalse(EkranNobeti.leaseBitti(1000L, 999L));
        assertTrue(EkranNobeti.leaseBitti(1000L, 1000L));
        assertTrue(EkranNobeti.leaseBitti(1000L, 1001L));
        assertTrue(EkranNobeti.leaseBitti(0L, 5L));
        assertTrue(EkranNobeti.leaseGecerli("1:1000", 500L));
        assertFalse(EkranNobeti.leaseGecerli("1:1000", 1000L));
        assertFalse(EkranNobeti.leaseGecerli("bozuk", 0L));
    }

    @Test
    public void birakmaSuresiSureArtiGecikme() {
        assertEquals(60_000L + EkranNobeti.RELEASE_MARGIN_MS, EkranNobeti.releaseDelayMs(60_000L));
        assertEquals(EkranNobeti.RELEASE_MARGIN_MS, EkranNobeti.releaseDelayMs(-5L));
        assertTrue(EkranNobeti.RELEASE_MARGIN_MS >= 12_000L && EkranNobeti.RELEASE_MARGIN_MS <= 15_000L);
    }

    @Test
    public void parktaKapaliKarari() {
        assertEquals(Boolean.TRUE, EkranNobeti.parktaKapaliKarari(0.0, 1.0, 0.0));
        assertEquals(Boolean.FALSE, EkranNobeti.parktaKapaliKarari(1.0, 1.0, 0.0));
        assertEquals(Boolean.FALSE, EkranNobeti.parktaKapaliKarari(0.0, 1.0, 5.0));
        assertEquals(Boolean.FALSE, EkranNobeti.parktaKapaliKarari(0.0, 2.0, 0.0));
        assertNull(EkranNobeti.parktaKapaliKarari(null, 1.0, 0.0));
        assertNull(EkranNobeti.parktaKapaliKarari(0.0, null, 0.0));
        assertNull(EkranNobeti.parktaKapaliKarari(0.0, 1.0, null));
    }

    @Test
    public void kararttiDamgasiYasi() {
        assertEquals("dokunma", EkranNobeti.damgaKarari(30L * 60_000L));
        assertEquals("yenile", EkranNobeti.damgaKarari(2L * 60L * 60_000L));
        assertEquals("sil", EkranNobeti.damgaKarari(25L * 60L * 60_000L));
    }

    @Test
    public void probeJsonKacisYapar() {
        String j = EkranNobeti.probeJson(true, false, true, false, false, false, "abc", "x\"y\\z\nw");
        assertTrue(j.contains("\"isikAc\":true"));
        assertTrue(j.contains("\"isikKapat\":false"));
        assertTrue(j.contains("\"pmWakeUp\":true"));
        assertTrue(j.contains("\"kilitliIsik\":false"));
        assertTrue(j.contains("\"accServis\":false"));
        assertTrue(j.contains("\"bydApi\":false"));
        assertTrue(j.contains("\"servicesSha256\":\"abc\""));
        assertTrue(j.contains("\"not\":\"x\\\"y\\\\z\\nw\""));
    }

    @Test
    public void sha256DosyaYoksaBos() {
        assertEquals("", EkranNobeti.sha256(new File("olmayan-dosya-" + System.nanoTime())));
        assertEquals("", EkranNobeti.sha256(null));
    }

    @Test
    public void uyariKomutuVeKarari() {
        String hex = "0123456789abcdef0123456789abcdef";
        String cmd = EkranNobeti.uyariKomutu("io.burkay.kesif", ".UyariActivity", hex);
        assertEquals("/system/bin/am start -n io.burkay.kesif/.UyariActivity --es nobetIs " + hex, cmd);
        assertNull(EkranNobeti.uyariKomutu("io.burkay.kesif", ".UyariActivity", "kisa"));
        assertNull(EkranNobeti.uyariKomutu("io.burkay.kesif", ".UyariActivity", "0123456789ABCDEF0123456789abcdef"));
        assertNull(EkranNobeti.uyariKomutu("", ".UyariActivity", hex));
        assertTrue(EkranNobeti.uyariBasarili(0, "Starting: Intent { cmp=io.burkay.kesif/.UyariActivity }", false));
        assertFalse(EkranNobeti.uyariBasarili(0, "Error: Activity class does not exist", false));
        assertFalse(EkranNobeti.uyariBasarili(0, "java.lang.Exception", false));
        assertFalse(EkranNobeti.uyariBasarili(1, "", false));
        assertFalse(EkranNobeti.uyariBasarili(0, "", true));
    }

    @Test
    public void kiraDosyasiYazilirOkunurVeGecerliKiraVarkenGorevReddedilir() {
        File dir = new File(System.getProperty("java.io.tmpdir", "."), "nobetci-ekran-test-" + System.nanoTime());
        assertTrue(dir.mkdirs());
        try {
            File lease = new File(dir, "nobetci-ekran.lease");
            EkranNobeti.writeLease(lease, 24433L, 1798736449323L);
            long[] l = EkranNobeti.readLease(lease);
            assertNotNull(l);
            assertEquals(24433L, l[0]);
            assertEquals(1798736449323L, l[1]);

            File lock = new File(dir, "nobetci-ekran.lock");
            File stamp = new File(dir, "nobetci-ekran.karartti");
            File log = new File(dir, "nobetci-ekran.log");
            // Android'siz ortamda uptime 0 doner; eski kira (bitis > 0) gecerli sayilir -> red.
            boolean ok = EkranNobeti.gorev(null, 999L, "test", 60_000L, 0L, lease, lock, stamp, log);
            assertFalse(ok);
            assertFalse(stamp.exists());
            // dosyalar test tarafindan birakilir; silme yok
        } finally {
            File[] fs = dir.listFiles();
            if (fs != null) for (File f : fs) f.delete();
            dir.delete();
        }
    }
}
