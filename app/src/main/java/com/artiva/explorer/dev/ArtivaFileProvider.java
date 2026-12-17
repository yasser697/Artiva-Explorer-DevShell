package com.artiva.explorer.dev;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * مزوّد ملفات بسيط: يمرّر أي ملف حقيقي للتطبيقات الخارجية
 * عبر content:// بدون مكتبة AndroidX.
 * المسار يأتي في معامل الاستعلام path.
 */
public class ArtivaFileProvider extends ContentProvider {

    private File fileOf(Uri uri) {
        String path = uri.getQueryParameter("path");
        return path == null ? null : new File(path);
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        File file = fileOf(uri);
        MatrixCursor cursor = new MatrixCursor(new String[]{
                OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
        if (file != null && file.exists()) {
            cursor.addRow(new Object[]{file.getName(), file.length()});
        }
        return cursor;
    }

    @Override
    public String getType(Uri uri) {
        File file = fileOf(uri);
        return file == null ? "application/octet-stream"
                : MainActivity.mimeFor(file.getName());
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
    public int update(Uri uri, ContentValues values, String selection,
                      String[] selectionArgs) {
        return 0;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode)
            throws FileNotFoundException {
        File file = fileOf(uri);
        if (file == null || !file.exists() || file.isDirectory()) {
            throw new FileNotFoundException("الملف غير موجود");
        }
        return ParcelFileDescriptor.open(
                file, ParcelFileDescriptor.MODE_READ_ONLY);
    }
}
