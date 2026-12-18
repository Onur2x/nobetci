package io.burkay.kesif;

import android.graphics.Bitmap;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import java.io.File;
import java.nio.ByteBuffer;

/** TextureView karelerini H.264 MP4'e yazar (yazilim yolu, ByteBuffer input). */
public final class VideoRecorder {

    private static final String MIME = MediaFormat.MIMETYPE_VIDEO_AVC;
    private final int width;
    private final int height;
    private final int fps;
    private final int bitrate;

    private MediaCodec codec;
    private MediaMuxer muxer;
    private int track = -1;
    private boolean muxerStarted = false;
    private boolean closed = false;
    private long frames = 0;
    private byte[] yuvBuf;
    private int[] argbBuf;
    private boolean planar = false;
    private File outFile;
    private File partFile;
    private boolean muxerOk = false;
    private boolean published = false;

    public VideoRecorder(File outFile, int width, int height, int fps, int bitrate) {
        this.outFile = outFile;
        this.width = width & ~1;
        this.height = height & ~1;
        this.fps = fps;
        this.bitrate = bitrate;
        this.yuvBuf = new byte[this.width * this.height * 3 / 2];
        this.argbBuf = new int[this.width * this.height];
    }

    public boolean start() {
        int[] formats = {
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
        };
        for (int fmt : formats) {
            try {
                MediaFormat f = MediaFormat.createVideoFormat(MIME, width, height);
                f.setInteger(MediaFormat.KEY_COLOR_FORMAT, fmt);
                f.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
                f.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
                f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
                MediaCodec c = MediaCodec.createEncoderByType(MIME);
                c.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                File parent = outFile.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                partFile = new File(parent, outFile.getName() + ".part");
                if (partFile.exists()) partFile.delete();
                muxerOk = false;
                published = false;
                frames = 0;
                MediaMuxer m = new MediaMuxer(partFile.getAbsolutePath(),
                        MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
                c.start();
                codec = c;
                muxer = m;
                planar = (fmt == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar);
                return true;
            } catch (Throwable ignored) {
                release();
            }
        }
        // Tum formatlar basarisizsa bos dosya birakma
        try {
            outFile.delete();
        } catch (Throwable ignored) {
        }
        return false;
    }

    public synchronized void addFrame(Bitmap bmp) {
        if (codec == null || closed) return;
        try {
            Bitmap src = bmp;
            if (src.getWidth() != width || src.getHeight() != height) {
                src = Bitmap.createScaledBitmap(bmp, width, height, true);
            }
            argbToYuv(src, yuvBuf, width, height, planar);

            int inIndex = codec.dequeueInputBuffer(6000);
            if (inIndex >= 0) {
                ByteBuffer ib = codec.getInputBuffer(inIndex);
                ib.clear();
                ib.put(yuvBuf);
                long pts = frames * 1_000_000L / fps;
                codec.queueInputBuffer(inIndex, 0, yuvBuf.length, pts, 0);
                frames++;
            }
            drain(false);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Kaydi durdurur (idempotent: ikinci cagri ayni sonucu dondurur).
     * true = tam ve okunabilir MP4 yayinlandi; false = yarim/bozuk kayit atildi.
     */
    public synchronized boolean stop() {
        if (closed) return published;
        closed = true;
        boolean eos = false;
        try {
            if (codec != null) {
                int inIndex = codec.dequeueInputBuffer(10000);
                if (inIndex >= 0) {
                    long pts = frames * 1_000_000L / fps;
                    codec.queueInputBuffer(inIndex, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                    eos = drain(true);
                }
            }
        } catch (Throwable ignored) {
        }
        long written = frames;
        release();
        long len = 0;
        boolean mp4Ok = false;
        try {
            if (partFile != null && partFile.exists()) len = partFile.length();
            mp4Ok = RecOutcome.canPublish(true, muxerOk, eos, written, len, true)
                    && Mp4Check.readable(partFile);
        } catch (Throwable ignored) {
            mp4Ok = false;
        }
        boolean ok = RecOutcome.canPublish(true, muxerOk, eos, written, len, mp4Ok);
        try {
            if (partFile != null) {
                if (ok) {
                    if (outFile.exists()) outFile.delete();
                    boolean moved = partFile.renameTo(outFile);
                    if (!moved) {
                        java.io.FileInputStream in = new java.io.FileInputStream(partFile);
                        java.io.FileOutputStream out = new java.io.FileOutputStream(outFile);
                        try {
                            byte[] buf = new byte[16384];
                            int n;
                            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                        } finally {
                            try { in.close(); } catch (Throwable ignored) {}
                            try { out.close(); } catch (Throwable ignored) {}
                        }
                        moved = outFile.exists() && outFile.length() == len;
                        partFile.delete();
                    }
                    ok = moved && Mp4Check.readable(outFile);
                    if (!ok && outFile.exists()) outFile.delete();
                }
                if (!ok && partFile.exists()) partFile.delete();
            } else {
                ok = false;
            }
        } catch (Throwable ignored) {
            ok = false;
            try {
                if (outFile.exists()) outFile.delete();
            } catch (Throwable ignored2) {
            }
            try {
                if (partFile != null && partFile.exists()) partFile.delete();
            } catch (Throwable ignored2) {
            }
        }
        if (!ok) {
            // hic kare yazilmadiysa veya yarim kaldiysa bos/bozuk dosya birikmesin
            try {
                outFile.delete();
            } catch (Throwable ignored) {
            }
        }
        published = ok;
        return ok;
    }

    public boolean published() {
        return published;
    }

    /** end=true: EOS'a kadar bosaltir; EOS gorulurse true, zaman asimi/hata ise false. */
    private boolean drain(boolean end) {
        try {
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            int tries = 0;
            while (true) {
                int outIndex = codec.dequeueOutputBuffer(info, end ? 10000 : 0);
                if (outIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (!end) return true;
                    // EOS takilirsa sonsuza kadar donme; yarim kayit yayinlanmaz.
                    if (++tries > 20) return false;
                } else if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = muxer.addTrack(codec.getOutputFormat());
                    muxer.start();
                    muxerStarted = true;
                } else if (outIndex >= 0) {
                    ByteBuffer ob = codec.getOutputBuffer(outIndex);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                        info.size = 0;
                    }
                    if (info.size > 0 && muxerStarted) {
                        ob.position(info.offset);
                        ob.limit(info.offset + info.size);
                        muxer.writeSampleData(track, ob, info);
                    }
                    codec.releaseOutputBuffer(outIndex, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return true;
                }
            }
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void release() {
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

    public long frameCount() {
        return frames;
    }

    private void argbToYuv(Bitmap bmp, byte[] out, int w, int h, boolean planar) {
        int[] argb = argbBuf;
        bmp.getPixels(argb, 0, w, 0, 0, w, h);
        int ySize = w * h;
        int cSize = ySize / 4;
        int uOff = ySize;
        int vOff = planar ? ySize + cSize : ySize;
        for (int j = 0; j < h; j++) {
            for (int i = 0; i < w; i++) {
                int c = argb[j * w + i];
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                int y = ((66 * r + 129 * g + 25 * b + 128) >> 8) + 16;
                out[j * w + i] = (byte) clamp(y);
                if ((j & 1) == 0 && (i & 1) == 0) {
                    int u = ((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128;
                    int v = ((112 * r - 94 * g - 18 * b + 128) >> 8) + 128;
                    int idx = (j / 2) * (w / 2) + (i / 2);
                    if (planar) {
                        out[uOff + idx] = (byte) clamp(u);
                        out[vOff + idx] = (byte) clamp(v);
                    } else {
                        out[uOff + idx * 2] = (byte) clamp(u);
                        out[uOff + idx * 2 + 1] = (byte) clamp(v);
                    }
                }
            }
        }
    }

    private static int clamp(int v) {
        return v < 0 ? 0 : (v > 255 ? 255 : v);
    }
}
