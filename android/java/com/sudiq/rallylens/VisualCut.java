package com.sudiq.rallylens;

import java.util.ArrayList;
import java.util.List;

/**
 * Finds the points in a match from the picture alone, for footage with no
 * usable sound.
 *
 * The signal is how much the court changes between frames: still while the
 * players walk about and reset, busy while the ball is in play. A point starts
 * when the picture comes alive after being still, and ends when it settles
 * again. That is the whole idea; the thresholds below are the tuning.
 *
 * This deliberately produces candidates, not answers. It is offered as
 * suggestions the player can keep or ignore, never as automatic cuts.
 */
public final class VisualCut {

    /** One candidate point, in seconds from the start of the video. */
    public static final class Span {
        public final double startS;
        public final double endS;

        Span(double startS, double endS) {
            this.startS = startS;
            this.endS = endS;
        }
    }

    public static final class Config {
        /** Frames per second the picture was sampled at. */
        public double sampleRate = 4.0;
        /** Smoothing window, seconds: long enough to bridge a single slow frame. */
        public double smoothS = 0.75;
        /**
         * Half-width of the window the resting level is measured over. It has to
         * be much longer than a point, or a long rally teaches the detector that
         * busy is normal and it goes quiet in the middle of the point.
         */
        public double baselineS = 20.0;
        /** Which part of that window is "resting". */
        public double baselinePercentile = 0.15;
        /** How much busier than resting counts as play. */
        public double activeFactor = 1.8;
        /** Absolute floor, so a silent, dead-still video cannot trip the factor. */
        public double activeFloor = 1.5;
        /** A pause shorter than this does not split a point (a bounce, a let). */
        public double bridgeGapS = 1.2;
        /** Points shorter than this are not points. */
        public double minPointS = 2.5;
        /** Points longer than this are probably two points, or a stuck signal. */
        public double maxPointS = 90.0;
    }

    private VisualCut() {
    }

    /**
     * @param motion how much the picture changed since the previous sample
     * @return candidate points, in order
     */
    public static List<Span> points(float[] motion, Config config) {
        List<Span> out = new ArrayList<>();
        if (motion == null || motion.length < 4) {
            return out;
        }
        int n = motion.length;
        double fps = Math.max(1.0, config.sampleRate);
        int smoothK = Math.max(1, (int) Math.round(config.smoothS * fps));
        int baseW = Math.max(2, (int) Math.round(config.baselineS * fps));
        int gapFrames = Math.max(1, (int) Math.round(config.bridgeGapS * fps));

        float[] smooth = new float[n];
        double running = 0;
        for (int i = 0; i < n; i++) {
            running += motion[i];
            if (i >= smoothK) {
                running -= motion[i - smoothK];
            }
            smooth[i] = (float) (running / Math.min(i + 1, smoothK));
        }

        boolean[] active = new boolean[n];
        float[] window = new float[2 * baseW + 1];
        for (int i = 0; i < n; i++) {
            int lo = Math.max(0, i - baseW);
            int hi = Math.min(n - 1, i + baseW);
            int count = 0;
            for (int j = lo; j <= hi; j++) {
                window[count++] = smooth[j];
            }
            float resting = percentile(window, count, config.baselinePercentile);
            float threshold = (float) Math.max(resting * config.activeFactor, config.activeFloor);
            active[i] = smooth[i] > threshold;
        }

        int i = 0;
        while (i < n) {
            if (!active[i]) {
                i++;
                continue;
            }
            int start = i;
            int end = i;
            int j = i + 1;
            while (j < n) {
                if (active[j]) {
                    end = j;
                    j++;
                } else {
                    // A short quiet spell inside a point (a ball being collected)
                    // does not end it; a long one does.
                    int k = j;
                    while (k < n && !active[k] && k - j < gapFrames) {
                        k++;
                    }
                    if (k < n && active[k]) {
                        j = k;
                    } else {
                        break;
                    }
                }
            }
            double startS = start / fps;
            double endS = (end + 1) / fps;
            double length = endS - startS;
            if (length >= config.minPointS && length <= config.maxPointS) {
                out.add(new Span(startS, endS));
            }
            i = Math.max(j, i + 1);
        }
        return out;
    }

    private static float percentile(float[] values, int count, double p) {
        float[] copy = new float[count];
        System.arraycopy(values, 0, copy, 0, count);
        java.util.Arrays.sort(copy);
        int index = (int) Math.round(p * (count - 1));
        return copy[Math.max(0, Math.min(count - 1, index))];
    }
}
