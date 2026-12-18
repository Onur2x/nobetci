package io.burkay.kesif;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** 12V aku koruma durum makinesi: gecersiz/bayat okuma, histerezis, devam teyidi. */
public class AkuGuardTest {

    private static AkuGuard.Result step(AkuGuard.State s, double v) {
        return AkuGuard.evaluate(s, v, 1000);
    }

    @Test
    public void invalidAndStaleReadingsAreNeverHealthy() {
        assertTrue(AkuGuard.valid(12.0));
        assertTrue(AkuGuard.valid(8.0));
        assertTrue(AkuGuard.valid(20.0));
        assertFalse(AkuGuard.valid(7.99));
        assertFalse(AkuGuard.valid(20.01));
        assertFalse(AkuGuard.valid(Double.NaN));
        assertFalse(AkuGuard.valid(-1));
        assertFalse(AkuGuard.valid(Double.POSITIVE_INFINITY));
        for (double bad : new double[]{-1, 0, 7.99, 20.01, Double.NaN}) {
            AkuGuard.Result r = AkuGuard.evaluate(new AkuGuard.State(), bad, 1000);
            assertEquals(AkuGuard.UNKNOWN, r.state.state);
            assertFalse(r.stop);
            assertFalse(r.warn);
        }
        // bayat okuma gecerli voltajda bile saglikli sayilmaz
        AkuGuard.Result stale = AkuGuard.evaluate(new AkuGuard.State(), 12.8, AkuGuard.MAX_AGE_MS + 1);
        assertEquals(AkuGuard.UNKNOWN, stale.state.state);
        assertFalse(stale.stop);
        AkuGuard.Result staleLow = AkuGuard.evaluate(new AkuGuard.State(), 11.0, -5);
        assertEquals(AkuGuard.UNKNOWN, staleLow.state.state);
        assertFalse(staleLow.stop);
    }

    @Test
    public void singleLowReadingDoesNotStopRecording() {
        AkuGuard.State s = new AkuGuard.State();
        AkuGuard.Result r1 = step(s, 11.5);
        assertEquals(AkuGuard.WARN, r1.state.state);
        assertFalse(r1.stop);
        assertFalse(r1.state.low);
        // gecersiz okuma sayaci sifirlar; tekrar tek dusuk kayit hala durdurmaz
        AkuGuard.Result bad = AkuGuard.evaluate(r1.state, Double.NaN, 100);
        assertEquals(AkuGuard.UNKNOWN, bad.state.state);
        assertFalse(bad.stop);
        AkuGuard.Result r2 = step(bad.state, 11.4);
        assertEquals(AkuGuard.WARN, r2.state.state);
        assertFalse(r2.stop);
    }

    @Test
    public void twoConfirmedLowReadingsStopAndWarnOnce() {
        AkuGuard.State s = new AkuGuard.State();
        AkuGuard.Result r1 = step(s, 11.5);
        AkuGuard.Result r2 = step(r1.state, 11.4);
        assertEquals(AkuGuard.LOW, r2.state.state);
        assertTrue(r2.stop);
        assertTrue(r2.warn);
        assertTrue(r2.state.low);
        // sonraki dusuk okumalarda tekrar uyari uretilmez, durdurma devam eder
        AkuGuard.Result r3 = step(r2.state, 11.2);
        assertEquals(AkuGuard.LOW, r3.state.state);
        assertTrue(r3.stop);
        assertFalse(r3.warn);
    }

    @Test
    public void lowHoldOnUnknownOrInvalidWhileLow() {
        AkuGuard.State low = new AkuGuard.State();
        low.low = true;
        low.state = AkuGuard.LOW;
        AkuGuard.Result bad = AkuGuard.evaluate(low, Double.NaN, 100);
        assertEquals(AkuGuard.LOW_HOLD, bad.state.state);
        assertTrue(bad.stop);
        assertTrue(bad.state.low);
        AkuGuard.Result stale = AkuGuard.evaluate(low, 12.9, AkuGuard.MAX_AGE_MS + 10);
        assertEquals(AkuGuard.LOW_HOLD, stale.state.state);
        assertTrue(stale.stop);
    }

    @Test
    public void hysteresisAndResumeConfirmation() {
        AkuGuard.State s = new AkuGuard.State();
        AkuGuard.Result r = step(s, 11.0);
        r = step(r.state, 11.0);
        assertTrue(r.state.low);
        // 12.0 V (< 12.3 resume): koruma devam, LOW_HOLD
        AkuGuard.Result mid = step(r.state, 12.0);
        assertEquals(AkuGuard.LOW_HOLD, mid.state.state);
        assertTrue(mid.stop);
        assertTrue(mid.state.low);
        // ilk 12.6 tek basina yetmez
        AkuGuard.Result hi1 = step(mid.state, 12.6);
        assertEquals(AkuGuard.LOW_HOLD, hi1.state.state);
        assertTrue(hi1.stop);
        assertTrue(hi1.state.low);
        // araya giren resume esigi altindaki okuma (12.2 < 12.3) teyit sayacini sifirlar
        AkuGuard.Result back = step(hi1.state, 12.2);
        assertEquals(AkuGuard.LOW_HOLD, back.state.state);
        assertTrue(back.stop);
        // iki ardisik >= 12.3 -> OK
        AkuGuard.Result r1 = step(back.state, 12.3);
        assertEquals(AkuGuard.LOW_HOLD, r1.state.state);
        assertTrue(r1.stop);
        AkuGuard.Result r2 = step(r1.state, 12.5);
        assertEquals(AkuGuard.OK, r2.state.state);
        assertFalse(r2.stop);
        assertFalse(r2.state.low);
    }

    @Test
    public void normalStatesAndResumeHelper() {
        AkuGuard.Result warn = step(new AkuGuard.State(), 12.0);
        assertEquals(AkuGuard.WARN, warn.state.state);
        assertFalse(warn.stop);
        AkuGuard.Result ok = step(new AkuGuard.State(), 12.8);
        assertEquals(AkuGuard.OK, ok.state.state);
        assertTrue(AkuGuard.canResume(12.3));
        assertFalse(AkuGuard.canResume(12.29));
        assertFalse(AkuGuard.canResume(25.0));
        assertFalse(AkuGuard.canResume(Double.NaN));
    }
}
