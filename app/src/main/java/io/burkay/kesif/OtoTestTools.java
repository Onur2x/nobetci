package io.burkay.kesif;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Oto TestTools: BYD dogrulama ekrani icin guncel sifreyi uygulama kendisi alir.
 *
 * Sifre sabit degil, ~saatlik pencereli uretiliyor (electro.app.br/usb sayfasindaki
 * SIFRE URETICI). Sayfa arka planda ayni istegi atiyor:
 *   POST https://electro.app.br/usb-instructions/generate-pwd
 *   {"imeiLast6":"367866"} -> {"pwd":"XXXXXX"}
 * IMEI son 6 hane cihazin kendi IMEI'sinden okunur (DeviceInfo.imei).
 */
public final class OtoTestTools {

    static final String API = "https://electro.app.br/usb-instructions/generate-pwd";
    private static final String PREFS = "nobetci";
    private static final String K_LAST6 = "oto_imei6";
    /** Araç TelephonyManager IMEI'sini uygulamaya vermiyor (Android 10 kisiti); bkz. sonCare. */
    private static final String SON_CARE = "367866";

    /** Son fetch hatasinin kisa nedeni (ekranda/tanida gosterilir). */
    static volatile String lastError = "";

    private OtoTestTools() {
    }

    /**
     * Cihaz IMEI'sinin son 6 hanesi. Android 10'da IMEI yalniz sistem/ayricalikli
     * uygulamalara acilir; okunamazsa kullanicinin kaydettigi deger, o da yoksa
     * bu aracin bilinen son 6 hanesi kullanilir.
     */
    public static String last6(Context c) {
        String imei = DeviceInfo.imei(c);
        if (imei != null && imei.length() >= 6) return imei.substring(imei.length() - 6);
        try {
            String s = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(K_LAST6, "");
            if (s != null && s.matches("\\d{6}")) return s;
        } catch (Throwable ignored) {
        }
        return SON_CARE;
    }

    public static void saveLast6(Context c, String v) {
        if (c == null || v == null || !v.trim().matches("\\d{6}")) return;
        try {
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(K_LAST6, v.trim()).apply();
        } catch (Throwable ignored) {
        }
    }

    /** Yanittaki {"pwd":"..."} alanini okur; yoksa/hata ise null. */
    static String parsePwd(String json) {
        if (json == null) return null;
        try {
            JSONObject o = new JSONObject(json);
            String p = o.optString("pwd", "");
            if (p == null) return null;
            p = p.trim();
            return p.isEmpty() ? null : p;
        } catch (Throwable t) {
            return null;
        }
    }

    /** Guncel TestTools sifresini electro API'sinden alir. Ag cagrisidir: arka plan thread'inde cagir. */
    public static String fetch(Context c) {
        String l6 = last6(c);
        lastError = "";
        if (l6 == null) {
            lastError = "IMEI son 6 hane yok";
            return null;
        }
        HttpURLConnection cn = null;
        try {
            URL u = new URL(API);
            cn = (HttpURLConnection) u.openConnection();
            cn.setConnectTimeout(8000);
            cn.setReadTimeout(10000);
            cn.setRequestMethod("POST");
            cn.setDoOutput(true);
            cn.setRequestProperty("Content-Type", "application/json");
            cn.setRequestProperty("Accept", "application/json, text/plain, */*");
            cn.setRequestProperty("Origin", "https://electro.app.br");
            cn.setRequestProperty("Referer", "https://electro.app.br/usb");
            cn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36");
            cn.setRequestProperty("Accept-Language", "tr,en;q=0.9");
            byte[] body = ("{\"imeiLast6\":\"" + l6 + "\"}").getBytes(StandardCharsets.UTF_8);
            cn.setFixedLengthStreamingMode(body.length);
            OutputStream os = cn.getOutputStream();
            try {
                os.write(body);
            } finally {
                os.close();
            }
            int code = cn.getResponseCode();
            InputStream is = code >= 400 ? cn.getErrorStream() : cn.getInputStream();
            if (is == null) {
                lastError = "HTTP " + code;
                return null;
            }
            BufferedReader r = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
            r.close();
            String p = parsePwd(sb.toString());
            if (p == null) lastError = "HTTP " + code + " " + sb.substring(0, Math.min(80, sb.length()));
            return p;
        } catch (Throwable t) {
            lastError = t.getClass().getSimpleName()
                    + (t.getMessage() == null ? "" : ": " + t.getMessage());
            return null;
        } finally {
            if (cn != null) try {
                cn.disconnect();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Kodu panoya kopyalar. Android 10'da pano yalniz odaktaki uygulamaya acilir;
     * uygulama arka plandaysa bu cagri sessizce engellenir.
     */
    public static boolean copy(Context c, String code) {
        if (c == null || code == null || code.isEmpty()) return false;
        try {
            ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null) return false;
            cm.setPrimaryClip(ClipData.newPlainText("TestTools sifresi", code));
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Kullaniciya ekranda gosterilecek adimlar (kod panoda). */
    public static String steps(Context c, String code) {
        return "TestTools şifresi: " + (code == null
                ? "(alınamadı: " + (lastError == null || lastError.isEmpty() ? "bilinmeyen hata" : lastError)
                        + "; IMEI son 6: " + last6(c) + ")" : code) + "\n\n"
                + "1) 'TestTools ekranını aç'a bas; açılan araç ekranındaki şifre alanına UZUN BAS → Yapıştır "
                + "(ya da buradaki kodu yaz), gri (Çin karakterli) düğmeye bas\n"
                + "2) TestTools'ta 'Wireless adb debug switch' ve 'Debug mode when USB is connected' seçeneklerini AÇ\n"
                + "3) Bu uygulamaya dönüp 'ADB bağla + kur (tek tuş)' düğmesine tekrar bas\n"
                + "4) Araç ekranındaki 'Her zaman izin ver' + Onayla'ya bas\n\n"
                + "Şifre yaklaşık saatte bir değişir; bu ekran her açılışta güncel şifreyi kendisi alır.\n"
                + "Not: 'Bir uygulama bir izin isteğinin anlaşılmasını engellediğinden...' yazarsa "
                + "ADB düğmesine uzun basıp 'Diğer uygulamaların üzerinde göster ayarını aç' ile "
                + "listede AÇIK olan uygulamayı kapat.\n"
                + (Protection.isEnabled(c)
                ? "Erişilebilirlik koruma AÇIK: doğrulama ekranını uygulama otomatik doldurup düğmeye basacak."
                : "Erişilebilirlik koruma kapalı: ekranı otomatik doldurma yalnız koruma açıkken çalışır.");
    }
}
