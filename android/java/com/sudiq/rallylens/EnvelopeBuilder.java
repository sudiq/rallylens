package com.sudiq.rallylens;

import java.util.Arrays;

/**
 * Streams mono PCM into one mean-power value per short frame (10 ms by
 * default). Everything upstream of the strike decision lives here, so a
 * 90-minute match costs about 2 MB of memory instead of 500 MB of samples.
 *
 * Audio is pre-emphasised first (x[n] - a*x[n-1]), which is a cheap high pass:
 * it takes out wind, traffic rumble and the low end of voices, and leaves the
 * broadband crack of a ball on a string.
 */
public final class EnvelopeBuilder {

    private final int frameSamples;
    private final float preEmphasis;
    private double acc;
    private int filled;
    private float prev;
    private float[] out;
    private int n;

    public EnvelopeBuilder(int sampleRate, StrikeDetector.Config c) {
        this.frameSamples = Math.max(1, Math.round(sampleRate * c.frameMs / 1000f));
        this.preEmphasis = c.preEmphasis;
        this.out = new float[1 << 16];
    }

    public void add(float[] mono, int len) {
        for (int i = 0; i < len; i++) {
            float x = mono[i];
            float hp = x - preEmphasis * prev;
            prev = x;
            acc += (double) hp * hp;
            if (++filled == frameSamples) {
                push();
            }
        }
    }

    private void push() {
        if (n == out.length) {
            out = Arrays.copyOf(out, out.length * 2);
        }
        out[n++] = (float) (acc / Math.max(1, filled));
        acc = 0;
        filled = 0;
    }

    /** Mean power per frame (not dB). */
    public float[] finish() {
        if (filled > 0) {
            push();
        }
        return Arrays.copyOf(out, n);
    }
}
