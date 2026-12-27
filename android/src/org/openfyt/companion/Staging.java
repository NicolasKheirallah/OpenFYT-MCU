package org.openfyt.companion;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.Locale;

/**
 * Copies a picked update file to where com.syu.ms, a different app, can open it. The app's private
 * cache is closed to it, so from Android 10 the copy goes to the shared Download folder.
 */
final class Staging {
    private Staging() {}

    /** Copies an update file and, if the user picked it too, its signature. */
    static File copy(Context ctx, List<Uri> sources) throws IOException {
        byte[] image = null, signature = null;
        for (Uri source : sources) {
            boolean isSignature = name(ctx, source).toLowerCase(Locale.US).endsWith(".sig");
            if (isSignature ? signature != null : image != null)
                throw new IOException("pick one update file and at most its .sig file");
            if (isSignature) signature = read(ctx, source);
            else image = read(ctx, source);
        }
        return writeBytes(ctx, image, signature);
    }

    /** Where the signature of the staged file is. com.syu.ms does not need it, so it stays private. */
    static File signature(Context ctx) { return new File(ctx.getFilesDir(), "update.sig"); }

    private static String name(Context ctx, Uri source) {
        try (Cursor c = ctx.getContentResolver().query(source, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
        }
        return "";
    }

    private static byte[] read(Context ctx, Uri source) throws IOException {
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
        return data.toByteArray();
    }

    static File writeBytes(Context ctx, byte[] data, byte[] signature) throws IOException {
        // Never leave the signature of an earlier file behind.
        if (!signature(ctx).delete() && signature(ctx).exists()) throw new IOException("cannot replace the signature");
        if (data == null || data.length == 0) throw new IOException("empty update file");
        if (data.length > UpdateValidator.LIMIT + 1) throw new IOException("too large for an MCU update");
        if (signature != null) {
            try (OutputStream out = new FileOutputStream(signature(ctx))) { out.write(signature); }
        }
        if (Build.VERSION.SDK_INT < 29) {
            File dir = ctx.getExternalFilesDir(null);
            if (dir == null) throw new IOException("External storage unavailable");
            File staged = new File(dir, "Stm32ud.bin");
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
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri target = resolver.insert(downloads, values);
        if (target == null) throw new IOException("cannot create the copy in Download");
        try {
            try (OutputStream out = resolver.openOutputStream(target)) {
                if (out == null) throw new IOException("cannot write the copy");
                out.write(data);
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            resolver.update(target, done, null, null);
            try (Cursor c = resolver.query(target, new String[]{MediaStore.MediaColumns.DATA}, null, null, null)) {
                if (c != null && c.moveToFirst() && c.getString(0) != null) return new File(c.getString(0));
            }
            throw new IOException("Android gave no path for the copy");
        } catch (IOException | RuntimeException e) {
            try { resolver.delete(target, null, null); } catch (Exception ignored) {}
            throw e;
        }
    }
}
