package io.burkay.kesif.daemon;

import java.io.File;
import java.io.FileWriter;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * BYDMate CommandDaemon.PowerManagerWakeLock'un Java karsiligi (DiLink 3 / Android 10).
 *
 * ServiceManager.getService("power") -> IBinder
 * IPowerManager.Stub.asInterface(IBinder) -> IPowerManager
 * IPowerManager.acquireWakeLock(IBinder token, int flags, String tag, String packageName, ...)
 * IPowerManager.releaseWakeLock(IBinder token, int flags)
 *
 * Imza CALISMA ZAMANINDA dogrulanir: acquire en az 6 argumanli, [0]=IBinder,
 * [1]=int, [2]=String, [3]=String; release argumanlari [IBinder, int].
 * Bilinmeyen ek argumanlar tipe gore varsayilan (int 0, long 0, boolean false,
 * float 0, double 0, diger null) ile doldurulur; farkli bir API denenmez.
 * Basari (invoke hatasiz dondu) AP'nin uyanik kaldiginin kaniti DEGILDIR;
 * gercek uyku olcumu ParkWakePolicy.deepSleepMs ile daemon'da yapilir.
 *
 * Sysfs (/sys/power/wake_lock) yalnizca IPowerManager basarisiz olursa yedek
 * olarak denenir; izin yoksa acikca loglanir.
 */
public final class PowerWakeLock implements PowerControl {

    public static final String WAKE_LOCK_TAG = "nobetci_daemon";
    public static final String SHELL_PACKAGE_NAME = "com.android.shell";
    public static final String WAKE_LOCK_NODE = "/sys/power/wake_lock";
    public static final String WAKE_UNLOCK_NODE = "/sys/power/wake_unlock";
    private static final int PARTIAL_WAKE_LOCK = 0x1;

    public interface LogSink {
        void log(String msg);
    }

    private final LogSink log;
    private Object service;
    private Method acquire;
    private Method release;
    private Method isInteractive;
    private Object token;
    private int acquireArgs;
    private boolean sysfsTried;
    private boolean sysfsAcquired;
    private String lastError = "";
    private boolean acquiredOnce;
    private boolean releasedOnce;

    public PowerWakeLock(LogSink log) {
        this.log = log;
    }

