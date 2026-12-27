package io.burkay.kesif.daemon;

/**
 * Hareket algilama (Nobetci Motion.java'nin saf Java, Bitmap'siz karsiligi):
 *  - 3x3 bolge maskesi (zoneMask, 511 = tumu acik)
 *  - gece faktoru: karanlik karede esik 1.0..1.7 carpani
 *  - esik: sens 0..100 -> 0.16 - sens/100*0.12
 *  - tetikleme sonrasi bekleme (cooldown, varsayilan 60 sn) yanlis alarmi azaltir
 * Girdi: lumaThumb (0..255) dizisi. Cikti: skor, esik, tetik karari.
 */
public final class MotionDetector {

    public static final class Result {
        public final boolean first;
        public final boolean trigger;
        public final double score;
        public final double threshold;
        public final double luma;
        public final double nightFactor;

        Result(boolean first, boolean trigger, double score, double threshold,
               double luma, double nightFactor) {
            this.first = first;
            this.trigger = trigger;
            this.score = score;
            this.threshold = threshold;
            this.luma = luma;
            this.nightFactor = nightFactor;
        }

        public String reason() {
            return "skor=" + String.format(java.util.Locale.US, "%.3f", score)
                    + "/esik=" + String.format(java.util.Locale.US, "%.3f", threshold)
                    + (nightFactor > 1.05 ? " gece" : "")
                    + (first ? " ilk-kare" : "")
                    + (trigger ? " TETIK" : "");
        }
    }

    private int[] prev;
    private int prevW;
    private int prevH;
    private long lastTriggerMs;

    public static int zoneOf(int x, int y, int w, int h) {
        int zx = w <= 0 ? 0 : Math.min(2, (x * 3) / w);
        int zy = h <= 0 ? 0 : Math.min(2, (y * 3) / h);
        return zy * 3 + zx;
    }

    public static double meanLuma(int[] thumb) {
        if (thumb == null || thumb.length == 0) return 255.0;
        long sum = 0;
        for (int v : thumb) sum += v;
        return sum / (double) thumb.length;
    }

    public static double nightFactor(double luma) {
        if (luma >= 60) return 1.0;
        if (luma <= 20) return 1.7;
        return 1.7 - (luma - 20) * (0.7 / 40.0);
    }

    /** Bolge maskeli ortalama mutlak fark (0..1). */
    public static double diffZoned(int[] a, int[] b, int w, int h, int mask) {
        if (a == null || b == null || a.length != b.length || w <= 0 || h <= 0) return 0;
        long sum = 0;
        long count = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if (mask != 511 && ((mask >> zoneOf(x, y, w, h)) & 1) == 0) continue;
                int i = y * w + x;
                if (i >= a.length) break;
                sum += Math.abs(a[i] - b[i]);
                count++;
            }
        }
        return count == 0 ? 0 : (sum / (double) count) / 255.0;
    }

    /** Yeni kareyi degerlendir; ilk kare yalnizca referans olur. */
    public Result evaluate(int[] thumb, int w, int h, long nowMs, DaemonConfig cfg) {
        double luma = meanLuma(thumb);
        double nf = cfg.nightAdapt ? nightFactor(luma) : 1.0;
        double th = cfg.motionThreshold() * nf;
        boolean first = prev == null || prevW != w || prevH != h;
        if (first) {
            prev = thumb == null ? null : thumb.clone();
            prevW = w;
            prevH = h;
            return new Result(true, false, 0.0, th, luma, nf);
        }
        double d = diffZoned(prev, thumb, w, h, cfg.zoneMask);
        prev = thumb == null ? null : thumb.clone();
        boolean trig = d > th && nowMs - lastTriggerMs >= cfg.motionCooldownMs;
        if (trig) lastTriggerMs = nowMs;
        return new Result(false, trig, d, th, luma, nf);
    }

    public void reset() {
        prev = null;
        prevW = 0;
        prevH = 0;
        lastTriggerMs = 0L;
    }

    public long lastTriggerMs() {
        return lastTriggerMs;
    }
}
