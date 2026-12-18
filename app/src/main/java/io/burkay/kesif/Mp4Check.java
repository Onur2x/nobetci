package io.burkay.kesif;

import android.media.MediaExtractor;

import java.io.File;
import java.nio.ByteBuffer;

/** MP4 dosyasinin gercekten okunabilir (en az bir medya izi ve ornek) oldugunu dogrular. */
public final class Mp4Check {

    private Mp4Check() {
    }

    public static boolean readable(File f) {
        if (f == null || !f.exists() || f.length() <= RecOutcome.MIN_BYTES) return false;
        MediaExtractor ex = new MediaExtractor();
        try {
            ex.setDataSource(f.getAbsolutePath());
            int tracks = ex.getTrackCount();
            if (tracks <= 0) return false;
            ByteBuffer buf = ByteBuffer.allocate(64 * 1024);
            for (int i = 0; i < tracks; i++) {
                ex.selectTrack(i);
                ex.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC);
                int n = ex.readSampleData(buf, 0);
                if (n > 0) return true;
            }
            return false;
        } catch (Throwable t) {
            return false;
        } finally {
            try {
                ex.release();
            } catch (Throwable ignored) {
            }
        }
    }
}
