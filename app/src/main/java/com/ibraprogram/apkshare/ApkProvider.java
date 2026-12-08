package com.ibraprogram.apkshare;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * مزوّد ملفات بسيط يعطي ملفات APK المجهّزة لتطبيقات الإرسال (البلوتوث وغيرها)
 * بدون الحاجة لمكتبات AndroidX.
 */
public class ApkProvider extends ContentProvider {

    public static String authority(Context c) {
        return c.getPackageName() + ".apkprovider";
    }

    public static Uri uriFor(Context c, File f) {
        return new Uri.Builder()
                .scheme("content")
                .authority(authority(c))
                .appendPath("share")
                .appendPath(f.getName())
                .build();
    }

    /** رابط لأي ملف في التخزين (لفتحه من مدير الملفات). */
    public static Uri fileUri(Context c, File f) {
        Uri.Builder b = new Uri.Builder().scheme("content").authority(authority(c)).appendPath("file");
        for (String part : f.getAbsolutePath().split("/")) {
            if (!part.isEmpty()) b.appendPath(part);
        }
        return b.build();
    }

    private File fileFor(Uri uri) {
        java.util.List<String> seg = uri.getPathSegments();
        if (seg == null || seg.size() < 2) return null;
        for (String s : seg) if (s.equals("..")) return null;
        Context c = getContext();
        if (c == null) return null;
        File f;
        if ("share".equals(seg.get(0)) && seg.size() == 2) {
            f = new File(ApkUtils.shareDir(c), seg.get(1));
        } else if ("file".equals(seg.get(0))) {
            StringBuilder p = new StringBuilder();
            for (int i = 1; i < seg.size(); i++) p.append('/').append(seg.get(i));
            f = new File(p.toString());
        } else {
            return null;
        }
        return f.isFile() ? f : null;
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        File f = fileFor(uri);
        String[] cols = projection != null ? projection
                : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor cursor = new MatrixCursor(cols, 1);
        if (f == null) return cursor;
        Object[] row = new Object[cols.length];
        for (int i = 0; i < cols.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) row[i] = f.getName();
            else if (OpenableColumns.SIZE.equals(cols[i])) row[i] = f.length();
            else row[i] = null;
        }
        cursor.addRow(row);
        return cursor;
    }

    @Override
    public String getType(Uri uri) {
        String name = uri.getLastPathSegment();
        return FileManagerActivity.mimeOf(name == null ? "" : name);
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (mode != null && mode.contains("w")) throw new SecurityException("read only");
        File f = fileFor(uri);
        if (f == null) throw new FileNotFoundException(String.valueOf(uri));
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }
}
