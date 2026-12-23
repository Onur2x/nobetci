package io.burkay.kesif;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Tani raporlarini (hal_discovery.json, park_log.txt) sistem paylasim ekranina
 * vermek icin basit icerik saglayici (androidx gerekmez).
 *
 * Yalnizca uygulamanin filesDir/diag altindaki izin verilen dosyalari acar;
 * yol ayirici iceren veya izin verilmeyen adlar reddedilir. Mod ne olursa olsun
 * yalnizca okuma izni verilir.
 */
public class DiagProvider extends ContentProvider {

    public static final String AUTHORITY = "io.burkay.kesif.diag";

    /** Paylasima acik dosya adlari (yalnizca filesDir/diag altinda). */
    private static final String[] ALLOWED = { "hal_discovery.json", "park_log.txt", "uyku_tanisi.txt" };

    public static Uri uriFor(File f) {
        return new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath(f.getName())
                .build();
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    private File resolve(Uri uri) {
        if (uri == null || getContext() == null) return null;
        String name = uri.getLastPathSegment();
        if (name == null || name.isEmpty()) return null;
        // Yol ayirici / ust dizin kacisi yok; yalnizca dosya adi.
        if (name.indexOf('/') >= 0 || name.indexOf('\\') >= 0 || name.contains("..")) return null;
        boolean allowed = false;
        for (String a : ALLOWED) {
            if (a.equals(name)) {
                allowed = true;
                break;
            }
        }
        if (!allowed) return null;
        File dir = AndroidHal.reportDir(getContext());
        File f = new File(dir, name);
        try {
            String base = dir.getCanonicalPath();
            String path = f.getCanonicalPath();
            if (!path.startsWith(base + File.separator)) return null;
        } catch (Throwable t) {
            return null;
        }
        return f.exists() && f.isFile() ? f : null;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File f = resolve(uri);
        if (f == null) throw new FileNotFoundException(String.valueOf(uri));
        // Mode ne olursa olsun yalnizca okuma acilir.
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        File f = resolve(uri);
        if (f == null) return null;
        // Paylasim hedefleri dosya adini ve boyutunu buradan sorar.
        if (projection == null || projection.length == 0) {
            projection = new String[] { android.provider.OpenableColumns.DISPLAY_NAME,
                    android.provider.OpenableColumns.SIZE };
        }
        android.database.MatrixCursor mc = new android.database.MatrixCursor(projection);
        android.database.MatrixCursor.RowBuilder row = mc.newRow();
        for (String col : projection) {
            if (android.provider.OpenableColumns.DISPLAY_NAME.equals(col)) row.add(f.getName());
            else if (android.provider.OpenableColumns.SIZE.equals(col)) row.add(f.length());
            else row.add(null);
        }
        return mc;
    }

    @Override
    public String getType(Uri uri) {
        String name = uri != null ? uri.getLastPathSegment() : null;
        if (name != null && name.endsWith(".json")) return "application/json";
        return "text/plain";
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
