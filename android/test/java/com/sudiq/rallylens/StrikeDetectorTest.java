package com.sudiq.rallylens;

import java.util.List;
import java.util.Random;

/**
 * Plain-JVM checks for the strike and rally detector: no Android, no JUnit.
 * Run with: java -cp <classes> com.sudiq.rallylens.StrikeDetectorTest
 * Exits non-zero if anything fails.
 */
public final class StrikeDetectorTest {

    private static int failures = 0;

    public static void main(String[] args) {
        testFindsKnownStrikesAndRallies();
        testQuietRecordingHasNoRallies();
        testLowHumIsNotAStrike();
        testClipBoundsStayInsideTheRecording();
        testSingleHitIsNotARally();
        testVoiceLikeBurstsAreNotStrikes();
        if (failures == 0) {
            System.out.println("ALL TESTS PASSED");
        } else {
            System.out.println(failures + " TEST(S) FAILED");
            System.exit(1);
        }
    }

    private static final int RATE = 48000;

    /** Quiet park background: hiss plus a 50 Hz mains hum and a slow breeze. */
    private static float[] background(double seconds, long seed) {
        Random rnd = new Random(seed);
        int n = (int) Math.round(seconds * RATE);
        float[] out = new float[n];
        for (int i = 0; i < n; i++) {
            double t = i / (double) RATE;
            double breeze = 0.02 * Math.sin(2 * Math.PI * 0.3 * t);
            double hum = 0.05 * Math.sin(2 * Math.PI * 50 * t);
            out[i] = (float) (0.01 * rnd.nextGaussian() + breeze + hum);
        }
        return out;
    }

    /** A ball strike: a few ms of broadband noise that decays fast. */
    private static void strike(float[] buf, double atSeconds, float amplitude, long seed) {
        Random rnd = new Random(seed);
        int start = (int) Math.round(atSeconds * RATE);
        int length = (int) Math.round(0.008 * RATE);
        for (int i = 0; i < length && start + i < buf.length; i++) {
            double env = Math.exp(-i / (0.0025 * RATE));
            buf[start + i] += (float) (amplitude * env * rnd.nextGaussian() * 0.5);
        }
    }

    private static float[] envelope(float[] pcm, StrikeDetector.Config cfg) {
        EnvelopeBuilder builder = new EnvelopeBuilder(RATE, cfg);
        builder.add(pcm, pcm.length);
        return builder.finish();
    }

    /** A shouted syllable: a sustained low tone that swells and fades. */
    private static void syllable(float[] buf, double atSeconds, double lengthSeconds) {
        int start = (int) Math.round(atSeconds * RATE);
        int length = (int) Math.round(lengthSeconds * RATE);
        for (int i = 0; i < length && start + i < buf.length; i++) {
            double t = i / (double) RATE;
            double env = Math.sin(Math.PI * i / length);
            double f0 = 180;
            double v = 0.3 * env * (Math.sin(2 * Math.PI * f0 * t)
                    + 0.5 * Math.sin(2 * Math.PI * 2 * f0 * t)
                    + 0.25 * Math.sin(2 * Math.PI * 3 * f0 * t));
            buf[start + i] += (float) v;
        }
    }

    private static void testVoiceLikeBurstsAreNotStrikes() {
        float[] audio = background(40, 21);
        double[] shouts = {5.0, 9.0, 13.5, 18.0, 22.5, 27.0, 31.5, 35.0};
        for (double at : shouts) {
            syllable(audio, at, 0.35);
        }
        StrikeDetector.Config cfg = new StrikeDetector.Config();
        float[] env = envelope(audio, cfg);
        int[] found = StrikeDetector.findStrikes(env, cfg);
        check("shouted syllables are not counted as strikes (got " + found.length + ")", found.length == 0);
    }

