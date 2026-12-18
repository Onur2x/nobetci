package io.burkay.kesif;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Kayit yayinlama karari: yarim/bozuk kayit asla "ok" sayilmaz. */
public class RecOutcomeTest {

    @Test
    public void publishesOnlyCompleteVerifiedRecording() {
        assertTrue(RecOutcome.canPublish(true, true, true, 10, 4096, true));
        assertFalse("stop hata", RecOutcome.canPublish(false, true, true, 10, 4096, true));
        assertFalse("muxer hata", RecOutcome.canPublish(true, false, true, 10, 4096, true));
        assertFalse("drain zaman asimi", RecOutcome.canPublish(true, true, false, 10, 4096, true));
        assertFalse("kare yok", RecOutcome.canPublish(true, true, true, 0, 4096, true));
        assertFalse("dosya kucuk", RecOutcome.canPublish(true, true, true, 10, 1024, true));
        assertFalse("mp4 bozuk", RecOutcome.canPublish(true, true, true, 10, 4096, false));
    }

    @Test
    public void failureReasonsAreExplicit() {
        assertEquals("encoder zaman asimi (drain tamamlanmadi)",
                RecOutcome.failReason(true, true, false, 10, 4096, true));
        assertEquals("MP4 okunamadi (bozuk/yarim dosya)",
                RecOutcome.failReason(true, true, true, 10, 4096, false));
        assertEquals("kayit duzgun kapatilamadi",
                RecOutcome.failReason(false, true, true, 10, 4096, true));
    }

    @Test
    public void resultStringsDistinguishSuccessAndFailure() {
        String ok = RecOutcome.result(true, "park_On.mp4", "");
        assertTrue(RecOutcome.saved(ok));
        assertEquals("ok park_On.mp4", ok);
        String bad = RecOutcome.result(false, "park_On.mp4", "MP4 okunamadi (bozuk/yarim dosya)");
        assertFalse(RecOutcome.saved(bad));
        assertTrue(bad.startsWith("hata: "));
        assertFalse(bad.contains("ok "));
        assertFalse(RecOutcome.saved(RecOutcome.result(false, "", "")));
        assertFalse(RecOutcome.saved(null));
    }
}
