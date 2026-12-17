package io.burkay.kesif;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Log;

import org.tensorflow.lite.Interpreter;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * AI insan/arac filtresi.
 *
 * Olay fotosunu TFLite SSD MobileNet v1 (COCO, 300x300 uint8) modeliyle inceler;
 * kisi veya arac (bisiklet, motor, otobus, tren, kamyon, tekne dahil) bulunamazsa
 * bildirimin gonderilmesini bastirir. Model yuklenemezse ya da pref kapaliysa
 * her zaman "gonder" der (filtre asla guvenlik katmanini bozmaz).
 *
 * Kapatma: prefs "ayar" -> ai_filter=false (varsayilan acik).
 */
public class Ai {
    private static final String TAG = "AI";
    private static final int SIZE = 300;
    private static final int MAX_DET = 10;
    private static final float SCORE_MIN = 0.55f;

    // COCO labelmap sirasi (detect.tflite ile gelen labelmap.txt)
    private static final String[] LABELS = {
        "???", "person", "bicycle", "car", "motorcycle", "airplane", "bus", "train",
        "truck", "boat", "traffic light", "fire hydrant"
    };

    private static final Object LOCK = new Object();
    private static Interpreter interp;
    private static volatile boolean tried;

    /** AI filtresi acik mi? (default acik) */
    public static boolean enabled(Context c) {
        try {
            return c.getSharedPreferences("ayar", Context.MODE_PRIVATE).getBoolean("ai_filter", true);
        } catch (Throwable t) {
            return true;
        }
    }

    /** Modeli bir kez yukler; basarili true. */
    private static boolean ensure(Context c) {
        if (interp != null) return true;
        if (tried) return false;
        tried = true;
        try {
            File f = new File(c.getFilesDir(), "detect.tflite");
            if (!f.exists() || f.length() < 100000) {
                InputStream in = c.getAssets().open("detect.tflite");
                FileOutputStream out = new FileOutputStream(f);
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                in.close();
                out.close();
            }
            FileChannel ch = new FileInputStream(f).getChannel();
            MappedByteBuffer mb = ch.map(FileChannel.MapMode.READ_ONLY, 0, ch.size());
            ch.close();
            Interpreter.Options opt = new Interpreter.Options();
            opt.setNumThreads(2);
            interp = new Interpreter(mb, opt);
            Log.i(TAG, "model yuklendi " + f.length() + " bayt");
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "model yuklenemedi: " + t);
            interp = null;
            return false;
        }
    }

    /**
     * Foto icinde hedef (insan/arac) var mi?
     * Donus: null = model yok/hata (filtre uygulanamaz), "" = hedef yok, aksi halde
     * "person 0.87" gibi en iyi hedef + skor.
     */
    public static String verdict(Context c, File jpg) {
        if (jpg == null || !jpg.exists() || jpg.length() < 2000) return null;
        Bitmap src = BitmapFactory.decodeFile(jpg.getAbsolutePath());
        if (src == null) return null;
        try {
            return best(c, src);
        } finally {
            src.recycle();
        }
    }

    /** true: bildirim gitsin (hedef var ya da AI kapali/model yok). */
    public static boolean allow(Context c, File jpg) {
        if (!enabled(c)) return true;
        String v = verdict(c, jpg);
        if (v == null) return true;
        return !v.isEmpty();
    }

    /** Bitmap uzerinde en iyi hedef sinif; null model yok/hata, "" hedef yok. */
    private static String best(Context c, Bitmap src) {
        synchronized (LOCK) {
            if (!ensure(c)) return null;
            try {
                Bitmap bmp = Bitmap.createScaledBitmap(src, SIZE, SIZE, true);
                int[] px = new int[SIZE * SIZE];
                bmp.getPixels(px, 0, SIZE, 0, 0, SIZE, SIZE);
                if (bmp != src) bmp.recycle();
                ByteBuffer in = ByteBuffer.allocateDirect(SIZE * SIZE * 3);
                for (int p : px) {
                    in.put((byte) ((p >> 16) & 255));
                    in.put((byte) ((p >> 8) & 255));
                    in.put((byte) (p & 255));
                }
                in.rewind();

                float[][][] loc = new float[1][MAX_DET][4];
                float[][] cls = new float[1][MAX_DET];
                float[][] sc = new float[1][MAX_DET];
                float[] num = new float[1];
                Map<Integer, Object> outs = new HashMap<>();
                outs.put(0, loc);
                outs.put(1, cls);
                outs.put(2, sc);
                outs.put(3, num);
                interp.runForMultipleInputsOutputs(new Object[]{in}, outs);

                int n = Math.min(MAX_DET, (int) num[0]);
                float top = 0f;
                int topId = -1;
                for (int i = 0; i < n; i++) {
                    int id = (int) cls[0][i];
                    if (id > 0 && id < LABELS.length && isTarget(id) && sc[0][i] > top) {
                        top = sc[0][i];
                        topId = id;
                    }
                }
                if (topId < 0 || top < SCORE_MIN) return "";
                return String.format(Locale.US, "%s %.2f", LABELS[topId], top);
            } catch (Throwable t) {
                Log.w(TAG, "cikarim hatasi: " + t);
                return null;
            }
        }
    }

    private static boolean isTarget(int id) {
        switch (id) {
            case 1:  // person
            case 2:  // bicycle
            case 3:  // car
            case 4:  // motorcycle
            case 6:  // bus
            case 7:  // train
            case 8:  // truck
            case 9:  // boat
                return true;
            default:
                return false;
        }
    }
}
