package io.burkay.kesif;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** ntfy.sh ile bildirim: mesaj (POST) ve fotograf eki (PUT). Hesap/token gerekmez. */
public final class Ntfy {

    /** Sabit varsayilanlar: arac uygulamasi ve cep PWA ayni degerleri kullanir.
     *  ntfy.sh tarayicidan (Origin baslikli) POST/PUT isteklerini 403 ile engelliyor;
     *  bu yuzden PWA komutlari icin CORS'a acik public ntfy sunucusu kullanilir.
     *  envs.net yanit vermedigi icin adminforge.de'ye gecildi (health/POST/PUT/poll/stream
     *  + CORS Access-Control-Allow-Origin: * ayrica dogrulandi). */
    public static final String DEFAULT_SERVER = "https://ntfy.adminforge.de";
    public static final String LEGACY_SERVER = "https://ntfy.sh";
    public static final String LEGACY_ENVS = "https://ntfy.envs.net";
    public static final String DEFAULT_TOPIC = "nobetci-brky-8k3v7q";

    private final String server;
    private final String topic;

    /**
     * 429 (gunluk mesaj/hiz limiti) sonrasi surec geneli kapı: limit doluyken
     * her istek yeni 429 uretip kotayi ve baglantiyi zorlamasin. Basarili bir
     * gonderimde sifirlanir. Retry-After varsa onunla, yoksa 60/120/240/480/900sn
     * artan bekleme uygulanir.
     */
    private static volatile long rateLimitedUntilMs = 0L;
    private static volatile int rateLimitStreak = 0;
    public static final long RATE_LIMIT_MAX_BACKOFF_MS = 900_000L;

    public static boolean rateLimited() {
        return System.currentTimeMillis() < rateLimitedUntilMs;
    }

    public static long rateLimitedLeftSec() {
        long left = rateLimitedUntilMs - System.currentTimeMillis();
        return left <= 0 ? 0 : (left + 999) / 1000;
    }

    /** 429 sonrasi bekleme suresi (ms); test edilebilir saf hesap. */
    public static long backoffMs(int streak, int retryAfterSec) {
        if (retryAfterSec > 0) {
            return Math.max(15_000L, Math.min(RATE_LIMIT_MAX_BACKOFF_MS, retryAfterSec * 1000L));
        }
        long mult = 1L << Math.min(Math.max(0, streak), 4);
        return Math.min(RATE_LIMIT_MAX_BACKOFF_MS, 60_000L * mult);
    }

    static synchronized void noteRateLimit(HttpURLConnection c) {
        int retry = 0;
        try {
            if (c != null) {
                String ra = c.getHeaderField("Retry-After");
                if (ra != null) retry = Integer.parseInt(ra.trim());
            }
        } catch (Throwable ignored) {
        }
        long wait = backoffMs(rateLimitStreak, retry);
        rateLimitStreak = Math.min(rateLimitStreak + 1, 8);
        rateLimitedUntilMs = System.currentTimeMillis() + wait;
    }

    static synchronized void noteOk() {
        if (rateLimiterHeld()) {
            rateLimitStreak = 0;
            rateLimitedUntilMs = 0L;
        }
    }

    private static boolean rateLimiterHeld() {
        return rateLimitStreak > 0 || rateLimitedUntilMs > 0L;
    }

    /** Testler icin: kapıyı sifirla. */
    public static synchronized void resetRateLimit() {
        rateLimitStreak = 0;
        rateLimitedUntilMs = 0L;
    }

    private static String gated() {
        return rateLimited() ? "hata: 429 beklemede " + rateLimitedLeftSec() + "sn" : null;
    }

    public Ntfy(String server, String topic) {
        this.server = norm(server);
        this.topic = topic == null ? "" : topic.trim();
    }

    public static String norm(String s) {
        if (s == null || s.trim().isEmpty()) return DEFAULT_SERVER;
        String v = s.trim();
        if (!v.startsWith("http")) v = "https://" + v;
        while (v.endsWith("/")) v = v.substring(0, v.length() - 1);
        // Eski varsayilanlar (ntfy.sh ve erisilemeyen ntfy.envs.net) kayitliysa yeni sunucuya tasi.
        String low = v.toLowerCase(java.util.Locale.US);
        if (low.equals("https://ntfy.sh") || low.equals("http://ntfy.sh")
                || low.equals("https://ntfy.envs.net") || low.equals("http://ntfy.envs.net")) {
            return DEFAULT_SERVER;
        }
        return v;
    }

