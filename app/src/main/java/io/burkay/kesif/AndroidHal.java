package io.burkay.kesif;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import dalvik.system.DexFile;

/**
 * Android tarafi: BYD HAL siniflarini framework jar/dex dosyalarindan listeler,
 * gercek uygulama Context'i ile getInstance/salt-okunur cagrilari yapar ve
 * raporu cihazda saklar. Izin taklidi YOKTUR (BydPermissionContext kullanilmaz).
 */
public final class AndroidHal {

    private static final String PREFIX_PATH = "android/hardware/bydauto/";
    private static final String PREFIX_DEX = "Landroid/hardware/bydauto/";
    private static final String[] FRAMEWORK_DIRS = {
            "/system/framework",
            "/system_ext/framework",
            "/vendor/framework",
            "/product/framework"
    };
    private static final int MAX_JARS = 140;
    private static final int MAX_DEX_BYTES = 64 * 1024 * 1024;

    private AndroidHal() {
    }

    public static BydHalDiscovery.ClassSource classSource(final Context c) {
        return new BydHalDiscovery.ClassSource() {
            @Override
            public List<String> candidates() {
                return scanFramework(c);
            }

            @Override
            public Class<?> load(String name) {
                return loadClass(name);
            }
        };
    }

    public static BydHalDiscovery.Bridge bridge(final Context c) {
        final Context real = realContext(c);
        return new BydHalDiscovery.Bridge() {
            @Override
            public Object getInstance(Class<?> cls, Method method, boolean useContext) throws Throwable {
                try {
                    if (useContext) {
                        if (real == null) throw new IllegalStateException("Context yok");
                        return method.invoke(null, real);
                    }
                    return method.invoke(null);
                } catch (InvocationTargetException e) {
                    throw e.getTargetException() != null ? e.getTargetException() : e;
                }
            }

            @Override
            public Object call(Object target, Method method) throws Throwable {
                try {
                    return method.invoke(target);
                } catch (InvocationTargetException e) {
                    throw e.getTargetException() != null ? e.getTargetException() : e;
                }
            }

            @Override
            public long nowMs() {
                return System.currentTimeMillis();
            }
        };
    }

    private static Context realContext(Context c) {
        if (c == null) return null;
        try {
            Context app = c.getApplicationContext();
            return app != null ? app : c;
        } catch (Throwable t) {
            return c;
        }
    }

    /** Kesif calistirir, raporu kaydeder ve gosterilecek ozeti dondurur. */
    public static String runAndSave(Context c) {
        if (c == null) return "HAL: Context yok";
        BydHalDiscovery.Report r = discover(c);
        String err = saveReport(c, r);
        StringBuilder sb = new StringBuilder(r.summary);
        if (!r.permissionAudit.isEmpty()) {
            sb.append("\n--- izin denetimi ---");
            for (String l : r.permissionAudit) sb.append('\n').append(l);
        }
        if (err != null) sb.append("\nrapor yazma: ").append(err);
        return sb.toString();
    }

    public static BydHalDiscovery.Report discover(Context c) {
        BydHalDiscovery.Report r = new BydHalDiscovery(classSource(c), bridge(c)).discover();
        r.permissionAudit.addAll(BydPermissionAudit.auditLines(c));
        return r;
    }

    public static String saveReport(Context c, BydHalDiscovery.Report r) {
        if (c == null || r == null) return "rapor yok";
        String err;
        try {
            err = r.writeTo(new File(reportDir(c), "hal_discovery.json"));
        } catch (Throwable t) {
            err = "rapor yazilamadi: " + t.getClass().getSimpleName();
        }
        try {
            c.getSharedPreferences("ayar", Context.MODE_PRIVATE).edit()
                    .putLong("hal_ts", r.tsMs)
                    .putString("hal_summary", r.summary)
                    .putInt("hal_found", r.foundCount)
                    .putInt("hal_read", r.readVerifiedCount)
                    .putInt("hal_denied", r.permissionDeniedCount)
                    .apply();
        } catch (Throwable ignored) {
        }
        return err;
    }

