package com.pocketbridge;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Serves the one shared clipboard picture (cache/clipboard.png) so the
 * phone's own clipboard can hold an image Uri other apps can read — the
 * same job a FileProvider does, without pulling in androidx.core. The
 * provider is not exported; access flows only through the temporary grants
 * the system hands out for clipboard Uris.
 */
public final class ClipboardImageProvider extends ContentProvider {
    public static final String AUTHORITY = "com.pocketbridge.clipboardimage";

    public static Uri imageUri(Context context) {
        return new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .path("/clipboard.png")
                .build();
    }

    private File imageFile() {
        Context context = getContext();
        return context == null ? null : new File(context.getCacheDir(), "clipboard.png");
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        String[] columns = projection == null
                ? new String[]{"_display_name", "_size"}
                : projection;
        MatrixCursor cursor = new MatrixCursor(columns);
        File file = imageFile();
        if (file != null && file.isFile()) {
            MatrixCursor.RowBuilder row = cursor.newRow();
            for (String column : columns) {
                if ("_display_name".equals(column)) row.add("clipboard.png");
                else if ("_size".equals(column)) row.add(file.length());
                else row.add(null);
            }
        }
        return cursor;
    }

    @Override
    public String getType(Uri uri) {
        return "image/png";
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File file = imageFile();
        if (file == null || !file.isFile()) {
            throw new FileNotFoundException("No shared clipboard image yet.");
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("Read-only provider.");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only provider.");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only provider.");
    }
}
