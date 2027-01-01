package io.burkay.kesif.daemon;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

/** BYDMate uyarlamasi saf Java cekirdek testleri (cihaz gerektirmez). */
public class DaemonCoreTest {

    @Test
    public void parkWindowStartsOnPowerOffAndIsCapped() {
        long now = 1_000_000L;
        long w = ParkWakePolicy.PARKED_WAKE_WINDOW_MS;
        assertEquals(0L, ParkWakePolicy.nextParkedUntil(now, 1, 1, 0L, w));
        long until = ParkWakePolicy.nextParkedUntil(now, 1, 0, 0L, w);
        assertEquals(now + w, until);
        assertEquals(w / 1000L, ParkWakePolicy.parkRemainingSec(now, until));
        // Ikinci kapanma gozlemi ayni pencereyi uzatmaz (sinirsiz yok).
        assertEquals(until, ParkWakePolicy.nextParkedUntil(now + 5000, 0, 0, until, w));
        // Ekran acilinca sifirlanir.
        assertEquals(0L, ParkWakePolicy.nextParkedUntil(now + 6000, 0, 1, until, w));
        // En fazla 30 dk.
        assertEquals(30L * 60_000L, w);
    }

    @Test
    public void wakeLockDecisionUsesWindowAndCharger() {
        long now = 100_000L;
        assertTrue(ParkWakePolicy.shouldHoldWakeLock(now, now + 1, null, 0L));
        assertFalse(ParkWakePolicy.shouldHoldWakeLock(now, 0L, null, 0L));
        assertTrue(ParkWakePolicy.shouldHoldWakeLock(now, 0L, null, now + 1));
        assertFalse(ParkWakePolicy.shouldHoldWakeLock(now, 0L, null, now - 1));
        assertTrue(ParkWakePolicy.shouldHoldWakeLock(now, 0L, 3, 0L));
        assertFalse(ParkWakePolicy.shouldHoldWakeLock(now, 0L, 0, 0L));
    }

    @Test
    public void wifiKeepaliveIsOptInAndAtMostEvery60s() {
        assertFalse(ParkWakePolicy.shouldRefreshWifiKeepalive(100_000L, 0L, false, 1000L));
        assertTrue(ParkWakePolicy.shouldRefreshWifiKeepalive(100_000L, 0L, true, 1000L));
        assertFalse(ParkWakePolicy.shouldRefreshWifiKeepalive(130_000L, 100_000L, true, 1000L));
        assertTrue(ParkWakePolicy.shouldRefreshWifiKeepalive(160_000L, 100_000L, true, 1000L));
    }

    @Test
    public void backoffAndSuspendMath() {
        assertEquals(0L, ParkWakePolicy.backoffMs(0, 5000L, 300000L));
        assertEquals(5000L, ParkWakePolicy.backoffMs(1, 5000L, 300000L));
        assertEquals(10000L, ParkWakePolicy.backoffMs(2, 5000L, 300000L));
        assertEquals(300000L, ParkWakePolicy.backoffMs(30, 5000L, 300000L));
        assertEquals(30000L, ParkWakePolicy.deepSleepMs(100_000L, 70_000L));
        assertEquals(0L, ParkWakePolicy.deepSleepMs(10L, 70_000L));
        assertEquals(2000L, ParkWakePolicy.suspendedSinceLast(30000L, 32000L));
    }