    public static File reportDir(Context c) {
        return new File(c.getFilesDir(), "diag");
    }

    private static Class<?> loadClass(String name) {
        try {
            ClassLoader cl = AndroidHal.class.getClassLoader();
            if (cl != null) return Class.forName(name, false, cl);
        } catch (Throwable ignored) {
        }
        try {
            return Class.forName(name, false, ClassLoader.getSystemClassLoader());
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** Framework jar'larindaki sinif girislerini ve (gerekirse) dex icerigini tarar. */
    static List<String> scanFramework(Context c) {
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        int jarCount = 0;
        for (String dirPath : FRAMEWORK_DIRS) {
            File dir = new File(dirPath);
            File[] fs;
            try {
                fs = dir.listFiles();
            } catch (Throwable t) {
                continue;
            }
            if (fs == null) continue;
            Arrays.sort(fs, new Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    return a.getName().compareTo(b.getName());
                }
            });
            for (File f : fs) {
                if (f == null || !f.isFile()) continue;
                String nm = f.getName().toLowerCase(Locale.US);
                if (!nm.endsWith(".jar") && !nm.endsWith(".apk")) continue;
                if (++jarCount > MAX_JARS) break;
                scanJar(c, f, nm, seen);
            }
            if (jarCount > MAX_JARS) break;
        }
        return new ArrayList<>(seen);
    }

    private static boolean isDexCandidate(String lowerName) {
        return lowerName.contains("byd") || lowerName.contains("framework") || lowerName.contains("service")
                || lowerName.contains("auto") || lowerName.contains("car");
    }

    private static void scanJar(Context c, File f, String lowerName, Set<String> out) {
        ZipFile z = null;
        try {
            z = new ZipFile(f);
            List<String> dexNames = new ArrayList<>();
            Enumeration<? extends ZipEntry> en = z.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (e == null) continue;
                String n = e.getName();
                if (n == null) continue;
                if (n.startsWith(PREFIX_PATH) && n.endsWith(".class") && n.indexOf('$') < 0) {
                    out.add(n.substring(0, n.length() - 6).replace('/', '.'));
                } else if (isDexCandidate(lowerName) && n.matches("classes\\d*\\.dex")) {
                    if (e.getSize() <= MAX_DEX_BYTES) dexNames.add(n);
                }
            }
            for (String dn : dexNames) {
                scanDex(c, z, dn, out);
            }
        } catch (Throwable ignored) {
        } finally {
            if (z != null) {
                try {
                    z.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /**
     * Jar icindeki classes*.dex dosyasini gecici olarak cikarip DexFile ile
     * sinif adlarini listeler. Gecici dosya yalnizca bu tarama icin olusturulur.
     */
    private static void scanDex(Context c, ZipFile z, String entryName, Set<String> out) {
        File tmp = null;
        InputStream in = null;
        FileOutputStream fo = null;
        try {
            if (c == null || c.getCacheDir() == null) return;
            tmp = File.createTempFile("hal_scan_", ".dex", c.getCacheDir());
            in = z.getInputStream(z.getEntry(entryName));
            if (in == null) return;
            fo = new FileOutputStream(tmp);
            byte[] buf = new byte[32768];
            int n;
            long total = 0;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > MAX_DEX_BYTES) return;
                fo.write(buf, 0, n);
            }
            fo.flush();
            fo.close();
            fo = null;
            in.close();
            in = null;
            DexFile df = new DexFile(tmp);
            try {
                Enumeration<String> en = df.entries();
                while (en != null && en.hasMoreElements()) {
                    String cn = en.nextElement();
                    if (cn == null || cn.indexOf('$') >= 0) continue;
                    if (cn.startsWith(BydHalDiscovery.PREFIX)) out.add(cn);
                }
            } finally {
                try {
                    df.close();
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (fo != null) {
                try {
                    fo.close();
                } catch (Throwable ignored) {
                }
            }
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
            if (tmp != null) {
                try {
                    // Kendi olusturdugumuz gecici tarama dosyasi; kullanici dosyasi degil.
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
