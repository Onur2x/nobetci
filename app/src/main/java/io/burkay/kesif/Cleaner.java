package io.burkay.kesif;

import android.content.Context;

import java.io.File;
import java.util.Locale;

/** Kayit alanini temizler (log / resim / video / hepsi). */
public final class Cleaner {

    private Cleaner() {
    }

    /**
     * what: "log" | "img" | "vid" | "all"
     * keepHours: son N saatteki dosyalar korunur (0 = hepsini sil)
     * Donus: silinen dosya sayisi + ozet
     */
    public static String clear(Context c, String what, int keepHours) {
        if (what == null) what = "all";
        long cut = System.currentTimeMillis() - keepHours * 3600_000L;
        int deleted = 0;
        long freed = 0;

        File park = Store.sub(c, "park");
        File foto = Store.sub(c, "foto");
        File video = Store.sub(c, "video");

        if (what.equals("log") || what.equals("all")) {
            deleted += wipe(park, "log.txt", cut);
            deleted += wipe(park, "log_eski.txt", cut);
        }
        if (what.equals("img") || what.equals("all")) {
            deleted += wipeExt(park, ".jpg", cut);
        }
        if (what.equals("vid") || what.equals("all")) {
            deleted += wipeExt(park, ".mp4", cut);
        }
        if (what.equals("img") || what.equals("all")) {
            deleted += wipeExt(foto, ".jpg", cut);
        }
        if (what.equals("vid") || what.equals("all")) {
            deleted += wipeExt(video, ".mp4", cut);
        }

        long used = Store.sizeOf(park) + Store.sizeOf(foto) + Store.sizeOf(video);
        return "silinen=" + deleted + " dosya, kalan=" + Store.human(used)
                + (keepHours > 0 ? " (son " + keepHours + " saat korundu)" : "");
    }

    private static int wipe(File dir, String name, long cut) {
        if (dir == null) return 0;
        File f = new File(dir, name);
        if (f.exists() && f.lastModified() < cut) {
            try {
                if (f.delete()) return 1;
            } catch (Throwable ignored) {
            }
        }
        return 0;
    }

    private static int wipeExt(File dir, String ext, long cut) {
        if (dir == null || !dir.exists()) return 0;
        File[] fs = dir.listFiles();
        if (fs == null) return 0;
        int n = 0;
        String lo = ext.toLowerCase(Locale.US);
        for (File f : fs) {
            if (f == null || !f.isFile()) continue;
            if (!f.getName().toLowerCase(Locale.US).endsWith(lo)) continue;
            if (f.lastModified() >= cut) continue;
            try {
                if (f.delete()) n++;
            } catch (Throwable ignored) {
            }
        }
        return n;
    }
}
