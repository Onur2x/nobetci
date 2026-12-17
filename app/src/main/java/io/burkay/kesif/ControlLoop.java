package io.burkay.kesif;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONObject;

/**
 * Telefonla iletisim (ntfy) - Activity'den bagimsiz.
 * Yoklama yerine TEK uzun omurlu akis kullanir; boylece ntfy hiz limitine takilmaz.
 * Baglanti kopunca artan bekleme ile yeniden baglanir.
 */
public final class ControlLoop {

    public static final String CMD_FOTO = "io.burkay.kesif.CMD_FOTO";
    public static final String CMD_REC = "io.burkay.kesif.CMD_REC";
    public static final String CMD_LIVE = "io.burkay.kesif.CMD_LIVE";

    private static volatile boolean started = false;
    private static volatile long lastCmdId = 0;
    private static volatile long sinceSec = System.currentTimeMillis() / 1000;
    private static volatile Context app;
    private static volatile long lastBeat = 0;

    private ControlLoop() {
    }

    private static Context ctx() {
        return app;
    }

    public static synchronized void start(Context c) {
        if (c != null) app = c.getApplicationContext();
        if (started) return;
        started = true;
        sinceSec = System.currentTimeMillis() / 1000;
        Thread t = new Thread(ControlLoop::loop, "control-stream");
        t.setDaemon(true);
        t.start();
        Log.d("ControlLoop", "stream started");
        // Baslangicta bir durum gonder, sonra periyodik heartbeat
        sendStatus();
        Thread hb = new Thread(ControlLoop::heartbeat, "control-hb");
        hb.setDaemon(true);
        hb.start();
    }

