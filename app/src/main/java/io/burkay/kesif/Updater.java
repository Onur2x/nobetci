package io.burkay.kesif;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.Uri;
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
        // Her adim Trace'e ve telefona (GUNCELLEME) yazilir; PWA'dan baslatilan
        // guncellemede ne oldugu (indirme, imza, guncel, kurulum penceresi) boylece
        // aractan gorulebilir.
        final Callback logCb = new Callback() {
            @Override
            public void onStatus(String s) {
                try {
                    Trace.log(c, "guncelle", s);
                } catch (Throwable ignored) {
                }
                try {
                    SharedPreferences pr = c.getSharedPreferences("ayar", Context.MODE_PRIVATE);
                    String tp = pr.getString("ntfy_topic", Ntfy.DEFAULT_TOPIC);
                    if (tp != null && !tp.trim().isEmpty()) {
                        Ntfy.sendRaw(Ntfy.fromPrefs(pr), tp, "GUNCELLEME", s);
                    }
                } catch (Throwable ignored) {
                }
                if (cb != null) {
                    try {
                        cb.onStatus(s);
                    } catch (Throwable ignored) {
                    }
                }
            }
        };
        Thread t = new Thread(() -> {
            try {
                step(logCb, "Surum kontrol ediliyor...");
                JSONObject rel = getJson(API);
                String tag = rel.optString("tag_name", "");
                String body = rel.optString("body", "");
                int relVc = releaseVc(body);
                int curVc = installedVersionCode(c);
                if (!shouldDownload(curVc, relVc)) {
                    step(logCb, "Guncel (kurulu " + curVc + ", yayindaki " + relVc
                            + ") - yeni surum yok, indirme yapilmadi");
                    return;
                }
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
                    step(logCb, "APK bulunamadi");
                    return;
                }
                File out = new File(c.getCacheDir(), "update.apk");
                if (out.exists()) out.delete();
                step(logCb, "Indiriliyor: " + tag);
                download(url, out, logCb);

                if (size > 0 && out.length() != size) {
                    step(logCb, "Indirilen APK boyutu uyusmuyor; kurulum iptal");
                    out.delete();
                    return;
                }
                if (!sameSignature(c, out)) {
                    step(logCb, "APK imzasi kurulu uygulamayla uyusmuyor; kurulum iptal");
                    out.delete();
                    return;
                }
                int newVc = apkVersionCode(c, out);
                curVc = installedVersionCode(c);
                if (newVc <= 0) {
                    step(logCb, "APK okunamadi");
                    return;
                }
                if (newVc <= curVc) {
                    step(logCb, "Guncel (kurulu " + curVc + ", yeni " + newVc + ") - yeni surum yok");
                    return;
                }
                step(logCb, "Kuruluyor: " + curVc + " -> " + newVc);
                // 0) En iyi yol: yerel ADB ile SESSIZ kurulum (Yoldas yardimcisi yontemi)
                String adbRes = null;
                try {
                    if (AdbHelper.conn(c) != null) {
                        step(logCb, "ADB ile sessiz kurulum deneniyor...");
                        adbRes = AdbHelper.installApk(c, out);
                    }
                } catch (Throwable ignored) {
                }
                if (adbRes != null && adbRes.contains("basarili")) {
                    step(logCb, adbRes);
                    return;
                }
                String res = install(c, out);
                notifyReady(c, out);
                step(logCb, res + " (bildirimden de kurabilirsin)"
                        + (adbRes != null ? " | adb: " + adbRes : ""));
            } catch (Throwable e) {
                step(logCb, "Guncelleme hata: " + e.getClass().getSimpleName());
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

    /** Indirilen APK bizim imza anahtarimizla imzali mi ve ayni paket mi? */
    static boolean sameSignature(Context c, File apk) {
        try {
            PackageManager pm = c.getPackageManager();
            PackageInfo cur = pm.getPackageInfo(c.getPackageName(), PackageManager.GET_SIGNATURES);
            PackageInfo arc = pm.getPackageArchiveInfo(apk.getAbsolutePath(), PackageManager.GET_SIGNATURES);
            if (cur == null || arc == null) return false;
            String[] a = new String[cur.signatures == null ? 0 : cur.signatures.length];
            String[] b = new String[arc.signatures == null ? 0 : arc.signatures.length];
            for (int i = 0; i < a.length; i++) a[i] = cur.signatures[i] == null ? null : cur.signatures[i].toCharsString();
            for (int i = 0; i < b.length; i++) b[i] = arc.signatures[i] == null ? null : arc.signatures[i].toCharsString();
            return signaturesMatch(c.getPackageName(), a, arc.packageName, b);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Saf imza karsilastirma (birim testli): paket adi ayni, imza listesi bos
     * degil, ayni uzunlukta ve her imza birebir ayni olmali. Aksi halde kurulum
     * REDDEDILIR (imza uyusmazligi / eksik imza / farkli paket).
     */
    static boolean signaturesMatch(String pkg, String[] curSigs, String arcPkg, String[] arcSigs) {
        if (pkg == null || arcPkg == null || !pkg.equals(arcPkg)) return false;
        if (curSigs == null || arcSigs == null) return false;
        if (curSigs.length == 0 || arcSigs.length != curSigs.length) return false;
        for (int i = 0; i < curSigs.length; i++) {
            if (curSigs[i] == null || !curSigs[i].equals(arcSigs[i])) return false;
        }
        return true;
    }

    /**
     * Yayin notundaki "Surum: 1.0.X" satirindan versionCode cikarir; satir yoksa 0.
     * (Saf, testli. Surum satiri olmayan eski yayinlarda indirme + APK versionCode
     * karsilastirmasi devreye girer.)
     */
    static int releaseVc(String body) {
        if (body == null) return 0;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("S[u\\u00fc]r[u\\u00fc]m\\s*:\\s*1\\.0\\.(\\d+)",
                        java.util.regex.Pattern.CASE_INSENSITIVE)
                .matcher(body);
        if (!m.find()) return 0;
        try {
            return Integer.parseInt(m.group(1));
        } catch (Throwable t) {
            return 0;
        }
    }

    /** Yayindaki surum kurulu surumden yeni mi? Surum bilgisi yoksa indirme yolunu ac (true). */
    static boolean shouldDownload(int curVc, int relVc) {
        if (relVc <= 0 || curVc <= 0) return true;
        return relVc > curVc;
    }

    /** Guncelleme adresi yalnizca HTTPS olabilir (saf, testli). */
    static boolean secureUrl(String u) {
        return u != null && u.startsWith("https://") && u.length() > "https://".length();
    }

    private static void download(String u, File out, Callback cb) throws Exception {
        if (!secureUrl(u)) throw new Exception("guvensiz guncelleme adresi");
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

    /** Indirilmis APK'yi sistem kurulum ekraniyla acar (on plandan cagrilmali). */
    public static String openInstaller(Context c, File apk) {
        if (apk == null || !apk.exists()) return "APK yok (once Guncelle'ye bas)";
        if (!sameSignature(c, apk)) return "APK imzasi uyusmuyor; kurulum iptal";
        return install(c, apk);
    }

    /** Kurulum ekrani gorunmezse bildirimden acmak icin. */
    public static void notifyReady(Context c, File apk) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(ApkProvider.uriFor(apk), "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            int pf = PendingIntent.FLAG_UPDATE_CURRENT
                    | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            PendingIntent pi = PendingIntent.getActivity(c, 771, i, pf);
            android.app.NotificationManager nm =
                    (android.app.NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            String chan = "guncelleme";
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new android.app.NotificationChannel(
                        chan, "Guncelleme", android.app.NotificationManager.IMPORTANCE_HIGH));
            }
            android.app.Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new android.app.Notification.Builder(c, chan)
                    : new android.app.Notification.Builder(c);
            b.setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle("Guncelleme hazir")
                    .setContentText("Kurmak icin dokun")
                    .setAutoCancel(true)
                    .setOngoing(true)
                    .setContentIntent(pi);
            nm.notify(2002, b.build());
        } catch (Throwable ignored) {
        }
    }

    public static File downloadedApk(Context c) {
        return new File(c.getCacheDir(), "update.apk");
    }

    /** Once sistem yukleyicisini dogrudan acar; olmazsa PackageInstaller'a duser. */
    private static String install(Context c, File apk) {
        // 1) Standart sistem kurulum ekrani (en uyumlu)
        try {
            Uri apkUri = ApkProvider.uriFor(apk);
            // APK'yi acabilen TUM paketlere okuma izni ver (vendor installer dahil)
            Intent probe = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(apkUri, "application/vnd.android.package-archive");
            try {
                java.util.List<android.content.pm.ResolveInfo> list =
                        c.getPackageManager().queryIntentActivities(probe, 0);
                for (android.content.pm.ResolveInfo ri : list) {
                    try {
                        c.grantUriPermission(ri.activityInfo.packageName, apkUri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(apkUri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_ACTIVITY_NEW_TASK);
            if (i.resolveActivity(c.getPackageManager()) != null) {
                c.startActivity(i);
                return "Kurulum ekrani acildi";
            }
            // ACTION_INSTALL_PACKAGE (eski ama bazi vendor ROM'larda tek calisan)
            try {
                Intent i2 = new Intent(Intent.ACTION_INSTALL_PACKAGE);
                i2.setDataAndType(apkUri, "application/vnd.android.package-archive");
                i2.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_ACTIVITY_NEW_TASK);
                if (i2.resolveActivity(c.getPackageManager()) != null) {
                    c.startActivity(i2);
                    return "Kurulum ekrani acildi (install_package)";
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }

        // 2) PackageInstaller oturumu (sistem arayuzu varsa)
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
            return "PackageInstaller baslatildi";
        } catch (Throwable t) {
            return "Kurulum baslatilamadi: " + t.getClass().getSimpleName();
        }
    }
}
