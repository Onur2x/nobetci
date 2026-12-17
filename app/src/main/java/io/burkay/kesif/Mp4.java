package io.burkay.kesif;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import java.io.File;
import java.nio.ByteBuffer;

/**
 * MP4 kesme (re-encode YOK, ornek kopyalama): hareket olayinin oldugu
 * segmentin ilgili araligini hizlica ayiklamak icin.
 */
public final class Mp4 {

    private Mp4() {
    }

    /**
     * src'nin [fromMs, toMs] araligini dst'ye yazar (keyframe'e hizalanir).
     * Basariya doner; dst kucuk/hataliysa false.
     */
    public static boolean clip(File src, File dst, long fromMs, long toMs) {
        if (src == null || dst == null || !src.exists()) return false;
        MediaExtractor ex = new MediaExtractor();
        MediaMuxer mux = null;
        boolean started = false;
        try {
            ex.setDataSource(src.getAbsolutePath());
            int track = -1;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("video/")) {
                    track = i;
                    break;
                }
            }
            if (track < 0) return false;
            ex.selectTrack(track);
            long fromUs = Math.max(0, fromMs) * 1000;
            long toUs = Math.max(fromMs, toMs) * 1000;
            if (fromUs > 0) ex.seekTo(fromUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC);
            mux = new MediaMuxer(dst.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int mt = mux.addTrack(ex.getTrackFormat(track));
            mux.start();
            started = true;
            ByteBuffer buf = ByteBuffer.allocateDirect(1024 * 1024);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long baseUs = -1;
            long cap = 16L * 1024 * 1024; // guvenlik siniri
            while (true) {
                int n = ex.readSampleData(buf, 0);
                if (n < 0) break;
                long t = ex.getSampleTime();
                if (t > toUs) break;
                if (baseUs < 0) baseUs = Math.max(0, t);
                info.offset = 0;
                info.size = n;
                info.presentationTimeUs = Math.max(0, t - baseUs);
                info.flags = ex.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC;
                mux.writeSampleData(mt, buf, info);
                if (dst.length() > cap) break;
                ex.advance();
            }
            return dst.exists() && dst.length() > 32 * 1024;
        } catch (Throwable t) {
            return false;
        } finally {
            try {
                if (mux != null && started) mux.stop();
            } catch (Throwable ignored) {
            }
            try {
                if (mux != null) mux.release();
            } catch (Throwable ignored) {
            }
            try {
                ex.release();
            } catch (Throwable ignored) {
            }
        }
    }
}
