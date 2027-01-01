package com.sudiq.rallylens;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.List;

/**
 * Joins several spans of one recording into a single file by copying the
 * compressed samples. Nothing is decoded or re-encoded, so the picture is
 * exactly what the camera wrote and the join runs at disk speed.
 *
 * Every span starts at a sync frame (the same rule ClipCutter follows), so the
 * result is a valid file. Timestamps are rebased span by span, and audio is
 * copied against the same span boundaries so the two tracks stay in step.
 */
public final class ExportJoin {

    public interface Listener {
        void onProgress(int percent);
    }

    private ExportJoin() {
    }

    /** @return the length of the joined file in seconds. */
    public static double join(File source, List<double[]> spans, File dest, int rotationDeg,
                              Listener listener) throws IOException {
        if (spans == null || spans.isEmpty()) {
            throw new IOException("Nothing to join");
        }
        MediaExtractor extractor = new MediaExtractor();
        MediaMuxer muxer = null;
        try {
            extractor.setDataSource(source.getAbsolutePath());
            int videoTrack = firstTrack(extractor, "video/");
            if (videoTrack < 0) {
                throw new IOException("No video in this recording");
            }
            int audioTrack = firstTrack(extractor, "audio/");
            MediaFormat videoFormat = extractor.getTrackFormat(videoTrack);
            MediaFormat audioFormat = audioTrack >= 0 ? extractor.getTrackFormat(audioTrack) : null;

            muxer = new MediaMuxer(dest.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int outVideo = muxer.addTrack(videoFormat);
            int outAudio = audioFormat == null ? -1 : muxer.addTrack(audioFormat);
            muxer.setOrientationHint(((rotationDeg % 360) + 360) % 360);
            muxer.start();

            double frameS = frameSeconds(videoFormat);
            ByteBuffer buffer = ByteBuffer.allocate(1 << 20);
            long[] starts = new long[spans.size()];
            long[] ends = new long[spans.size()];
            long[] offsets = new long[spans.size()];

            // Pass one: video, span by span, rebasing each span onto the end of
            // the one before it.
            long runningUs = 0;
            long lastUs = -1;
            for (int i = 0; i < spans.size(); i++) {
                double[] span = spans.get(i);
                long startUs = (long) (Math.max(0, span[0]) * 1_000_000L);
                long endUs = (long) (Math.max(span[0], span[1]) * 1_000_000L);
                extractor.selectTrack(videoTrack);
                extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                long base = -1;
                long last = -1;
                MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
                while (true) {
                    int size = extractor.readSampleData(buffer, 0);
                    if (size < 0) {
                        break;
                    }
                    long time = extractor.getSampleTime();
                    if (time > endUs) {
                        break;
                    }
                    if (base < 0) {
                        base = time;
                        starts[i] = base;
                        offsets[i] = runningUs;
                    }
                    if (lastUs >= 0 && runningUs + (time - base) <= lastUs) {
                        // Guard against a source that steps backwards.
                        break;
                    }
                    info.offset = 0;
                    info.size = size;
                    info.presentationTimeUs = runningUs + (time - base);
                    info.flags = extractor.getSampleFlags();
                    muxer.writeSampleData(outVideo, buffer, info);
                    last = time;
                    lastUs = info.presentationTimeUs;
                    extractor.advance();
                }
                if (base < 0) {
                    starts[i] = startUs;
                    ends[i] = endUs;
                    offsets[i] = runningUs;
                    continue;
                }
                ends[i] = Math.min(endUs, last + (long) (frameS * 1_000_000L));
                runningUs = lastUs + (long) (frameS * 1_000_000L);
                if (listener != null) {
                    listener.onProgress((int) (45.0 * (i + 1) / spans.size()));
                }
            }

            // Pass two: audio, laid against the same span starts.
            if (audioTrack >= 0) {
                extractor.selectTrack(audioTrack);
                MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
                long lastAudioUs = -1;
                for (int i = 0; i < spans.size(); i++) {
                    long base = starts[i];
                    long endUs = ends[i];
                    if (endUs <= base) {
                        continue;
                    }
                    extractor.seekTo(base, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                    while (true) {
                        int size = extractor.readSampleData(buffer, 0);
                        if (size < 0) {
                            break;
                        }
                        long time = extractor.getSampleTime();
                        if (time > endUs) {
                            break;
                        }
                        if (time < base) {
                            extractor.advance();
                            continue;
                        }
                        long pts = offsets[i] + (time - base);
                        if (pts <= lastAudioUs) {
                            extractor.advance();
                            continue;
                        }
                        info.offset = 0;
                        info.size = size;
                        info.presentationTimeUs = pts;
                        info.flags = extractor.getSampleFlags();
                        muxer.writeSampleData(outAudio, buffer, info);
                        lastAudioUs = pts;
                        extractor.advance();
                    }
                    if (listener != null) {
                        listener.onProgress(45 + (int) (55.0 * (i + 1) / spans.size()));
                    }
                }
            }
            return runningUs / 1_000_000.0;
        } finally {
            if (muxer != null) {
                try {
                    muxer.stop();
                } catch (RuntimeException ignored) {
                    // stop() throws when nothing was written; the caller sees
                    // the empty file and reports it.
                }
                try {
                    muxer.release();
                } catch (RuntimeException ignored) {
                }
            }
            extractor.release();
        }
    }

    private static int firstTrack(MediaExtractor extractor, String prefix) {
        for (int i = 0; i < extractor.getTrackCount(); i++) {
            MediaFormat format = extractor.getTrackFormat(i);
            String mime = format.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith(prefix)) {
                return i;
            }
        }
        return -1;
    }

    private static double frameSeconds(MediaFormat videoFormat) {
        try {
            if (videoFormat.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                int fps = videoFormat.getInteger(MediaFormat.KEY_FRAME_RATE);
                if (fps > 0) {
                    return 1.0 / fps;
                }
            }
        } catch (RuntimeException ignored) {
        }
        return 1.0 / 30.0;
    }
}
