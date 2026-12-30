package com.sudiq.rallylens;

import java.io.DataInputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.List;

/**
 * Runs the detector over a raw mono float32 PCM file (ffmpeg -f f32le) and
 * prints what it found. Used to check the detector against real recordings.
 *
 * java com.sudiq.rallylens.RallyProbe <file.f32> <sampleRate>
 */
public final class RallyProbe {
    public static void main(String[] args) throws IOException {
        String path = args[0];
        int rate = Integer.parseInt(args[1]);
        StrikeDetector.Config cfg = new StrikeDetector.Config();

        EnvelopeBuilder builder = new EnvelopeBuilder(rate, cfg);
        DataInputStream in = new DataInputStream(new FileInputStream(path));
        byte[] chunk = new byte[4 * 65536];
        long samples = 0;
        float[] mono = new float[65536];
        while (true) {
            int read = in.read(chunk);
            if (read <= 0) {
                break;
            }
            int n = read / 4;
            for (int i = 0; i < n; i++) {
                int b0 = chunk[4 * i] & 0xff;
                int b1 = chunk[4 * i + 1] & 0xff;
                int b2 = chunk[4 * i + 2] & 0xff;
                int b3 = chunk[4 * i + 3] & 0xff;
                mono[i] = Float.intBitsToFloat(b0 | (b1 << 8) | (b2 << 16) | (b3 << 24));
            }
            builder.add(mono, n);
            samples += n;
        }
        in.close();

        float[] env = builder.finish();
        double duration = samples / (double) rate;
        int[] strikes = StrikeDetector.findStrikes(env, cfg);
        List<StrikeDetector.Rally> rallies = StrikeDetector.groupRallies(strikes, cfg.frameMs, duration, cfg);

        System.out.printf("duration %.1fs, strikes %d, rallies %d%n", duration, strikes.length, rallies.size());
        for (int i = 0; i < Math.min(rallies.size(), 25); i++) {
            StrikeDetector.Rally r = rallies.get(i);
            System.out.printf("  rally %2d  %6.1fs - %6.1fs  %d hits  (%.1fs)%n",
                    i + 1, r.startS, r.endS, r.strikes, r.lengthS());
        }
        if (!rallies.isEmpty()) {
            double total = 0;
            int hits = 0;
            for (StrikeDetector.Rally r : rallies) {
                total += r.lengthS();
                hits += r.strikes;
            }
            System.out.printf("rallies cover %.1fs of %.1fs (%.0f%%), %d hits total%n",
                    total, duration, 100 * total / duration, hits);
        }
    }
}
