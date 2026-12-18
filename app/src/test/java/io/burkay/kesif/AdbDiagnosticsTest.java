package io.burkay.kesif;

import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AdbDiagnosticsTest {

    private static class FakeShell implements AdbDiagnostics.Shell {
        final Map<String, String> out = new HashMap<>();
        final List<String> ran = new ArrayList<>();

        FakeShell() {
            out.put(AdbDiagnostics.CMD_ECHO, "adb_ok");
            out.put("getprop ro.build.display.id", "13.1.33.2506030.1");
            out.put("getprop ro.build.version.incremental", "2506030");
            out.put("getprop ro.build.version.release", "12");
            out.put("getprop ro.build.version.sdk", "31");
            out.put("getprop ro.product.brand", "BYD");
            out.put("getprop ro.product.model", "SEAL U DM-i");
            out.put("getprop ro.build.fingerprint", "byd/seal/xxx:12/SP1A/1:user/release-keys");
            out.put("id", "uid=2000(shell) gid=2000(shell)");
            out.put("settings get global adb_enabled", "1");
            out.put("service list | grep -i byd", "42\tbydauto.bodywork: [android.hardware.bydauto.bodywork.IBYDAutoBodywork]");
            out.put("pm list packages | grep -i byd", "package:com.byd.byddevelopme");
            out.put("dumpsys package io.burkay.kesif | grep -i BYDAUTO",
                    "android.permission.BYDAUTO_BODYWORK_GET: granted=false");
            out.put("ls /system/framework | grep -i byd", "bydauto.jar");
        }

        @Override
        public String run(String command) {
            ran.add(command);
            return out.get(command);
        }
    }

    @Test
    public void collectsReadOnlyDiagnostics() throws Exception {
        FakeShell sh = new FakeShell();
        AdbDiagnostics.Report r = AdbDiagnostics.collect(sh);
        assertTrue(r.adbOk);
        assertEquals("13.1.33.2506030.1", r.prop("ro.build.display.id"));
        assertEquals("BYD SEAL U DM-i", r.prop("ro.product.brand") + " " + r.prop("ro.product.model"));
        assertTrue(r.bydServices.contains("bydauto.bodywork"));
        assertTrue(r.bydPackages.contains("com.byd"));
        String t = r.toText();
        assertTrue(t.startsWith("ADB TANI: shell=OK"));
        assertTrue(t.contains("firmware: display=13.1.33.2506030.1"));
        assertTrue(t.contains("BYD servisleri"));
        JSONObject j = r.toJson();
        assertEquals("adbdiag", j.getString("t"));
        assertTrue(j.getBoolean("adbOk"));
    }

    @Test
    public void onlyReadOnlyCommandsAreIssued() {
        FakeShell sh = new FakeShell();
        AdbDiagnostics.Report r = AdbDiagnostics.collect(sh);
        assertTrue(r.commandsRun.size() >= 10);
        for (String c : sh.ran) {
            assertFalse("yazan komut yasak: " + c, c.contains(" put ") || c.contains(" set ")
                    || c.startsWith("set ") || c.contains("pm install") || c.contains("pm uninstall")
                    || c.contains("rm ") || c.contains("am ") || c.contains("kill") || c.contains("disable"));
            assertTrue("okuma komutu degil: " + c,
                    c.equals(AdbDiagnostics.CMD_ECHO) || c.startsWith("getprop ")
                            || c.equals("id") || c.startsWith("settings get ")
                            || c.startsWith("service list") || c.startsWith("pm list packages")
                            || c.startsWith("dumpsys package ") || c.startsWith("ls "));
        }
    }

    @Test
    public void adbDropIsReportedNotCrashing() {
        AdbDiagnostics.Report r = AdbDiagnostics.collect(null);
        assertFalse(r.adbOk);
        assertTrue(r.error.contains("ADB kopuk"));
        assertTrue(r.toText().startsWith("ADB TANI: shell=YOK"));
        assertEquals(0, r.commandsRun.size());

        AdbDiagnostics.Report blank = AdbDiagnostics.collect(cmd -> "");
        assertFalse(blank.adbOk);
        assertTrue(blank.error.contains("ADB kopuk"));
        assertTrue(blank.toText().startsWith("ADB TANI: shell=YOK"));

        AdbDiagnostics.Report nul = AdbDiagnostics.collect(cmd -> null);
        assertFalse(nul.adbOk);
        assertTrue(nul.error.contains("ADB kopuk"));

        AdbDiagnostics.Report thrown = AdbDiagnostics.collect(cmd -> {
            throw new RuntimeException("socket kapandi");
        });
        assertFalse(thrown.adbOk);
        assertTrue(thrown.error.contains("ADB kopuk"));
        assertTrue(thrown.toText().contains("socket kapandi"));
    }

    @Test
    public void missingCommandsShowFriendlyMarkers() {
        AdbDiagnostics.Report r = AdbDiagnostics.collect(cmd -> AdbDiagnostics.CMD_ECHO.equals(cmd) ? "adb_ok\n" : null);
        assertTrue(r.adbOk);
        assertEquals("(yanit yok)", r.prop("ro.build.display.id"));
        assertEquals("(yanit yok)", r.shellId);
        assertTrue(r.toText().contains("(yanit yok)"));
    }
}
