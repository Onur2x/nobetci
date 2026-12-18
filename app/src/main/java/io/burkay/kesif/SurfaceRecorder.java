package io.burkay.kesif;

import android.graphics.SurfaceTexture;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.view.Surface;

import java.io.File;
import java.nio.ByteBuffer;

/**
 * Ekransiz kayit: MediaCodec giris yuzeyi + GlBridge.
 * start() bir SurfaceTexture dondurur; bunu AVMCamera.addTexture(surfaceTexture, kanal)
 * ile baglayip startPreview cagirinca kayit baslar. Ekran gerekmez.
 */
public final class SurfaceRecorder {

    private static final String MIME = MediaFormat.MIMETYPE_VIDEO_AVC;

    private final File file;
    private final int width;
    private final int height;
    private final int fps;
    private final int bitrate;

    private MediaCodec codec;
    private MediaMuxer muxer;
    private GlBridge bridge;
    private Surface inputSurface;
    private int track = -1;
    private boolean muxerStarted = false;
    private volatile boolean running = false;
    private volatile boolean stopFlag = false;
    private Thread drain;
    private long lastPts = 0;
    private volatile long frameCount = 0;
    private SurfaceTexture tex;
    /** Kayit once .part dosyasina yazilir; stop basarili olursa asil dosyaya tasinir. */
    private File partFile;
    private boolean muxerOk = false;
    private volatile boolean drainDone = false;
    private boolean stopCalled = false;
    private boolean published = false;

    public long frames() {
        return frameCount;
    }

    /** Son stop() sonucu: true = tam MP4 yayinlandi. */
    public boolean published() {
        return published;
    }

    /** start() ile acilan yuzey dokusu (AVM'ye baglamak icin). */
    public SurfaceTexture texture() {
        return tex;
    }

    public SurfaceRecorder(File file, int width, int height, int fps, int bitrate) {
        this.file = file;
        this.width = width & ~1;
        this.height = height & ~1;
        this.fps = fps;
        this.bitrate = bitrate;
    }

    /** SurfaceTexture dondurur (AVM'ye vermek icin); basarisizsa null. */
    public SurfaceTexture start() {
        try {
            MediaFormat f = MediaFormat.createVideoFormat(MIME, width, height);
            f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            f.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
            f.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
            f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);

            codec = MediaCodec.createEncoderByType(MIME);
            codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            inputSurface = codec.createInputSurface();

            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            frameCount = 0;
            lastPts = 0;
            muxerOk = false;
            drainDone = false;
            stopCalled = false;
            published = false;
            partFile = new File(parent, file.getName() + ".part");
            if (partFile.exists()) partFile.delete();
            muxer = new MediaMuxer(partFile.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            codec.start();

            running = true;
            stopFlag = false;
            drain = new Thread(this::drainLoop, "sr-drain");
            drain.setDaemon(true);
            drain.start();

            bridge = new GlBridge(inputSurface, width, height);
            SurfaceTexture st = bridge.start();
            tex = st;
            bridge.enable();
            return st;
        } catch (Throwable t) {
            release();
            try {
                if (partFile != null) partFile.delete();
            } catch (Throwable ignored) {
            }
            return null;
        }
    }

    /** Ekransiz JPEG yakalama (gercek kare). */
    public boolean snapshot(File out, long timeoutMs) {
        return bridge != null && bridge.snapshot(out, timeoutMs);
    }

