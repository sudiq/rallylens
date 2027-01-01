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


    /** One rung of the recording ladder: a size and the rate asked for at it. */
    public static final class Recording {
        public final Size size;
        public final int fps;

        Recording(Size size, int fps) {
            this.size = size;
            this.fps = fps;
        }

        @Override
        public String toString() {
            return size.getWidth() + "x" + size.getHeight() + "@" + fps;
        }
    }

    /**
     * The best recording this camera can actually hold, from the spec down:
     * 4K60, 4K30, 1080p60, 1080p30. A rung is only offered when the camera
     * lists the size for recording and can deliver frames fast enough for the
     * rate, so the recorder is never asked for something the hardware will
     * refuse halfway through a session.
     */
    public static Recording chooseRecording(Size[] supported, FrameDurations durations) {
        int[][] ladder = {{3840, 2160, 60}, {3840, 2160, 30}, {1920, 1080, 60}, {1920, 1080, 30}};
        for (int[] rung : ladder) {
            Size want = new Size(rung[0], rung[1]);
            if (!offers(supported, want)) {
                continue;
            }
            if (durations != null && !durations.canHold(want, rung[2])) {
                continue;
            }
            return new Recording(want, rung[2]);
        }
        // Nothing on the ladder: the largest 16:9 it offers, at 30.
        return new Recording(chooseVideoSize(supported), 30);
    }

    /** How fast this camera can produce frames at a given size. */
    public interface FrameDurations {
        boolean canHold(Size size, int fps);
    }

    private static boolean offers(Size[] supported, Size want) {
        if (supported == null) {
            return false;
        }
        for (Size s : supported) {
            if (s.getWidth() == want.getWidth() && s.getHeight() == want.getHeight()) {
                return true;
            }
        }
        return false;
    }

    /** Largest preview that has the same shape as the recording, capped at 4K. */
    public static Size choosePreviewSize(Size[] supported, Size videoSize) {
        if (supported == null || supported.length == 0) {
            return videoSize;
        }
        double want = aspect(videoSize);
        Size best = null;
        for (Size s : supported) {
            if (s.getWidth() > 3840 || s.getHeight() > 2160) {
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
            if (s.getWidth() > 3840 || s.getHeight() > 2160) {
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
