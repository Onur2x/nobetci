package io.burkay.kesif;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.Test;

public class DiagTextTest {

    @Test
    public void kisaMetinTekParca() {
        List<String> p = DiagText.split("merhaba", 100);
        assertEquals(1, p.size());
        assertEquals("merhaba", p.get(0));
    }

    @Test
    public void bosMetinBosListe() {
        assertTrue(DiagText.split("", 100).isEmpty());
        assertTrue(DiagText.split(null, 100).isEmpty());
    }

    @Test
    public void satirSinirindaBolunurVeHepsiSigir() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 500; i++) sb.append("satir ").append(i).append(" abcdefghij\n");
        List<String> p = DiagText.split(sb.toString(), 400);
        assertTrue(p.size() > 1);
        StringBuilder back = new StringBuilder();
        for (String s : p) {
            assertTrue(s.getBytes(StandardCharsets.UTF_8).length <= 400);
            assertFalse("parca bos olmamali", s.isEmpty());
            back.append(s);
        }
        assertEquals(sb.toString(), back.toString());
    }

    @Test
    public void tekUzunSatirKirpilmazUtf8OrtasindanBolunmez() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 300; i++) sb.append("ğüşöçıİ");
        String text = sb.toString();
        List<String> p = DiagText.split(text, 100);
        assertTrue(p.size() > 1);
        StringBuilder back = new StringBuilder();
        for (String s : p) {
            assertTrue(s.getBytes(StandardCharsets.UTF_8).length <= 100);
            back.append(s);
        }
        assertEquals(text, back.toString());
    }

    @Test
    public void varsayilanSinir3500() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 2000; i++) sb.append("log satiri ").append(i).append(" deger=12345\n");
        for (String s : DiagText.split(sb.toString(), DiagText.NTFY_CHUNK_BYTES)) {
            assertTrue(s.getBytes(StandardCharsets.UTF_8).length <= DiagText.NTFY_CHUNK_BYTES);
        }
    }
}
