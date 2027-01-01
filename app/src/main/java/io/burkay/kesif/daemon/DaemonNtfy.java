package io.burkay.kesif.daemon;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Shell daemon icin ntfy istemcisi (saf Java, android.* yok).
 * Ntfy.java'daki protokolun aynisi: mesaj POST, fotograf PUT (Filename/Message
 * basliklari ASCII). Internet yoksa/HTTP hata donerse cagiran kuyruga alir.
 */
public final class DaemonNtfy {

    /** ntfy NDJSON akis satiri (Ntfy.LineConsumer ile ayni sozlesme). */
    public interface LineConsumer {
        void onLine(String line);
    }

    /** stream() donusu: okuma zaman asimi (baglanti sessiz kaldi; yeniden baglan). */
    public static final int STREAM_TIMEOUT = -2;

    private DaemonNtfy() {
    }

    /**
     * Ntfy.java stream() karsiligi: GET /<topic>/json?since=<epoch> (ndjson, uzun sureli).
     * Donus: 0 = sunucu akisi normal kapatti, 429 = kota, -1 = hata, STREAM_TIMEOUT = okuma zaman asimi.
     */
    public static int stream(String server, String topic, long sinceSec, LineConsumer h, int readTimeoutMs) {
        if (topic == null || topic.trim().isEmpty()) return -1;
        HttpURLConnection c = null;
        try {
            String srv = norm(server);
            c = (HttpURLConnection) new URL(srv + "/" + topic.trim()
                    + "/json?since=" + Math.max(0L, sinceSec)).openConnection();
            c.setRequestMethod("GET");
            c.setConnectTimeout(10000);
            c.setReadTimeout(Math.max(1000, readTimeoutMs));
            c.setRequestProperty("Accept", "application/x-ndjson");
            int code = c.getResponseCode();
            if (code == 429) return 429;
            if (code != 200) return code;
            BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8));
            try {
                String line;
                while ((line = r.readLine()) != null) {
                    if (line.isEmpty()) continue;
                    try {
                        h.onLine(line);
                    } catch (Throwable ignored) {
                        // Tek bozuk satir akisi kesmesin.
                    }
                }
            } finally {
                try {
                    r.close();
                } catch (Throwable ignored) {
                }
            }
            return 0;
        } catch (SocketTimeoutException e) {
            return STREAM_TIMEOUT;
        } catch (Throwable e) {
            String m = String.valueOf(e.getMessage());
            return m.contains("429") ? 429 : -1;
        } finally {
            if (c != null) {
                try {
                    c.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    public static String sendMessage(String server, String topic, String title, String body,
                                     int priority, int timeoutMs) {
        if (topic == null || topic.trim().isEmpty()) return "hata: konu bos";
        HttpURLConnection c = null;
        try {
            String srv = norm(server);
            c = (HttpURLConnection) new URL(srv + "/" + topic.trim()).openConnection();
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            int t = Math.max(1000, timeoutMs);
            c.setConnectTimeout(t);
            c.setReadTimeout(t);
            if (title != null && !title.isEmpty()) c.setRequestProperty("Title", ascii(title));
            c.setRequestProperty("Priority", String.valueOf(priority));
            c.setRequestProperty("Tags", "camera");
            OutputStream os = c.getOutputStream();
            os.write(body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8));
            os.close();
            int code = c.getResponseCode();
            readQuiet(c);
            return code >= 200 && code < 300 ? "ok(" + code + ")" : "HTTP " + code;
        } catch (Throwable e) {
            return "hata: " + e.getClass().getSimpleName();
        } finally {
            if (c != null) c.disconnect();
        }
    }

    public static String sendPhoto(String server, String topic, File photo, String title,
                                   String message, int priority, int timeoutMs) {
        if (topic == null || topic.trim().isEmpty()) return "hata: konu bos";
        if (photo == null || !photo.isFile()) return "hata: foto yok";
        HttpURLConnection c = null;
        try {
            String srv = norm(server);
            c = (HttpURLConnection) new URL(srv + "/" + topic.trim()).openConnection();
            c.setRequestMethod("PUT");
            c.setDoOutput(true);
            int t = Math.max(1000, timeoutMs);
            c.setConnectTimeout(t);
            c.setReadTimeout(Math.max(t, t * 3));
            c.setRequestProperty("Filename", ascii(photo.getName()));
            c.setRequestProperty("Title", ascii(title == null ? "" : title));
            c.setRequestProperty("Message", ascii(message == null ? "" : message));
            c.setRequestProperty("Priority", String.valueOf(priority));
            c.setRequestProperty("Tags", "camera");
            c.setRequestProperty("Content-Type", "image/jpeg");
            c.setFixedLengthStreamingMode((int) Math.min(photo.length(), Integer.MAX_VALUE));
            OutputStream os = c.getOutputStream();
            FileInputStream fis = new FileInputStream(photo);
            try {
                byte[] buf = new byte[16384];
                int n;
                while ((n = fis.read(buf)) > 0) os.write(buf, 0, n);
            } finally {
                fis.close();
            }
            os.close();
            int code = c.getResponseCode();
            readQuiet(c);
            return code >= 200 && code < 300 ? "ok(" + code + ")" : "HTTP " + code;
        } catch (Throwable e) {
            return "hata: " + e.getClass().getSimpleName();
        } finally {
            if (c != null) c.disconnect();
        }
    }

    static String norm(String s) {
        if (s == null || s.trim().isEmpty()) return DaemonConfig.DEFAULT_SERVER;
        String v = s.trim();
        if (!v.startsWith("http")) v = "https://" + v;
        while (v.endsWith("/")) v = v.substring(0, v.length() - 1);
        return v;
    }

    private static String ascii(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            sb.append(ch > 127 || ch == '\r' || ch == '\n' ? ' ' : ch);
        }
        return sb.toString();
    }

    private static void readQuiet(HttpURLConnection c) {
        try {
            InputStream is = c.getInputStream();
            if (is == null) is = c.getErrorStream();
            if (is == null) return;
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] b = new byte[1024];
            int n;
            while ((n = is.read(b)) > 0 && bos.size() < 4096) bos.write(b, 0, n);
            is.close();
        } catch (Throwable ignored) {
        }
    }
}
