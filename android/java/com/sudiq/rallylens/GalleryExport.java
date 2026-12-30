package com.sudiq.rallylens;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** Copies finished clips into the phone's gallery under Movies/RallyLens. */
public final class GalleryExport {

    private GalleryExport() {
    }

    public static Uri save(Context ctx, File clip, String displayName) throws IOException {
        ContentResolver cr = ctx.getContentResolver();
        ContentValues values = new ContentValues();
        values.put(MediaStore.Video.Media.DISPLAY_NAME, displayName);
        values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
        values.put(MediaStore.Video.Media.DATE_ADDED, System.currentTimeMillis() / 1000L);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/RallyLens");
            values.put(MediaStore.Video.Media.IS_PENDING, 1);
        }
        Uri uri = cr.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values);
        if (uri == null) {
            throw new IOException("Could not create a gallery entry");
        }
        try (InputStream in = new FileInputStream(clip);
             OutputStream out = cr.openOutputStream(uri)) {
            if (out == null) {
                throw new IOException("Could not open the gallery entry for writing");
            }
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
        } catch (IOException | RuntimeException e) {
            // A half-copied entry would sit invisible in the gallery forever.
            try {
                cr.delete(uri, null, null);
            } catch (RuntimeException ignored) {
            }
            throw e;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues done = new ContentValues();
            done.put(MediaStore.Video.Media.IS_PENDING, 0);
            cr.update(uri, done, null, null);
        }
        return uri;
    }
}
