package com.sudiq.rallylens;

import java.io.DataInputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Runs the detector over real recorded audio (raw mono float32 from ffmpeg).
 *
 *   FieldTest bg    <file.f32> <rate>          detector on the recording as-is
 *   FieldTest mixed <file.f32> <rate> <out.f32> real background + known strikes
 *
 * "mixed" is the useful one: it drops ball strikes at known times into a real
 * noisy recording, so recall and precision have a ground truth.
 */
public final class FieldTest {

    public static void main(String[] args) throws IOException {
        String mode = args[0];
        float[] audio = read(args[1]);
        int rate = Integer.parseInt(args[2]);
        StrikeDetector.Config cfg = new StrikeDetector.Config();

        if (mode.equals("bg")) {
            report(audio, rate, cfg, "real recording, no ground truth");
            return;
        }
        if (mode.equals("times")) {
            EnvelopeBuilder b = new EnvelopeBuilder(rate, cfg);
            b.add(audio, audio.length);
            int[] hits = StrikeDetector.findStrikes(b.finish(), cfg);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < Math.min(hits.length, 40); i++) {
                sb.append(String.format(java.util.Locale.UK, "%.2f ", hits[i] * cfg.frameMs / 1000.0));
            }
            System.out.println("strike times: " + sb);
            return;
        }

        // Insert rallies of strikes into the real background.
        double[][] rallies = {
                {40, 41.4, 42.6, 44.3, 45.9},
                {120, 121.1, 123.0, 124.4},
                {200, 201.5, 203.1, 205.0, 206.2, 207.8},
                {320, 321.3, 322.9},
                {400, 401.2, 402.6, 404.1, 405.9, 407.2, 408.9},
                {500, 501.0, 502.4},
        };
        Random rnd = new Random(99);
        int inserted = 0;
        for (double[] rally : rallies) {
            for (double at : rally) {
                insertStrike(audio, at, 0.45f, rate, rnd.nextLong());
                inserted++;
            }
        }
        if (args.length > 3) {
            write(args[3], audio);
        }
        System.out.println("inserted " + inserted + " strikes in " + rallies.length + " rallies");
        report(audio, rate, cfg, "real background + known strikes");
    }

    private static void report(float[] audio, int rate, StrikeDetector.Config cfg, String label) {
        EnvelopeBuilder builder = new EnvelopeBuilder(rate, cfg);
        builder.add(audio, audio.length);
        float[] env = builder.finish();
        double duration = audio.length / (double) rate;
        int[] strikes = StrikeDetector.findStrikes(env, cfg);
        List<StrikeDetector.Rally> found = StrikeDetector.groupRallies(strikes, cfg.frameMs, duration, cfg);
        System.out.printf("%s: %.1fs, %d strikes, %d rallies%n", label, duration, strikes.length, found.size());
        for (int i = 0; i < Math.min(12, found.size()); i++) {
            StrikeDetector.Rally r = found.get(i);
            System.out.printf("   rally %2d  %6.1f - %6.1f  %d hits%n", i + 1, r.startS, r.endS, r.strikes);
        }
    }

    private static void insertStrike(float[] buf, double atSeconds, float amplitude, int rate, long seed) {
        Random rnd = new Random(seed);
        int start = (int) Math.round(atSeconds * rate);
        int length = (int) Math.round(0.010 * rate);
        for (int i = 0; i < length && start + i < buf.length; i++) {
            double env = Math.exp(-i / (0.0030 * rate));
            buf[start + i] += (float) (amplitude * env * rnd.nextGaussian() * 0.6);
        }
    }

    private static float[] read(String path) throws IOException {
        DataInputStream in = new DataInputStream(new FileInputStream(path));
        byte[] all = in.readAllBytes();
        in.close();
        int n = all.length / 4;
        float[] out = new float[n];
        for (int i = 0; i < n; i++) {
            int b0 = all[4 * i] & 0xff;
            int b1 = all[4 * i + 1] & 0xff;
            int b2 = all[4 * i + 2] & 0xff;
            int b3 = all[4 * i + 3] & 0xff;
            out[i] = Float.intBitsToFloat(b0 | (b1 << 8) | (b2 << 16) | (b3 << 24));
        }
        return out;
    }

    private static void write(String path, float[] data) throws IOException {
        java.io.DataOutputStream out = new java.io.DataOutputStream(new java.io.FileOutputStream(path));
        for (float v : data) {
            out.writeInt(Float.floatToIntBits(v));
        }
        out.close();
    }
}
