package io.burkay.kesif.daemon;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import io.burkay.kesif.CmdAuth;

/** Uygulama kapaliyken daemon kontrol konusu: satir ayristirma, DURUM/ACK JSON, nonce defteri. */
public class KontrolKomutTest {

    private static final String KEY = "0123456789abcdef0123456789abcdef";
    private static final long NOW = 1_800_000_000L;

    private static JSONObject signed(String cmd, String nonce, long ts) throws Exception {
        JSONObject o = new JSONObject();
        o.put("cmd", cmd);
        o.put("cid", "cid-0123456789abcdef");
        o.put("nonce", nonce);
        o.put("ts", ts);
        o.put("sig", CmdAuth.hmacHex(KEY, ts + "|" + nonce + "|" + CmdAuth.canonical(o)));
        return o;
    }

    @Test
    public void parseLineExtractsSignedCommand() throws Exception {
        JSONObject inner = signed("stat", "nonce-0123456789", NOW);
        JSONObject ev = new JSONObject();
        ev.put("id", "evt123456");
        ev.put("time", NOW + 2);
        ev.put("event", "message");
        ev.put("message", inner.toString());
        NobetciKontrol.Mesaj m = NobetciKontrol.parseLine(ev.toString());
        assertNotNull(m);
        assertEquals(NOW + 2, m.zaman);
        assertEquals("stat", m.cmd);
        assertEquals("cid-0123456789abcdef", m.cid);
        assertNotNull(m.cj);
    }

    @Test
    public void parseLineIgnoresNonMessageAndGarbage() throws Exception {
        JSONObject ev = new JSONObject();
        ev.put("event", "open");
        ev.put("time", NOW);
        NobetciKontrol.Mesaj m = NobetciKontrol.parseLine(ev.toString());
        assertNotNull(m);
        assertNull(m.cj);
        assertNull(NobetciKontrol.parseLine("bozuk json"));
        assertNull(NobetciKontrol.parseLine(""));
    }

    @Test
    public void statJsonCarriesDaemonFieldsAndStatusMarker() throws Exception {
        String snap = "pid=4242\nuid=2000\nver=2\nhb=7\nepoch=65000\nstarted=30000\nup=35\n"
                + "wrapper=111\nwake_lock=1\nwl_backend=binder\npark_remaining_sec=120\n"
                + "suspended_ms=1000\nsuspended_frozen_ms=500\nsuspend_reports=2\n"
                + "app_alive=0\napp_beacon_age=90000\nuser_closed=1\ntakeover=1\n"
                + "camera=izliyor\ncamera_frames=9\ncamera_fails=1\ncamera_last_bytes=12345\n"
                + "camera_last_capture_ms=88\ncamera_last_err=\n"
                + "net_http=ok(200)\nnet_wifi=1\nnet_lte=on\nnet_fails=0\nrelaunch=3\n"
                + "handoffs=4\napp_cmd=foto\nqueued=5\n";
        JSONObject o = NobetciKontrol.statJson(snap, "1.0.29979999", 123456L);
        assertEquals("st", o.getString("t"));
        assertTrue(o.getBoolean("daemonOnly"));
        assertEquals("1.0.29979999", o.getString("ver"));
        assertEquals(35L, o.getLong("up"));
        assertTrue(o.getBoolean("dmAlive"));
        assertFalse(o.getBoolean("dmFrozen"));
        assertTrue(o.getBoolean("dmDaemonHbFresh"));
        assertEquals(4242L, o.getLong("dmPid"));
        assertEquals("2000", o.getString("dmUid"));
        assertEquals("2", o.getString("dmVer"));
        assertEquals(7L, o.getLong("dmHb"));
        assertEquals(111L, o.getLong("dmWrapperPid"));
        assertEquals("1", o.getString("dmWakeLock"));
        assertEquals("izliyor", o.getString("dmCameraState"));
        assertEquals("9", o.getString("dmCameraFrames"));
        assertEquals("ok(200)", o.getString("dmNetHttp"));
        assertEquals("foto", o.getString("dmAppCmd"));
        assertEquals("1", o.getString("dmUserClosed"));
        assertEquals(123456L, o.getLong("ts"));
        assertTrue(o.getBoolean("cmdKey"));
        assertTrue(o.getBoolean("hb"));
    }

