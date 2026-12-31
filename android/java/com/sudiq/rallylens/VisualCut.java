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
        public double activeFactor = 1.6;
        /** Absolute floor, so a dead-still video cannot trip the factor. */
        public double activeFloor = 0.06;
        /**
         * More than this much of the frame changing at once is something close
         * to the lens - a player walking past, a hand, a bag - not a rally.
         */
        public double obstructionFraction = 0.75;
        /** How long the picture must have been still before a point can start. */
        public double stillnessS = 1.5;
        /** A pause shorter than this does not split a point (a bounce, a let). */
        public double bridgeGapS = 1.2;
        /** Points shorter than this are not points. */
        public double minPointS = 2.5;
        /** Points longer than this are probably two points, or a stuck signal. */
        public double maxPointS = 90.0;
        /** How far before a serve a point starts. */
        public double serveLeadInS = 0.6;
        /** How far before the next serve the previous point ends. */
        public double serveTrailS = 0.4;
    }

    private VisualCut() {
    }

    /**
     * @param activity the fraction of the court that changed since the previous
     *                 sample, 0 to 1
     * @return candidate points, in order
     */
    public static List<Span> points(float[] activity, Config config) {
        List<Span> out = new ArrayList<>();
        if (activity == null || activity.length < 4) {
            return out;
        }
        int n = activity.length;
        double fps = Math.max(1.0, config.sampleRate);
        int smoothK = Math.max(1, (int) Math.round(config.smoothS * fps));
        int baseW = Math.max(2, (int) Math.round(config.baselineS * fps));
        int gapFrames = Math.max(1, (int) Math.round(config.bridgeGapS * fps));
        int stillFrames = Math.max(1, (int) Math.round(config.stillnessS * fps));

        // Something right in front of the lens is not play: drop it before
        // smoothing so it cannot drag the baseline or start a point.
        float[] cleaned = new float[n];
        for (int i = 0; i < n; i++) {
            cleaned[i] = activity[i] > config.obstructionFraction ? 0f : activity[i];
        }

        float[] smooth = new float[n];
        double running = 0;
        for (int i = 0; i < n; i++) {
            running += cleaned[i];
            if (i >= smoothK) {
                running -= cleaned[i - smoothK];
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
            // A point starts from stillness: if the picture was already busy,
            // this is the middle of something, not the start of a point.
            int quietBefore = 0;
            for (int k = start - 1; k >= 0 && !active[k]; k--) {
                quietBefore++;
            }
            int end = i;
            int j = i + 1;
            while (j < n) {
                if (active[j]) {
                    end = j;
                    j++;
                } else {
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
            boolean startsFromStillness = quietBefore >= stillFrames;
            if (startsFromStillness && length >= config.minPointS && length <= config.maxPointS) {
                out.add(new Span(startS, endS));
            }
            i = Math.max(j, i + 1);
        }
        return out;
    }

    /**
     * Points cut from serve times: a point runs from just before a serve to just
     * before the next one. This is the shape the serve-event model feeds, and it
     * is here so a better event signal can replace the picture-change one
     * without touching the cutter or the screen.
     *
     * @param serveTimes seconds at which a serve was struck, in order
     * @param durationS  the clip's length, so the last point has an end
     */
    public static List<Span> pointsFromServes(double[] serveTimes, double durationS, Config config) {
        List<Span> out = new ArrayList<>();
        if (serveTimes == null || serveTimes.length == 0 || durationS <= 0) {
            return out;
        }
        double lead = Math.max(0, config.serveLeadInS);
        double trail = Math.max(0, config.serveTrailS);
        double[] sorted = serveTimes.clone();
        java.util.Arrays.sort(sorted);
        for (int i = 0; i < sorted.length; i++) {
            double start = Math.max(0, sorted[i] - lead);
            double end = i + 1 < sorted.length
                    ? Math.min(durationS, sorted[i + 1] - trail)
                    : durationS;
            if (end - start >= config.minPointS) {
                out.add(new Span(start, end));
            }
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
