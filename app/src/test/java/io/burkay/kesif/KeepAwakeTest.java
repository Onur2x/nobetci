package io.burkay.kesif;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Uyku engelleme: AP hold script metinleri, cikti ayristirma ve 12V karar mantigi. */
public class KeepAwakeTest {

    @Test
    public void scriptsUseOwnTokenAndProps() {
        String a = KeepAwake.applyScript();
        assertTrue(a.contains(KeepAwake.PROP_LIST));
        assertTrue(a.contains(KeepAwake.PROP_STATE));
        assertTrue(a.contains("nobetci"));
        assertTrue(a.contains("ONLINE"));
        assertTrue(a.contains("APPLIED"));
        assertFalse("baska uygulamanin tokeni kullanilmaz", a.contains("ovdrv"));

        String c = KeepAwake.checkScript();
        assertTrue(c.contains(KeepAwake.PROP_STATE));
        assertTrue(c.contains("echo OK"));

        String r = KeepAwake.releaseScript();
        assertTrue(r.contains("OFFLINE"));
        assertTrue(r.contains("RELEASED"));
        assertTrue(r.contains("nobetci"));
    }

    @Test
    public void parsesAdbOutputsStrictly() {
        assertTrue(KeepAwake.checkOk("STATE=ONLINE\nOK\n"));
        assertTrue(KeepAwake.checkOk("OK\r\n"));
        assertFalse(KeepAwake.checkOk("STATE=ONLINE\nNO\n"));
        assertFalse(KeepAwake.checkOk("NOTOK\n"));
        assertFalse(KeepAwake.checkOk(""));
        assertFalse(KeepAwake.checkOk(null));

        assertTrue(KeepAwake.applied("BEFORE=\nAFTER=foo nobetci\nAPPLIED\n"));
        assertFalse(KeepAwake.applied("BAD_TOKEN\n"));
        assertFalse(KeepAwake.applied(null));

        assertTrue(KeepAwake.releasedOut("STATE=OFFLINE\nRELEASED\n"));
        assertFalse(KeepAwake.releasedOut("BAD_TOKEN\n"));
        assertFalse(KeepAwake.releasedOut(null));
    }

    @Test
    public void lowBatteryDecision() {
        assertTrue(KeepAwake.isAkuLow(11.5));
        assertFalse(KeepAwake.isAkuLow(11.8));
        assertFalse(KeepAwake.isAkuLow(12.6));
        assertFalse("gecersiz okuma dusuk sayilmaz", KeepAwake.isAkuLow(-1));
        assertFalse(KeepAwake.isAkuLow(0));
        assertFalse(KeepAwake.isAkuLow(Double.NaN));
    }

    @Test
    public void constantsMatchBydFeatureIds() {
        assertEquals(-1442840502, KeepAwake.FEAT_POWER_HOLD);
        assertEquals(1901, KeepAwake.FEAT_SENTRY_ENTER);
        assertEquals(1902, KeepAwake.FEAT_SENTRY_STATE);
        assertEquals(782237711, KeepAwake.FEAT_SENTRY_ENTER_D4);
        assertEquals(782237728, KeepAwake.FEAT_SENTRY_STATE_D4);
        assertEquals("android.hardware.bydauto.power.BYDAutoPowerDevice", KeepAwake.POWER_CLS);
        assertEquals(1306529812, KeepAwake.FEAT_PANO_WORK);
        assertEquals("android.hardware.bydauto.BYDAutoDeviceManager", KeepAwake.MGR_CLS);
    }

    @Test
    public void markerOfNamesAdbFailureReason() {
        assertEquals("BAD_LIST", KeepAwake.markerOf("BEFORE=foo nobetci\nBAD_LIST\n"));
        assertEquals("BAD_STATE", KeepAwake.markerOf("BEFORE=foo\nBAD_STATE\n"));
        assertEquals("BAD_STATE_CHECK", KeepAwake.markerOf("BAD_STATE_CHECK\n"));
        assertEquals("BAD_TOKEN", KeepAwake.markerOf("AFTER=foo\nBAD_TOKEN\n"));
        assertEquals("APPLIED", KeepAwake.markerOf("BEFORE=\nAFTER=foo nobetci\nAPPLIED\n"));
        assertEquals("Permission denied", KeepAwake.markerOf("setprop: Permission denied\n"));
        assertEquals("ayrinti", KeepAwake.markerOf("BEFORE=x\nAFTER=x\n"));
        assertEquals("", KeepAwake.markerOf(""));
        assertEquals("", KeepAwake.markerOf(null));
        assertEquals("kisa cikti", KeepAwake.markerOf("kisa cikti"));
    }

    @Test
    public void activeOnlyWhenApOrHalReallyHeld() {
        assertTrue(KeepAwake.activeFrom("OK", ""));
        assertTrue(KeepAwake.activeFrom("yok", "pwr"));
        assertTrue(KeepAwake.activeFrom("ADB yok", "sp,pano"));
        assertFalse(KeepAwake.activeFrom("yok", ""));
        assertFalse(KeepAwake.activeFrom("ADB yok", null));
        assertFalse(KeepAwake.activeFrom(null, "  "));
    }

    @Test
    public void condenseCollapsesWhitespaceAndCaps() {
        assertEquals("a b c", KeepAwake.condense("a\r\n  b\tc"));
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 300; i++) big.append('x');
        assertEquals(220, KeepAwake.condense(big.toString()).length());
        assertEquals("", KeepAwake.condense(null));
    }
}
