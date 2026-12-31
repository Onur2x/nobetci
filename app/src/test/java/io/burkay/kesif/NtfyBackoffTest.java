package io.burkay.kesif;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/** 429 (ntfy gunluk/hiz limiti) sonrasi bekleme hesabi. */
public class NtfyBackoffTest {

    @Test
    public void artanBeklemeUstSinirli() {
        assertEquals(60_000L, Ntfy.backoffMs(0, 0));
        assertEquals(120_000L, Ntfy.backoffMs(1, 0));
        assertEquals(240_000L, Ntfy.backoffMs(2, 0));
        assertEquals(480_000L, Ntfy.backoffMs(3, 0));
        assertEquals(900_000L, Ntfy.backoffMs(4, 0));
        assertEquals(900_000L, Ntfy.backoffMs(8, 0));
    }

    @Test
    public void retryAfterOncelikliVeSinirli() {
        assertEquals(30_000L, Ntfy.backoffMs(0, 30));
        assertEquals(15_000L, Ntfy.backoffMs(0, 5));      // alt sinir 15 sn
        assertEquals(900_000L, Ntfy.backoffMs(0, 99999)); // ust sinir 15 dk
    }
}
