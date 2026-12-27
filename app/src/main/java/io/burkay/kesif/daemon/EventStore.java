package io.burkay.kesif.daemon;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * Daemon olay arsivi + cevrimdisi gonderim kuyrugu (saf Java).
 *
 *  events/  olay_<ts>/  -> olay aninin cevresi (onceki kareler, olay karesi, sonraki kareler)
 *                          + event.meta (skor/esik/zaman/kamera)
 *  queue/   <ts>_<seq>.jpg + .meta (title/message/priority/kind/event) -> gonderilecekler
 *
 * Internet yoksa veya ntfy hatasi olursa oge kuyrukta kalir; sonraki turlarda
 * yeniden denenir. Kuyruk/arsiv boyutu sinira ulasinca EN ESKI kayit atilir
 * (disk ve 12V korumasi). Gonderilen ogenin fotografi arsivde kalir.
 */
public final class EventStore {

    private static final Object LOCK = new Object();
    private static int seq;

    private final File eventsDir;
    private final File queueDir;

    public EventStore(File root) {
        this.eventsDir = new File(root, "events");
        this.queueDir = new File(root, "queue");
        this.eventsDir.mkdirs();
        this.queueDir.mkdirs();
    }

    public File eventsDir() {
        return eventsDir;
    }

    public File queueDir() {
        return queueDir;
    }

    // ---------------- kuyruk ----------------

    public static final class Item {
        public final File jpg;
        public final File meta;
        public final long created;
        public final String title;
        public final String message;
        public final int priority;
        public final String kind;
        public final String eventId;

        Item(File jpg, File meta, long created, String title, String message,
             int priority, String kind, String eventId) {
            this.jpg = jpg;
            this.meta = meta;
            this.created = created;
            this.title = title;
            this.message = message;
            this.priority = priority;
            this.kind = kind;
            this.eventId = eventId;
        }
    }

    /** Fotografi kuyruga ekler; meta atomik yazilir. Basarisizsa null. */
    public Item enqueue(File jpg, String title, String message, int priority,
                        String kind, String eventId, long nowMs) {
        if (jpg == null || !jpg.isFile() || jpg.length() == 0) return null;
        synchronized (LOCK) {
            try {
                String base;
                File dj;
                File dm;
                int tries = 0;
                do {
                    base = nowMs + "_" + (seq++ % 100000);
                    dj = new File(queueDir, base + ".jpg");
                    dm = new File(queueDir, base + ".meta");
                    tries++;
                } while ((dj.exists() || dm.exists()) && tries < 1000);
                byte[] bytes = readAll(jpg);
                writeAtomic(dj, bytes);
                String meta = "created=" + nowMs + "\n"
                        + "title=" + oneLine(title) + "\n"
                        + "message=" + oneLine(message) + "\n"
                        + "priority=" + priority + "\n"
                        + "kind=" + oneLine(kind) + "\n"
                        + "event=" + oneLine(eventId) + "\n";
                writeAtomic(dm, meta.getBytes("UTF-8"));
                return new Item(dj, dm, nowMs, title, message, priority, kind, eventId);
            } catch (Throwable t) {
                return null;
            }
        }
    }

