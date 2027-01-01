package io.burkay.kesif.daemon;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Yoldas "Gece Nobeti" ayarlarinin Nöbetçi karsiligi (saf Java, Android'siz test edilir).
 *
 * Anahtarlar (DaemonConfig conf dosyasinda):
 *   nobet/acik=true|false          (varsayilan false: hicbir nobet kodu calismaz)
 *   nobet/maske=0,1,2              (bos = tum 4x4 bolgeler; 0..15 virgullu bolge listesi)
 *   nobet/nesne=kisi,arac,hayvan   (sessiz: bildirim yok, kayit var)
 *   nobet/hassasiyet=0..100        (on eleme esigi; 100 = en hassas)
 *   nobet/isik=true|false          (parlaklik/isik degisimini on elemede ele)
 *   nobet/kaynak=avm:5|sl7:mozaik|kamera
 *   nobet/izleme_dk=3..60          (olay sonrasi izleme/ekran penceresi)
 *   nobet/kare_ms=200..5000        (nobet kare araligi)
 *   nobet/islem_ms=100..5000       (model islem butcesi)
 *
 * Alternatif olarak "nobet_acik" ya da "nobet.acik" onekleri de kabul edilir.
 * Gecersiz degerler varsayilana duser ve notlar listesine yazilir (sessizce yutulmaz).
 */
public final class NobetAyarlari {

    public static final String KAYNAK_AVM = "avm:5";
    public static final String KAYNAK_SL7 = "sl7:mozaik";
    public static final String KAYNAK_KAMERA = "kamera";
    public static final String NESNE_KISI = "kisi";
    public static final String NESNE_ARAC = "arac";
    public static final String NESNE_HAYVAN = "hayvan";
    public static final String NESNE_SESSIZ = "sessiz";

    // Yoldas durum adlari
    public static final String KAPALI = "kapali";
    public static final String BEKLIYOR = "bekliyor";
    public static final String VERI_YOK = "veriYok";
    public static final String IZLIYOR = "izliyor";
    public static final String MESGUL = "mesgul";
    public static final String OGRENIYOR = "ogreniyor";
    public static final String HATA = "hata";
    public static final String ALGILAMA = "algilama";
    public static final String KARE_YOK = "kareYok";
    public static final String GERI = "geri";
    public static final String MODEL_YOK = "modelYok";
    public static final String MASKE_YOK = "maskeYok";
    public static final String YUK = "yuk";

    public static final int IZLEME_DK_MIN = 3;
    public static final int IZLEME_DK_MAX = 60;
    public static final int KARE_MS_MIN = 200;
    public static final int KARE_MS_MAX = 5000;
    public static final int ISLEM_MS_MIN = 100;
    public static final int ISLEM_MS_MAX = 5000;

    public final boolean acik;
    public final String maske;
    public final String nesne;
    public final int hassasiyet;
    public final boolean isik;
    public final String kaynak;
    public final int izlemeDk;
    public final int kareMs;
    public final int islemMs;
    /** Gecersiz bulunan degerlerin aciklamalari (bos olabilir). */
    public final List<String> notlar;

    private NobetAyarlari(boolean acik, String maske, String nesne, int hassasiyet, boolean isik,
                          String kaynak, int izlemeDk, int kareMs, int islemMs, List<String> notlar) {
        this.acik = acik;
        this.maske = maske;
        this.nesne = nesne;
        this.hassasiyet = hassasiyet;
        this.isik = isik;
        this.kaynak = kaynak;
        this.izlemeDk = izlemeDk;
        this.kareMs = kareMs;
        this.islemMs = islemMs;
        this.notlar = Collections.unmodifiableList(new ArrayList<String>(notlar));
    }

    public static NobetAyarlari defaults() {
        return new NobetAyarlari(false, "", "kisi,arac,hayvan", 50, false,
                KAYNAK_AVM, 10, 1000, 1500, Collections.<String>emptyList());
    }

    public long izlemeMs() {
        return izlemeDk * 60_000L;
    }

    /** "sessiz" modda bildirim gonderilmez (kayit yine tutulur). */
    public boolean sessiz() {
        return nesneler().contains(NESNE_SESSIZ);
    }

    /** Etkin tespit siniflari (kisi/arac/hayvan). */
    public Set<String> nesneler() {
        Set<String> s = new LinkedHashSet<String>();
        for (String p : nesne.split(",")) {
            String t = p.trim().toLowerCase(Locale.ROOT);
            if (t.equals(NESNE_KISI) || t.equals(NESNE_ARAC) || t.equals(NESNE_HAYVAN) || t.equals(NESNE_SESSIZ)) {
                s.add(t);
            }
        }
        return s;
    }

    /** Maske bos ise null; dolu ise 0..15 bolge indeksleri (gecersizse bos liste). */
    public List<Integer> maskeBolgeleri() {
        if (maske == null || maske.trim().isEmpty()) return null;
        List<Integer> out = new ArrayList<Integer>();
        for (String p : maske.split(",")) {
            String t = p.trim();
            if (t.isEmpty()) continue;
            try {
                int v = Integer.parseInt(t);
                if (v < 0 || v > 15) return Collections.emptyList();
                out.add(v);
            } catch (NumberFormatException e) {
                return Collections.emptyList();
            }
        }
        return out;
    }

    public boolean maskeGecerli() {
        List<Integer> m = maskeBolgeleri();
        return m == null || !m.isEmpty();
    }

    public static NobetAyarlari fromMap(Map<String, String> m) {
        NobetAyarlari def = defaults();
        if (m == null || m.isEmpty()) return def;
        List<String> notlar = new ArrayList<String>();

        boolean acik = parseBool(val(m, "acik"), def.acik, "acik", notlar);
        String maske = val(m, "maske");
        if (maske == null) maske = def.maske;
        maske = maske.trim();
        // maske dogrulamasi asagida gecici ayarlarla
        String nesneRaw = val(m, "nesne");
        String nesne = def.nesne;
        if (nesneRaw != null) {
            Set<String> s = new LinkedHashSet<String>();
            for (String p : nesneRaw.split(",")) {
                String t = p.trim().toLowerCase(Locale.ROOT);
                if (t.equals(NESNE_KISI) || t.equals(NESNE_ARAC) || t.equals(NESNE_HAYVAN) || t.equals(NESNE_SESSIZ)) {
                    s.add(t);
                } else if (!t.isEmpty()) {
                    notlar.add("nobet/nesne bilinmeyen sinif: " + t);
                }
            }
            if (s.isEmpty()) {
                notlar.add("nobet/nesne gecersiz (" + nesneRaw + "), varsayilan " + def.nesne);
            } else {
                StringBuilder sb = new StringBuilder();
                for (String x : s) {
                    if (sb.length() > 0) sb.append(',');
                    sb.append(x);
                }
                nesne = sb.toString();
            }
        }
        int hassasiyet = parseInt(val(m, "hassasiyet"), def.hassasiyet, 0, 100, "hassasiyet", notlar);
        boolean isik = parseBool(val(m, "isik"), def.isik, "isik", notlar);
        String kaynakRaw = val(m, "kaynak");
        String kaynak = def.kaynak;
        if (kaynakRaw != null) {
            String k = kaynakRaw.trim().toLowerCase(Locale.ROOT);
            if (k.equals(KAYNAK_AVM) || k.equals(KAYNAK_SL7) || k.equals(KAYNAK_KAMERA)) {
                kaynak = k;
            } else {
                notlar.add("nobet/kaynak gecersiz (" + kaynakRaw + "), varsayilan " + def.kaynak);
            }
        }
        int izlemeDk = parseInt(val(m, "izleme_dk"), def.izlemeDk, IZLEME_DK_MIN, IZLEME_DK_MAX, "izleme_dk", notlar);
        int kareMs = parseInt(val(m, "kare_ms"), def.kareMs, KARE_MS_MIN, KARE_MS_MAX, "kare_ms", notlar);
        int islemMs = parseInt(val(m, "islem_ms"), def.islemMs, ISLEM_MS_MIN, ISLEM_MS_MAX, "islem_ms", notlar);

        NobetAyarlari a = new NobetAyarlari(acik, maske, nesne, hassasiyet, isik, kaynak,
                izlemeDk, kareMs, islemMs, notlar);
        if (!a.maskeGecerli()) {
            notlar.add("nobet/maske gecersiz (" + maske + "), bos (tum bolgeler) kullanilir");
            a = new NobetAyarlari(acik, "", nesne, hassasiyet, isik, kaynak, izlemeDk, kareMs, islemMs, notlar);
        }
        return a;
    }

    private static String val(Map<String, String> m, String key) {
        String[] prefixes = {"nobet/", "nobet_", "nobet."};
        for (String p : prefixes) {
            String v = m.get(p + key);
            if (v != null) return v;
        }
        return null;
    }

    private static boolean parseBool(String raw, boolean def, String key, List<String> notlar) {
        if (raw == null) return def;
        String t = raw.trim().toLowerCase(Locale.ROOT);
        if (t.equals("true") || t.equals("1") || t.equals("evet") || t.equals("acik")) return true;
        if (t.equals("false") || t.equals("0") || t.equals("hayir") || t.equals("kapali")) return false;
        notlar.add("nobet/" + key + " gecersiz (" + raw + "), varsayilan " + def);
        return def;
    }

    private static int parseInt(String raw, int def, int min, int max, String key, List<String> notlar) {
        if (raw == null) return def;
        try {
            int v = Integer.parseInt(raw.trim());
            if (v < min) {
                notlar.add("nobet/" + key + "=" + v + " alt sinirin altinda, " + min + " kullanilir");
                return min;
            }
            if (v > max) {
                notlar.add("nobet/" + key + "=" + v + " ust sinirin ustunde, " + max + " kullanilir");
                return max;
            }
            return v;
        } catch (NumberFormatException e) {
            notlar.add("nobet/" + key + " gecersiz (" + raw + "), varsayilan " + def);
            return def;
        }
    }
}