    /** Prefs'teki ntfy_server degerini (eski ntfy.sh kaydini tasiyarak) dondurur. */
    public static String fromPrefs(android.content.SharedPreferences p) {
        return norm(p == null ? null : p.getString("ntfy_server", ""));
    }

    public boolean configured() {
        return !topic.isEmpty();
    }

    public String sendMessage(String title, String body, int priority) {
        if (!configured()) return "konu bos";
        String gate = gated();
        if (gate != null) return gate;
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(server + "/" + topic).openConnection();
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setConnectTimeout(15000);
            c.setReadTimeout(15000);
            c.setRequestProperty("Title", enc(title));
            c.setRequestProperty("Priority", String.valueOf(priority));
            c.setRequestProperty("Tags", "camera");
            OutputStream os = c.getOutputStream();
            os.write(body.getBytes(StandardCharsets.UTF_8));
            os.close();
            String r = read(c);
            int code = c.getResponseCode();
            if (code == 429) noteRateLimit(c);
            else if (code >= 200 && code < 300) noteOk();
            return (code >= 200 && code < 300 ? "ok(" + code + ") " : "HTTP " + code + " ") + r;
        } catch (Throwable t) {
            return "hata: " + t;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    public String sendPhoto(File photo, String title, String caption, int priority) {
        if (!configured()) return "konu bos";
        String gate = gated();
        if (gate != null) return gate;
        if (photo == null || !photo.exists()) return "foto yok";
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(server + "/" + topic).openConnection();
            c.setRequestMethod("PUT");
            c.setDoOutput(true);
            c.setConnectTimeout(20000);
            c.setReadTimeout(40000);
            c.setRequestProperty("Filename", photo.getName());
            c.setRequestProperty("Title", enc(title));
            c.setRequestProperty("Message", enc(caption));
            c.setRequestProperty("Priority", String.valueOf(priority));
            c.setRequestProperty("Tags", "camera");
            c.setRequestProperty("Content-Type", "image/jpeg");
            c.setFixedLengthStreamingMode((int) photo.length());
            OutputStream os = c.getOutputStream();
            FileInputStream fis = new FileInputStream(photo);
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) > 0) os.write(buf, 0, n);
            fis.close();
            os.close();
            String r = read(c);
            int code = c.getResponseCode();
            if (code == 429) noteRateLimit(c);
            else if (code >= 200 && code < 300) noteOk();
            return (code >= 200 && code < 300 ? "ok(" + code + ") " : "HTTP " + code + " ") + r;
        } catch (Throwable t) {
            return "hata: " + t;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /**
     * Metin/JSON gibi dosyalari ek olarak gonderir (log, HAL raporu). Sistem
     * paylasim ekranina bagimli degildir; telefon ntfy bildirimindeki ek
     * baglantisindan dosyayi acar. ntfy eki siniri ~15MB.
     */
    public String sendFile(File file, String title, String caption, int priority, String contentType) {
        if (!configured()) return "konu bos";
        String gate = gated();
        if (gate != null) return gate;
        if (file == null || !file.exists()) return "dosya yok";
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(server + "/" + topic).openConnection();
            c.setRequestMethod("PUT");
            c.setDoOutput(true);
            c.setConnectTimeout(20000);
            c.setReadTimeout(60000);
            c.setRequestProperty("Filename", file.getName());
            c.setRequestProperty("Title", enc(title));
            c.setRequestProperty("Message", enc(caption));
            c.setRequestProperty("Priority", String.valueOf(priority));
            c.setRequestProperty("Tags", "page_facing_up");
            c.setRequestProperty("Content-Type", contentType == null ? "application/octet-stream" : contentType);
            c.setFixedLengthStreamingMode((int) Math.min(file.length(), Integer.MAX_VALUE));
            OutputStream os = c.getOutputStream();
            FileInputStream fis = new FileInputStream(file);
            byte[] buf = new byte[16384];
            int n;
            while ((n = fis.read(buf)) > 0) os.write(buf, 0, n);
            fis.close();
            os.close();
            String r = read(c);
            int code = c.getResponseCode();
            if (code == 429) noteRateLimit(c);
            else if (code >= 200 && code < 300) noteOk();
            return (code >= 200 && code < 300 ? "ok(" + code + ") " : "HTTP " + code + " ") + r;
        } catch (Throwable t) {
            return "hata: " + t;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** Video eki (MP4) gonderir. ntfy.sh eki siniri ~15MB; buyukse cagiran taraf kirmali. */
    public String sendVideo(File video, String title, String caption, int priority) {
        if (!configured()) return "konu bos";
        String gate = gated();
        if (gate != null) return gate;
        if (video == null || !video.exists()) return "video yok";
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(server + "/" + topic).openConnection();
            c.setRequestMethod("PUT");
            c.setDoOutput(true);
            c.setConnectTimeout(20000);
            c.setReadTimeout(120000);
            c.setRequestProperty("Filename", video.getName());
            c.setRequestProperty("Title", enc(title));
            c.setRequestProperty("Message", enc(caption));
            c.setRequestProperty("Priority", String.valueOf(priority));
            c.setRequestProperty("Tags", "rotating_light");
            c.setRequestProperty("Content-Type", "video/mp4");
            c.setFixedLengthStreamingMode((int) video.length());
            OutputStream os = c.getOutputStream();
            FileInputStream fis = new FileInputStream(video);
            byte[] buf = new byte[16384];
            int n;
            while ((n = fis.read(buf)) > 0) os.write(buf, 0, n);
            fis.close();
            os.close();
            String r = read(c);
            int code = c.getResponseCode();
            if (code == 429) noteRateLimit(c);
            else if (code >= 200 && code < 300) noteOk();
            return (code >= 200 && code < 300 ? "ok(" + code + ") " : "HTTP " + code + " ") + r;
        } catch (Throwable t) {
            return "hata: " + t;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private String read(HttpURLConnection c) throws Exception {
        InputStream is;
        try {
            is = c.getInputStream();
        } catch (Throwable t) {
            is = c.getErrorStream();
        }
        if (is == null) return "";
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] b = new byte[4096];
        int n;
        while ((n = is.read(b)) > 0) bos.write(b, 0, n);
        String s = new String(bos.toByteArray(), StandardCharsets.UTF_8);
        return s.length() > 160 ? s.substring(0, 160) : s;
    }

    private String enc(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (char ch : s.toCharArray()) {
            if (ch > 127) sb.append(' ');
            else sb.append(ch);
        }
        return sb.toString();
    }

    /** Basit ham mesaj gonderir (DURUM gibi). Anahtar/deger JSON olabilir. */
    public static String sendRaw(String server, String topic, String title, String body) {
        if (topic == null || topic.trim().isEmpty()) return "konu bos";
        String gate = gated();
        if (gate != null) return gate;
        String srv = norm(server);
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(srv + "/" + topic).openConnection();
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            if (title != null && !title.isEmpty()) c.setRequestProperty("Title", title);
            OutputStream os = c.getOutputStream();
            os.write(body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8));
            os.close();
            int code = c.getResponseCode();
            if (code == 429) noteRateLimit(c);
            else if (code >= 200 && code < 300) noteOk();
            return code >= 200 && code < 300 ? "ok(" + code + ")" : "HTTP " + code;
        } catch (Throwable t) {
            return "hata: " + t;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** Bir konudaki mesajlari ndjson olarak ceker. sinceSec = unix saniye. */
    public static String pollRaw(String server, String topic, long sinceSec) {
        if (topic == null || topic.trim().isEmpty()) return "";
        String srv = norm(server);
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(srv + "/" + topic + "/json?poll=1&since=" + sinceSec).openConnection();
            c.setRequestMethod("GET");
            c.setConnectTimeout(6000);
            c.setReadTimeout(6000);
            InputStream is = c.getInputStream();
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = is.read(b)) > 0) bos.write(b, 0, n);
            is.close();
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return "";
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** Uzun omurlu SSE benzeri ndjson akisi. Her satiri satirTuketici'ye verir.
     *  Donus: 0=normal bitti, 429=hiz limiti, digerleri hata. */
    public static int stream(String server, String topic, long sinceSec, LineConsumer h) {
        if (topic == null || topic.trim().isEmpty()) return -1;
        String srv = norm(server);
        HttpURLConnection c = null;
        try {
            String url = srv + "/" + topic + "/json?since=" + sinceSec;
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestMethod("GET");
            c.setConnectTimeout(10000);
            c.setReadTimeout(0); // akis: sinirsiz
            c.setRequestProperty("Accept", "application/x-ndjson");
            int code = c.getResponseCode();
            if (code == 429) return 429;
            if (code != 200) return code;
            InputStream is = c.getInputStream();
            java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.InputStreamReader(is, StandardCharsets.UTF_8));
            String line;
            while ((line = r.readLine()) != null) {
                if (line.trim().isEmpty()) continue;
                try {
                    h.onLine(line);
                } catch (Throwable ignored) {
                }
            }
            return 0;
        } catch (Throwable t) {
            String m = String.valueOf(t);
            if (m.contains("429")) return 429;
            return -1;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    public interface LineConsumer {
        void onLine(String line);
    }
}
