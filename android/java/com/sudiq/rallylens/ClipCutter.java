package com.sudiq.rallylens;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * Cuts a clip out of a recording without re-encoding: samples are copied
 * straight through, so a cut takes seconds and the picture stays exactly as
 * recorded. The clip starts at the keyframe before the requested start, which
 * is why rally clips begin a little early rather than with a broken frame.
 */
public final class ClipCutter {

    private ClipCutter() {
    }

    /** @return length of the written clip in seconds. */
    public static double cut(File source, double startS, double endS, File dest) throws IOException {
        MediaExtractor ex = new MediaExtractor();
        MediaMuxer mux = null;
        try {
            ex.setDataSource(source.getAbsolutePath());
            int trackCount = ex.getTrackCount();
            int[] outTrack = new int[trackCount];
            Arrays.fill(outTrack, -1);
            int rotation = 0;
            int tracks = 0;
            mux = new MediaMuxer(dest.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            for (int i = 0; i < trackCount; i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime == null) {
                    continue;
                }
                if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                    outTrack[i] = mux.addTrack(f);
                    tracks++;
                    if (mime.startsWith("video/") && f.containsKey(MediaFormat.KEY_ROTATION)) {
                        rotation = f.getInteger(MediaFormat.KEY_ROTATION);
                    }
                }
            }
            if (tracks == 0) {
                throw new IOException("No audio or video track in " + source.getName());
            }
            mux.setOrientationHint(rotation);

            long startUs = Math.max(0, (long) (startS * 1_000_000L));
            long endUs = (long) (endS * 1_000_000L);
            ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            for (int i = 0; i < trackCount; i++) {
                ex.selectTrack(i);
            }

            mux.start();
            ByteBuffer buffer = ByteBuffer.allocateDirect(1 << 21);
            MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
            long firstUs = -1;
            long lastUs = -1;
            while (true) {
                int track = ex.getSampleTrackIndex();
                if (track < 0) {
                    break;
                }
                long t = ex.getSampleTime();
                if (t > endUs) {
                    break;
                }
                if (outTrack[track] >= 0) {
                    buffer.clear();
                    int size = ex.readSampleData(buffer, 0);
                    if (size > 0) {
                        bi.offset = 0;
                        bi.size = size;
                        bi.presentationTimeUs = t;
                        bi.flags = ex.getSampleFlags();
                        mux.writeSampleData(outTrack[track], buffer, bi);
                        if (firstUs < 0 || t < firstUs) {
                            firstUs = t;
                        }
                        if (t > lastUs) {
                            lastUs = t;
                        }
                    }
                }
                if (!ex.advance()) {
                    break;
                }
            }
            mux.stop();
            return firstUs >= 0 ? (lastUs - firstUs) / 1_000_000.0 : 0;
        } finally {
            if (mux != null) {
                try {
                    mux.release();
                } catch (RuntimeException ignored) {
                }
            }
            ex.release();
        }
    }
}
