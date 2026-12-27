package io.burkay.kesif.daemon;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Shell UID daemon: durum dosyasi bicimi ve sahte PID reddi. */
public class NobetciDaemonTest {

    @Test
    public void stateTextHasAllFields() {
        String s = NobetciDaemon.stateText("1234", "2000", "1", 7L, 65000L, 30000L);
        assertTrue(s.contains("pid=1234\n"));
        assertTrue(s.contains("uid=2000\n"));
        assertTrue(s.contains("ver=1\n"));
        assertTrue(s.contains("hb=7\n"));
        assertTrue(s.contains("epoch=65000\n"));
        assertTrue(s.contains("started=30000\n"));
        assertTrue(s.contains("up=35\n"));
    }

    @Test
    public void stateTextClampsNegativeUptime() {
        String s = NobetciDaemon.stateText("1", "2000", "1", 0L, 10L, 20L);
        assertTrue(s.contains("up=0\n"));
    }

    @Test
    public void pidChecksRejectBogusAndSelf() {
        assertFalse(NobetciDaemon.isDaemonProcess(null));
        assertFalse(NobetciDaemon.isDaemonProcess(""));
        assertFalse("olmayan pid kabul edilmez", NobetciDaemon.isDaemonProcess("999999999"));
        assertFalse("sayi olmayan pid kabul edilmez", NobetciDaemon.isDaemonProcess("../1"));
    }

    @Test
    public void selfPidLooksLikeNumber() {
        String p = NobetciDaemon.selfPid();
        assertTrue("pid sayisal olmali: " + p, p.matches("\\d+"));
        assertFalse(p.isEmpty());
    }

    @Test
    public void stateTextWithWrapperIncludesWrapperPid() {
        String s = NobetciDaemon.stateText("1234", "2000", "1", 7L, 65000L, 30000L, "4321");
        assertTrue(s.contains("wrapper=4321\n"));
        assertTrue(s.contains("hb=7\n"));
    }

    @Test
    public void stateTextWithoutWrapperOmitsWrapperLine() {
        String s = NobetciDaemon.stateText("1234", "2000", "1", 7L, 65000L, 30000L, "");
        assertFalse(s.contains("wrapper="));
        assertEquals(s, NobetciDaemon.stateText("1234", "2000", "1", 7L, 65000L, 30000L));
    }

    @Test
    public void constantsAreStable() {
        assertEquals("nobetci_shell_daemon", NobetciDaemon.NAME);
        assertEquals(5000L, NobetciDaemon.HEARTBEAT_MS);
        assertEquals(512L * 1024L, NobetciDaemon.MAX_LOG_BYTES);
    }
}
