package io.burkay.kesif;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Uzun tani metnini ntfy mesaj sinirina (~4 KB) sigacak parcalara boler.
 * Dosya eki yok: log duz metin olarak bildirimlere sigdirilir.
 * Satir siniri tercih edilir; tek satir siniri asiyorsa UTF-8 karakter
 * ortasindan kesmemek icin kod noktasi sinirinda bolunur.
 */
public final class DiagText {

    /** ntfy govde siniri 4096 bayt; baslik/encoding payi icin 3500. */
    public static final int NTFY_CHUNK_BYTES = 3500;

    private DiagText() {
    }

    public static List<String> split(String text, int maxBytes) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        if (maxBytes < 16) maxBytes = 16;
        String rest = text;
        while (!rest.isEmpty()) {
            if (utf8Len(rest) <= maxBytes) {
                out.add(rest);
                break;
            }
            int cut = fitPrefix(rest, maxBytes);
            if (cut <= 0) cut = 1;
            // Son tam satir sonuna kadar kes; yoksa (tek uzun satir) karakter sinirinda kes.
            int nl = rest.lastIndexOf('\n', cut - 1);
            if (nl > 0 && nl >= cut / 2) {
                cut = nl + 1;
            }
            out.add(rest.substring(0, cut));
            rest = rest.substring(cut);
        }
        return out;
    }

    /** Metnin UTF-8 ile maxBytes'a sigacak en buyuk karakter sayisini dondurur. */
    private static int fitPrefix(String s, int maxBytes) {
        int bytes = 0;
        int i = 0;
        while (i < s.length()) {
            int cp = s.codePointAt(i);
            int n = cp < 0x80 ? 1 : (cp < 0x800 ? 2 : (cp < 0x10000 ? 3 : 4));
            if (bytes + n > maxBytes) break;
            bytes += n;
            i += Character.charCount(cp);
        }
        return i;
    }

    private static int utf8Len(String s) {
        return s.getBytes(StandardCharsets.UTF_8).length;
    }
}
