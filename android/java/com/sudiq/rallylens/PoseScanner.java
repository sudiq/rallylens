package com.sudiq.rallylens;

import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.pose.Pose;
import com.google.mlkit.vision.pose.PoseDetection;
import com.google.mlkit.vision.pose.PoseDetector;
import com.google.mlkit.vision.pose.PoseLandmark;
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Reads body landmarks off a recording a few frames a second.
 *
 * <p>Nothing here runs unless the body-tracking switch is turned on: the
 * detector is created on demand, and the model ships inside the app, so no
 * download and no network are involved. It is slow (a frame every quarter of a
 * second over half an hour is thousands of inferences), so the caller gets
 * progress and can stop it.
 */
public final class PoseScanner {

    public interface Progress {
        void onProgress(int percent);
    }

    private PoseScanner() {
    }

    /** Landmarks visible in one frame, with the time they came from. */
    public static List<PoseRallies.Frame> scan(File video, double framesPerSecond, Progress progress)
            throws Exception {
        List<PoseRallies.Frame> frames = new ArrayList<>();
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        PoseDetector detector = null;
        try {
            retriever.setDataSource(video.getAbsolutePath());
            double durationS = 0;
            String ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (ms != null) {
                durationS = Long.parseLong(ms) / 1000.0;
            }
            if (durationS <= 0 || framesPerSecond <= 0) {
                return frames;
            }
            PoseDetectorOptions options = new PoseDetectorOptions.Builder()
                    .setDetectorMode(PoseDetectorOptions.SINGLE_IMAGE_MODE)
                    .build();
            detector = PoseDetection.getClient(options);

            double step = 1.0 / framesPerSecond;
            int total = (int) Math.ceil(durationS / step);
            for (int i = 0; i < total; i++) {
                double t = i * step;
                Bitmap bitmap = retriever.getFrameAtTime((long) (t * 1_000_000L),
                        MediaMetadataRetriever.OPTION_CLOSEST);
                PoseRallies.Frame frame = new PoseRallies.Frame();
                frame.t = t;
                if (bitmap != null) {
                    try {
                        Pose pose = Tasks.await(
                                detector.process(InputImage.fromBitmap(bitmap, 0)),
                                5, TimeUnit.SECONDS);
                        read(pose, frame);
                    } finally {
                        bitmap.recycle();
                    }
                }
                frames.add(frame);
                if (progress != null && (i % 10 == 0 || i == total - 1)) {
                    progress.onProgress((int) (100.0 * (i + 1) / total));
                }
            }
        } finally {
            if (detector != null) {
                try {
                    detector.close();
                } catch (RuntimeException ignored) {
                }
            }
            try {
                retriever.release();
            } catch (RuntimeException ignored) {
            }
        }
        return frames;
    }

    private static void read(Pose pose, PoseRallies.Frame frame) {
        if (pose == null) {
            return;
        }
        PoseLandmark nose = pose.getPoseLandmark(PoseLandmark.NOSE);
        PoseLandmark leftAnkle = pose.getPoseLandmark(PoseLandmark.LEFT_ANKLE);
        PoseLandmark rightAnkle = pose.getPoseLandmark(PoseLandmark.RIGHT_ANKLE);
        PoseLandmark leftWrist = pose.getPoseLandmark(PoseLandmark.LEFT_WRIST);
        PoseLandmark rightWrist = pose.getPoseLandmark(PoseLandmark.RIGHT_WRIST);
        if (nose == null || leftAnkle == null || rightAnkle == null
                || leftWrist == null || rightWrist == null) {
            return;
        }
        frame.noseY = nose.getPosition().y;
        frame.leftAnkleX = leftAnkle.getPosition().x;
        frame.leftAnkleY = leftAnkle.getPosition().y;
        frame.rightAnkleX = rightAnkle.getPosition().x;
        frame.rightAnkleY = rightAnkle.getPosition().y;
        frame.leftWristX = leftWrist.getPosition().x;
        frame.leftWristY = leftWrist.getPosition().y;
        frame.rightWristX = rightWrist.getPosition().x;
        frame.rightWristY = rightWrist.getPosition().y;
        frame.ok = true;
    }
}
