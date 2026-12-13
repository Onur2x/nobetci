package io.burkay.kesif;

import android.content.Context;
import android.content.Intent;
import android.util.Log;

import org.json.JSONObject;

/**
 * Telefonla iletisim dongusu (ntfy). Activity'den BAGIMSIZ calisir; servis
 * baslattiginda ayakta kalir. Boylece arac ekrani/uygulamasi kapansa da
 * durum yayini ve komut dinleme devam eder.
 */
public final class ControlLoop {

    public static final String CMD_FOTO = "io.burkay.kesif.CMD_FOTO";
    public static final String CMD_REC = "io.burkay.kesif.CMD_REC";

    private static volatile boolean started = false;
    private static volatile boolean run = true;
    private static volatile long lastCmdSince = 0;
    private static volatile String lastCmdId = "";
    private static Context app;

    private ControlLoop() {
    }

    public static synchronized void start(Context c) {
        app = c.getApplicationContext();
        if (started) return;
        started = true;
        lastCmdSince = System.currentTimeMillis() / 1000;
        Thread t = new Thread(ControlLoop::loop, "control-loop");
        t.setDaemon(true);
        t.start();
        Log.d("ControlLoop", "started");
    }

    private static void loop() {
        while (run) {
            try {
                String topic = app.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                        .getString("ntfy_topic", "");
                if (topic != null && !topic.trim().isEmpty()) {
                    String server = app.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                            .getString("ntfy_server", "https://ntfy.sh");
                    long nowSec = System.currentTimeMillis() / 1000;
                    String raw = Ntfy.pollRaw(server, topic + "-c", lastCmdSince);
                    if (raw != null && !raw.isEmpty()) handle(raw);
                    lastCmdSince = nowSec;
                }
            } catch (Throwable ignored) {
            }
            try {
                Thread.sleep(15000);
            } catch (InterruptedException e) {
                break;
            }
        }
    }

    private static void handle(String raw) {
        for (String line : raw.split("\n")) {
            if (line.trim().isEmpty()) continue;
            try {
                JSONObject o = new JSONObject(line);
                if (!"message".equals(o.optString("event"))) continue;
                String id = o.optString("id", "");
                if (!id.isEmpty() && id.equals(lastCmdId)) continue;
                String msg = o.optString("message", "");
                if (msg.trim().isEmpty()) continue;
                JSONObject c = new JSONObject(msg);
                String cmd = c.optString("cmd", "");
                if ("stat".equals(cmd)) {
                    sendStatus();
                } else if ("diag".equals(cmd)) {
                    sendDiag();
                } else if ("foto".equals(cmd)) {
                    String cam = c.optString("cam", "On");
                    Intent i = new Intent(CMD_FOTO);
                    i.setPackage(app.getPackageName());
                    i.putExtra("cam", cam);
                    app.sendBroadcast(i);
                } else if ("rec".equals(cmd)) {
                    String cam = c.optString("cam", "");
                    int sec = c.optInt("sec", 15);
                    if (sec < 5) sec = 5;
                    if (sec > 120) sec = 120;
                    Intent i = new Intent(CMD_REC);
                    i.setPackage(app.getPackageName());
                    i.putExtra("cam", cam);
                    i.putExtra("sec", sec);
                    app.sendBroadcast(i);
                } else if ("update".equals(cmd)) {
                    Updater.checkAndInstall(app, null);
                }
                lastCmdId = id;
            } catch (Throwable ignored) {
            }
        }
    }

    public static void sendStatus() {
        try {
            String topic = app.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                    .getString("ntfy_topic", "");
            if (topic == null || topic.trim().isEmpty()) return;
            String server = app.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                    .getString("ntfy_server", "https://ntfy.sh");
            Ntfy.sendRaw(server, topic, "DURUM", Status.json(app));
        } catch (Throwable ignored) {
        }
    }

    public static void sendDiag() {
        try {
            Context c = app;
            if (c == null) return;
            String topic = c.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                    .getString("ntfy_topic", "");
            if (topic == null || topic.trim().isEmpty()) return;
            String server = c.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                    .getString("ntfy_server", "https://ntfy.sh");
            String body = Status.diag(c);
            if (body.length() > 3500) body = body.substring(body.length() - 3500);
            Ntfy.sendRaw(server, topic, "TANI", body);
        } catch (Throwable ignored) {
        }
    }
}
