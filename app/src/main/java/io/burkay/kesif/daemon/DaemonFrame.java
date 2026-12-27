package io.burkay.kesif.daemon;

/** Daemon kamera karesi: JPEG + luma indisi + olcumler. */
public final class DaemonFrame {
    public final byte[] jpeg;
    public final int jpegW;
    public final int jpegH;
    public final int[] luma;
    public final int lw;
    public final int lh;
    public final long captureMs;
    public final String note;

    public DaemonFrame(byte[] jpeg, int jpegW, int jpegH, int[] luma, int lw, int lh,
                       long captureMs, String note) {
        this.jpeg = jpeg;
        this.jpegW = jpegW;
        this.jpegH = jpegH;
        this.luma = luma;
        this.lw = lw;
        this.lh = lh;
        this.captureMs = captureMs;
        this.note = note == null ? "" : note;
    }

    public int bytes() {
        return jpeg == null ? 0 : jpeg.length;
    }
}
