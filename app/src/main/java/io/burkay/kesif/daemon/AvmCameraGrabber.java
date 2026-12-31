package io.burkay.kesif.daemon;

import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.YuvImage;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import dalvik.system.PathClassLoader;

/**
 * BYDMate BmmCameraGrabber.kt + NvFrame.kt'nin Java karsiligi (saf reflection):
 *
 *   /system/framework/bmmcamera.jar -> android.hardware.AVMCamera
 *   BmmCameraInfo.getCameraId("pano_h"/"pano_l") yoksa id=1 (surround pano)
 *   open(id) (once public static open(int), sonra private constructor + open())
 *   setPreviewCallback(IPreviewCallback) -> enablePreviewCallback(0) -> startPreview()
 *   callback: onPreview(ByteArray plane, int w, int h) NV21 strip, kopyalanir
 *   NvFrame: 4 tile'li surround strip -> 2x2 grid (2560x1920) -> YuvImage JPEG
 *   finally: disablePreviewCallback, stopPreview, close
 *
 * Kamera yoksa/izin yoksa/istisna olursa null doner ve neden loglanir.
 * SELinux veya kamera guvenlik kontrolleri zorlanmaz; yalniz mevcut
 * sistem kutuphanesi cagrilir.
 */
public final class AvmCameraGrabber implements CameraSource {

    public static final String DEFAULT_JAR = "/system/framework/bmmcamera.jar";
    private static final String[] EXTRA_JARS = {
            "/system_ext/framework/bmmcamera.jar",
            "/vendor/framework/bmmcamera.jar"
    };
    public static final String NATIVE_LIB_PATH = "/system/lib64:/system/lib";
    public static final String CAMERA_CLASS = "android.hardware.AVMCamera";
    public static final String INFO_CLASS = "android.hardware.BmmCameraInfo";
    public static final String CALLBACK_CLASS = "android.hardware.AVMCamera$IPreviewCallback";
    public static final int FALLBACK_SURROUND_CAMERA_ID = 1;
    public static final int PREVIEW_INDEX = 0;

    private static final int THUMB_W = 48;
    private static final int THUMB_H = 36;

    private final PowerWakeLock.LogSink log;
    private ClassLoader loader;
    private Class<?> cameraClass;
    private String loadNote = "";
    private boolean loaded;

    public AvmCameraGrabber(PowerWakeLock.LogSink log) {
        this.log = log;
    }

    private synchronized boolean ensureLoaded() {
        if (loaded) return cameraClass != null;
        loaded = true;
        try {
            String jar = null;
            if (new File(DEFAULT_JAR).isFile()) jar = DEFAULT_JAR;
            else {
                for (String j : EXTRA_JARS) {
                    if (new File(j).isFile()) {
                        jar = j;
                        break;
                    }
                }
            }
            if (jar == null) {
                loadNote = "bmmcamera.jar yok";
                logNote("camera direct: " + loadNote);
                return false;
            }
            logNote("camera direct: jar=" + jar + " sinif yukleniyor " + CAMERA_CLASS);
            loader = new PathClassLoader(jar, NATIVE_LIB_PATH, AvmCameraGrabber.class.getClassLoader());
            logNote("camera direct: loader hazir");
            cameraClass = Class.forName(CAMERA_CLASS, true, loader);
            loadNote = jar;
            logNote("camera direct: hazir jar=" + jar + " sinif=" + CAMERA_CLASS);
            return true;
        } catch (Throwable t) {
            cameraClass = null;
            String d = "yukleme: " + brief(t);
            loadNote = d.length() > 240 ? d.substring(0, 240) : d;
            logNote("camera direct: " + d);
            return false;
        }
    }

    /** Log yazimi asla kamera yolunu bozmaz (orn. ikinci bir StackOverflowError). */
    private void logNote(String msg) {
        if (log == null) return;
        try {
            log.log(msg);
        } catch (Throwable ignored) {
        }
    }

