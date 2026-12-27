package io.burkay.kesif.daemon;

/**
 * BYDMate NvFrame'in saf Java karsiligi: AVMCamera surround (pano) karesi
 * 4 yatay tile'dan olusan bir NV21 strip'tir (ornek 5120x960). 2x2 grid'e
 * cevrilir (2560x1920) ve JPEG'e bu grid'den basılır; hareket algilama icin
 * ayni grid'den kucuk parlaklik (luma) indisi cikarilir.
 */
public final class NvFrame {

    public static final int STRIP_TILES = 4;
    public static final int GRID_COLUMNS = 2;

    private NvFrame() {
    }

    public static int nv21Size(int w, int h) {
        return w > 0 && h > 0 ? w * h * 3 / 2 : 0;
    }

    /** Gecerli surround strip mi? 4 esit tile, her tile 4:3 ve cift genislik. */
    public static boolean isSurroundStrip(int w, int h) {
        if (w <= 0 || h <= 0) return false;
        if (w % STRIP_TILES != 0 || h % 2 != 0) return false;
        int tileW = w / STRIP_TILES;
        return tileW % 2 == 0 && tileW * 3 == h * 4;
    }

    public static int gridWidth(int stripW) {
        return stripW / STRIP_TILES * GRID_COLUMNS;
    }

    public static int gridHeight(int stripH) {
        return stripH * 2;
    }

    /** Strip NV21 -> 2x2 grid NV21 (Y ve VU duzlemleri tile sirayla kopyalanir). */
    public static byte[] stripToGrid(byte[] nv21, int w, int h) {
        int tileW = w / STRIP_TILES;
        int outW = tileW * GRID_COLUMNS;
        int outH = h * 2;
        byte[] out = new byte[nv21Size(outW, outH)];
        int uvRows = h / 2;
        int srcUvBase = w * h;
        int dstUvBase = outW * outH;
        for (int tile = 0; tile < STRIP_TILES; tile++) {
            int row = tile / GRID_COLUMNS;
            int col = tile % GRID_COLUMNS;
            int srcTileX = tile * tileW;
            int dstTileX = col * tileW;
            // Y duzlemi
            for (int y = 0; y < h; y++) {
                int src = y * w + srcTileX;
                int dst = (row * h + y) * outW + dstTileX;
                System.arraycopy(nv21, src, out, dst, tileW);
            }
            // VU duzlemi (her satir tileW byte; tileW cift oldugu icin cift hizali)
            for (int y = 0; y < uvRows; y++) {
                int src = srcUvBase + y * w + srcTileX;
                int dst = dstUvBase + (row * uvRows + y) * outW + dstTileX;
                System.arraycopy(nv21, src, out, dst, tileW);
            }
        }
        return out;
    }

    /**
     * Grid NV21'in Y duzleminden tw x th parlaklik indisi (ortalama luma 0..255).
     * Hareket algilamada Bitmap olusturmadan karsilastirma icin kullanilir.
     */
    public static int[] lumaThumbGrid(byte[] grid, int w, int h, int tw, int th) {
        int[] out = new int[tw * th];
        if (grid == null || w <= 0 || h <= 0 || tw <= 0 || th <= 0) return out;
        for (int ty = 0; ty < th; ty++) {
            int y0 = ty * h / th;
            int y1 = Math.max(y0 + 1, (ty + 1) * h / th);
            for (int tx = 0; tx < tw; tx++) {
                int x0 = tx * w / tw;
                int x1 = Math.max(x0 + 1, (tx + 1) * w / tw);
                long sum = 0;
                int n = 0;
                for (int y = y0; y < y1; y += 2) {
                    int row = y * w;
                    for (int x = x0; x < x1; x += 2) {
                        sum += grid[row + x] & 0xFF;
                        n++;
                    }
                }
                out[ty * tw + tx] = n == 0 ? 0 : (int) (sum / n);
            }
        }
        return out;
    }

    /**
     * Strip NV21'den dogrudan 2x2 grid duzenine gore tw x th luma indisi
     * (grid byte dizisi olusturmadan). Hareket algilama bunu kullanir.
     */
    public static int[] lumaThumbStrip(byte[] nv21, int w, int h, int tw, int th) {
        int[] out = new int[tw * th];
        if (nv21 == null || !isSurroundStrip(w, h) || tw <= 0 || th <= 0) return out;
        int tileW = w / STRIP_TILES;
        int outW = tileW * GRID_COLUMNS;
        int outH = h * 2;
        int xStep = Math.max(1, outW / (tw * 8));
        int yStep = Math.max(1, outH / (th * 8));
        for (int ty = 0; ty < th; ty++) {
            int gy0 = ty * outH / th;
            int gy1 = Math.max(gy0 + 1, (ty + 1) * outH / th);
            for (int tx = 0; tx < tw; tx++) {
                int gx0 = tx * outW / tw;
                int gx1 = Math.max(gx0 + 1, (tx + 1) * outW / tw);
                long sum = 0;
                int n = 0;
                for (int gy = gy0; gy < gy1; gy += yStep) {
                    int tileRow = gy / h;
                    int sy = gy % h;
                    int rowBase = sy * w;
                    for (int gx = gx0; gx < gx1; gx += xStep) {
                        int tileCol = gx / tileW;
                        int lx = gx % tileW;
                        int tile = tileRow * GRID_COLUMNS + tileCol;
                        sum += nv21[rowBase + tile * tileW + lx] & 0xFF;
                        n++;
                    }
                }
                out[ty * tw + tx] = n == 0 ? 0 : (int) (sum / n);
            }
        }
        return out;
    }
}