    private static void testFindsKnownStrikesAndRallies() {
        double duration = 80;
        float[] audio = background(duration, 7);
        double[] hits = {10.0, 11.6, 13.1, 14.9, 16.3,      // rally 1: 5 hits
                30.0, 31.2, 33.0,                            // rally 2: 3 hits
                60.0, 61.0, 62.5, 64.0, 65.5, 67.0, 68.5};   // rally 3: 7 hits
        for (int i = 0; i < hits.length; i++) {
            strike(audio, hits[i], 0.6f, 100 + i);
        }
        StrikeDetector.Config cfg = new StrikeDetector.Config();
        float[] env = envelope(audio, cfg);
        int[] found = StrikeDetector.findStrikes(env, cfg);
        List<StrikeDetector.Rally> rallies = StrikeDetector.groupRallies(found, cfg.frameMs, duration, cfg);

        check("detects every strike (found " + found.length + " of " + hits.length + ")",
                Math.abs(found.length - hits.length) <= 1);
        check("groups them into 3 rallies (got " + rallies.size() + ")", rallies.size() == 3);
        if (rallies.size() == 3) {
            check("rally 1 hit count", Math.abs(rallies.get(0).strikes - 5) <= 1);
            check("rally 2 hit count", Math.abs(rallies.get(1).strikes - 3) <= 1);
            check("rally 3 hit count", Math.abs(rallies.get(2).strikes - 7) <= 1);
            check("rally 1 starts near 8s (got " + rallies.get(0).startS + ")",
                    rallies.get(0).startS > 7.0 && rallies.get(0).startS < 9.0);
        }
    }

    private static void testQuietRecordingHasNoRallies() {
        StrikeDetector.Config cfg = new StrikeDetector.Config();
        float[] env = envelope(background(30, 11), cfg);
        int[] found = StrikeDetector.findStrikes(env, cfg);
        check("quiet 30s has no strikes (got " + found.length + ")", found.length == 0);
    }

    private static void testLowHumIsNotAStrike() {
        StrikeDetector.Config cfg = new StrikeDetector.Config();
        int n = RATE * 20;
        float[] audio = new float[n];
        for (int i = 0; i < n; i++) {
            double t = i / (double) RATE;
            audio[i] = (float) (0.4 * Math.sin(2 * Math.PI * 50 * t));
        }
        int[] found = StrikeDetector.findStrikes(envelope(audio, cfg), cfg);
        check("a loud 50 Hz hum is not a strike (got " + found.length + ")", found.length == 0);
    }

    private static void testClipBoundsStayInsideTheRecording() {
        double duration = 40;
        float[] audio = background(duration, 3);
        strike(audio, 0.5, 0.6f, 1);
        strike(audio, 1.2, 0.6f, 2);
        strike(audio, 39.0, 0.6f, 3);
        strike(audio, 39.4, 0.6f, 4);
        StrikeDetector.Config cfg = new StrikeDetector.Config();
        float[] env = envelope(audio, cfg);
        List<StrikeDetector.Rally> rallies =
                StrikeDetector.groupRallies(StrikeDetector.findStrikes(env, cfg), cfg.frameMs, duration, cfg);
        boolean inside = true;
        double previousEnd = -1;
        for (StrikeDetector.Rally r : rallies) {
            if (r.startS < 0 || r.endS > duration + 1e-6 || r.startS < previousEnd) {
                inside = false;
            }
            previousEnd = r.endS;
        }
        check("clip bounds stay inside the recording and never overlap", inside && rallies.size() == 2);
    }

    private static void testSingleHitIsNotARally() {
        float[] audio = background(30, 5);
        strike(audio, 12.0, 0.6f, 42);
        StrikeDetector.Config cfg = new StrikeDetector.Config();
        float[] env = envelope(audio, cfg);
        List<StrikeDetector.Rally> rallies =
                StrikeDetector.groupRallies(StrikeDetector.findStrikes(env, cfg), cfg.frameMs, 30, cfg);
        check("one hit alone is not a rally (got " + rallies.size() + ")", rallies.isEmpty());
    }

    private static void check(String label, boolean ok) {
        System.out.println((ok ? "  PASS  " : "  FAIL  ") + label);
        if (!ok) {
            failures++;
        }
    }
}