    @Test
    public void nvFrameValidatesAndConvertsStrip() {
        assertFalse(NvFrame.isSurroundStrip(5120, 900));
        assertTrue(NvFrame.isSurroundStrip(5120, 960));
        assertEquals(2560, NvFrame.gridWidth(5120));
        assertEquals(1920, NvFrame.gridHeight(960));
        assertEquals(5120 * 960 * 3 / 2, NvFrame.nv21Size(5120, 960));

        // Kucuk gecerli strip: 4 tile (8x6 each) -> 16x12 grid.
        int w = 32;
        int h = 6;
        assertTrue(NvFrame.isSurroundStrip(w, h));
        byte[] strip = new byte[NvFrame.nv21Size(w, h)];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) strip[y * w + x] = (byte) (x / 8 + 1);
        }
        byte[] grid = NvFrame.stripToGrid(strip, w, h);
        int gw = NvFrame.gridWidth(w);
        int gh = NvFrame.gridHeight(h);
        assertEquals(16, gw);
        assertEquals(12, gh);
        // 2x2 grid: sol ust tile (0) degeri 1, sag ust (1) degeri 2, alt satir 3 ve 4.
        assertEquals(1, grid[0] & 0xFF);
        assertEquals(2, grid[8] & 0xFF);
        assertEquals(3, grid[6 * gw] & 0xFF);
        assertEquals(4, grid[6 * gw + 8] & 0xFF);
        int[] thumb = NvFrame.lumaThumbGrid(grid, gw, gh, 4, 4);
        assertEquals(16, thumb.length);
        assertEquals(1, thumb[0]);
        assertEquals(4, thumb[15]);
    }

    @Test
    public void motionDetectorTriggersOnlyAfterCooldown() {
        DaemonConfig cfg = DaemonConfig.defaults();
        cfg.motionSens = 50;
        cfg.motionCooldownMs = 60_000L;
        cfg.zoneMask = 511;
        cfg.nightAdapt = true;
        MotionDetector m = new MotionDetector();
        int[] base = new int[12 * 9];
        for (int i = 0; i < base.length; i++) base[i] = 100;
        MotionDetector.Result r0 = m.evaluate(base, 12, 9, 100000L, cfg);
        assertTrue(r0.first);
        assertFalse(r0.trigger);
        int[] same = base.clone();
        assertFalse(m.evaluate(same, 12, 9, 101000L, cfg).trigger);
        int[] moved = base.clone();
        for (int i = 0; i < moved.length; i++) moved[i] = 220;
        MotionDetector.Result r1 = m.evaluate(moved, 12, 9, 102000L, cfg);
        assertTrue(r1.trigger);
        // Cooldown icinde ikinci tetik yok.
        m.evaluate(base, 12, 9, 103000L, cfg);
        int[] moved2 = base.clone();
        for (int i = 0; i < moved2.length; i++) moved2[i] = 220;
        assertFalse(m.evaluate(moved2, 12, 9, 104000L, cfg).trigger);
    }

    @Test
    public void motionZoneMaskBlocksUnselectedZones() {
        int[] a = new int[9];
        int[] b = new int[9];
        // Yalniz sag alt bolge (indeks 8) farkli; maske sadece sol ust (bit 0).
        for (int i = 0; i < 9; i++) {
            a[i] = 10;
            b[i] = i == 8 ? 250 : 10;
        }
        double dMasked = MotionDetector.diffZoned(a, b, 3, 3, 1);
        double dAll = MotionDetector.diffZoned(a, b, 3, 3, 511);
        assertEquals(0.0, dMasked, 0.0001);
        assertTrue(dAll > 0.1);
        assertEquals(8, MotionDetector.zoneOf(2, 2, 3, 3));
    }

    @Test
    public void beaconFreshnessAndAge() throws Exception {
        File dir = Files.createTempDirectory("nobetci-beacon").toFile();
        File b = new File(dir, "nobetci_heartbeat");
        assertEquals(-1L, AppBeacon.ageMs(b, 100000L));
        long now = 1000000000000L; // 13 hane epoch ms
        Files.write(b.toPath(), String.valueOf(now - 1000L).getBytes(StandardCharsets.UTF_8));
        assertEquals(1000L, AppBeacon.ageMs(b, now));
        assertTrue(AppBeacon.isFresh(1000L, 20000L));
        assertFalse(AppBeacon.isFresh(1000L, 500L));
        assertFalse(AppBeacon.isFresh(-1L, 20000L));
        // Gelecekteki damga 0'a kirpilir.
        assertEquals(0L, AppBeacon.ageMs(b, now - 5000L));
        Files.write(b.toPath(), "abc".getBytes(StandardCharsets.UTF_8));
        assertEquals(-1L, AppBeacon.ageMs(b, 100000L));
    }

    @Test
    public void supervisorDecisions() {
        assertTrue(AppSupervisor.processAlive("1234\n"));
        assertFalse(AppSupervisor.processAlive(""));
        assertFalse(AppSupervisor.processAlive("abc"));
        assertEquals(AppSupervisor.REASON_NOT_RUNNING,
                AppSupervisor.relaunchReason(false, -1L, 120000L));
        assertNull(AppSupervisor.relaunchReason(true, -1L, 120000L));
        assertNull(AppSupervisor.relaunchReason(true, 5000L, 120000L));
        assertNotNull(AppSupervisor.relaunchReason(true, 130000L, 120000L));
        // pidof bos (16 karakterlik paket adi) ama beacon taze -> canli, relaunch YOK
        assertNull(AppSupervisor.relaunchReason(false, 1405L, 120000L));
        assertNull(AppSupervisor.relaunchReason(false, 0L, 120000L));
        // beacon bayat -> pidof'tan bagimsiz relaunch
        assertNotNull(AppSupervisor.relaunchReason(false, 130000L, 120000L));
        assertTrue(AppSupervisor.cooldownElapsed(100L, 0L, 60L));
        assertFalse(AppSupervisor.cooldownElapsed(130L, 100L, 60L));
        assertTrue(AppSupervisor.cooldownElapsed(160L, 100L, 60L));
        // Supervisor komutu UI/aktivite ACMAMALI; arka plan yayini kullanmali.
        String cmd = AppSupervisor.activityCommand("io.burkay.kesif");
        assertTrue(cmd.startsWith("am broadcast "));
        assertTrue(cmd.contains("io.burkay.kesif.action.START_BACKGROUND"));
        assertTrue(cmd.contains("-n io.burkay.kesif/.DaemonStartReceiver"));
        assertFalse(cmd.contains("am start"));
        assertFalse(cmd.contains("MainActivity"));
    }

    @Test
    public void diagHandoffFindsAppTraceSources() throws Exception {
        File files = Files.createTempDirectory("nobetci-appfiles").toFile();
        File park = new File(files, "kayit/park");
        assertTrue(park.mkdirs());
        File log = new File(park, "log.txt");
        File old = new File(park, "log_eski.txt");
        Files.write(log.toPath(), "uygulama\n".getBytes(StandardCharsets.UTF_8));
        File[] none = DiagHandoff.appTraceSources(
                Files.createTempDirectory("nobetci-appfiles-bos").toFile(), "io.burkay.kesif.yok");
        assertNull(none[0]);
        assertNull(none[1]);
        // pkg null olsa bile ilk kaynak appFilesDir altindan bulunur.
        File[] found = DiagHandoff.appTraceSources(files, null);
        assertEquals(log.getAbsolutePath(), found[0].getAbsolutePath());
        assertNull(found[1]);
        Files.write(old.toPath(), "eski\n".getBytes(StandardCharsets.UTF_8));
        found = DiagHandoff.appTraceSources(files, null);
        assertEquals(old.getAbsolutePath(), found[1].getAbsolutePath());
    }

    @Test
    public void eventStoreQueueRoundTripAndTrim() throws Exception {
        File root = Files.createTempDirectory("nobetci-store").toFile();
        EventStore st = new EventStore(root);
        File jpg = new File(root, "a.jpg");
        Files.write(jpg.toPath(), new byte[]{1, 2, 3, 4});
        EventStore.Item it = st.enqueue(jpg, "Baslik", "Mesaj", 4, "hareket", "olay_1", 1000L);
        assertNotNull(it);
        assertEquals(1, st.pendingCount());
        List<EventStore.Item> pend = st.pending();
        assertEquals("Baslik", pend.get(0).title);
        assertEquals("hareket", pend.get(0).kind);
        assertTrue(st.markSent(it));
        assertEquals(0, st.pendingCount());

        File ev = st.newEventDir(2000L);
        assertNotNull(EventStore.saveFrame(ev, "olay.jpg", new byte[]{9, 9}));
        assertTrue(EventStore.saveMeta(ev, "created=2000\n"));
        assertEquals(1, st.eventCount());
        assertEquals(0, st.trimEvents(0, 1024L * 1024L)); // en az 1 olay korunur
    }

    @Test
    public void configParseClampsAndUsesDefaults() throws Exception {
        File f = Files.createTempFile("nobetci-conf", ".conf").toFile();
        Files.write(f.toPath(), ("# yorum\n"
                + "park_wake_window_ms=999999999\n"
                + "wifi_keepalive=1\n"
                + "wifi_keepalive_interval_ms=1000\n"
                + "motion_sens=999\n"
                + "zone_mask=63\n"
                + "jpeg_quality=7\n"
                + "bilinmeyen=1\n").getBytes(StandardCharsets.UTF_8));
        DaemonConfig c = DaemonConfig.load(f);
        // park penceresi config'de kirpilmaz; uygulama siniri buildConf'ta uygular.
        assertEquals(999999999L, c.parkWindowMs);
        assertTrue(c.wifiKeepalive);
        assertEquals(60000L, c.wifiKeepaliveIntervalMs);
        assertEquals(100, c.motionSens);
        assertEquals(63, c.zoneMask);
        assertEquals(85, c.jpegQuality); // alt sinirin alti -> varsayilan
        assertTrue(c.wakeLockEnabled);
        assertEquals(DaemonConfig.DEFAULT_SERVER, c.ntfyServer);
        assertEquals(DaemonConfig.DEFAULT_TOPIC, c.ntfyTopic);
        assertTrue(c.appBeaconPath().endsWith("nobetci_heartbeat"));
    }

    @Test
    public void diagHandoffWritesTailAndDeletesRequest() throws Exception {
        File dir = Files.createTempDirectory("nobetci-diag").toFile();
        File log = new File(dir, "daemon.log");
        Files.write(log.toPath(), "satir1\nsatir2\n".getBytes(StandardCharsets.UTF_8));
        File req = new File(dir, DiagHandoff.REQUEST);
        Files.write(req.toPath(), "1".getBytes(StandardCharsets.UTF_8));
        assertTrue(DiagHandoff.serve(dir, 5000L, log));
        assertFalse(req.exists());
        String out = new String(Files.readAllBytes(new File(dir, DiagHandoff.OUTPUT).toPath()),
                StandardCharsets.UTF_8);
        assertTrue(out.contains("daemon handoff at 5000"));
        assertTrue(out.contains("satir2"));
    }

    @Test
    public void netParsersAreStrict() {
        assertTrue(NetMonitor.wifiEnabledFromSetting("1\n"));
        assertFalse(NetMonitor.wifiEnabledFromSetting("0"));
        assertEquals("bagli", NetMonitor.cellStateFromRegistry("mDataConnectionState=2"));
        assertEquals("kapali", NetMonitor.cellStateFromRegistry("mDataConnectionState=0"));
        assertEquals("?", NetMonitor.cellStateFromRegistry("yok"));
    }

    @Test
    public void stateTextKeepsOldFieldsAndAddsWrapper() {
        String s = NobetciDaemon.stateText("7", "2000", "2", 3L, 100L, 100L, "99");
        assertTrue(s.contains("pid=7\n"));
        assertTrue(s.contains("ver=2\n"));
        assertTrue(s.contains("wrapper=99\n"));
        assertEquals(NobetciDaemon.NAME, "nobetci_shell_daemon");
    }
}
