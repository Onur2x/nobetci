package io.burkay.kesif;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class SleepDiagTest {

    @Test
    public void nullShellReportsNoAdb() {
        String r = SleepDiag.collect(null, null);
        assertTrue(r.contains("ADB YOK"));
    }

    @Test
    public void echoFailureReportsDisconnected() {
        String r = SleepDiag.collect(cmd -> "", null);
        assertTrue(r.contains("ADB kopuk"));
    }

    @Test
    public void collectsAllCommandsAndDetectsSuspend() {
        final List<String> ran = new ArrayList<>();
        final String boot = "11111111-2222-3333-4444-555555555555";
        SleepDiag.Shell sh = cmd -> {
            ran.add(cmd);
            if (cmd.equals(SleepDiag.CMD_ECHO)) return "adb_ok\n";
            if (cmd.startsWith("cat /proc/sys/kernel/random/boot_id")) return boot + "\n";
            if (cmd.startsWith("logcat")) return "01-01 SHUTDOWN_PREPARE\nSTR_SUSPENDING\n";
            if (cmd.startsWith("dumpsys deviceidle whitelist")) return "user,io.burkay.kesif,10234\n";
            return "ornek\n";
        };
        String r = SleepDiag.collect(sh, boot);
        assertTrue(r.contains("UYKU TANISI"));
        assertTrue(r.contains("boot_id ayni"));
        assertTrue(r, r.contains("SUSPEND izi"));
        assertTrue(r.contains("Pil muafiyeti whitelist'te"));
        // Her komut en az bir kez calistirilmis olmali.
        assertEquals(SleepDiag.commands().size() + 1, ran.size());
    }

    @Test
    public void gapMsDetectsOnlyRealSuspend() {
        // 20 sn'lik gercek suspend (10000 -> 30000 ms) algilanir.
        assertEquals(20000L, SleepDiag.gapMs(10000L, 30000L, 15000L));
        // 5 sn'lik kucuk gecikme sayilmaz.
        assertEquals(0L, SleepDiag.gapMs(10000L, 15000L, 15000L));
        // Geri giden deger (reboot) veya ilk olcum (-1) sifir doner.
        assertEquals(0L, SleepDiag.gapMs(30000L, 10000L, 15000L));
        assertEquals(0L, SleepDiag.gapMs(-1L, 30000L, 15000L));
    }

    @Test
    public void fmtDurFormatsTurkishShort() {
        assertEquals("45sn", SleepDiag.fmtDur(45));
        assertEquals("2dk 5sn", SleepDiag.fmtDur(125));
        assertEquals("1s 20dk", SleepDiag.fmtDur(4800));
        assertEquals("0sn", SleepDiag.fmtDur(-5));
    }

    @Test
    public void detectsRebootAndCarpower() {
        final String boot = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee";
        SleepDiag.Shell sh = cmd -> {
            if (cmd.equals(SleepDiag.CMD_ECHO)) return "adb_ok\n";
            if (cmd.startsWith("cat /proc/sys/kernel/random/boot_id")) return boot + "\n";
            if (cmd.startsWith("logcat")) return "shutdown,carpower\n";
            if (cmd.startsWith("dumpsys activity services")) return "";
            return "ornek\n";
        };
        String r = SleepDiag.collect(sh, "ffffffff-0000-0000-0000-000000000000");
        assertTrue(r.contains("REBOOT"));
        assertTrue(r.contains("CARPOWER izi"));
        assertTrue(r.contains("SERVIS YOK"));
    }
}
