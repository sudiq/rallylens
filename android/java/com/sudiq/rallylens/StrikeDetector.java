package com.sudiq.rallylens;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Turns a tennis recording's audio into strikes, then rallies.
 *
 * Pure Java on purpose: no Android classes, so it runs and is tested on a
 * desktop JVM (see test/java/.../StrikeDetectorTest.java and FieldTest.java).
 *
 * A ball strike is a very short, very sharp transient. Two things separate it
 * from the rest of a park's noise: it is far louder than the last tenth of a
 * second (wind, traffic, chatter all move slowly by comparison), and it rises
 * within a single 10 ms frame. Both are measured against the recent past, not
 * a fixed level, so a quiet court and a noisy one behave the same way.
 */
public final class StrikeDetector {

    public static final class Config {
        /** Analysis frame length. */
        public float frameMs = 10f;
        /** Pre-emphasis coefficient: a cheap high pass before measuring power. */
        public float preEmphasis = 0.97f;
        /** Strike must beat the recent average by this much. */
        public float onsetAboveRecentDb = 12f;
        /** ...and rise this fast from the previous frame. */
        public float minRiseDb = 6f;
        /** Window the "recent average" is taken over. */
        public float recentWindowS = 0.10f;
        /** Ignore anything quieter than this outright (silent or muted mic). */
        public float floorDb = -60f;
        /** Two strikes cannot be closer than this. Real hits are 0.4 s apart at
         *  the fastest, so anything tighter is a bounce or noise. */
        public float refractoryS = 0.25f;
        /** Max gap between hits inside one rally; longer than this ends it. */
        public float rallyGapS = 6f;
        /** No clip is longer than this; longer runs are split at their widest gaps. */
        public float maxRallyS = 30f;
        /** A split never makes a piece shorter than this. */
        public float minSplitS = 5f;
        /** A rally needs at least this many hits (serve + return = 2). */
        public int minStrikesPerRally = 2;
        /** Clip starts this long before the first hit (catches the toss). */
        public float padBeforeS = 2.0f;
        /** Clip ends this long after the last hit. */
        public float padAfterS = 2.5f;
        /** Clips shorter than this are dropped. */
        public float minClipS = 3.0f;
    }

    /** One rally, in seconds from the start of the recording. */
    public static final class Rally {
        public final double startS;
        public final double endS;
        public final int strikes;
        public final double firstStrikeS;
        public final double lastStrikeS;

        public Rally(double startS, double endS, int strikes, double firstStrikeS, double lastStrikeS) {
            this.startS = startS;
            this.endS = endS;
            this.strikes = strikes;
            this.firstStrikeS = firstStrikeS;
            this.lastStrikeS = lastStrikeS;
        }

        public double lengthS() {
            return endS - startS;
        }

        @Override
        public String toString() {
            return String.format(java.util.Locale.UK, "%.1fs-%.1fs (%d hits)", startS, endS, strikes);
        }
    }

    private StrikeDetector() {
    }

    /** Per-frame level in dB for a mean-power envelope. */
    public static float[] toDb(float[] power) {
        float[] db = new float[power.length];
        for (int i = 0; i < power.length; i++) {
            db[i] = (float) (10.0 * Math.log10(Math.max(power[i], 1e-12)));
        }
        return db;
    }

