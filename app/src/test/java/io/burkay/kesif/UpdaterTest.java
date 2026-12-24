package io.burkay.kesif;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** OTA imza uyusmazligi ve guvenli URL testleri (saf karar mantigi). */
public class UpdaterTest {

    private static final String PKG = "io.burkay.kesif";
    private static final String SIG_A = "308201aa";
    private static final String SIG_B = "308201bb";

    @Test
    public void acceptsSamePackageAndSignature() {
        assertTrue(Updater.signaturesMatch(PKG, new String[]{SIG_A}, PKG, new String[]{SIG_A}));
    }

    @Test
    public void rejectsMismatchedSignature() {
        assertFalse("farkli imza (yeni anahtar/eski kurulum)",
                Updater.signaturesMatch(PKG, new String[]{SIG_A}, PKG, new String[]{SIG_B}));
    }

    @Test
    public void rejectsDifferentPackageMissingOrExtraSignatures() {
        assertFalse(Updater.signaturesMatch(PKG, new String[]{SIG_A}, "com.baska.uygulama", new String[]{SIG_A}));
        assertFalse(Updater.signaturesMatch(PKG, new String[]{SIG_A}, PKG, new String[]{}));
        assertFalse(Updater.signaturesMatch(PKG, new String[]{}, PKG, new String[]{SIG_A}));
        assertFalse(Updater.signaturesMatch(PKG, new String[]{SIG_A}, PKG, new String[]{SIG_A, SIG_B}));
        assertFalse(Updater.signaturesMatch(PKG, null, PKG, new String[]{SIG_A}));
        assertFalse(Updater.signaturesMatch(PKG, new String[]{SIG_A}, null, new String[]{SIG_A}));
        assertFalse(Updater.signaturesMatch(PKG, new String[]{null}, PKG, new String[]{SIG_A}));
        assertFalse(Updater.signaturesMatch(null, new String[]{SIG_A}, PKG, new String[]{SIG_A}));
    }

    @Test
    public void releaseVersionParsedFromBodyAndComparedBeforeDownload() {
        assertEquals(29969127, Updater.releaseVc(
                "Surum: 1.0.29969127\nSurum kodu (versionCode): 29969127\n"));
        assertEquals(29969127, Updater.releaseVc("Sürüm: 1.0.29969127"));
        assertEquals(0, Updater.releaseVc("Surum yok\n"));
        assertEquals(0, Updater.releaseVc(""));
        assertEquals(0, Updater.releaseVc(null));

        assertFalse("ayni surum: indirme yok", Updater.shouldDownload(29969127, 29969127));
        assertFalse("kurulu daha yeni: indirme yok", Updater.shouldDownload(29969128, 29969127));
        assertTrue("yayin yeni", Updater.shouldDownload(29969127, 29969128));
        assertTrue("yayin notunda surum yoksa indirip versionCode'a bakilir",
                Updater.shouldDownload(29969127, 0));
        assertTrue("kurulu surum bilinmiyorsa dene", Updater.shouldDownload(0, 29969127));
    }

    @Test
    public void onlyHttpsDownloadUrlsAllowed() {
        assertTrue(Updater.secureUrl("https://github.com/burkaybaddal/nobetci/releases/download/app-debug.apk"));
        assertFalse(Updater.secureUrl("http://github.com/x.apk"));
        assertFalse(Updater.secureUrl("https://"));
        assertFalse(Updater.secureUrl("file:///sdcard/x.apk"));
        assertFalse(Updater.secureUrl(null));
    }
}
