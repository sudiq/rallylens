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
 * Two extractors, one per track. Selecting a track on Android's MediaExtractor
 * adds it to a set rather than replacing it, so a single extractor hands back
 * samples from every selected track; with one extractor per track the sample
 * that arrives is always the one being written.
 *
 * Video keeps its own presentation timestamps in decode order: a source with
 * B-frames legitimately sends them out of order, and the muxer reorders them.
 * Only the span's end and the running offset use the highest timestamp seen.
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
        MediaExtractor videoEx = new MediaExtractor();
        MediaExtractor audioEx = null;
        MediaMuxer muxer = null;
        boolean stopped = false;
        try {
            videoEx.setDataSource(source.getAbsolutePath());
            int videoTrack = firstTrack(videoEx, "video/");
            if (videoTrack < 0) {
                throw new IOException("No video in this recording");
            }
            videoEx.selectTrack(videoTrack);
            MediaFormat videoFormat = videoEx.getTrackFormat(videoTrack);

            audioEx = new MediaExtractor();
            audioEx.setDataSource(source.getAbsolutePath());
            int audioTrack = firstTrack(audioEx, "audio/");
            MediaFormat audioFormat = null;
            if (audioTrack >= 0) {
                audioEx.selectTrack(audioTrack);
                audioFormat = audioEx.getTrackFormat(audioTrack);
            }

            muxer = new MediaMuxer(dest.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int outVideo = muxer.addTrack(videoFormat);
            int outAudio = audioFormat == null ? -1 : muxer.addTrack(audioFormat);
            muxer.setOrientationHint(((rotationDeg % 360) + 360) % 360);
            muxer.start();

            double frameS = frameSeconds(videoFormat);
            long frameUs = (long) (frameS * 1_000_000L);
            ByteBuffer buffer = ByteBuffer.allocate(1 << 20);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();

            long runningUs = 0;
            long lastAudioUs = -1;
            long highestVideoUs = -1;

            for (int i = 0; i < spans.size(); i++) {
                double[] span = spans.get(i);
                long wantStartUs = (long) (Math.max(0, span[0]) * 1_000_000L);
                long wantEndUs = (long) (Math.max(span[0], span[1]) * 1_000_000L);

                // ---- video for this span, from the sync frame before it
                videoEx.seekTo(wantStartUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                long base = -1;
                long highestSource = -1;
                long written = 0;
                while (true) {
                    int size = videoEx.readSampleData(buffer, 0);
                    if (size < 0) {
                        break;
                    }
                    if (videoEx.getSampleTrackIndex() != videoTrack) {
                        videoEx.advance();
                        continue;
                    }
                    long time = videoEx.getSampleTime();
                    if (time > wantEndUs) {
                        break;
                    }
                    if (base < 0) {
                        base = time;
                    }
                    long pts = runningUs + (time - base);
                    info.offset = 0;
                    info.size = size;
                    info.presentationTimeUs = pts;
                    info.flags = videoEx.getSampleFlags();
                    muxer.writeSampleData(outVideo, buffer, info);
                    // The span's end is a source timestamp, so it is measured in
                    // source time. Comparing it with the rebased output pts was
                    // wrong the moment a range did not start at zero: the audio
                    // loop then saw every sample past the end and wrote none, and
                    // the next range restarted on top of the last one.
                    if (time > highestSource) {
                        highestSource = time;
                    }
                    if (pts > highestVideoUs) {
                        highestVideoUs = pts;
                    }
                    written++;
                    videoEx.advance();
                }
                if (base < 0 || written == 0) {
                    continue;
                }
                long spanEndUs = Math.min(wantEndUs, highestSource + frameUs);

                // ---- audio for the same span, against the same base time
                if (audioTrack >= 0) {
                    audioEx.seekTo(base, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                    while (true) {
                        int size = audioEx.readSampleData(buffer, 0);
                        if (size < 0) {
                            break;
                        }
                        if (audioEx.getSampleTrackIndex() != audioTrack) {
                            audioEx.advance();
                            continue;
                        }
                        long time = audioEx.getSampleTime();
                        if (time > spanEndUs) {
                            break;
                        }
                        if (time < base) {
                            audioEx.advance();
                            continue;
                        }
                        long pts = runningUs + (time - base);
                        if (pts <= lastAudioUs) {
                            audioEx.advance();
                            continue;
                        }
                        info.offset = 0;
                        info.size = size;
                        info.presentationTimeUs = pts;
                        info.flags = audioEx.getSampleFlags();
                        muxer.writeSampleData(outAudio, buffer, info);
                        lastAudioUs = pts;
                        audioEx.advance();
                    }
                }

                // The next span starts one frame past the last frame written,
                // never on top of it: a range that ends exactly on a sample
                // wrote that sample, and reusing its offset put two frames at
                // the same timestamp across the join.
                long spanLengthUs = (highestSource - base) + frameUs;
                if (spanLengthUs <= 0) {
                    spanLengthUs = frameUs;
                }
                runningUs += spanLengthUs;
                if (listener != null) {
                    listener.onProgress((int) (100.0 * (i + 1) / spans.size()));
                }
            }

            if (highestVideoUs < 0) {
                throw new IOException("No frames could be copied from those points");
            }

            // stop() is the step that writes the index. If it throws, the file
            // is not playable, so the failure has to reach the caller instead
            // of being swallowed on the way out.
            muxer.stop();
            stopped = true;
            return (highestVideoUs + frameUs) / 1_000_000.0;
        } finally {
            if (muxer != null) {
                if (!stopped) {
                    try {
                        muxer.stop();
                    } catch (RuntimeException ignored) {
                    }
                }
                try {
                    muxer.release();
                } catch (RuntimeException ignored) {
                }
            }
            videoEx.release();
            if (audioEx != null) {
                audioEx.release();
            }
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
