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
}
