package com.sudiq.rallylens;

import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;

import java.io.File;

/**
 * Reads a video's picture and measures how much of the court changes from frame
 * to frame.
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
    /** Blocks the frame is judged in. */
    private static final int BLOCK_COLS = 10;
    private static final int BLOCK_ROWS = 6;
    private static final int BLOCK_W = WIDTH / BLOCK_COLS;
    private static final int BLOCK_H = HEIGHT / BLOCK_ROWS;
    /** The strip nearest the camera: a passer-by fills it, play does not. */
    private static final int PLAY_AREA_BOTTOM = (int) (HEIGHT * 0.82);
    /** A block counts as changed above this much grey difference (0-255). */
    private static final int BLOCK_CHANGE = 4;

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

    /**
     * What fraction of the court changed, block by block. Counting blocks
     * rather than averaging pixels keeps one huge change (a player walking
     * across the lens) from swamping a rally, and the strip nearest the camera
     * is left out because that is where a passer-by fills the frame.
     */
    private static float difference(int[] a, int[] b) {
        int changed = 0;
        int blocks = 0;
        for (int by = 0; by < BLOCK_ROWS; by++) {
            int y0 = by * BLOCK_H;
            if (y0 >= PLAY_AREA_BOTTOM) {
                continue;
            }
            for (int bx = 0; bx < BLOCK_COLS; bx++) {
                int x0 = bx * BLOCK_W;
                int sum = 0;
                int count = 0;
                for (int y = y0; y < Math.min(y0 + BLOCK_H, PLAY_AREA_BOTTOM); y += 2) {
                    int row = y * WIDTH;
                    for (int x = x0; x < x0 + BLOCK_W; x++) {
                        int pa = a[row + x];
                        int pb = b[row + x];
                        int la = ((pa >> 16 & 0xFF) * 77 + (pa >> 8 & 0xFF) * 150 + (pa & 0xFF) * 29) >> 8;
                        int lb = ((pb >> 16 & 0xFF) * 77 + (pb >> 8 & 0xFF) * 150 + (pb & 0xFF) * 29) >> 8;
                        sum += Math.abs(la - lb);
                        count++;
                    }
                }
                blocks++;
                if (count > 0 && sum / count > BLOCK_CHANGE) {
                    changed++;
                }
            }
        }
        return blocks == 0 ? 0f : (float) changed / blocks;
    }
}