    /** 10 dakikada bir durum yayinlar (telefon 'bagli' gorsun). */
    private static void heartbeat() {
        while (true) {
            sleep(600000);
            try {
                sendStatus();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void loop() {
        int backoff = 5;
        while (true) {
            Context c = ctx();
            if (c == null) {
                sleep(3000);
                continue;
            }
            String topic = c.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                    .getString("ntfy_topic", Ntfy.DEFAULT_TOPIC);
            String server = c.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                    .getString("ntfy_server", "https://ntfy.sh");
            if (topic == null || topic.trim().isEmpty()) {
                sleep(20000);
                continue;
            }
            try {
                final long from = sinceSec;
                int res = Ntfy.stream(server, topic + "-c", from, line -> {
                    try {
                        handleLine(line);
                    } catch (Throwable ignored) {
                    }
                });
                if (res == 429) {
                    Log.d("ControlLoop", "429 -> geri cekiliyor");
                    sleep(180000); // hiz limiti: 3 dk bekle
                    continue;
                }
                // akis kapandi (normal/ag): yeni mesajlardan devam
                sinceSec = System.currentTimeMillis() / 1000;
                sleep(3000);
            } catch (Throwable t) {
                sleep(backoff * 1000L);
                backoff = Math.min(backoff * 2, 120);
            }
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    private static String topic(Context c) {
        return c.getSharedPreferences("ayar", Context.MODE_PRIVATE).getString("ntfy_topic", Ntfy.DEFAULT_TOPIC);
    }

    private static String server(Context c) {
        return c.getSharedPreferences("ayar", Context.MODE_PRIVATE).getString("ntfy_server", "https://ntfy.sh");
    }

    private static void handleLine(String line) {
        Context c = ctx();
        if (c == null) return;
        JSONObject o;
        try {
            o = new JSONObject(line);
        } catch (Throwable t) {
            return;
        }
        if (!"message".equals(o.optString("event"))) {
            long t = o.optLong("time", 0);
            if (t > sinceSec) sinceSec = t;
            return;
        }
        long t = o.optLong("time", 0);
        if (t > sinceSec) sinceSec = t;
        long idNum = Math.abs(o.optString("id", "").hashCode());
        if (idNum != 0 && idNum == lastCmdId) return;
        String msg = o.optString("message", "");
        if (msg.trim().isEmpty()) return;
        JSONObject cj;
        try {
            cj = new JSONObject(msg);
        } catch (Throwable t2) {
            return;
        }
        String cmd = cj.optString("cmd", "");
        if ("stat".equals(cmd)) {
            sendStatus();
        } else if ("diag".equals(cmd)) {
            sendDiag();
        } else if ("foto".equals(cmd)) {
            String cam = cj.optString("cam", "On");
            Intent i = new Intent(CMD_FOTO);
            i.setPackage(c.getPackageName());
            i.putExtra("cam", cam);
            c.sendBroadcast(i);
        } else if ("rec".equals(cmd)) {
            String cam = cj.optString("cam", "");
            int sec = cj.optInt("sec", 15);
            if (sec < 5) sec = 5;
            if (sec > 120) sec = 120;
            Intent i = new Intent(CMD_REC);
            i.setPackage(c.getPackageName());
            i.putExtra("cam", cam);
            i.putExtra("sec", sec);
            c.sendBroadcast(i);
        } else if ("live".equals(cmd)) {
            // Canli akis: sec suresince ~3 sn'de bir kare (nobet aktifken)
            String cam = cj.optString("cam", "all");
            int sec = cj.optInt("sec", 30);
            if (sec < 10) sec = 10;
            if (sec > 120) sec = 120;
            Intent i = new Intent(CMD_LIVE);
            i.setPackage(c.getPackageName());
            i.putExtra("cam", cam);
            i.putExtra("sec", sec);
            c.sendBroadcast(i);
        } else if ("update".equals(cmd)) {
            Updater.checkAndInstall(c, null);
        } else if ("setup".equals(cmd) || "adb".equals(cmd)) {
            // ADB yardimcisi: erisilebilirlik + izleyici + tani
            final String res;
            String adbSetup = AdbHelper.setup(c);
            if (adbSetup.startsWith("ADB YOK")) {
                // ADB yoksa yine de yerel yolları dene
                boolean local = Protection.isEnabled(c) || Protection.enable(c);
                res = adbSetup + " | yerel koruma=" + (local ? "ACIK" : "kapali")
                        + " | " + Vehicle.probe(c);
            } else {
                res = adbSetup + " | " + Vehicle.probe(c);
            }
            new Thread(() -> {
                try {
                    Ntfy.sendRaw(server(c), topic(c), "KURULUM", res);
                } catch (Throwable ignored) {
                }
            }).start();
        } else if ("clear".equals(cmd)) {
            String what = cj.optString("what", "all");
            int hours = cj.optInt("hours", 0);
            final String res = Cleaner.clear(c, what, hours);
            new Thread(() -> {
                try {
                    Ntfy.sendRaw(server(c), topic(c), "TEMIZLENDI", res);
                } catch (Throwable ignored) {
                }
            }).start();
        } else if ("park".equals(cmd)) {
            // Uzaktan park nobeti ac/kapa (PWA PARK sekmesi)
            boolean on = cj.optBoolean("on", false);
            SharedPreferences pr = c.getSharedPreferences("ayar", Context.MODE_PRIVATE);
            if (on) {
                SentinelService.dashcam = false;
                pr.edit().putBoolean(SentinelService.PREF_AUTO, true)
                        .putBoolean("dash_on", false).apply();
                SentinelService.start(c);
            } else {
                pr.edit().putBoolean(SentinelService.PREF_AUTO, false)
                        .putBoolean("dash_on", false).apply();
                SentinelService.stop(c);
            }
            sendStatus();
        } else if ("dash".equals(cmd)) {
            // Uzaktan surus kaydi ac/kapa (PWA)
            boolean on = cj.optBoolean("on", false);
            SharedPreferences pr = c.getSharedPreferences("ayar", Context.MODE_PRIVATE);
            if (on) {
                SentinelService.dashcam = true;
                pr.edit().putBoolean(SentinelService.PREF_AUTO, true)
                        .putBoolean("dash_on", true).apply();
                SentinelService.start(c);
            } else {
                SentinelService.dashcam = false;
                pr.edit().putBoolean(SentinelService.PREF_AUTO, false)
                        .putBoolean("dash_on", false).apply();
                SentinelService.stop(c);
            }
            sendStatus();
        } else if ("byd".equals(cmd)) {
            // BYD bulut API: locate / lock / unlock / climate_on / climate_off / find_car / vin
            final String action = cj.optString("action", "");
            final Context cc = c;
            new Thread(() -> {
                String res;
                try {
                    if ("locate".equals(action)) {
                        res = Byd.locate(cc);
                    } else if ("vin".equals(action)) {
                        res = Byd.vin(cc);
                    } else {
                        res = Byd.command(cc, action);
                    }
                } catch (Throwable bt) {
                    res = "hata: " + bt;
                }
                try {
                    Ntfy.sendRaw(server(cc), topic(cc), "BYD", res);
                } catch (Throwable ignored) {
                }
                sendStatus();
            }).start();
        } else if ("set".equals(cmd)) {
            // Uzaktan ayar degistir: auto_park / aku_guard / night_adapt / hq / alarm
            String key = cj.optString("key", "");
            boolean val = cj.optBoolean("value", false);
            SharedPreferences pr = c.getSharedPreferences("ayar", Context.MODE_PRIVATE);
            if ("auto_park".equals(key)) {
                pr.edit().putBoolean("auto_park", val).apply();
            } else if ("alarm".equals(key)) {
                pr.edit().putBoolean("alarm", val).apply();
            } else if ("aku_guard".equals(key)) {
                pr.edit().putBoolean("aku_guard", val).apply();
                if (!val) {
                    // Korumayi kapat: voltaj bekleme durumu temizle, park varsa devam ettir
                    pr.edit().putBoolean("aku_low", false).apply();
                    if (pr.getBoolean(SentinelService.PREF_AUTO, false)
                            && !SentinelService.dashcam) {
                        SentinelService.start(c);
                    }
                }
            } else if ("night_adapt".equals(key)) {
                pr.edit().putBoolean("night_adapt", val).apply();
            } else if ("hq".equals(key)) {
                pr.edit().putBoolean("hq", val).apply();
            } else if ("ai_filter".equals(key)) {
                pr.edit().putBoolean("ai_filter", val).apply();
            }
            sendStatus();
        }
        lastCmdId = idNum;
    }

    public static void sendStatus() {
        try {
            Context c = ctx();
            if (c == null) return;
            String topic = c.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                    .getString("ntfy_topic", Ntfy.DEFAULT_TOPIC);
            if (topic == null || topic.trim().isEmpty()) return;
            String server = c.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                    .getString("ntfy_server", "https://ntfy.sh");
            Ntfy.sendRaw(server, topic, "DURUM", Status.json(c));
        } catch (Throwable ignored) {
        }
    }

    public static void sendDiag() {
        try {
            Context c = ctx();
            if (c == null) return;
            String topic = c.getSharedPreferences("ayar", Context.MODE_PRIVATE)
                    .getString("ntfy_topic", Ntfy.DEFAULT_TOPIC);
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
