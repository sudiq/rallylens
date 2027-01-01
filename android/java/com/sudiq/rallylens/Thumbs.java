package com.sudiq.rallylens;

import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Small stills for the point list. One worker, a small cache, and every frame
 * is fetched from the nearest sync frame so a 75 row list does not crawl.
 */
public final class Thumbs {

    private static final LruCache<String, Bitmap> CACHE = new LruCache<>(64);
    private static final ExecutorService POOL = Executors.newSingleThreadExecutor();
    private static final Handler UI = new Handler(Looper.getMainLooper());

    private Thumbs() {
    }

    public static void load(final File video, final double atS, final ImageView into, final int sizePx) {
        if (video == null || into == null) {
            return;
        }
        final String key = video.getAbsolutePath() + "@" + (long) atS + "@" + sizePx;
        Bitmap cached = CACHE.get(key);
        if (cached != null) {
            into.setImageBitmap(cached);
            return;
        }
        into.setTag(key);
        POOL.execute(() -> {
            Bitmap frame = null;
            MediaMetadataRetriever retriever = new MediaMetadataRetriever();
            try {
                retriever.setDataSource(video.getAbsolutePath());
                frame = retriever.getFrameAtTime((long) (atS * 1_000_000L),
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            } catch (RuntimeException ignored) {
                // A frame we cannot read is a blank tile, not a crash.
            } finally {
                try {
                    retriever.release();
                } catch (java.io.IOException | RuntimeException ignored) {
                }
            }
            if (frame == null) {
                return;
            }
            int width = frame.getWidth();
            int height = frame.getHeight();
            if (width > 0 && height > 0) {
                float scale = (float) sizePx / Math.min(width, height);
                Bitmap scaled = Bitmap.createScaledBitmap(frame,
                        Math.max(1, Math.round(width * scale)),
                        Math.max(1, Math.round(height * scale)), true);
                if (scaled != frame) {
                    frame.recycle();
                }
                frame = scaled;
            }
            final Bitmap done = frame;
            CACHE.put(key, done);
            UI.post(() -> {
                if (key.equals(into.getTag())) {
                    into.setImageBitmap(done);
                }
            });
        });
    }
}
