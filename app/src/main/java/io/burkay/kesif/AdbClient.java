package io.burkay.kesif;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Minimal ADB istemcisi (TCP 127.0.0.1:5555).
 * Yoldas'in yardimcisiyla ayni islevi gorur: kurulum, ayar degistirme, uygulamayi
 * yeniden baslatma. Araçta "Wireless adb debug" acik + bir kez "Her zaman izin ver"
 * yeterlidir.
 */
public final class AdbClient {

    private static final int A_CNXN = 0x4e584e43;
    private static final int A_AUTH = 0x48545541;
    private static final int A_OPEN = 0x4e45504f;
    private static final int A_OKAY = 0x59414b4f;
    private static final int A_CLSE = 0x45534c43;
    private static final int A_WRTE = 0x45545257;
    private static final int A_STLS = 0x534c5453;

    private static final int AUTH_TOKEN = 1;
    private static final int AUTH_SIGNATURE = 2;
    private static final int AUTH_PUBKEY = 3;

    private static final int MAXDATA = 256 * 1024;

    private Socket sock;
    private InputStream in;
    private OutputStream out;
    private String status = "kapali";
    private int nextLocal = 1;
    private boolean pubkeySent = false;

    public String status() {
        return status;
    }

    public boolean connected() {
        return sock != null && sock.isConnected() && !sock.isClosed();
    }

    /** 127.0.0.1:5555'e baglan ve el sikis. */
    public synchronized boolean connect(AdbKey key, int timeoutMs) {
        return connect(key, "127.0.0.1", 5555, timeoutMs);
    }

    /** Belirtilen host:port'taki adbd'ye baglan. */
    public synchronized boolean connect(AdbKey key, int port, int timeoutMs) {
        return connect(key, "127.0.0.1", port, timeoutMs);
    }

    /** Belirtilen host:port'taki adbd'ye baglan (Wi-Fi IP'si dahil). */
    public synchronized boolean connect(AdbKey key, String host, int port, int timeoutMs) {
        close();
        pubkeySent = false;
        try {
            sock = new Socket();
            sock.connect(new InetSocketAddress(host, port), timeoutMs);
            sock.setSoTimeout(timeoutMs);
            in = sock.getInputStream();
            out = sock.getOutputStream();

            // Feature BEYAN ETME: klasik shell: protokolu kullaniyoruz.
            send(A_CNXN, 0x01000001, MAXDATA, "host::\0".getBytes(StandardCharsets.UTF_8));

            while (true) {
                Packet p = read();
                if (p == null) {
                    status = pubkeySent ? "onay bekleniyor (aracta izin ver)" : "yanit yok";
                    close();
                    return false;
                }
                if (p.cmd == A_CNXN) {
                    status = "bagli";
                    return true;
                }
                if (p.cmd == A_AUTH) {
                    if (p.arg0 == AUTH_TOKEN) {
                        if (key == null) {
                            status = "anahtar yok";
                            close();
                            return false;
                        }
                        byte[] sig = key.sign(p.data);
                        if (sig != null && !pubkeySent) {
                            send(A_AUTH, AUTH_SIGNATURE, 0, sig);
                            continue;
                        }
                        // Anahtar taninmadi -> public key gonder, kullanici onaylasin
                        if (!pubkeySent) {
                            send(A_AUTH, AUTH_PUBKEY, 0, key.publicKeyPayload());
                            pubkeySent = true;
                            status = "onay bekleniyor (aracta izin ver)";
                            try {
                                sock.setSoTimeout(120000); // onay icin 2 dk bekle
                            } catch (Throwable ignored) {
                            }
                            continue;
                        }
                        // pubkey gonderdik, hala token geliyorsa onay verilmedi
                        status = "onay verilmedi (aracta 'Her zaman izin ver')";
                        close();
                        return false;
                    }
                    status = "izin bekleniyor (aracta onayla)";
                    close();
                    return false;
                }
                if (p.cmd == A_STLS) {
                    status = "TLS gerekli (desteklenmiyor)";
                    close();
                    return false;
                }
                // diger paketleri yoksay
            }
        } catch (java.net.SocketTimeoutException te) {
            status = pubkeySent ? "onay bekleniyor (aracta izin ver)" : "zaman asimi";
            close();
            return false;
        } catch (Throwable t) {
            status = "hata: " + t.getClass().getSimpleName();
            close();
            return false;
        }
    }

    /** "shell:<cmd>" calistirir ve ciktiyi dondurur. */
    public synchronized String shell(String command, int timeoutMs) {
        if (!connected()) return null;
        int local = nextLocal++;
        try {
            byte[] payload = ("shell:" + command + "\0").getBytes(StandardCharsets.UTF_8);
            send(A_OPEN, local, 0, payload);

            ByteArrayOutputStream acc = new ByteArrayOutputStream();
            long deadline = System.currentTimeMillis() + timeoutMs;
            boolean closed = false;
            while (!closed && System.currentTimeMillis() < deadline) {
                Packet p = read();
                if (p == null) break;
                if (p.cmd == A_OKAY) {
                    if (p.arg0 == local) continue;
                } else if (p.cmd == A_WRTE) {
                    if (p.data != null) acc.write(p.data, 0, p.data.length);
                    send(A_OKAY, local, p.arg1, null);
                } else if (p.cmd == A_CLSE) {
                    closed = true;
                }
            }
            return new String(acc.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            status = "shell hata: " + t.getClass().getSimpleName();
            return null;
        }
    }

    /** Tek satir sonuc (pratik yardimci). */
    public String shellLine(String command, int timeoutMs) {
        String r = shell(command, timeoutMs);
        if (r == null) return null;
        r = r.trim();
        int nl = r.indexOf('\n');
        return nl >= 0 ? r.substring(0, nl).trim() : r;
    }

    // ---------- protokol ----------

    private void send(int cmd, int arg0, int arg1, byte[] data) throws Exception {
        int len = data == null ? 0 : data.length;
        int crc = 0;
        if (data != null) for (byte b : data) crc += (b & 0xFF);
        ByteBuffer bb = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(cmd);
        bb.putInt(arg0);
        bb.putInt(arg1);
        bb.putInt(len);
        bb.putInt(crc);
        bb.putInt(cmd ^ 0xFFFFFFFF);
        out.write(bb.array());
        if (len > 0) out.write(data);
        out.flush();
    }

    private static final class Packet {
        int cmd, arg0, arg1;
        byte[] data;
    }

    private Packet read() {
        try {
            byte[] h = readFully(24);
            if (h == null) return null;
            ByteBuffer bb = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN);
            Packet p = new Packet();
            p.cmd = bb.getInt();
            p.arg0 = bb.getInt();
            p.arg1 = bb.getInt();
            int len = bb.getInt();
            bb.getInt(); // crc
            bb.getInt(); // magic
            if (len > 0 && len <= MAXDATA) {
                p.data = readFully(len);
                if (p.data == null) return null;
            }
            return p;
        } catch (Throwable t) {
            return null;
        }
    }

    private byte[] readFully(int n) {
        try {
            byte[] b = new byte[n];
            int off = 0;
            while (off < n) {
                int r = in.read(b, off, n - off);
                if (r < 0) return null;
                off += r;
            }
            return b;
        } catch (Throwable t) {
            return null;
        }
    }

    public synchronized void close() {
        try {
            if (sock != null) sock.close();
        } catch (Throwable ignored) {
        }
        sock = null;
        in = null;
        out = null;
    }
}
