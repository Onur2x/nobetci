package io.burkay.kesif;

import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

public class HalSignalTest {

    private static final long NOW = 1_700_000_000_000L;

    @Test
    public void unknownIsNeverZero() throws Exception {
        HalSignal s = HalSignal.unknown("soc", HalSignal.SOURCE_LOCAL,
                HalSignal.STATUS_SERVICE_UNAVAILABLE, NOW);
        assertFalse(s.valid);
        assertTrue(Double.isNaN(s.value));
        assertNotEquals(0.0, s.value, 0.0);
        assertEquals(HalSignal.STATUS_SERVICE_UNAVAILABLE, s.status);
        JSONObject j = s.toJson();
        assertFalse(j.getBoolean("valid"));
        assertTrue(j.isNull("value"));
    }

    @Test
    public void badValueAndBadTypeAreRejected() {
        HalSignal nan = HalSignal.ofRaw("x", Double.NaN, HalSignal.SOURCE_LOCAL, NOW);
        assertFalse(nan.valid);
        assertEquals(HalSignal.STATUS_BAD_VALUE, nan.status);
        HalSignal inf = HalSignal.ofRaw("x", Double.POSITIVE_INFINITY, HalSignal.SOURCE_LOCAL, NOW);
        assertEquals(HalSignal.STATUS_BAD_VALUE, inf.status);
        HalSignal nul = HalSignal.ofRaw("x", null, HalSignal.SOURCE_LOCAL, NOW);
        assertEquals(HalSignal.STATUS_NO_DATA, nul.status);
        HalSignal txt = HalSignal.ofRaw("x", "eco", HalSignal.SOURCE_LOCAL, NOW);
        assertEquals(HalSignal.STATUS_BAD_TYPE, txt.status);
        HalSignal badObj = HalSignal.ofRaw("x", new Object(), HalSignal.SOURCE_LOCAL, NOW);
        assertEquals(HalSignal.STATUS_BAD_TYPE, badObj.status);
        HalSignal ok = HalSignal.ofRaw("x", "12,5", HalSignal.SOURCE_LOCAL, NOW);
        assertTrue(ok.valid);
        assertEquals(12.5, ok.value, 1e-9);
    }

    @Test
    public void invalidScalingIsRejected() {
        HalSignal zeroScale = HalSignal.scaled("aux", 12000, 0.0, "V", HalSignal.SOURCE_LOCAL,
                NOW, 5, 30, 60_000, NOW);
        assertEquals(HalSignal.STATUS_BAD_SCALE, zeroScale.status);
        assertFalse(zeroScale.valid);
        HalSignal nanScale = HalSignal.scaled("aux", 12000, Double.NaN, "V", HalSignal.SOURCE_LOCAL,
                NOW, 5, 30, 60_000, NOW);
        assertEquals(HalSignal.STATUS_BAD_SCALE, nanScale.status);
        HalSignal badRange = HalSignal.scaled("aux", 12000, 0.001, "V", HalSignal.SOURCE_LOCAL,
                NOW, 30, 5, 60_000, NOW);
        assertEquals(HalSignal.STATUS_BAD_SCALE, badRange.status);
        HalSignal out = HalSignal.scaled("soc", 1500, 0.1, "%", HalSignal.SOURCE_LOCAL,
                NOW, 0, 100, 60_000, NOW);
        assertEquals(HalSignal.STATUS_OUT_OF_RANGE, out.status);
        assertFalse(out.valid);
    }

    @Test
    public void staleDataIsRejected() {
        HalSignal stale = HalSignal.scaled("soc", 55, 1.0, "%", HalSignal.SOURCE_LOCAL,
                NOW - 61_000, 0, 100, 60_000, NOW);
        assertEquals(HalSignal.STATUS_STALE, stale.status);
        assertFalse(stale.valid);
        HalSignal future = HalSignal.scaled("soc", 55, 1.0, "%", HalSignal.SOURCE_LOCAL,
                NOW + 5_000, 0, 100, 60_000, NOW);
        assertEquals(HalSignal.STATUS_STALE, future.status);
        HalSignal fresh = HalSignal.scaled("soc", 55, 1.0, "%", HalSignal.SOURCE_LOCAL,
                NOW - 1_000, 0, 100, 60_000, NOW);
        assertTrue(fresh.valid);
        assertEquals(55.0, fresh.value, 1e-9);
        assertTrue(fresh.fresh(NOW, 60_000));
        assertFalse(fresh.fresh(NOW + 120_000, 60_000));
    }

    @Test
    public void validScalingCarriesSourceAndUnit() {
        HalSignal s = HalSignal.scaled("aux", 12400, 0.001, "V", HalSignal.SOURCE_LOCAL,
                NOW, 5, 30, 60_000, NOW);
        assertTrue(s.valid);
        assertEquals(12.4, s.value, 1e-9);
        assertEquals("V", s.unit);
        assertEquals(HalSignal.SOURCE_LOCAL, s.source);
        assertEquals(NOW, s.tsMs);
        assertEquals(HalSignal.STATUS_OK, s.status);
    }
}
