package com.sudiq.rallylens;

import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;

import java.io.File;

/**
 * Reads a video's picture and measures how much it changes from frame to frame.
 *
 * Sound is not used at all, so a clip recorded with the microphone off, or one
 * where the court noise drowns everything, still produces a signal: still while
 * the players reset, busy while the ball is in play.
 */
public final class VisualScanner {

    public interface Progress {
        void onProgress(int percent);
    }

    public static final class Result {
        public final float[] motion;
        public final double sampleRate;
        public final double durationS;

        Result(float[] motion, double sampleRate, double durationS) {
            this.motion = motion;
            this.sampleRate = sampleRate;
            this.durationS = durationS;
        }
    }

    /** Wide and small: the point is where the play is, not what the players look like. */
    private static final int WIDTH = 160;
    private static final int HEIGHT = 90;
    /** A long match is sampled more coarsely so the scan still finishes. */
    private static final int MAX_SAMPLES = 4800;

    private VisualScanner() {
    }

    public static Result scan(File file, double wantedFps, Progress progress) {
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(file.getAbsolutePath());
            double durationS = parseDuration(retriever);
            if (durationS <= 0) {
                return new Result(new float[0], wantedFps, 0);
            }
            double fps = wantedFps;
            if (durationS * fps > MAX_SAMPLES) {
                fps = MAX_SAMPLES / durationS;
            }
            int count = (int) Math.floor(durationS * fps);
            float[] motion = new float[count];
            int[] previous = null;
            int[] pixels = new int[WIDTH * HEIGHT];
            for (int i = 0; i < count; i++) {
                long us = (long) ((i / fps) * 1_000_000L);
                Bitmap frame = retriever.getScaledFrameAtTime(us,
                        MediaMetadataRetriever.OPTION_CLOSEST, WIDTH, HEIGHT);
                if (frame == null) {
                    continue;
                }
                frame.getPixels(pixels, 0, WIDTH, 0, 0, WIDTH, HEIGHT);
                frame.recycle();
                int[] current = pixels.clone();
                if (previous != null) {
                    motion[i] = difference(previous, current);
                }
                previous = current;
                if (progress != null && i % 8 == 0) {
                    progress.onProgress((int) (100L * i / Math.max(1, count)));
                }
            }
            return new Result(motion, fps, durationS);
        } catch (RuntimeException e) {
            return new Result(new float[0], wantedFps, 0);
        } finally {
            try {
                retriever.release();
            } catch (RuntimeException | java.io.IOException ignored) {
                // Nothing useful to do if the reader will not close.
            }
        }
    }

    private static double parseDuration(MediaMetadataRetriever retriever) {
        String ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
        try {
            return ms == null ? 0 : Long.parseLong(ms) / 1000.0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Mean change per pixel, on a 0-255 grey scale. */
    private static float difference(int[] a, int[] b) {
        long sum = 0;
        for (int i = 0; i < a.length; i++) {
            int pa = a[i];
            int pb = b[i];
            int la = ((pa >> 16 & 0xFF) * 77 + (pa >> 8 & 0xFF) * 150 + (pa & 0xFF) * 29) >> 8;
            int lb = ((pb >> 16 & 0xFF) * 77 + (pb >> 8 & 0xFF) * 150 + (pb & 0xFF) * 29) >> 8;
            sum += Math.abs(la - lb);
        }
        return (float) ((double) sum / a.length);
    }
}