    /** Frame indices of detected ball strikes. */
    public static int[] findStrikes(float[] power, Config c) {
        if (power.length == 0) {
            return new int[0];
        }
        float[] db = toDb(power);
        int recent = Math.max(2, Math.round(c.recentWindowS * 1000f / c.frameMs));
        int refractory = Math.max(1, Math.round(c.refractoryS * 1000f / c.frameMs));
        List<Integer> hits = new ArrayList<>();
        int last = -1000000;
        double windowSum = 0;
        for (int i = 0; i < db.length; i++) {
            // Average of the frames BEFORE this one, so a strike cannot hide in
            // its own baseline.
            int count = Math.min(i, recent);
            double meanPower = count > 0 ? windowSum / count : power[i];
            windowSum += power[i];
            if (i >= recent) {
                windowSum -= power[i - recent];
            }
            float recentDb = (float) (10.0 * Math.log10(Math.max(meanPower, 1e-12)));
            float rise = i > 0 ? db[i] - db[i - 1] : 0;
            boolean loudEnough = db[i] >= c.floorDb;
            boolean standsOut = db[i] - recentDb >= c.onsetAboveRecentDb;
            boolean sharp = rise >= c.minRiseDb;
            if (loudEnough && standsOut && sharp && (i - last) >= refractory) {
                int best = i;
                int stop = Math.min(db.length - 1, i + 3);
                for (int k = i + 1; k <= stop; k++) {
                    if (db[k] > db[best]) {
                        best = k;
                    }
                }
                hits.add(best);
                last = best;
            }
        }
        int[] out = new int[hits.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = hits.get(i);
        }
        return out;
    }

    /** Groups strike frames into rallies and gives each rally its clip bounds. */
    public static List<Rally> groupRallies(int[] strikeFrames, float frameMs, double durationS, Config c) {
        List<Rally> out = new ArrayList<>();
        if (strikeFrames.length == 0) {
            return out;
        }
        double frameS = frameMs / 1000.0;
        List<Double> times = new ArrayList<>(strikeFrames.length);
        for (int f : strikeFrames) {
            times.add(f * frameS);
        }

        // 1. A gap longer than rallyGapS ends a run.
        List<List<Double>> runs = new ArrayList<>();
        List<Double> run = new ArrayList<>();
        for (double t : times) {
            if (!run.isEmpty() && t - run.get(run.size() - 1) > c.rallyGapS) {
                runs.add(run);
                run = new ArrayList<>();
            }
            run.add(t);
        }
        if (!run.isEmpty()) {
            runs.add(run);
        }

        // 2. A run can still be far too long: on real recordings commentary,
        //    crowd and bounces fill the gaps between points, so the whole match
        //    arrives as one run. Split it at its widest internal gaps.
        List<List<Double>> points = new ArrayList<>();
        for (List<Double> r : runs) {
            List<Double> rest = r;
            while (rest.size() >= c.minStrikesPerRally
                    && rest.get(rest.size() - 1) - rest.get(0) > c.maxRallyS) {
                int best = -1;
                double bestGap = -1;
                for (int i = 1; i < rest.size(); i++) {
                    double gap = rest.get(i) - rest.get(i - 1);
                    double at = rest.get(i - 1) - rest.get(0);
                    if (at >= c.minSplitS && at <= c.maxRallyS && gap > bestGap) {
                        bestGap = gap;
                        best = i;
                    }
                }
                if (best < 0) {
                    break;
                }
                points.add(new ArrayList<>(rest.subList(0, best)));
                rest = new ArrayList<>(rest.subList(best, rest.size()));
            }
            points.add(rest);
        }

        // 3. Turn each point into clip bounds.
        double prevEnd = -1;
        for (List<Double> p : points) {
            int hits = p.size();
            if (hits < c.minStrikesPerRally) {
                continue;
            }
            double first = p.get(0);
            double last = p.get(hits - 1);
            double start = Math.max(0, first - c.padBeforeS);
            double end = last + c.padAfterS;
            if (durationS > 0) {
                end = Math.min(durationS, end);
            }
            if (start <= prevEnd) {
                start = prevEnd; // never overlap the previous clip
            }
            if (end - start < c.minClipS) {
                continue;
            }
            out.add(new Rally(start, end, hits, first, last));
            prevEnd = end;
        }
        return out;
    }

    static float median(float[] a, int lo, int hi) {
        if (hi <= lo) {
            return a[Math.min(lo, a.length - 1)];
        }
        float[] copy = Arrays.copyOfRange(a, lo, hi);
        Arrays.sort(copy);
        return copy[copy.length / 2];
    }
}
