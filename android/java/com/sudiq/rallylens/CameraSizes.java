package com.sudiq.rallylens;

import android.util.Size;

/**
 * Picking camera sizes. Kept separate and free of camera calls so the choice can
 * be tested: the preview must have the same shape as the recording, or the frame
 * he sets up is not the frame that gets recorded.
 */
public final class CameraSizes {

    private CameraSizes() {
    }

    /** Largest recording size up to 1920x1080, preferring 16:9. */
    public static Size chooseVideoSize(Size[] supported) {
        if (supported == null || supported.length == 0) {
            return new Size(1920, 1080);
        }
        Size best = null;
        for (Size s : supported) {
            if (s.getWidth() > 1920 || s.getHeight() > 1080) {
                continue;
            }
            if (Math.abs(aspect(s) - 16.0 / 9.0) > 0.02) {
                continue;
            }
            if (best == null || s.getWidth() * s.getHeight() > best.getWidth() * best.getHeight()) {
                best = s;
            }
        }
        if (best != null) {
            return best;
        }
        // Nothing 16:9: take the closest shape to it, then the largest of those.
        double want = 16.0 / 9.0;
        for (Size s : supported) {
            if (s.getWidth() > 1920 || s.getHeight() > 1080) {
                continue;
            }
            if (best == null || Math.abs(aspect(s) - want) < Math.abs(aspect(best) - want)) {
                best = s;
            }
        }
        return best == null ? supported[0] : best;
    }

    /** Largest preview that has the same shape as the recording, capped at 1080p. */
    public static Size choosePreviewSize(Size[] supported, Size videoSize) {
        if (supported == null || supported.length == 0) {
            return videoSize;
        }
        double want = aspect(videoSize);
        Size best = null;
        for (Size s : supported) {
            if (s.getWidth() > 1920 || s.getHeight() > 1080) {
                continue;
            }
            if (Math.abs(aspect(s) - want) > 0.02) {
                continue;
            }
            if (best == null || s.getWidth() * s.getHeight() > best.getWidth() * best.getHeight()) {
                best = s;
            }
        }
        if (best != null) {
            return best;
        }
        // Nothing matching: take the closest shape that the camera actually
        // offers. Returning the video size here would ask for a preview size the
        // device may not support and the session would fail.
        double bestDelta = Double.MAX_VALUE;
        for (Size s : supported) {
            if (s.getWidth() > 1920 || s.getHeight() > 1080) {
                continue;
            }
            double delta = Math.abs(aspect(s) - want);
            if (delta < bestDelta) {
                bestDelta = delta;
                best = s;
            }
        }
        return best == null ? supported[0] : best;
    }

    private static double aspect(Size s) {
        return s.getHeight() == 0 ? 0 : s.getWidth() / (double) s.getHeight();
    }
}