    private void drainLoop() {
        try {
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            while (running || !stopFlag) {
                int out = codec.dequeueOutputBuffer(info, 5000);
                if (out == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (stopFlag) break;
                    continue;
                } else if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = muxer.addTrack(codec.getOutputFormat());
                    muxer.start();
                    muxerStarted = true;
                } else if (out >= 0) {
                    ByteBuffer ob = codec.getOutputBuffer(out);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                        info.size = 0;
                    }
                    if (info.size > 0 && muxerStarted && ob != null) {
                        ob.position(info.offset);
                        ob.limit(info.offset + info.size);
                        if (info.presentationTimeUs <= lastPts) {
                            info.presentationTimeUs = lastPts + 1000;
                        }
                        lastPts = info.presentationTimeUs;
                        muxer.writeSampleData(track, ob, info);
                        frameCount++;
                    }
                    codec.releaseOutputBuffer(out, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
                }
            }
        } catch (Throwable ignored) {
        } finally {
            // drain thread (EOS veya hata ile) bitti: yalnizca bu gercekten
            // tamamlandiysa kayit yayinlanabilir.
            drainDone = true;
        }
    }

    /**
     * Kaydi durdurur (idempotent: ikinci cagri ayni sonucu dondurur).
     * true = tam ve okunabilir MP4 yayinlandi; false = yarim/bozuk kayit atildi.
     */
    public synchronized boolean stop() {
        if (stopCalled) return published;
        stopCalled = true;
        stopFlag = true;
        try {
            if (bridge != null) bridge.stop();
        } catch (Throwable ignored) {
        }
        try {
            if (codec != null) codec.signalEndOfInputStream();
        } catch (Throwable ignored) {
        }
        // Drain thread'in EOS'u isleyip son kareleri muxer'a yazmasini bekle.
        joinDrain(5000);
        if (drain != null && drain.isAlive()) {
            // Encoder takildi: kodu zorla durdurup drain'in cikmasini bekle.
            try {
                if (codec != null) codec.stop();
            } catch (Throwable ignored) {
            }
            joinDrain(1500);
        }
        running = false;
        boolean drainFinished = drainDone && (drain == null || !drain.isAlive());
        long frames = frameCount;
        release();
        // Yayinlama karari RecOutcome'da: stop tamam, drain tamam (zaman asimi yok),
        // muxer kapandi, kare/boyut yeterli VE dosya okunabilir MP4. .part asla
        // dogrudan yayinlanmaz; herhangi bir kosul saglanmazsa silinir.
        long len = 0;
        boolean mp4Ok = false;
        boolean muxOk = muxerOk;
        try {
            if (partFile != null && partFile.exists()) len = partFile.length();
            mp4Ok = RecOutcome.canPublish(true, muxOk, drainFinished, frames, len, true)
                    && Mp4Check.readable(partFile);
        } catch (Throwable ignored) {
            mp4Ok = false;
        }
        boolean ok = RecOutcome.canPublish(true, muxOk, drainFinished, frames, len, mp4Ok);
        try {
            if (partFile != null) {
                if (ok) {
                    if (file.exists()) file.delete();
                    boolean moved = partFile.renameTo(file);
                    if (!moved) {
                        java.io.FileInputStream in = new java.io.FileInputStream(partFile);
                        java.io.FileOutputStream out = new java.io.FileOutputStream(file);
                        try {
                            byte[] buf = new byte[16384];
                            int n;
                            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                        } finally {
                            try { in.close(); } catch (Throwable ignored) {}
                            try { out.close(); } catch (Throwable ignored) {}
                        }
                        moved = file.exists() && file.length() == len;
                        partFile.delete();
                    }
                    ok = moved && Mp4Check.readable(file);
                    if (!ok && file.exists()) file.delete();
                }
                if (!ok && partFile.exists()) partFile.delete();
            } else {
                ok = false;
            }
        } catch (Throwable ignored) {
            ok = false;
            try {
                if (file.exists()) file.delete();
            } catch (Throwable ignored2) {
            }
            try {
                if (partFile != null && partFile.exists()) partFile.delete();
            } catch (Throwable ignored2) {
            }
        }
        published = ok;
        drain = null;
        return ok;
    }

    private void joinDrain(long ms) {
        try {
            if (drain != null) drain.join(ms);
        } catch (InterruptedException ignored) {
        }
    }

    private void release() {
        running = false;
        try {
            if (inputSurface != null) inputSurface.release();
        } catch (Throwable ignored) {
        }
        inputSurface = null;
        try {
            if (codec != null) codec.stop();
        } catch (Throwable ignored) {
        }
        try {
            if (codec != null) codec.release();
        } catch (Throwable ignored) {
        }
        codec = null;
        try {
            if (muxer != null && muxerStarted) {
                muxer.stop();
                muxerOk = true;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (muxer != null) muxer.release();
        } catch (Throwable ignored) {
        }
        muxer = null;
        muxerStarted = false;
    }
}