    /** Bir kez cagrilir: Binder + imza dogrulamasi; sonucu loglar. */
    public boolean init() {
        try {
            String androidVer = String.valueOf(Class.forName("android.os.Build$VERSION")
                    .getField("RELEASE").get(null));
            String sdk = String.valueOf(Class.forName("android.os.Build$VERSION")
                    .getField("SDK_INT").get(null));
            Object binder = null;
            Object power = null;
            try {
                binder = Class.forName("android.os.ServiceManager")
                        .getMethod("getService", String.class).invoke(null, "power");
                if (binder == null) {
                    lastError = "ServiceManager.getService(\"power\") null";
                    log.log("wakelock IPowerManager yok: " + lastError + " (android=" + androidVer + " sdk=" + sdk + ")");
                    return false;
                }
                power = Class.forName("android.os.IPowerManager$Stub")
                        .getMethod("asInterface", Class.forName("android.os.IBinder"))
                        .invoke(null, binder);
            } catch (InvocationTargetException ite) {
                Throwable c = ite.getCause() != null ? ite.getCause() : ite;
                lastError = "asInterface: " + c.getClass().getSimpleName() + ": " + c.getMessage();
                log.log("wakelock IPowerManager yok: " + lastError);
                return false;
            }
            if (power == null) {
                lastError = "IPowerManager.asInterface null";
                log.log("wakelock IPowerManager yok: " + lastError);
                return false;
            }
            Class<?> iface = Class.forName("android.os.IPowerManager");
            Method acq = null;
            Method rel = null;
            for (Method m : iface.getMethods()) {
                if ("acquireWakeLock".equals(m.getName()) && acq == null) acq = m;
                if ("releaseWakeLock".equals(m.getName()) && rel == null) rel = m;
            }
            if (acq == null || rel == null) {
                lastError = "imza yok: acquireWakeLock=" + (acq != null) + " releaseWakeLock=" + (rel != null);
                log.log("wakelock IPowerManager yok: " + lastError);
                return false;
            }
            Class<?>[] at = acq.getParameterTypes();
            Class<?>[] rt = rel.getParameterTypes();
            boolean acqOk = at.length >= 6
                    && Class.forName("android.os.IBinder").isAssignableFrom(at[0])
                    && at[1] == int.class && at[2] == String.class && at[3] == String.class;
            boolean relOk = rt.length == 2
                    && Class.forName("android.os.IBinder").isAssignableFrom(rt[0]) && rt[1] == int.class;
            StringBuilder sig = new StringBuilder();
            for (Class<?> t : at) sig.append(t.getSimpleName()).append(',');
            if (sig.length() > 0) sig.setLength(sig.length() - 1);
            StringBuilder rsig = new StringBuilder();
            for (Class<?> t : rt) rsig.append(t.getSimpleName()).append(',');
            if (rsig.length() > 0) rsig.setLength(rsig.length() - 1);
            if (!acqOk || !relOk) {
                lastError = "imza beklenenden farkli: acquire(" + sig + ") release(" + rsig + ")";
                log.log("wakelock IPowerManager yok: " + lastError);
                return false;
            }
            for (Method m : iface.getMethods()) {
                if ("isInteractive".equals(m.getName()) && m.getParameterTypes().length == 0) {
                    isInteractive = m;
                }
            }
            this.service = power;
            this.acquire = acq;
            this.release = rel;
            this.acquireArgs = at.length;
            this.token = newToken();
            log.log("wakelock IPowerManager ready: android=" + androidVer + " sdk=" + sdk
                    + " acquire(" + sig + ") release(" + rsig + ") acquire_args=" + at.length
                    + " token=" + token.getClass().getSimpleName()
                    + " (invoke basarisi = AP uyanik kaniti DEGIL; gercek suspend olcumu ayrica)");
            return true;
        } catch (Throwable t) {
            lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
            log.log("wakelock IPowerManager yok: " + lastError);
            return false;
        }
    }

    private static Object newToken() throws Exception {
        return Class.forName("android.os.Binder").getDeclaredConstructor().newInstance();
    }

    private static Object defaultValue(Class<?> t) {
        if (t == int.class || t == Integer.class) return 0;
        if (t == long.class || t == Long.class) return 0L;
        if (t == boolean.class || t == Boolean.class) return Boolean.FALSE;
        if (t == float.class || t == Float.class) return 0f;
        if (t == double.class || t == Double.class) return 0.0;
        return null;
    }

    @Override
    public boolean available() {
        return service != null && acquire != null && release != null && token != null;
    }

    @Override
    public boolean acquire() {
        if (!available()) {
            log.log("wakelock acquire basarisiz: IPowerManager hazir degil (" + lastError + ")");
            return sysfsAcquire();
        }
        try {
            Class<?>[] types = acquire.getParameterTypes();
            Object[] args = new Object[types.length];
            for (int i = 0; i < types.length; i++) {
                if (i == 0) args[i] = token;
                else if (i == 1) args[i] = PARTIAL_WAKE_LOCK;
                else if (i == 2) args[i] = WAKE_LOCK_TAG;
                else if (i == 3) args[i] = SHELL_PACKAGE_NAME;
                else args[i] = defaultValue(types[i]);
            }
            acquire.invoke(service, args);
            if (!acquiredOnce) {
                acquiredOnce = true;
                log.log("wakelock acquire OK via IPowerManager: token=" + token.hashCode()
                        + " flags=PARTIAL_WAKE_LOCK(0x1) tag=" + WAKE_LOCK_TAG
                        + " pkg=" + SHELL_PACKAGE_NAME + " args=" + types.length);
            }
            return true;
        } catch (InvocationTargetException ite) {
            Throwable c = ite.getCause() != null ? ite.getCause() : ite;
            lastError = "acquire: " + c.getClass().getSimpleName() + ": " + describe(c);
            log.log("wakelock acquire basarisiz: " + lastError);
            return sysfsAcquire();
        } catch (Throwable t) {
            lastError = "acquire: " + t.getClass().getSimpleName() + ": " + describe(t);
            log.log("wakelock acquire basarisiz: " + lastError);
            return sysfsAcquire();
        }
    }

