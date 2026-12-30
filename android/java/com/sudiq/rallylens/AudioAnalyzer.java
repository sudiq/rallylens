package com.sudiq.rallylens;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Decodes the audio track of a video file into a strike-detection envelope. */
public final class AudioAnalyzer {

    public interface Progress {
        void onProgress(float fraction, String label);
    }

    public static final class Result {
        public final float[] envDb;
        public final int sampleRate;
        public final long durationUs;
        public final boolean hasAudio;

        Result(float[] envDb, int sampleRate, long durationUs, boolean hasAudio) {
            this.envDb = envDb;
            this.sampleRate = sampleRate;
            this.durationUs = durationUs;
            this.hasAudio = hasAudio;
        }
    }

    private AudioAnalyzer() {
    }

    public static Result analyze(File file, StrikeDetector.Config cfg, Progress progress) throws IOException {
        MediaExtractor ex = new MediaExtractor();
        ex.setDataSource(file.getAbsolutePath());
        int track = -1;
        MediaFormat fmt = null;
        for (int i = 0; i < ex.getTrackCount(); i++) {
            MediaFormat m = ex.getTrackFormat(i);
            String mime = m.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("audio/")) {
                track = i;
                fmt = m;
                break;
            }
        }
        long durationUs = fmt != null && fmt.containsKey(MediaFormat.KEY_DURATION)
                ? fmt.getLong(MediaFormat.KEY_DURATION) : 0L;
        if (track < 0) {
            ex.release();
            return new Result(new float[0], 0, durationUs, false);
        }
        ex.selectTrack(track);

        MediaCodec codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME));
        codec.configure(fmt, null, null, 0);
        codec.start();

        int sampleRate = fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                ? fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 48000;
        EnvelopeBuilder builder = null;
        int encoding = android.media.AudioFormat.ENCODING_PCM_16BIT;
        int channels = 1;
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        boolean inputDone = false;
        boolean outputDone = false;
        float[] mono = new float[8192];
        ByteBuffer outBuf = null;

        try {
            while (!outputDone) {
                if (!inputDone) {
                    int inIdx = codec.dequeueInputBuffer(10000);
                    if (inIdx >= 0) {
                        ByteBuffer ib = codec.getInputBuffer(inIdx);
                        if (ib == null) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, 0);
                        } else {
                            ib.clear();
                            int size = ex.readSampleData(ib, 0);
                            if (size < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                inputDone = true;
                            } else {
                                codec.queueInputBuffer(inIdx, 0, size, ex.getSampleTime(), 0);
                                ex.advance();
                            }
                        }
                    }
                }
                int outIdx = codec.dequeueOutputBuffer(info, 10000);
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = codec.getOutputFormat();
                    sampleRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    channels = of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                            ? of.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 1;
                    if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                        encoding = of.getInteger(MediaFormat.KEY_PCM_ENCODING);
                    }
                    builder = new EnvelopeBuilder(sampleRate, cfg);
                } else if (outIdx >= 0) {
                    outBuf = codec.getOutputBuffer(outIdx);
                    if (outBuf != null && info.size > 0) {
                        if (builder == null) {
                            builder = new EnvelopeBuilder(sampleRate, cfg);
                        }
                        int bytesPerSample = encoding == android.media.AudioFormat.ENCODING_PCM_FLOAT ? 4 : 2;
                        int frames = info.size / (bytesPerSample * Math.max(1, channels));
                        if (mono.length < frames) {
                            mono = new float[frames];
                        }
                        outBuf.position(info.offset);
                        outBuf.limit(info.offset + info.size);
                        int produced = toMono(outBuf, frames, channels, encoding, mono);
                        builder.add(mono, produced);
                    }
                    codec.releaseOutputBuffer(outIdx, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true;
                    }
                    if (progress != null && durationUs > 0) {
                        progress.onProgress(Math.min(1f, info.presentationTimeUs / (float) durationUs),
                                "Listening to the audio");
                    }
                } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER && inputDone) {
                    // decoder has nothing more to give
                    break;
                }
            }
        } finally {
            try {
                codec.stop();
            } catch (RuntimeException ignored) {
            }
            codec.release();
            ex.release();
        }
        float[] env = builder == null ? new float[0] : builder.finish();
        return new Result(env, sampleRate, durationUs, true);
    }

    private static int toMono(ByteBuffer buf, int frames, int channels, int encoding, float[] mono) {
        int produced = 0;
        if (encoding == android.media.AudioFormat.ENCODING_PCM_FLOAT) {
            buf.order(ByteOrder.nativeOrder());
            for (int f = 0; f < frames; f++) {
                float sum = 0;
                for (int ch = 0; ch < channels; ch++) {
                    sum += buf.getFloat();
                }
                mono[produced++] = sum / channels;
            }
        } else {
            buf.order(ByteOrder.nativeOrder());
            for (int f = 0; f < frames; f++) {
                float sum = 0;
                for (int ch = 0; ch < channels; ch++) {
                    sum += buf.getShort() / 32768f;
                }
                mono[produced++] = sum / channels;
            }
        }
        return produced;
    }
}
