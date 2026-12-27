package io.burkay.kesif.daemon;

import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Ag izleme (BYDMate NetworkAvailableMonitor + Wi-Fi keepalive mantigi):
 *  - Wi-Fi acik olmasi internetin calistigini GOSTERMEZ; bu yuzden gercek HTTP
 *    testi (ntfy /v1/health) ayrica yapilir.
 *  - Wi-Fi (settings global wifi_on) ve hucresel veri (telephony.registry
 *    mDataConnectionState) AYRI izlenir.
 *  - Wi-Fi keepalive ("svc wifi enable") varsayilan KAPALI, opt-in; en fazla
 *    60 sn'de bir calisir ve hata daemon'u oldurmez.
 */
public final class NetMonitor {

    private NetMonitor() {
    }

    /** Gercek HTTP testi: ntfy /v1/health -> 200 ise "ok(200)". */
    public static String httpCheck(String server, int timeoutMs) {
        HttpURLConnection c = null;
        try {
            String srv = DaemonNtfy.norm(server);
            c = (HttpURLConnection) new URL(srv + "/v1/health").openConnection();
            c.setRequestMethod("GET");
            c.setConnectTimeout(Math.max(1000, timeoutMs));
            c.setReadTimeout(Math.max(1000, timeoutMs));
            int code = c.getResponseCode();
            return code == 200 ? "ok(200)" : "HTTP " + code;
        } catch (Throwable t) {
            return "hata: " + t.getClass().getSimpleName();
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** settings get global wifi_on -> "1" ise acik. */
    public static boolean wifiEnabledFromSetting(String v) {
        return v != null && "1".equals(v.trim());
    }

    /** mDataConnectionState=2 -> bagli, 0 -> kapali, diger -> ? (ayrismamis). */
    public static String cellStateFromRegistry(String text) {
        if (text == null) return "?";
        int i = text.indexOf("mDataConnectionState=");
        if (i < 0) return "?";
        int p = i + "mDataConnectionState=".length();
        int e = p;
        while (e < text.length() && Character.isDigit(text.charAt(e))) e++;
        if (e == p) return "?";
        try {
            int v = Integer.parseInt(text.substring(p, e));
            if (v == 2) return "bagli";
            if (v == 0) return "kapali";
            return "durum" + v;
        } catch (Throwable t) {
            return "?";
        }
    }

    /** Wi-Fi durumu (salt okuma). */
    public static boolean wifiOn() {
        String v = Shell.run("settings get global wifi_on 2>/dev/null", 2500).text;
        return wifiEnabledFromSetting(v);
    }

    /** Hucresel veri durumu (salt okuma). */
    public static String cellState() {
        String out = Shell.run("dumpsys telephony.registry 2>/dev/null | grep -m1 mDataConnectionState=", 3000).text;
        return cellStateFromRegistry(out);
    }

    /** Opt-in Wi-Fi keepalive: svc wifi enable; sonucu loglayacak sekilde dondurur. */
    public static String refreshWifiKeepalive() {
        Shell.Out o = Shell.run("svc wifi enable", 5000);
        return "svc wifi enable (exit=" + (o.timeout ? "zaman asimi" : String.valueOf(o.code)) + ")";
    }
}
