package io.burkay.kesif.daemon;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

import dalvik.system.PathClassLoader;

/**
 * AVMCamera onizleme karesi alici (saf reflection). Yoldas'in PanoramaKamera +
 * KareYakalayici yolunun sadelestirilmis Java karsiligi:
 *
 *   /system/framework/bmmcamera.jar -> android.hardware.AVMCamera
 *   BmmCameraInfo.getCameraId("pano_h"/"pano_l") yoksa id=1
 *   open(id) -> addTexture(SurfaceTexture, slot) -> startPreview()
 *   kare: SurfaceTexture (GL_TEXTURE_EXTERNAL_OES) -> EGL shader -> glReadPixels RGBA
 *   -> 640x480 Bitmap JPEG + 48x36 luma indeksi
 *   finally: stopPreview, close, EGL/SurfaceTexture birak
 *
 * Eski setPreviewCallback/enablePreviewCallback yolu bu aracta startPreview
 * reddettigi icin (cikis Surface'i yoktu) kaldirildi. Kamera yoksa/izin
 * yoksa/istisna olursa null doner ve neden loglanir. SELinux veya kamera
 * guvenlik kontrolleri zorlanmaz; yalniz mevcut sistem kutuphanesi cagrilir.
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

    /** Frame boyutlari: Yoldas KareYakalayici gibi 640x480 okuyup JPEG'e basar. */
    static final int FRAME_W = 640;
    static final int FRAME_H = 480;

    private DaemonFrame captureLocked(long timeoutMs, int jpegQuality) {
        final long t0 = System.currentTimeMillis();
        if (!ensureLoaded()) return null;
        final int id = surroundCameraId();
        try {
            // Yoldas yolu: AVMCamera.startPreview() yalniz bir SurfaceTexture/Surface
            // eklendiyse calisiyor (addTexture). EGL + SurfaceTexture okuma GL
            // thread'inde yapilir; kareler oradan CPU'ya alinir.
            return AvmEglOkuyucu.glThreadte(new AvmEglOkuyucu.Is<DaemonFrame>() {
                @Override
                public DaemonFrame run() {
                    AvmEglOkuyucu okuyucu = new AvmEglOkuyucu();
                    Object cam = null;
                    boolean started = false;
                    int slot = -1;
                    try {
                        okuyucu.kur();
                        cam = openCamera(id, null);
                        if (cam == null) return null;
                        Method addTex = cameraClass.getMethod("addTexture",
                                android.graphics.SurfaceTexture.class, int.class);
                        boolean added = false;
                        for (int s : new int[]{1, 0, 2, 3, 4, 5, 6}) {
                            Object r = addTex.invoke(cam, okuyucu.yuzey(), s);
                            if (Boolean.TRUE.equals(r)) {
                                added = true;
                                slot = s;
                                break;
                            }
                        }
                        if (!added) {
                            logNote("camera direct: addTexture reddedildi (camera id=" + id + ")");
                            return null;
                        }
                        // Olum olaylari icin bos callback (Yoldas da yalniz olum dinler).
                        try {
                            Class<?> ev = Class.forName("android.hardware.AVMCamera$IEventCallback", true, loader);
                            cameraClass.getMethod("setEventCallback", ev).invoke(cam, (Object) null);
                        } catch (Throwable ignored) {
                        }
                        Object sp = cameraClass.getMethod("startPreview").invoke(cam);
                        if (!(sp == null || Boolean.TRUE.equals(sp))) {
                            logNote("camera direct: startPreview failed (camera id=" + id + " slot=" + slot + ")");
                            return null;
                        }
                        started = true;
                        if (!okuyucu.kareBekle(Math.max(500L, timeoutMs))) {
                            logNote("camera direct: no frame in " + timeoutMs + "ms (camera id=" + id + ")");
                            return null;
                        }
                        byte[] raw = okuyucu.oku(FRAME_W, FRAME_H);
                        // glReadPixels alt satirdan baslar: dikey cevir.
                        byte[] rgba = new byte[raw.length];
                        int rowBytes = FRAME_W * 4;
                        for (int y = 0; y < FRAME_H; y++) {
                            System.arraycopy(raw, (FRAME_H - 1 - y) * rowBytes, rgba, y * rowBytes, rowBytes);
                        }
                        int[] luma = rgbaLumaThumb(rgba, FRAME_W, FRAME_H, THUMB_W, THUMB_H);
                        android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(
                                FRAME_W, FRAME_H, android.graphics.Bitmap.Config.ARGB_8888);
                        bmp.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(rgba));
                        ByteArrayOutputStream out = new ByteArrayOutputStream(65536);
                        int q = Math.max(10, Math.min(100, jpegQuality));
                        boolean ok = bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, q, out);
                        bmp.recycle();
                        if (!ok) {
                            logNote("camera direct: jpeg compress false (" + FRAME_W + "x" + FRAME_H + ")");
                            return null;
                        }
                        byte[] jpeg = out.toByteArray();
                        long ms = System.currentTimeMillis() - t0;
                        String note = "egl=" + FRAME_W + "x" + FRAME_H + " slot=" + slot + " id=" + id;
                        logNote("camera direct: camera id=" + id + " " + FRAME_W + "x" + FRAME_H
                                + " slot=" + slot + " egl -> jpeg " + jpeg.length + " B " + ms + "ms");
                        return new DaemonFrame(jpeg, FRAME_W, FRAME_H, luma, THUMB_W, THUMB_H, ms, note);
                    } catch (InvocationTargetException ite) {
                        Throwable c = ite.getCause() != null ? ite.getCause() : ite;
                        logNote("camera direct: hata (id=" + id + ") " + brief(c));
                        return null;
                    } catch (Throwable t) {
                        logNote("camera direct: hata (id=" + id + ") " + brief(t));
                        return null;
                    } finally {
                        if (cam != null) {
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
                        try {
                            okuyucu.kapat();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            });
        } catch (Throwable t) {
            logNote("camera direct: hata (id=" + id + ") " + brief(t));
            return null;
        }
    }

    /** RGBA (ust satir ilk) -> tw x th ortalama luma (0..255), NvFrame.lumaThumbGrid ile ayni olcek. */
    static int[] rgbaLumaThumb(byte[] rgba, int w, int h, int tw, int th) {
        int[] out = new int[tw * th];
        if (rgba == null || w <= 0 || h <= 0 || tw <= 0 || th <= 0) return out;
        for (int ty = 0; ty < th; ty++) {
            int y0 = ty * h / th;
            int y1 = Math.max(y0 + 1, (ty + 1) * h / th);
            for (int tx = 0; tx < tw; tx++) {
                int x0 = tx * w / tw;
                int x1 = Math.max(x0 + 1, (tx + 1) * w / tw);
                long sum = 0;
                int n = 0;
                for (int y = y0; y < y1; y += 2) {
                    int row = y * w * 4;
                    for (int x = x0; x < x1; x += 2) {
                        int i = row + x * 4;
                        int r = rgba[i] & 0xFF;
                        int g = rgba[i + 1] & 0xFF;
                        int b = rgba[i + 2] & 0xFF;
                        sum += (299 * r + 587 * g + 114 * b) / 1000;
                        n++;
                    }
                }
                out[ty * tw + tx] = n == 0 ? 0 : (int) (sum / n);
            }
        }
        return out;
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
