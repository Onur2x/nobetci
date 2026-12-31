package io.burkay.kesif;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** UserClose tazelik esigi (saf Java): daemon heartbeat yasi karari. */
public class UserCloseTest {

    @Test
    public void freshWithinWindow() {
        assertTrue(UserClose.freshAge(0L));
        assertTrue(UserClose.freshAge(15_000L));
        assertTrue(UserClose.freshAge(UserClose.DAEMON_FRESH_MS));
        // Kucuk negatif yas (dosya zamani saatten ileri) tolere edilir.
        assertTrue(UserClose.freshAge(-5_000L));
    }

    @Test
    public void staleOutsideWindow() {
        assertFalse(UserClose.freshAge(UserClose.DAEMON_FRESH_MS + 1L));
        assertFalse(UserClose.freshAge(120_000L));
        assertFalse(UserClose.freshAge(-5_001L));
    }
}