    /** Kuyruktaki bekleyen ogeler (eskiden yeniye). */
    public List<Item> pending() {
        List<Item> out = new ArrayList<>();
        File[] list = queueDir.listFiles();
        if (list == null) return out;
        Arrays.sort(list, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return a.getName().compareTo(b.getName());
            }
        });
        for (File f : list) {
            if (!f.getName().endsWith(".meta") || !f.isFile()) continue;
            String base = f.getName().substring(0, f.getName().length() - 5);
            File jpg = new File(queueDir, base + ".jpg");
            if (!jpg.isFile() || jpg.length() == 0) continue;
            String[] kv = readMeta(f);
            long created = parseLong(kv[0], f.lastModified());
            String title = kv[1] == null ? "Nobetci daemon" : kv[1];
            String msg = kv[2] == null ? "" : kv[2];
            int prio = (int) parseLong(kv[3], 4L);
            String kind = kv[4] == null ? "foto" : kv[4];
            String ev = kv[5] == null ? "" : kv[5];
            out.add(new Item(jpg, f, created, title, msg, prio, kind, ev));
        }
        return out;
    }

    /** Gonderim basarili: kuyruktan sil (arsivdeki kopya kalir). */
    public boolean markSent(Item it) {
        if (it == null) return false;
        boolean a = it.jpg.delete();
        boolean b = it.meta.delete();
        return a || b;
    }

    public int pendingCount() {
        return pending().size();
    }

    /** Kuyruk sinira ulastiysa en eski ogeleri siler. */
    public int trimQueue(int maxItems, long maxBytes) {
        List<Item> list = pending();
        int removed = 0;
        long bytes = 0;
        for (Item it : list) bytes += it.jpg.length() + it.meta.length();
        while (list.size() - removed > Math.max(1, maxItems) || (bytes > maxBytes && list.size() - removed > 1)) {
            Item old = list.get(removed);
            bytes -= old.jpg.length() + old.meta.length();
            markSent(old);
            removed++;
        }
        return removed;
    }

    // ---------------- arsiv ----------------

    /** Yeni olay klasoru adi (olay_<ts>). */
    public File newEventDir(long tsMs) {
        File d = new File(eventsDir, "olay_" + tsMs);
        d.mkdirs();
        return d;
    }

    public static File saveFrame(File eventDir, String name, byte[] jpeg) {
        if (eventDir == null || jpeg == null || jpeg.length == 0) return null;
        eventDir.mkdirs();
        File f = new File(eventDir, name);
        try {
            writeAtomic(f, jpeg);
            return f;
        } catch (Throwable t) {
            return null;
        }
    }

    public static boolean saveMeta(File eventDir, String metaText) {
        if (eventDir == null) return false;
        try {
            writeAtomic(new File(eventDir, "event.meta"), metaText.getBytes("UTF-8"));
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public int eventCount() {
        return eventDirs().size();
    }

    public List<File> eventDirs() {
        List<File> out = new ArrayList<>();
        File[] list = eventsDir.listFiles();
        if (list == null) return out;
        for (File f : list) {
            if (f.isDirectory() && f.getName().startsWith("olay_")) out.add(f);
        }
        java.util.Collections.sort(out, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return a.getName().compareTo(b.getName());
            }
        });
        return out;
    }

    /** Arşivi sinirda tutar: en eski olay klasorlerini siler. */
    public int trimEvents(int maxEvents, long maxBytes) {
        List<File> dirs = eventDirs();
        int removed = 0;
        long total = 0;
        for (File d : dirs) total += dirBytes(d);
        while (dirs.size() - removed > Math.max(1, maxEvents)
                || (total > maxBytes && dirs.size() - removed > 1)) {
            File old = dirs.get(removed);
            long b = dirBytes(old);
            deleteTree(old);
            total -= b;
            removed++;
        }
        return removed;
    }

    public static long dirBytes(File d) {
        if (d == null || !d.exists()) return 0;
        if (d.isFile()) return d.length();
        long sum = 0;
        File[] list = d.listFiles();
        if (list != null) for (File f : list) sum += dirBytes(f);
        return sum;
    }

    public static void deleteTree(File d) {
        if (d == null || !d.exists()) return;
        File[] list = d.listFiles();
        if (list != null) for (File f : list) {
            if (f.isDirectory()) deleteTree(f);
            else f.delete();
        }
        d.delete();
    }

    // ---------------- yardimcilar ----------------

    static String[] readMeta(File f) {
        String[] kv = new String[]{"0", "Nobetci daemon", "", "4", "foto", ""};
        try {
            String text = new String(readAll(f), "UTF-8");
            for (String line : text.split("\\r?\\n")) {
                int i = line.indexOf('=');
                if (i <= 0) continue;
                String k = line.substring(0, i);
                String v = line.substring(i + 1);
                if ("created".equals(k)) kv[0] = v;
                else if ("title".equals(k)) kv[1] = v;
                else if ("message".equals(k)) kv[2] = v;
                else if ("priority".equals(k)) kv[3] = v;
                else if ("kind".equals(k)) kv[4] = v;
                else if ("event".equals(k)) kv[5] = v;
            }
        } catch (Throwable ignored) {
        }
        return kv;
    }

    private static String oneLine(String s) {
        return s == null ? "" : s.replace('\n', ' ').replace('\r', ' ').replace('=', ':');
    }

    private static long parseLong(String s, long def) {
        try {
            return Long.parseLong(s.trim());
        } catch (Throwable t) {
            return def;
        }
    }

    public static byte[] readAll(File f) throws IOException {
        byte[] buf = new byte[(int) Math.min(f.length(), Integer.MAX_VALUE)];
        java.io.FileInputStream in = new java.io.FileInputStream(f);
        try {
            int off = 0;
            while (off < buf.length) {
                int n = in.read(buf, off, buf.length - off);
                if (n < 0) break;
                off += n;
            }
            if (off == buf.length) return buf;
            return Arrays.copyOf(buf, off);
        } finally {
            in.close();
        }
    }

    public static void writeAtomic(File target, byte[] data) throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory()) parent.mkdirs();
        File tmp = new File(parent, target.getName() + ".tmp");
        FileOutputStream fos = new FileOutputStream(tmp, false);
        try {
            fos.write(data);
            fos.flush();
        } finally {
            fos.close();
        }
        if (!tmp.renameTo(target)) {
            target.delete();
            if (!tmp.renameTo(target)) {
                FileOutputStream direct = new FileOutputStream(target, false);
                try {
                    direct.write(data);
                    direct.flush();
                } finally {
                    direct.close();
                }
                tmp.delete();
            }
        }
    }
}
