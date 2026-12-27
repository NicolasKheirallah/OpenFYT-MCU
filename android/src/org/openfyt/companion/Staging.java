package org.openfyt.companion;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Copies a picked update file to where com.syu.ms, a different app, can open it. The app's private
 * cache is closed to it, so from Android 10 the copy goes to the shared Download folder.
 */
final class Staging {
    private Staging() {}

    static File copy(Context ctx, Uri source) throws IOException {
        ContentResolver resolver = ctx.getContentResolver();
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        try (InputStream in = resolver.openInputStream(source)) {
            if (in == null) throw new IOException("cannot open the file");
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                data.write(buf, 0, n);
                if (data.size() > UpdateValidator.LIMIT + 1) throw new IOException("too large for an MCU update");
            }
        }
        return writeBytes(ctx, data.toByteArray());
    }

    static File writeBytes(Context ctx, byte[] data) throws IOException {
        if (data == null || data.length == 0) throw new IOException("empty update file");
        if (data.length > UpdateValidator.LIMIT + 1) throw new IOException("too large for an MCU update");
        if (Build.VERSION.SDK_INT < 29) {
            File staged = new File(ctx.getExternalFilesDir(null), "Stm32ud.bin");
            try (OutputStream out = new FileOutputStream(staged)) { out.write(data); }
            return staged;
        }
        ContentResolver resolver = ctx.getContentResolver();
        Uri downloads = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
        // Without storage permission this only matches copies this app made.
        resolver.delete(downloads, MediaStore.MediaColumns.DISPLAY_NAME + " LIKE ?", new String[]{"Stm32ud%.bin"});
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, "Stm32ud.bin");
        values.put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream");
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
        Uri target = resolver.insert(downloads, values);
        if (target == null) throw new IOException("cannot create the copy in Download");
        try (OutputStream out = resolver.openOutputStream(target)) {
            if (out == null) throw new IOException("cannot write the copy");
            out.write(data);
        }
        try (Cursor c = resolver.query(target, new String[]{MediaStore.MediaColumns.DATA}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return new File(c.getString(0));
        }
        throw new IOException("Android gave no path for the copy");
    }
}
