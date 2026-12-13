package io.burkay.kesif;

import android.content.Context;
import android.util.Base64;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.Signature;

/**
 * ADB RSA anahtari: bir kez uretilir, dosyada saklanir.
 * Arac ekraninda "Her zaman izin ver" dendikten sonra anahtar kalicidir.
 */
public final class AdbKey {

    private static final String DIR = "adb";
    private static final String PRIV = "adb_key.der";
    private static final String PUB = "adb_key.pub";

    private final RSAPrivateKey priv;
    private final String pubBlob;

    private AdbKey(RSAPrivateKey priv, String pubBlob) {
        this.priv = priv;
        this.pubBlob = pubBlob;
    }

    /** Yuku veya uret. */
    public static synchronized AdbKey get(Context c) {
        File dir = new File(c.getFilesDir(), DIR);
        if (!dir.exists()) dir.mkdirs();
        File fPriv = new File(dir, PRIV);
        File fPub = new File(dir, PUB);
        try {
            if (fPriv.exists() && fPub.exists()) {
                byte[] der = readAll(fPriv);
                java.security.KeyFactory kf = java.security.KeyFactory.getInstance("RSA");
                java.security.spec.PKCS8EncodedKeySpec spec =
                        new java.security.spec.PKCS8EncodedKeySpec(der);
                RSAPrivateKey pk = (RSAPrivateKey) kf.generatePrivate(spec);
                String pub = new String(readAll(fPub), StandardCharsets.UTF_8).trim();
                if (pub.length() > 20) return new AdbKey(pk, pub);
            }
        } catch (Throwable ignored) {
        }
        try {
            KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
            g.initialize(2048);
            KeyPair kp = g.generateKeyPair();
            RSAPrivateKey pk = (RSAPrivateKey) kp.getPrivate();
            RSAPublicKey pub = (RSAPublicKey) kp.getPublic();
            String blob = androidPublicBlob(pub);
            writeAll(fPriv, pk.getEncoded());
            writeAll(fPub, blob.getBytes(StandardCharsets.UTF_8));
            return new AdbKey(pk, blob);
        } catch (Throwable t) {
            return null;
        }
    }

    /** AUTH imzasi: token'i SHA1withRSA ile imzalar. */
    public byte[] sign(byte[] token) {
        try {
            Signature s = Signature.getInstance("SHA1withRSA");
            s.initSign(priv);
            s.update(token);
            return s.sign();
        } catch (Throwable t) {
            return null;
        }
    }

    /** ADB'ye gonderilecek acik anahtar (base64 + '\0'). */
    public byte[] publicKeyPayload() {
        byte[] b = (pubBlob + "\0").getBytes(StandardCharsets.UTF_8);
        return b;
    }

    /**
     * Android RSAPublicKey yapisi: len, n0inv, modulus(LE), rr(LE), exponent(LE)
     * Sonra base64 + " user@host".
     */
    private static String androidPublicBlob(RSAPublicKey pub) {
        BigInteger n = pub.getModulus();
        BigInteger e = pub.getPublicExponent();
        int len = (n.bitLength() + 7) / 8;
        byte[] nLE = leBytes(n, len);
        BigInteger r32 = BigInteger.ONE.shiftLeft(32);
        BigInteger n0inv = n.mod(r32).modInverse(r32);
        n0inv = r32.subtract(n0inv).mod(r32);
        byte[] n0 = leBytes(n0inv, 4);
        BigInteger rr = BigInteger.ONE.shiftLeft(n.bitLength() * 2).mod(n);
        byte[] rrLE = leBytes(rr, len);
        byte[] eLE = leBytes(e, 4);

        ByteBuffer bb = ByteBuffer.allocate(4 + 4 + len + len + 4)
                .order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(len);
        bb.put(n0);
        bb.put(nLE);
        bb.put(rrLE);
        bb.put(eLE);

        String b64 = Base64.encodeToString(bb.array(), Base64.NO_WRAP);
        return b64 + " burkay@nobetci";
    }

    private static byte[] leBytes(BigInteger v, int len) {
        byte[] be = v.toByteArray();
        byte[] out = new byte[len];
        for (int i = 0; i < len; i++) {
            int src = be.length - 1 - i;
            out[i] = src >= 0 ? be[src] : 0;
        }
        return out;
    }

    private static byte[] readAll(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        byte[] b = new byte[(int) f.length()];
        int off = 0;
        while (off < b.length) {
            int n = in.read(b, off, b.length - off);
            if (n <= 0) break;
            off += n;
        }
        in.close();
        return b;
    }

    private static void writeAll(File f, byte[] data) throws Exception {
        FileOutputStream out = new FileOutputStream(f);
        out.write(data);
        out.close();
    }
}
