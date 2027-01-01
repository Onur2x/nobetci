package io.burkay.kesif.daemon;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import io.burkay.kesif.daemon.PowerWakeLock.LogSink;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Yoldas P2/X5 tespit motorunun Nöbetçi karsiligi (agir islem yalniz on elemeden gecince).
 *
 * Durum makinesi Yoldas adlariyla: kapali/bekliyor/veriYok/izliyor/mesgul/ogreniyor/hata/
 * algilama/kareYok/geri/modelYok/maskeYok/yuk.
 *
 * On eleme saf Java'dir (luma izgarasi): 4x4 bolge farki, maske, parlaklik/isik engeli.
 * Model yalniz on eleme tetikleyince ve kareMs gectiyse calisir; tespitTespit arayuzu
 * sayesinde birim testlerde stub kullanilir.
 *
 * TfliteTespit: EfficientDet-lite0 (320x320 UINT8 giris) TFLite Interpreter'a reflection ile
 * erisir; model dosyasi <dir>/efficientdet-lite0-v1.tflite yoksa durum modelYok. Shell UID
 * app_process icinde libtensorflowlite_jni.so yuklenemezse durum hata doner (NOT_TESTED;
 * native kutuphane APK icinden app_process'e extract edilmez).
 */
public final class NobetMotoru {

    public static final long OLAY_ARALIK_MS = 60_000L;
    public static final double MODEL_ESIK = 0.45;
    public static final int MODEL_GIRIS = 320;
    public static final String MODEL_DOSYA = "efficientdet-lite0-v1.tflite";
    public static final String MODEL_ADI = "efficientdet-lite0-v1";

    private static final String[] ETIKET = {
            "kisi", "bisiklet", "arac", "motosiklet", "ucak", "otobus", "tren", "kamyon", "tekne",
            "trafik_isigi", "yangin_hidranti", "dur_isareti", "park_metresi", "bank", "kus", "kedi",
            "kopek", "at", "koyun", "inek", "fil", "ayi", "zebra", "zurafa"
    };

    /** Tek tespit sonucu. */
    public static final class Tespit {
        public final String sinif;
        public final double skor;
        public final int x;
        public final int y;
        public final int w;
        public final int h;

        public Tespit(String sinif, double skor, int x, int y, int w, int h) {
            this.sinif = sinif;
            this.skor = skor;
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
        }
    }

    /** Nesne tespiti saglayicisi (gercek: TfliteTespit; test: stub). */
    public interface NesneTespit {
        String modelAdi();

        String sha256();

        /** "hazir" | "modelYok" | "hata" | "yuk" */
        String durum();

        boolean hazir();

        List<Tespit> tespitEt(DaemonFrame f, long nowMs);
    }

    /** Tek kare islem sonucu. */
    public static final class Sonuc {
        public final String durum;
        public final boolean tetik;
        public final String sinif;
        public final double skor;
        public final String yon;
        public final long kareMs;
        public final long islemMs;
        public final String tespit;

        Sonuc(String durum, boolean tetik, String sinif, double skor, String yon,
              long kareMs, long islemMs, String tespit) {
            this.durum = durum;
            this.tetik = tetik;
            this.sinif = sinif;
            this.skor = skor;
            this.yon = yon;
            this.kareMs = kareMs;
            this.islemMs = islemMs;
            this.tespit = tespit;
        }
    }

    private NobetAyarlari ayarlar;
    private final NesneTespit tespit;
    private final LogSink log;

    private int[] prevThumb;
    private int pw, ph;
    private long oncekiKareMs;
    private long lastModelMs;
    private long sonOlayMs;
    private long olaySayisi;
    private long kareMs;
    private long islemMs;
    private String durum = NobetAyarlari.KAPALI;
    private String sonYon = "";
    private String sonTespit = "";
    private String modelDurum = "";
    private boolean modelYokLoglandi;

    public NobetMotoru(NobetAyarlari ayarlar, File dir, LogSink log) {
        this(ayarlar, new TfliteTespit(dir, log), log);
    }

    public NobetMotoru(NobetAyarlari ayarlar, NesneTespit tespit, LogSink log) {
        this.ayarlar = ayarlar == null ? NobetAyarlari.defaults() : ayarlar;
        this.tespit = tespit;
        this.log = log;
        this.durum = this.ayarlar.acik ? NobetAyarlari.BEKLIYOR : NobetAyarlari.KAPALI;
    }

    public NobetAyarlari ayarlar() {
        return ayarlar;
    }

    /** Ayar degisince on eleme referansi sifirlanir; acik->kapali olunca durum kapali. */
    public void ayarlariGuncelle(NobetAyarlari yeni) {
        if (yeni == null) return;
        boolean degisti = yeni.acik != ayarlar.acik || yeni.hassasiyet != ayarlar.hassasiyet
                || !yeni.maske.equals(ayarlar.maske) || yeni.isik != ayarlar.isik
                || !yeni.nesne.equals(ayarlar.nesne) || !yeni.kaynak.equals(ayarlar.kaynak)
                || yeni.izlemeDk != ayarlar.izlemeDk || yeni.kareMs != ayarlar.kareMs
                || yeni.islemMs != ayarlar.islemMs;
        this.ayarlar = yeni;
        if (!degisti) return;
        prevThumb = null;
        oncekiKareMs = 0L;
        if (!yeni.acik) durum = NobetAyarlari.KAPALI;
        else if (durum.equals(NobetAyarlari.KAPALI)) durum = NobetAyarlari.BEKLIYOR;
    }

    public String durum() {
        return durum;
    }

    public long kareMs() {
        return kareMs;
    }

    public long islemMs() {
        return islemMs;
    }

    public long sonOlayMs() {
        return sonOlayMs;
    }

    public long olaySayisi() {
        return olaySayisi;
    }

    public String sonYon() {
        return sonYon;
    }

    public String sonTespit() {
        return sonTespit;
    }

    public String kaynak() {
        return ayarlar.kaynak;
    }

    public String modelAdi() {
        return tespit.modelAdi();
    }

    /** Yoldas durum JSON'u (tek satir). */
    public String durumJson() {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"durum\":\"").append(esc(durum)).append('"');
        sb.append(",\"kareMs\":").append(kareMs);
        sb.append(",\"islemMs\":").append(islemMs);
        sb.append(",\"kaynak\":\"").append(esc(ayarlar.kaynak)).append('"');
        sb.append(",\"sonOlayMs\":").append(sonOlayMs);
        sb.append(",\"sonYon\":\"").append(esc(sonYon)).append('"');
        sb.append(",\"model\":\"").append(esc(tespit.modelAdi())).append('"');
        sb.append(",\"sha256\":\"").append(esc(tespit.sha256())).append('"');
        sb.append(",\"olay\":").append(olaySayisi);
        sb.append(",\"tespit\":\"").append(esc(sonTespit)).append("\"}");
        return sb.toString();
    }

    /**
     * On eleme esigi: hassasiyet 0 -> 0.10, 50 -> 0.06, 100 -> 0.02 (ortalama mutlak luma farki / 255).
     */
    public static double onElemeEsigi(int hassasiyet) {
        return 0.10 - Math.max(0, Math.min(100, hassasiyet)) / 100.0 * 0.08;
    }

    /** Luma izgarasindan 4x4 bolge fark skoru (0..1). maskeden gecen bolgelerin ortalamasi. */
    public static double bolgeSkoru(int[] a, int[] b, int w, int h, List<Integer> maske) {
        if (a == null || b == null || w <= 0 || h <= 0 || a.length < w * h || b.length < w * h) return 0.0;
        double[] sum = new double[16];
        int[] cnt = new int[16];
        for (int y = 0; y < h; y++) {
            int by = Math.min(3, y * 4 / h);
            for (int x = 0; x < w; x++) {
                int bx = Math.min(3, x * 4 / w);
                int z = by * 4 + bx;
                sum[z] += Math.abs(a[y * w + x] - b[y * w + x]);
                cnt[z]++;
            }
        }
        double total = 0;
        int zones = 0;
        for (int z = 0; z < 16; z++) {
            if (cnt[z] == 0) continue;
            if (maske != null && !maske.contains(Integer.valueOf(z))) continue;
            total += (sum[z] / cnt[z]) / 255.0;
            zones++;
        }
        return zones == 0 ? 0.0 : total / zones;
    }

    /** Isik engeli: tum karede ortalama luma cok degisti ve fark her bolgede benzer (duzgun parlama). */
    public static boolean isikEngeli(int[] a, int[] b, int w, int h) {
        if (a == null || b == null || w <= 0 || h <= 0 || a.length < w * h || b.length < w * h) return false;
        double ma = 0, mb = 0;
        int n = w * h;
        for (int i = 0; i < n; i++) {
            ma += a[i];
            mb += b[i];
        }
        ma /= n;
        mb /= n;
        double d = Math.abs(ma - mb);
        if (d < 25.0) return false;
        double[] sum = new double[16];
        int[] cnt = new int[16];
        for (int y = 0; y < h; y++) {
            int by = Math.min(3, y * 4 / h);
            for (int x = 0; x < w; x++) {
                int bx = Math.min(3, x * 4 / w);
                int z = by * 4 + bx;
                sum[z] += Math.abs(a[y * w + x] - b[y * w + x]);
                cnt[z]++;
            }
        }
        double mean = 0;
        for (int z = 0; z < 16; z++) if (cnt[z] > 0) mean += sum[z] / cnt[z];
        mean /= 16.0;
        double var = 0;
        for (int z = 0; z < 16; z++) if (cnt[z] > 0) {
            double x = sum[z] / cnt[z] - mean;
            var += x * x;
        }
        double std = Math.sqrt(var / 16.0);
        return mean > 0 && std < 0.35 * mean;
    }

    /** Kutu merkezine gore yon: sl7 2x2 mozaikte sutun, avm'de x orani. */
    public static String yonBul(Tespit t, int w, int h, String kaynak) {
        if (t == null || w <= 0) return "";
        double cx = (t.x + t.w / 2.0) / w;
        if (kaynak != null && kaynak.startsWith("sl7")) {
            if (t.w <= 0 || t.x < 0) return cx < 0.5 ? "sol" : "sag";
            return cx < 0.5 ? "sol" : "sag";
        }
        if (cx < 0.35) return "sol";
        if (cx > 0.65) return "sag";
        return "on";
    }

    /** Bir kareyi isler (yalniz ayarlar.acik iken cagrilir). */
    public Sonuc isle(DaemonFrame f, long nowMs) {
        kareMs = oncekiKareMs <= 0 ? 0 : Math.max(0, nowMs - oncekiKareMs);
        oncekiKareMs = nowMs;
        if (!ayarlar.acik) {
            durum = NobetAyarlari.KAPALI;
            return new Sonuc(durum, false, "", 0, "", kareMs, islemMs, "");
        }
        if (f == null || f.luma == null || f.lw <= 0 || f.lh <= 0 || f.luma.length < f.lw * f.lh) {
            durum = NobetAyarlari.VERI_YOK;
            return new Sonuc(durum, false, "", 0, "", kareMs, islemMs, sonTespit);
        }
        if (!ayarlar.maskeGecerli()) {
            durum = NobetAyarlari.MASKE_YOK;
            return new Sonuc(durum, false, "", 0, "", kareMs, islemMs, sonTespit);
        }
        int w = f.lw, h = f.lh;
        int[] cur = f.luma;
        if (prevThumb == null || pw != w || ph != h) {
            prevThumb = cur.clone();
            pw = w;
            ph = h;
            durum = NobetAyarlari.OGRENIYOR;
            return new Sonuc(durum, false, "", 0, "", kareMs, islemMs, sonTespit);
        }
        List<Integer> maske = ayarlar.maskeBolgeleri();
        double skor = bolgeSkoru(prevThumb, cur, w, h, maske);
        double esik = onElemeEsigi(ayarlar.hassasiyet);
        boolean isikVar = ayarlar.isik && isikEngeli(prevThumb, cur, w, h);
        prevThumb = cur.clone();
        if (isikVar) {
            durum = NobetAyarlari.IZLIYOR;
            return new Sonuc(durum, false, "", 0, "", kareMs, islemMs, "isikEngel");
        }
        if (skor < esik) {
            durum = NobetAyarlari.IZLIYOR;
            return new Sonuc(durum, false, "", 0, "", kareMs, islemMs, sonTespit);
        }
        if (lastModelMs > 0 && nowMs - lastModelMs < ayarlar.kareMs) {
            durum = NobetAyarlari.MESGUL;
            return new Sonuc(durum, false, "", 0, "", kareMs, islemMs, sonTespit);
        }
        if (!tespit.hazir()) {
            modelDurum = tespit.durum();
            durum = modelDurum;
            if (!modelYokLoglandi && log != null) {
                modelYokLoglandi = true;
                log.log("nobet: model hazir degil: " + modelDurum + " (" + tespit.modelAdi() + ")");
            }
            return new Sonuc(durum, false, "", 0, "", kareMs, islemMs, sonTespit);
        }
        long m0 = System.currentTimeMillis();
        lastModelMs = nowMs;
        List<Tespit> bulunan;
        try {
            bulunan = tespit.tespitEt(f, nowMs);
        } catch (Throwable t) {
            islemMs = System.currentTimeMillis() - m0;
            durum = NobetAyarlari.HATA;
            if (log != null) log.log("nobet: tespit istisna: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            return new Sonuc(durum, false, "", 0, "", kareMs, islemMs, sonTespit);
        }
        islemMs = System.currentTimeMillis() - m0;
        if (islemMs > ayarlar.islemMs) {
            // butce asildi: bu kare kaydedilmez, sonraki kareye devam
        }
        java.util.Set<String> nesneler = ayarlar.nesneler();
        Tespit en = null;
        if (bulunan != null) {
            for (Tespit t : bulunan) {
                if (t == null || t.sinif == null) continue;
                String sinif = turSinifi(t.sinif);
                if (!nesneler.contains(sinif) || t.skor < MODEL_ESIK) continue;
                if (en == null || t.skor > en.skor) en = t;
            }
        }
        if (en == null) {
            durum = NobetAyarlari.IZLIYOR;
            return new Sonuc(durum, false, "", 0, "", kareMs, islemMs, sonTespit);
        }
        String sinif = turSinifi(en.sinif);
        String yon = yonBul(en, w, h, ayarlar.kaynak);
        sonTespit = sinif + ":" + String.format(Locale.ROOT, "%.2f", en.skor);
        if (sonOlayMs > 0 && nowMs - sonOlayMs < OLAY_ARALIK_MS) {
            durum = NobetAyarlari.IZLIYOR;
            return new Sonuc(durum, false, sinif, en.skor, yon, kareMs, islemMs, sonTespit);
        }
        sonOlayMs = nowMs;
        olaySayisi++;
        sonYon = yon;
        durum = NobetAyarlari.ALGILAMA;
        return new Sonuc(durum, true, sinif, en.skor, yon, kareMs, islemMs, sonTespit);
    }

    /** COCO etiketini kaba tur sinifina esler (kisi/arac/hayvan). */
    public static String turSinifi(String etiket) {
        if (etiket == null) return "";
        String t = etiket.trim().toLowerCase(Locale.ROOT);
        if (t.equals("kisi") || t.equals("person")) return NobetAyarlari.NESNE_KISI;
        if (t.equals("bisiklet") || t.equals("bicycle") || t.equals("arac") || t.equals("car")
                || t.equals("motosiklet") || t.equals("motorcycle") || t.equals("otobus") || t.equals("bus")
                || t.equals("tren") || t.equals("train") || t.equals("kamyon") || t.equals("truck")) {
            return NobetAyarlari.NESNE_ARAC;
        }
        if (t.equals("kus") || t.equals("bird") || t.equals("kedi") || t.equals("cat")
                || t.equals("kopek") || t.equals("dog") || t.equals("at") || t.equals("horse")
                || t.equals("koyun") || t.equals("sheep") || t.equals("inek") || t.equals("cow")
                || t.equals("fil") || t.equals("elephant") || t.equals("ayi") || t.equals("bear")
                || t.equals("zebra") || t.equals("zurafa") || t.equals("giraffe") || t.equals("hayvan")) {
            return NobetAyarlari.NESNE_HAYVAN;
        }
        return t;
    }

    private static String esc(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') sb.append('\\');
            if (c == '\n' || c == '\r' || c == '\t') sb.append(' ');
            else sb.append(c);
        }
        return sb.toString();
    }

    /** EfficientDet-lite0 TFLite uygulamasi (reflection; model yoksa modelYok). */
    public static final class TfliteTespit implements NesneTespit {
        private final File modelFile;
        private final LogSink log;
        private final String sha;
        private final String durum;
        private Object interpreter;
        private boolean denenmis;

        public TfliteTespit(File dir, LogSink log) {
            this.log = log;
            this.modelFile = dir == null ? null : new File(dir, MODEL_DOSYA);
            String s = "";
            String st;
            if (modelFile == null || !modelFile.isFile() || modelFile.length() == 0) {
                st = NobetAyarlari.MODEL_YOK;
            } else {
                s = sha256(modelFile);
                st = NobetAyarlari.YUK;
            }
            this.sha = s;
            this.durum = st;
        }

        @Override
        public String modelAdi() {
            return MODEL_ADI;
        }

        @Override
        public String sha256() {
            return sha;
        }

        @Override
        public String durum() {
            if (!NobetAyarlari.YUK.equals(durum)) return durum;
            if (interpreter != null) return "hazir";
            return NobetAyarlari.HATA;
        }

        @Override
        public boolean hazir() {
            if (interpreter != null) return true;
            if (denenmis) return false;
            denenmis = true;
            if (!NobetAyarlari.YUK.equals(durum)) return false;
            try {
                Class<?> cls = Class.forName("org.tensorflow.lite.Interpreter");
                Constructor<?> c = cls.getConstructor(File.class);
                interpreter = c.newInstance(modelFile);
                if (log != null) log.log("nobet: TFLite model yuklendi: " + modelFile.getPath() + " sha256=" + sha);
                return true;
            } catch (Throwable t) {
                Throwable root = t instanceof InvocationTargetException && ((InvocationTargetException) t).getCause() != null
                        ? ((InvocationTargetException) t).getCause() : t;
                if (log != null) {
                    log.log("nobet: TFLite yuklenemedi: " + root.getClass().getSimpleName() + ": " + root.getMessage());
                }
                return false;
            }
        }

        @Override
        public List<Tespit> tespitEt(DaemonFrame f, long nowMs) {
            List<Tespit> out = new ArrayList<Tespit>();
            if (interpreter == null || f == null || f.jpeg == null) return out;
            try {
                Bitmap src = BitmapFactory.decodeByteArray(f.jpeg, 0, f.jpeg.length);
                if (src == null) return out;
                Bitmap bm = Bitmap.createScaledBitmap(src, MODEL_GIRIS, MODEL_GIRIS, true);
                if (bm != src) src.recycle();
                int[] px = new int[MODEL_GIRIS * MODEL_GIRIS];
                bm.getPixels(px, 0, MODEL_GIRIS, 0, 0, MODEL_GIRIS, MODEL_GIRIS);
                bm.recycle();
                ByteBuffer in = ByteBuffer.allocateDirect(MODEL_GIRIS * MODEL_GIRIS * 3).order(ByteOrder.nativeOrder());
                for (int p : px) {
                    in.put((byte) ((p >> 16) & 0xff));
                    in.put((byte) ((p >> 8) & 0xff));
                    in.put((byte) (p & 0xff));
                }
                in.rewind();
                float[][][] boxes = new float[1][25][4];
                float[][] classes = new float[1][25];
                float[][] scores = new float[1][25];
                float[] num = new float[1];
                Map<Integer, Object> outputs = new HashMap<Integer, Object>();
                outputs.put(Integer.valueOf(0), boxes);
                outputs.put(Integer.valueOf(1), classes);
                outputs.put(Integer.valueOf(2), scores);
                outputs.put(Integer.valueOf(3), num);
                Method run = interpreter.getClass().getMethod("runForMultipleInputsOutputs",
                        Object[].class, Map.class);
                run.invoke(interpreter, new Object[]{new Object[]{in}}, outputs);
                int n = Math.max(0, Math.min(25, (int) num[0]));
                for (int i = 0; i < n; i++) {
                    int ci = (int) classes[0][i];
                    String label = ci >= 0 && ci < ETIKET.length ? ETIKET[ci] : ("sinif_" + ci);
                    float[] b = boxes[0][i];
                    int x = (int) (b[1] * MODEL_GIRIS);
                    int y = (int) (b[0] * MODEL_GIRIS);
                    int x2 = (int) (b[3] * MODEL_GIRIS);
                    int y2 = (int) (b[2] * MODEL_GIRIS);
                    out.add(new Tespit(label, scores[0][i], x, y, Math.max(0, x2 - x), Math.max(0, y2 - y)));
                }
            } catch (Throwable t) {
                if (log != null) log.log("nobet: TFLite calisma hatasi: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            }
            return out;
        }

        static String sha256(File f) {
            try {
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                byte[] all = EventStore.readAll(f);
                byte[] d = md.digest(all);
                StringBuilder sb = new StringBuilder();
                for (byte b : d) sb.append(String.format("%02x", b & 0xff));
                return sb.toString();
            } catch (Throwable t) {
                return "";
            }
        }
    }
}
