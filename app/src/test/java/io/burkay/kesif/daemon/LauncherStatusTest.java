package io.burkay.kesif.daemon;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Launcher status ciktisi ayristirma ve donmus daemon tespiti. */
public class LauncherStatusTest {

    private static final long NOW = 1_800_000_000_000L;

    private static String status(boolean alive, long epoch) {
        return "alive=" + (alive ? 1 : 0) + "\n"
                + "pid=27616\nuid=2000\nver=2\nhb=11766\n"
                + "epoch=" + epoch + "\nstarted=" + (epoch - 60000) + "\nup=60\nwrapper=27564\n"
                + "wrapper_pid=27564\nwrapper_alive=1\nlife_state=running\n"
                + "exit_code=0\nexit_reason=\nexit_at=0\nrestarts=0\n"
                + "last_hb=11766\nlast_hb_epoch=" + epoch + "\nlast_pid=27616\nlast_ver=2\n";
    }

    @Test
    public void tazeHeartbeatDonmusDegil() {
        String s = status(true, NOW - 5000);
        assertTrue(LauncherStatus.alive(s));
        assertFalse(LauncherStatus.stale(s, NOW, LauncherStatus.STALE_MS));
        assertEquals(5000L, LauncherStatus.epochAgeMs(s, NOW));
    }

    @Test
    public void bayatEpochDonmusSayilir() {
        // Gercek olay: 29.12'de baslayan daemon 31.12'de hala pid 27616, hb=11766 sabit.
        String s = status(true, NOW - 36L * 3600_000L);
        assertTrue(LauncherStatus.alive(s));
        assertTrue(LauncherStatus.stale(s, NOW, LauncherStatus.STALE_MS));
    }

    @Test
    public void oluProsesDonmusSayilmaz() {
        String s = status(false, NOW - 36L * 3600_000L);
        assertFalse(LauncherStatus.alive(s));
        assertFalse(LauncherStatus.stale(s, NOW, LauncherStatus.STALE_MS));
    }

    @Test
    public void epochYoksaLastHbEpochKullanilir() {
        String s = "alive=1\npid=5\nhb=3\nlast_hb_epoch=" + (NOW - 9999L) + "\n";
        assertEquals(NOW - 9999L, LauncherStatus.epochMs(s));
        assertFalse(LauncherStatus.stale(s, NOW, LauncherStatus.STALE_MS));
    }

    @Test
    public void epochYoksaDonmusDenmez() {
        String s = "alive=1\npid=5\nhb=3\n";
        assertEquals(-1L, LauncherStatus.epochAgeMs(s, NOW));
        assertFalse(LauncherStatus.stale(s, NOW, LauncherStatus.STALE_MS));
    }
}
