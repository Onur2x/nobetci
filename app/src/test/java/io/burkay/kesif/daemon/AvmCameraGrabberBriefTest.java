package io.burkay.kesif.daemon;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** AvmCameraGrabber.brief: tek satir, sinirli uzunluk, StackOverflowError'da da guvenli. */
public class AvmCameraGrabberBriefTest {

    @Test
    public void briefNullIsQuestionMark() {
        assertEquals("?", AvmCameraGrabber.brief(null));
    }

    @Test
    public void briefIncludesMessageAndFrame() {
        IllegalStateException e = new IllegalStateException("test mesaji");
        String s = AvmCameraGrabber.brief(e);
        assertTrue(s.startsWith("IllegalStateException: test mesaji @ "));
        assertTrue(s.contains("AvmCameraGrabberBriefTest"));
        assertTrue(!s.contains("\n"));
        assertTrue(s.length() <= 500);
    }

    @Test
    public void briefSurvivesRealStackOverflow() {
        StackOverflowError caught = null;
        try {
            recurse(0);
        } catch (StackOverflowError so) {
            caught = so;
        }
        assertNotNull("StackOverflowError bekleniyordu", caught);
        String s = AvmCameraGrabber.brief(caught);
        assertTrue(s.startsWith("StackOverflowError"));
        assertTrue(!s.contains("\n"));
        assertTrue(s.length() <= 500);
    }

    private static int recurse(int n) {
        return recurse(n + 1) + 1;
    }

    @Test
    public void rgbaLumaThumbOrtalamaLuma() {
        // 4x2 RGBA: sol yari kirmizi (luma ~76), sag yari yesil (luma ~149).
        byte[] rgba = new byte[4 * 2 * 4];
        for (int y = 0; y < 2; y++) {
            for (int x = 0; x < 4; x++) {
                int i = (y * 4 + x) * 4;
                if (x < 2) {
                    rgba[i] = (byte) 255;
                } else {
                    rgba[i + 1] = (byte) 255;
                }
            }
        }
        int[] t = AvmCameraGrabber.rgbaLumaThumb(rgba, 4, 2, 2, 1);
        assertEquals(2, t.length);
        assertEquals(76, t[0]);
        assertEquals(149, t[1]);
        // Gecersiz argumanlarda sifir dizisi (istisna yok).
        assertEquals(4, AvmCameraGrabber.rgbaLumaThumb(null, 4, 2, 2, 2).length);
    }
}
