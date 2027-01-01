package com.sudiq.rallylens;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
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
 *
 * <p>Every cut is checked after it is written. A nine second rally that came
 * out at 326 MB (about the size of the whole recording) was the reason: the
 * old version trusted the extractor to stop where it was told and never looked
 * at what it had produced. A clip that runs long is now deleted and reported
 * instead of being offered for saving.
 */
public final class ClipCutter {

    private ClipCutter() {
    }

    /** How much longer than the mark a clip may be before it counts as a bad cut. */
    private static final double SLACK_SECONDS = 2.0;

    /**
     * @param rotationHint degrees to write into the clip, so a player that
     *                     honours the hint shows it upright; -1 keeps the source's own.
     * @return length of the written clip in seconds.
     */
    public static double cut(File source, double startS, double endS, File dest, int rotationHint)
            throws IOException {
        MediaExtractor ex = new MediaExtractor();
        MediaMuxer mux = null;
        boolean written = false;
        try {
            ex.setDataSource(source.getAbsolutePath());
            int trackCount = ex.getTrackCount();
            int[] outTrack = new int[trackCount];
            Arrays.fill(outTrack, -1);
            int fileRotation = 0;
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
                        fileRotation = f.getInteger(MediaFormat.KEY_ROTATION);
                    }
                }
            }
            if (tracks == 0) {
                throw new IOException("No audio or video track in " + source.getName());
            }
            int hint = rotationHint < 0 ? fileRotation : rotationHint;
            mux.setOrientationHint(((hint % 360) + 360) % 360);

            long startUs = Math.max(0L, (long) (startS * 1_000_000L));
            long endUs = (long) (endS * 1_000_000L);
            if (endUs <= startUs) {
                throw new IOException("The mark is empty");
            }
            // Select before seeking: on some Android versions seekTo only moves
            // the tracks that are selected, so an unselected extractor stays at
            // the start of the file and cuts from there.
            for (int i = 0; i < trackCount; i++) {
                ex.selectTrack(i);
            }
            ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            // Keep a couple of seconds of lead so the clip opens on a keyframe,
            // but never let that lead turn into the whole file.
            long fromUs = Math.max(0L, startUs - 2_000_000L);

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
                if (t < 0) {
                    throw new IOException("Unreadable sample times in " + source.getName());
                }
                if (t > endUs) {
                    break;
                }
                if (outTrack[track] >= 0 && t >= fromUs) {
                    buffer.clear();
                    int size = ex.readSampleData(buffer, 0);
                    if (size > 0) {
                        bi.offset = 0;
                        bi.size = size;
                        bi.presentationTimeUs = t;
                        bi.flags = ex.getSampleFlags();
                        mux.writeSampleData(outTrack[track], buffer, bi);
                        if (firstUs < 0) {
                            firstUs = t;
                        }
                        lastUs = t;
                    }
                }
                if (!ex.advance()) {
                    break;
                }
            }
            mux.stop();
            written = true;

            double asked = endS - startS;
            double got = firstUs >= 0 ? (lastUs - firstUs) / 1_000_000.0 : 0;
            if (got > asked + SLACK_SECONDS) {
                throw new IOException("Cut ran long: " + Math.round(got) + "s for a "
                        + Math.round(asked) + "s rally, so it was thrown away");
            }
            long expected = expectedBytes(source, asked);
            if (expected > 0 && dest.length() > expected) {
                throw new IOException("Cut wrote " + (dest.length() / (1024 * 1024)) + " MB for a "
                        + Math.round(asked) + "s rally, so it was thrown away");
            }
            return got;
        } finally {
            if (mux != null) {
                try {
                    mux.release();
                } catch (RuntimeException ignored) {
                }
            }
            ex.release();
            if (!written) {
                //noinspection ResultOfMethodCallIgnored
                dest.delete();
            }
        }
    }

    /**
     * What a clip of this length should weigh, from the source's own bitrate,
     * with room for a lead keyframe and for a variable bitrate. Zero when the
     * source's length cannot be read, in which case only the span check applies.
     */
    private static long expectedBytes(File source, double seconds) {
        double sourceSeconds = 0;
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(source.getAbsolutePath());
            String ms = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (ms != null) {
                sourceSeconds = Long.parseLong(ms) / 1000.0;
            }
        } catch (Exception ignored) {
            return 0;
        } finally {
            try {
                r.release();
            } catch (Exception ignored) {
            }
        }
        if (sourceSeconds <= 1) {
            return 0;
        }
        double perSecond = source.length() / sourceSeconds;
        // Three times the bitrate plus the keyframe lead: generous for a normal
        // cut, impossible for one that copied the rest of the file.
        return (long) ((seconds + 3.0) * perSecond * 3.0) + (1 << 20);
    }
}
