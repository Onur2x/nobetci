package io.burkay.kesif.daemon;

import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Yoldas KareYakalayici'nin (EGL + SurfaceTexture) sade Java karsiligi.
 *
 * AVMCamera.startPreview() yalniz bir cikis (SurfaceTexture / Surface) eklendiyse
 * calisiyor. Burada GL_TEXTURE_EXTERNAL_OES dokulu bir SurfaceTexture olusturulur,
 * AVMCamera.addTexture(st, slot) + startPreview() yapilir; kare geldiginde
 * updateTexImage + basit shader ile pbuffer'a cizilip glReadPixels ile RGBA
 * olarak CPU'ya alinir. Tum EGL cagrilari tek bir GL thread'inde (kendi Looper'i)
 * yapilmalidir; SurfaceTexture(frame callback) da o Looper'da calisir.
 */
public final class AvmEglOkuyucu {

    private static final int GL_TEXTURE_EXTERNAL_OES = 0x8D65;
    private static final int EGL_OPENGL_ES2_BIT = 4;
    private static final int EGL_CONTEXT_CLIENT_VERSION = 0x3098;
    private static final int EGL_OPENGL_ES2_BIT_FLAG = 0x0004;

    private static final String VS =
            "attribute vec2 aPos;\n" +
            "attribute vec2 aTex;\n" +
            "uniform mat4 uM;\n" +
            "varying vec2 vTex;\n" +
            "void main() {\n" +
            "  gl_Position = vec4(aPos, 0.0, 1.0);\n" +
            "  vTex = (uM * vec4(aTex, 0.0, 1.0)).xy;\n" +
            "}\n";
    private static final String FS =
            "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float;\n" +
            "uniform samplerExternalOES s;\n" +
            "varying vec2 vTex;\n" +
            "void main() {\n" +
            "  gl_FragColor = texture2D(s, vTex);\n" +
            "}\n";

    private EGLDisplay dpy;
    private EGLContext ctx;
    private EGLSurface surf;
    private int tex;
    private int program;
    private int aPos;
    private int aTex;
    private int uM;
    private SurfaceTexture st;
    private FloatBuffer quad;
    private final float[] mat = new float[16];
    private volatile CountDownLatch frameLatch = new CountDownLatch(1);
    private volatile int frameW;
    private volatile int frameH;

    /** GL thread baslatir ve orada bir gorev calistirir; sonucu bekler. */
    public interface Is<T> {
        T run() throws Exception;
    }

    public static <T> T glThreadte(final Is<T> is) throws Exception {
        final Object lock = new Object();
        final Object[] res = new Object[2];
        HandlerThread ht = new HandlerThread("nobetci-egl");
        ht.start();
        try {
            Looper looper = ht.getLooper();
            if (looper == null) throw new IllegalStateException("looper yok");
            Handler h = new Handler(looper);
            h.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        res[0] = is.run();
                    } catch (Throwable t) {
                        res[1] = t;
                    } finally {
                        synchronized (lock) {
                            lock.notifyAll();
                        }
                    }
                }
            });
            synchronized (lock) {
                long end = System.currentTimeMillis() + 30_000L;
                while (res[0] == null && res[1] == null) {
                    long left = end - System.currentTimeMillis();
                    if (left <= 0) throw new IllegalStateException("GL gorev zaman asimi");
                    lock.wait(left);
                }
            }
            if (res[1] != null) {
                if (res[1] instanceof Exception) throw (Exception) res[1];
                throw new RuntimeException((Throwable) res[1]);
            }
            @SuppressWarnings("unchecked")
            T out = (T) res[0];
            return out;
        } finally {
            ht.quitSafely();
        }
    }

    /** GL thread'inde cagrilmali. */
    public void kur() throws Exception {
        dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        if (dpy == EGL14.EGL_NO_DISPLAY) throw new IllegalStateException("egl display yok");
        int[] ver = new int[2];
        if (!EGL14.eglInitialize(dpy, ver, 0, ver, 1)) throw new IllegalStateException("eglInitialize hata");
        int[] cfgAttr = {
                EGL14.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_NONE
        };
        EGLConfig[] cfgs = new EGLConfig[1];
        int[] n = new int[1];
        if (!EGL14.eglChooseConfig(dpy, cfgAttr, 0, cfgs, 0, 1, n, 0) || n[0] <= 0) {
            throw new IllegalStateException("egl config yok");
        }
        EGLConfig cfg = cfgs[0];
        int[] ctxAttr = {EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE};
        ctx = EGL14.eglCreateContext(dpy, cfg, EGL14.EGL_NO_CONTEXT, ctxAttr, 0);
        if (ctx == EGL14.EGL_NO_CONTEXT) throw new IllegalStateException("egl context yok");
        int[] sAttr = {
                EGL14.EGL_WIDTH, 640,
                EGL14.EGL_HEIGHT, 480,
                EGL14.EGL_NONE
        };
        surf = EGL14.eglCreatePbufferSurface(dpy, cfg, sAttr, 0);
        if (surf == EGL14.EGL_NO_SURFACE) throw new IllegalStateException("egl pbuffer yok");
        if (!EGL14.eglMakeCurrent(dpy, surf, surf, ctx)) throw new IllegalStateException("eglMakeCurrent hata");

        int[] t = new int[1];
        GLES20.glGenTextures(1, t, 0);
        tex = t[0];
        GLES20.glBindTexture(GL_TEXTURE_EXTERNAL_OES, tex);
        GLES20.glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

        int vs = derle(GLES20.GL_VERTEX_SHADER, VS);
        int fs = derle(GLES20.GL_FRAGMENT_SHADER, FS);
        program = GLES20.glCreateProgram();
        GLES20.glAttachShader(program, vs);
        GLES20.glAttachShader(program, fs);
        GLES20.glLinkProgram(program);
        int[] link = new int[1];
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, link, 0);
        if (link[0] == 0) throw new IllegalStateException("shader link hata: " + GLES20.glGetProgramInfoLog(program));
        aPos = GLES20.glGetAttribLocation(program, "aPos");
        aTex = GLES20.glGetAttribLocation(program, "aTex");
        uM = GLES20.glGetUniformLocation(program, "uM");

        // Iki ucgen (TRIANGLE_STRIP): pozisyon + doku koordinati.
        float[] q = {
                -1f, -1f, 0f, 0f,
                1f, -1f, 1f, 0f,
                -1f, 1f, 0f, 1f,
                1f, 1f, 1f, 1f
        };
        quad = ByteBuffer.allocateDirect(q.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        quad.put(q).position(0);

        st = new SurfaceTexture(tex);
        st.setDefaultBufferSize(1280, 960);
        st.setOnFrameAvailableListener(new SurfaceTexture.OnFrameAvailableListener() {
            @Override
            public void onFrameAvailable(SurfaceTexture surfaceTexture) {
                frameLatch.countDown();
            }
        });
    }

    private static int derle(int type, String src) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) throw new IllegalStateException("shader derleme hata: " + GLES20.glGetShaderInfoLog(s));
        return s;
    }

    public SurfaceTexture yuzey() {
        return st;
    }

    /** Yeni kare beklenir; sure dolarsa false. */
    public boolean kareBekle(long timeoutMs) {
        try {
            return frameLatch.await(Math.max(200L, timeoutMs), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Gelen kareyi okuyup RGBA baytlarini dondurur (w*h*4). GL thread'inde cagrilmali. */
    public byte[] oku(int w, int h) {
        frameLatch = new CountDownLatch(1);
        st.updateTexImage();
        st.getTransformMatrix(mat);
        GLES20.glViewport(0, 0, w, h);
        GLES20.glClearColor(0f, 0f, 0f, 1f);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        GLES20.glUseProgram(program);
        quad.position(0);
        GLES20.glEnableVertexAttribArray(aPos);
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, quad);
        quad.position(2);
        GLES20.glEnableVertexAttribArray(aTex);
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 16, quad);
        GLES20.glUniformMatrix4fv(uM, 1, false, mat, 0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GL_TEXTURE_EXTERNAL_OES, tex);
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "s"), 0);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glFinish();
        ByteBuffer buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder());
        GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf);
        byte[] out = new byte[w * h * 4];
        buf.position(0);
        buf.get(out);
        return out;
    }

    /** GL thread'inde cagrilmali; tum EGL kaynaklarini birakir. */
    public void kapat() {
        try {
            if (st != null) {
                st.setOnFrameAvailableListener(null);
                st.release();
            }
        } catch (Throwable ignored) {
        }
        try {
            if (program != 0) GLES20.glDeleteProgram(program);
            if (tex != 0) GLES20.glDeleteTextures(1, new int[]{tex}, 0);
        } catch (Throwable ignored) {
        }
        try {
            if (dpy != null && dpy != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                if (surf != null) EGL14.eglDestroySurface(dpy, surf);
                if (ctx != null) EGL14.eglDestroyContext(dpy, ctx);
                EGL14.eglTerminate(dpy);
            }
        } catch (Throwable ignored) {
        }
    }
}
