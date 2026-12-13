package io.burkay.kesif;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * GitHub Releases'ten APK indirip PackageInstaller ile kurar.
 * Sistem "sessiz kurulum" yetkisi olmadan calisir (kullanici onayi ile).
 */
public final class Updater {

    private static final String API =
            "https://api.github.com/repos/burkaybaddal/nobetci/releases/latest";
    static final String ACTION_RESULT = "io.burkay.kesif.INSTALL_RESULT";

    private Updater() {
    }

    public interface Callback {
        void onStatus(String s);
    }

    /** Arka planda calistir. */
    public static void checkAndInstall(Context c, Callback cb) {
        Thread t = new Thread(() -> {
            try {
                step(cb, "Surum kontrol ediliyor...");
                JSONObject rel = getJson(API);
                String tag = rel.optString("tag_name", "");
                String url = null;
                long size = 0;
                JSONArray assets = rel.optJSONArray("assets");
                if (assets != null) {
                    for (int i = 0; i < assets.length(); i++) {
                        JSONObject a = assets.getJSONObject(i);
                        String n = a.optString("name", "");
                        if (n.endsWith(".apk")) {
                            url = a.optString("browser_download_url", null);
                            size = a.optLong("size", 0);
                            break;
                        }
                    }
                }
                if (url == null) {
                    step(cb, "APK bulunamadi");
                    return;
                }
                File out = new File(c.getCacheDir(), "update.apk");
                if (out.exists()) out.delete();
                step(cb, "Indiriliyor: " + tag);
                download(url, out, cb);

                int newVc = apkVersionCode(c, out);
                int curVc = installedVersionCode(c);
                if (newVc <= 0) {
                    step(cb, "APK okunamadi");
                    return;
                }
                if (newVc <= curVc) {
                    step(cb, "Guncel (kurulu " + curVc + ", yeni " + newVc + ")");
                    return;
                }
                step(cb, "Kuruluyor: " + curVc + " -> " + newVc);
                boolean ok = install(c, out);
                step(cb, ok ? "Kurulum ekrani acildi (Kur'a bas)" : "Kurulum baslatilamadi");
            } catch (Throwable e) {
                step(cb, "Guncelleme hata: " + e.getClass().getSimpleName());
            }
        }, "updater");
        t.setDaemon(true);
        t.start();
    }

    private static void step(Callback cb, String s) {
        if (cb != null) {
            try {
                cb.onStatus(s);
            } catch (Throwable ignored) {
            }
        }
    }

    private static JSONObject getJson(String u) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("User-Agent", "nobetci");
        InputStream is = c.getInputStream();
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = is.read(b)) > 0) bos.write(b, 0, n);
        is.close();
        return new JSONObject(new String(bos.toByteArray(), "UTF-8"));
    }

    private static void download(String u, File out, Callback cb) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setInstanceFollowRedirects(true);
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent", "nobetci");
        InputStream is = c.getInputStream();
        long total = c.getContentLength();
        FileOutputStream fos = new FileOutputStream(out);
        byte[] b = new byte[16384];
        long done = 0;
        int n;
        int lastPct = -1;
        while ((n = is.read(b)) > 0) {
            fos.write(b, 0, n);
            done += n;
            if (total > 0) {
                int pct = (int) (done * 100 / total);
                if (pct != lastPct && pct % 20 == 0) {
                    lastPct = pct;
                    step(cb, "Indiriliyor %" + pct);
                }
            }
        }
        fos.close();
        is.close();
    }

    private static int installedVersionCode(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return pi.versionCode;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static int apkVersionCode(Context c, File apk) {
        try {
            PackageManager pm = c.getPackageManager();
            PackageInfo pi = pm.getPackageArchiveInfo(apk.getAbsolutePath(), 0);
            return pi == null ? 0 : pi.versionCode;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static boolean install(Context c, File apk) {
        try {
            PackageInstaller pi = c.getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams p =
                    new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            p.setAppPackageName(c.getPackageName());
            int id = pi.createSession(p);
            PackageInstaller.Session session = pi.openSession(id);
            long len = apk.length();
            InputStream is = new java.io.FileInputStream(apk);
            OutputStream os = session.openWrite("base.apk", 0, len);
            byte[] b = new byte[16384];
            int n;
            while ((n = is.read(b)) > 0) os.write(b, 0, n);
            session.fsync(os);
            os.close();
            is.close();

            Intent res = new Intent(c, InstallResultReceiver.class);
            res.setAction(ACTION_RESULT);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT
                    | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            PendingIntent cb = PendingIntent.getBroadcast(c, id, res, flags);
            session.commit(cb.getIntentSender());
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
