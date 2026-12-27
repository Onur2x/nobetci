package io.burkay.kesif.daemon;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.concurrent.TimeUnit;

/** Daemon icin kucuk kabuk komutu calistirici (zaman asimli, asla firlatmaz). */
final class Shell {

    static final class Out {
        final int code;
        final String text;
        final boolean timeout;

        Out(int code, String text, boolean timeout) {
            this.code = code;
            this.text = text == null ? "" : text;
            this.timeout = timeout;
        }
    }

    private Shell() {
    }

    static Out run(String cmd, long timeoutMs) {
        Process p = null;
        try {
            p = new ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start();
            final InputStream is = p.getInputStream();
            final ByteArrayOutputStream bos = new ByteArrayOutputStream();
            Thread reader = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        byte[] b = new byte[2048];
                        int n;
                        while ((n = is.read(b)) > 0 && bos.size() < 262144) bos.write(b, 0, n);
                    } catch (Throwable ignored) {
                    }
                }
            }, "sh-read");
            reader.setDaemon(true);
            reader.start();
            boolean done = p.waitFor(Math.max(200L, timeoutMs), TimeUnit.MILLISECONDS);
            if (!done) {
                p.destroy();
                try {
                    if (!p.waitFor(500, TimeUnit.MILLISECONDS)) p.destroyForcibly();
                } catch (Throwable ignored) {
                }
                reader.join(300);
                return new Out(-1, bos.toString("UTF-8"), true);
            }
            reader.join(500);
            return new Out(p.exitValue(), bos.toString("UTF-8"), false);
        } catch (Throwable t) {
            if (p != null) {
                try {
                    p.destroy();
                } catch (Throwable ignored) {
                }
            }
            return new Out(-1, "hata: " + t.getClass().getSimpleName() + ": " + t.getMessage(), false);
        }
    }
}