    @Test
    public void statJsonFallsBackToDaemonVersion() throws Exception {
        JSONObject o = NobetciKontrol.statJson("pid=1\nver=2\n", "", NOW);
        assertEquals("2", o.getString("ver"));
        assertEquals(1L, o.getLong("dmPid"));
    }

    @Test
    public void ackJsonMatchesAppProtocol() throws Exception {
        JSONObject a = NobetciKontrol.ackJson("dlog", "cid-12345678", true, "EXECUTING", "kabul edildi");
        assertEquals("ack", a.getString("t"));
        assertEquals("dlog", a.getString("cmd"));
        assertEquals("cid-12345678", a.getString("cid"));
        assertTrue(a.getBoolean("ok"));
        assertEquals("EXECUTING", a.getString("state"));
        assertEquals("kabul edildi", a.getString("why"));
        JSONObject b = NobetciKontrol.ackJson("stat", "cid-12345678", false, "FAILED", "");
        assertFalse(b.has("why"));
    }

    @Test
    public void redStateMapsTimeoutToExpired() {
        assertEquals("EXPIRED", NobetciKontrol.redState("zaman asimi"));
        assertEquals("FAILED", NobetciKontrol.redState("imza gecersiz"));
        assertEquals("FAILED", NobetciKontrol.redState("tekrar (replay)"));
    }

    @Test
    public void fileNonceStorePersistsAndBlocksReplayAcrossRestart() throws Exception {
        File tmp = File.createTempFile("nobetci-nonces", ".txt");
        tmp.deleteOnExit();
        JSONObject c = signed("stat", "nonce-aaaaaaaaaaaa", NOW);
        assertNull(CmdAuth.verifyPure(KEY, c, NOW, new NobetciKontrol.DosyaNonceDeposu(tmp)));
        // "Yeniden baslatma": yeni depo nesnesi diskten okur, ayni nonce ikinci kez gecmez.
        String why = CmdAuth.verifyPure(KEY, c, NOW, new NobetciKontrol.DosyaNonceDeposu(tmp));
        assertEquals("tekrar (replay)", why);
        String saved = new String(Files.readAllBytes(tmp.toPath()), StandardCharsets.UTF_8);
        assertTrue(saved.contains("nonce-aaaaaaaaaaaa"));
        // Yeni nonce kabul edilir.
        assertNull(CmdAuth.verifyPure(KEY, signed("dlog", "nonce-bbbbbbbbbbbb", NOW),
                NOW, new NobetciKontrol.DosyaNonceDeposu(tmp)));
    }

    @Test
    public void diagHandoffBuildIncludesSourcesWithoutWriting() throws Exception {
        File dir = Files.createTempDirectory("handoff-test").toFile();
        File log = new File(dir, "daemon.log");
        Files.write(log.toPath(), "satir1\nsatir2\n".getBytes(StandardCharsets.UTF_8));
        String text = DiagHandoff.build(12345L, log, null, new File(dir, "yok.log"));
        assertTrue(text.startsWith("daemon handoff at 12345"));
        assertTrue(text.contains("daemon.log"));
        assertTrue(text.contains("satir2"));
        assertTrue(text.contains("yok.log"));
        assertTrue(text.contains("(yok/bos)"));
        assertFalse(new File(dir, DiagHandoff.OUTPUT).exists());
    }

    @Test
    public void daemonConfigReadsCommandKeyAndAppVer() throws Exception {
        File tmp = File.createTempFile("nobetci-conf", ".conf");
        tmp.deleteOnExit();
        String conf = "ntfy_topic=topic-x\napp_ver=1.2.3\ncmd_key=" + KEY + "\napp_pkg=io.burkay.kesif\n";
        Files.write(tmp.toPath(), conf.getBytes(StandardCharsets.UTF_8));
        DaemonConfig c = DaemonConfig.load(tmp);
        assertEquals("topic-x", c.ntfyTopic);
        assertEquals("1.2.3", c.appVer);
        assertEquals(KEY, c.cmdKey);
        DaemonConfig d = DaemonConfig.defaults();
        assertEquals("", d.cmdKey);
        assertEquals("", d.appVer);
    }
}