    private int surroundCameraId() {
        try {
            Class<?> info = Class.forName(INFO_CLASS, true, loader);
            Method m = info.getMethod("getCameraId", String.class);
            Object inst = java.lang.reflect.Modifier.isStatic(m.getModifiers()) ? null
                    : info.getDeclaredConstructor().newInstance();
            for (String tag : new String[]{"pano_h", "pano_l"}) {
                try {
                    Object r = m.invoke(inst, tag);
                    if (r instanceof Number) {
                        int v = ((Number) r).intValue();
                        if (v >= 0) {
                            logNote("camera direct: BmmCameraInfo." + tag + " -> id=" + v);
                            return v;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            logNote("camera direct: BmmCameraInfo pano bulunamadi -> id=" + FALLBACK_SURROUND_CAMERA_ID);
        } catch (Throwable t) {
            logNote("camera direct: BmmCameraInfo yok (" + describe(t) + ") -> id=" + FALLBACK_SURROUND_CAMERA_ID);
        }
        return FALLBACK_SURROUND_CAMERA_ID;
    }

    private Object openCamera(int id, Class<?> callbackClass) throws Exception {
        Object cam = null;
        try {
            Method pub = cameraClass.getMethod("open", int.class);
            Object r = pub.invoke(null, id);
            if (r != null) cam = r;
            else {
                // Ayni isimli static open(int) null donebilir; private constructor + open() yolu.
                Object obj = null;
                try {
                    java.lang.reflect.Constructor<?> ctor = cameraClass.getDeclaredConstructor(int.class);
                    ctor.setAccessible(true);
                    obj = ctor.newInstance(id);
                } catch (Throwable ignored) {
                }
                if (obj != null) {
                    try {
                        Method om = cameraClass.getDeclaredMethod("open");
                        om.setAccessible(true);
                        Object b = om.invoke(obj);
                        if (Boolean.TRUE.equals(b)) cam = obj;
                    } catch (Throwable t) {
                        logNote("camera direct: open() hata " + describe(t));
                    }
                }
            }
        } catch (NoSuchMethodException nsme) {
            try {
                java.lang.reflect.Constructor<?> ctor = cameraClass.getDeclaredConstructor(int.class);
                ctor.setAccessible(true);
                Object obj = ctor.newInstance(id);
                Method om = cameraClass.getDeclaredMethod("open");
                om.setAccessible(true);
                Object b = om.invoke(obj);
                if (Boolean.TRUE.equals(b)) cam = obj;
            } catch (Throwable t) {
                logNote("camera direct: open(" + id + ") hata " + describe(t));
            }
        } catch (Throwable t) {
            logNote("camera direct: open(" + id + ") hata " + describe(t));
        }
        if (cam == null) logNote("camera direct: open(" + id + ") failed");
        return cam;
    }

    private static final class FrameBox {
        byte[] data;
        int w;
        int h;
    }

    @Override
    public DaemonFrame capture(long timeoutMs, int jpegQuality) {
        synchronized (this) {
            // Tum yol (ensureLoaded dahil) tek dis try/catch icinde: StackOverflowError
            // gibi Error'lar da yakalanir, log yazimi ayri korunur.
            try {
                return captureLocked(timeoutMs, jpegQuality);
            } catch (Throwable t) {
                logNote("camera direct: capture istisna " + brief(t));
                return null;
            }
        }
    }

    private DaemonFrame captureLocked(long timeoutMs, int jpegQuality) {
        long t0 = System.currentTimeMillis();
        if (!ensureLoaded()) return null;
        Object cam = null;
        boolean callbackSet = false;
        boolean enabled = false;
        boolean started = false;
        int id = -1;
        try {
                id = surroundCameraId();
                Class<?> callbackClass = Class.forName(CALLBACK_CLASS, true, loader);
                cam = openCamera(id, callbackClass);
                if (cam == null) return null;
                final Class<?> cbClass = callbackClass;
                final CountDownLatch latch = new CountDownLatch(1);
                final AtomicReference<FrameBox> box = new AtomicReference<>();
                InvocationHandler h = new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        try {
                            String n = method.getName();
                            if ("onPreview".equals(n) && args != null && args.length >= 4) {
                                Object data = args[1];
                                Object w = args[2];
                                Object hh = args[3];
                                if (data instanceof byte[] && w instanceof Number && hh instanceof Number) {
                                    int width = ((Number) w).intValue();
                                    int height = ((Number) hh).intValue();
                                    int size = NvFrame.nv21Size(width, height);
                                    if (width > 0 && height > 0 && ((byte[]) data).length >= size) {
                                        FrameBox fb = new FrameBox();
                                        // Kutuphane tamponu yeniden kullaniyor: kopyala.
                                        fb.data = java.util.Arrays.copyOf((byte[]) data, size);
                                        fb.w = width;
                                        fb.h = height;
                                        box.set(fb);
                                        latch.countDown();
                                    }
                                }
                                return null;
                            }
                            if ("hashCode".equals(n)) return System.identityHashCode(proxy);
                            if ("equals".equals(n)) return proxy == (args != null && args.length > 0 ? args[0] : null);
                            if ("toString".equals(n)) return "NobetciPreviewCallback";
                            return null;
                        } catch (Throwable t) {
                            logNote("camera direct: callback hata " + describe(t));
                            return null;
                        }
                    }
                };
                Object cb = Proxy.newProxyInstance(loader, new Class<?>[]{cbClass}, h);
                cameraClass.getMethod("setPreviewCallback", cbClass).invoke(cam, cb);
                callbackSet = true;
                Object en = cameraClass.getMethod("enablePreviewCallback", int.class).invoke(cam, PREVIEW_INDEX);
                if (!Boolean.TRUE.equals(en)) {
                    logNote("camera direct: enablePreviewCallback rejected (camera id=" + id + ")");
                    return null;
                }
                enabled = true;
                Object prev = null;
                try {
                    prev = cameraClass.getMethod("isPreview").invoke(cam);
                } catch (Throwable ignored) {
                }
                if (!Boolean.TRUE.equals(prev)) {
                    Object sp = cameraClass.getMethod("startPreview").invoke(cam);
                    if (!(sp == null ? true : Boolean.TRUE.equals(sp))) {
                        logNote("camera direct: startPreview failed (camera id=" + id + ")");
                        return null;
                    }
                }
                started = true;
                boolean got = latch.await(Math.max(500L, timeoutMs), TimeUnit.MILLISECONDS);
                if (!got) {
                    logNote("camera direct: no frame in " + timeoutMs + "ms (camera id=" + id + ")");
                    return null;
                }
                FrameBox fb = box.get();
                if (fb == null) return null;
                int sw = fb.w;
                int sh = fb.h;
                if (!NvFrame.isSurroundStrip(sw, sh)) {
                    logNote("camera direct: camera id=" + id + " " + sw + "x" + sh + " surround strip degil");
                    return null;
                }
                byte[] grid = NvFrame.stripToGrid(fb.data, sw, sh);
                int gw = NvFrame.gridWidth(sw);
                int gh = NvFrame.gridHeight(sh);
                int[] luma = NvFrame.lumaThumbGrid(grid, gw, gh, THUMB_W, THUMB_H);
                ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(65536, gw * gh / 8));
                YuvImage yuv = new YuvImage(grid, ImageFormat.NV21, gw, gh, null);
                int q = Math.max(10, Math.min(100, jpegQuality));
                boolean ok = yuv.compressToJpeg(new Rect(0, 0, gw, gh), q, out);
                if (!ok) {
                    logNote("camera direct: compressToJpeg false (" + gw + "x" + gh + ")");
                    return null;
                }
                byte[] jpeg = out.toByteArray();
                long ms = System.currentTimeMillis() - t0;
                String note = "strip=" + sw + "x" + sh + " grid=" + gw + "x" + gh + " id=" + id;
                logNote("camera direct: camera id=" + id + " " + sw + "x" + sh + " -> " + gw + "x" + gh
                        + " jpeg " + jpeg.length + " B " + ms + "ms");
                return new DaemonFrame(jpeg, gw, gh, luma, THUMB_W, THUMB_H, ms, note);
            } catch (InvocationTargetException ite) {
                Throwable c = ite.getCause() != null ? ite.getCause() : ite;
                logNote("camera direct: hata (id=" + id + ") " + brief(c));
                return null;
            } catch (Throwable t) {
                logNote("camera direct: hata (id=" + id + ") " + brief(t));
                return null;
            } finally {
                if (cam != null) {
                    if (enabled) {
                        try {
                            cameraClass.getMethod("disablePreviewCallback", int.class).invoke(cam, PREVIEW_INDEX);
                        } catch (Throwable ignored) {
                        }
                    }
                    if (started) {
                        try {
                            cameraClass.getMethod("stopPreview").invoke(cam);
                        } catch (Throwable ignored) {
                        }
                    }
                    try {
                        cameraClass.getMethod("close").invoke(cam);
                    } catch (Throwable ignored) {
                    }
                }
            }
    }

    @Override
    public String describe() {
        return loaded && cameraClass != null ? ("AVMCamera(" + loadNote + ")")
                : ("AVMCamera yok: " + (loadNote.isEmpty() ? "yuklenmedi" : loadNote));
    }

    private static String describe(Throwable t) {
        if (t == null) return "?";
        String name = "";
        String m = "";
        try {
            name = t.getClass().getSimpleName();
            m = t.getMessage() == null ? "" : t.getMessage();
        } catch (Throwable ignored) {
        }
        if (m.length() > 160) m = m.substring(0, 160);
        return name + ": " + m;
    }

    /**
     * Hata ozeti + stack trace'in ilk 8 karesi (tek satir, en fazla 500 karakter).
     * StackOverflowError'da Throwable'in kendi izi bos olabilir; o zaman mevcut
     * thread'in yigini kullanilir. Hata olursa yalniz kisa aciklama doner.
     */
    public static String brief(Throwable t) {
        if (t == null) return "?";
        String s = describe(t);
        try {
            StackTraceElement[] st = t.getStackTrace();
            if (st == null || st.length == 0) st = Thread.currentThread().getStackTrace();
            StringBuilder sb = new StringBuilder(s);
            int max = st == null ? 0 : Math.min(st.length, 8);
            for (int i = 0; i < max; i++) {
                StackTraceElement e = st[i];
                if (e == null) continue;
                sb.append(i == 0 ? " @ " : " <- ").append(e.getClassName()).append('.')
                        .append(e.getMethodName()).append(':').append(e.getLineNumber());
            }
            if (sb.length() > 500) sb.setLength(500);
            return sb.toString();
        } catch (Throwable ignored) {
            return s;
        }
    }
}