    @Override
    public boolean release() {
        boolean ok = false;
        if (available()) {
            try {
                release.invoke(service, token, 0);
                ok = true;
                if (!releasedOnce) {
                    releasedOnce = true;
                    log.log("wakelock release OK via IPowerManager: token=" + token.hashCode()
                            + " args=2");
                }
            } catch (InvocationTargetException ite) {
                Throwable c = ite.getCause() != null ? ite.getCause() : ite;
                lastError = "release: " + c.getClass().getSimpleName() + ": " + describe(c);
                log.log("wakelock release basarisiz: " + lastError);
            } catch (Throwable t) {
                lastError = "release: " + t.getClass().getSimpleName() + ": " + describe(t);
                log.log("wakelock release basarisiz: " + lastError);
            }
        } else {
            lastError = "release: IPowerManager hazir degil";
            log.log("wakelock release basarisiz: " + lastError);
        }
        if (sysfsAcquired) sysfsRelease();
        return ok;
    }

    private boolean sysfsAcquire() {
        try {
            if (sysfsTried && sysfsAcquired) return true;
            sysfsTried = true;
            File f = new File(WAKE_LOCK_NODE);
            if (!f.canWrite()) {
                lastError += "; sysfs yazilamaz (" + WAKE_LOCK_NODE + " izin yok)";
                log.log("wakelock sysfs yedek kullanilamadi: " + WAKE_LOCK_NODE + " yazilamaz - platform suspend kararini kendisi verir");
                return false;
            }
            writeText(f, WAKE_LOCK_TAG);
            sysfsAcquired = true;
            log.log("wakelock acquire OK via sysfs: " + WAKE_LOCK_NODE + " tag=" + WAKE_LOCK_TAG);
            return true;
        } catch (Throwable t) {
            lastError += "; sysfs: " + t.getClass().getSimpleName() + ": " + describe(t);
            log.log("wakelock sysfs yedek hata: " + t.getClass().getSimpleName() + ": " + describe(t));
            return false;
        }
    }

    private void sysfsRelease() {
        try {
            File f = new File(WAKE_UNLOCK_NODE);
            if (f.canWrite()) {
                writeText(f, WAKE_LOCK_TAG);
                log.log("wakelock release OK via sysfs: " + WAKE_UNLOCK_NODE);
            }
            sysfsAcquired = false;
        } catch (Throwable ignored) {
        }
    }

    private static void writeText(File f, String s) throws Exception {
        FileWriter w = new FileWriter(f, false);
        try {
            w.write(s);
            w.flush();
        } finally {
            w.close();
        }
    }

    @Override
    public Integer isInteractive() {
        if (isInteractive == null || service == null) return null;
        try {
            Object r = isInteractive.invoke(service);
            if (r instanceof Boolean) return ((Boolean) r) ? 1 : 0;
        } catch (Throwable ignored) {
        }
        return null;
    }

    @Override
    public String diagnostics() {
        if (!available()) return "backend=none hata=" + (lastError.isEmpty() ? "?" : lastError);
        return "backend=IPowerManager acquire_args=" + acquireArgs + " token=" + token.hashCode()
                + " tag=" + WAKE_LOCK_TAG + (lastError.isEmpty() ? "" : " son_hata=" + lastError);
    }

    public String lastError() {
        return lastError;
    }

    private static String describe(Throwable t) {
        String m = t.getMessage();
        if (m == null) m = "";
        return m.length() > 160 ? m.substring(0, 160) : m;
    }
}
