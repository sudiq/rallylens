package com.sudiq.rallylens;

import android.app.Activity;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.Size;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.view.Surface;
import android.view.TextureView;
import android.view.WindowManager;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Records 1080p30 video with sound through camera2 + MediaRecorder.
 * Recording inside the app is the point of the thing: the file lands in the
 * app's own folder and goes straight into analysis.
 */
public final class Camera2Recorder {

    public interface Listener {
        void onRecordingStarted();

        void onError(String message);
    }

    private final Activity activity;
    private final TextureView textureView;
    private final Listener listener;
    private HandlerThread thread;
    private Handler handler;
    private CameraDevice device;
    private CameraCaptureSession session;
    private MediaRecorder recorder;
    private Surface previewSurface;
    private Surface recorderSurface;
    private volatile long previewFrames;
    private volatile boolean previewOnly;
    private volatile int recordingFps = 30;
    private volatile String formatNote = "";
    private volatile CameraCaptureSession previewSession;
    private volatile int bestWidth;
    private volatile int bestHeight;
    private volatile int bestFps;
    private Size videoSize = new Size(1920, 1080);
    private Size previewSize = new Size(1280, 720);
    private int sensorOrientation;
    private boolean recording;
    private File pendingOutput;
    /** Set by stop() or by the first failure: nothing may open or configure after it. */
    private volatile boolean stopped;
    private volatile boolean failed;
    /**
     * Stopped is not the same as closed: teardown finalises the MP4. A caller
     * waiting for the close must wait for that, not for the flag.
     */
    private final Object closeLock = new Object();
    private final List<Runnable> closeCompletions = new ArrayList<>();
    private boolean closed;

    public Camera2Recorder(Activity activity, TextureView textureView, Listener listener) {
        this.activity = activity;
        this.textureView = textureView;
        this.listener = listener;
    }

    /** Frames the preview has delivered since the camera opened. */
    public long previewFrames() {
        return previewFrames;
    }

    public int videoWidth() {
        return videoSize.getWidth();
    }

    public int videoHeight() {
        return videoSize.getHeight();
    }

    public int requestedFps() {
        return 30;
    }

    /** The largest recording size this camera offers, and the fastest it holds. */
    public int bestWidth() {
        return bestWidth;
    }

    public int bestHeight() {
        return bestHeight;
    }

    public int bestFps() {
        return bestFps;
    }

    private void recordBest(StreamConfigurationMap map, Size[] recordSizes) {
        if (recordSizes == null) {
            return;
        }
        Size best = null;
        for (Size s : recordSizes) {
            if (Math.abs((double) s.getWidth() / s.getHeight() - 16.0 / 9.0) > 0.02) {
                continue;
            }
            if (best == null || s.getWidth() * s.getHeight() > best.getWidth() * best.getHeight()) {
                best = s;
            }
        }
        if (best == null) {
            return;
        }
        bestWidth = best.getWidth();
        bestHeight = best.getHeight();
        long minDuration = map.getOutputMinFrameDuration(MediaRecorder.class, best);
        bestFps = minDuration > 0 ? (int) Math.round(1_000_000_000.0 / minDuration) : 30;
        // Some devices report a rate the encoder will not hold; 60 is the
        // useful ceiling and anything above it is not worth claiming.
        if (bestFps > 60) {
            bestFps = 60;
        }
    }

    public boolean isRecording() {
        return recording;
    }

    public void start(final File output) {
        if (stopped) {
            return;
        }
        pendingOutput = output;
        thread = new HandlerThread("rallylens-camera");
        thread.start();
        handler = new Handler(thread.getLooper());
        textureView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
                open(output);
            }

            @Override
            public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {
                configureTransform();
            }

            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(SurfaceTexture surface) {
                previewFrames++;
            }
        });
        if (textureView.isAvailable()) {
            open(output);
        }
    }

    private void open(File output) {
        try {
            CameraManager manager = (CameraManager) activity.getSystemService(Context.CAMERA_SERVICE);
            String cameraId = null;
            for (String id : manager.getCameraIdList()) {
                CameraCharacteristics ch = manager.getCameraCharacteristics(id);
                Integer facing = ch.get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                    cameraId = id;
                    break;
                }
            }
            if (cameraId == null && manager.getCameraIdList().length > 0) {
                cameraId = manager.getCameraIdList()[0];
            }
            if (cameraId == null) {
                fail("No camera on this device");
                return;
            }
            CameraCharacteristics ch = manager.getCameraCharacteristics(cameraId);
            Integer so = ch.get(CameraCharacteristics.SENSOR_ORIENTATION);
            sensorOrientation = so == null ? 90 : so;
            StreamConfigurationMap map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            if (map != null) {
                Size[] recordSizes = map.getOutputSizes(MediaRecorder.class);
                recordBest(map, recordSizes);
                final StreamConfigurationMap configuration = map;
                CameraSizes.Recording chosen = CameraSizes.chooseRecording(recordSizes,
                        (size, fps) -> {
                            long min = configuration.getOutputMinFrameDuration(
                                    MediaRecorder.class, size);
                            // No answer means the camera will not say; let the
                            // recorder try rather than refuse the rung.
                            return min <= 0 || 1_000_000_000L / min >= fps * 0.9;
                        });
                videoSize = chosen.size;
                recordingFps = chosen.fps;
                previewSize = CameraSizes.choosePreviewSize(
                        map.getOutputSizes(SurfaceTexture.class), videoSize);
            }
            manager.openCamera(cameraId, stateCallback, handler);
        } catch (CameraAccessException | SecurityException | IllegalArgumentException e) {
            fail("Camera would not open: " + e.getMessage());
        }
    }

    private final CameraDevice.StateCallback stateCallback = new CameraDevice.StateCallback() {
        @Override
        public void onOpened(CameraDevice camera) {
            if (stopped) {
                // He stopped, or the app went to the background, while the camera was opening.
                camera.close();
                return;
            }
            device = camera;
            prepareRecorder();
        }

        @Override
        public void onDisconnected(CameraDevice camera) {
            camera.close();
            device = null;
            finishRecordingQuietly();
            fail("Camera disconnected. The recording up to that point is kept.");
        }

        @Override
        public void onError(CameraDevice camera, int error) {
            camera.close();
            device = null;
            finishRecordingQuietly();
            fail("Camera error " + error + ". The recording up to that point is kept.");
        }
    };

    private void prepareRecorder() {
        if (stopped) {
            return;
        }
        if (previewOnly) {
            preparePreviewSession();
            return;
        }
        try {
            File out = pendingOutput;
            recorder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                    ? new MediaRecorder(activity) : new MediaRecorder();
            recorder.setAudioSource(MediaRecorder.AudioSource.CAMCORDER);
            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
            recorder.setVideoSize(videoSize.getWidth(), videoSize.getHeight());
            recorder.setVideoFrameRate(recordingFps);
            // Enough bits for the pixels and the rate: 1080p30 keeps its 10 Mbps,
            // 4K60 gets room instead of turning the ball into mush.
            long bitrate = (long) ((double) videoSize.getWidth() * videoSize.getHeight()
                    * recordingFps * 0.10);
            recorder.setVideoEncodingBitRate((int) Math.max(8_000_000L,
                    Math.min(70_000_000L, bitrate)));
            formatNote = videoSize.getWidth() + "x" + videoSize.getHeight()
                    + "@" + recordingFps;
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            recorder.setAudioSamplingRate(48000);
            recorder.setAudioChannels(1);
            recorder.setAudioEncodingBitRate(96_000);
            recorder.setOrientationHint(orientationHint());
            recorder.setOutputFile(out.getAbsolutePath());
            try {
                recorder.prepare();
            } catch (RuntimeException e) {
                // The camera said it could hold 4K60 but the encoder disagreed.
                // Step down rather than lose the recording.
                releaseRecorder();
                videoSize = new Size(1920, 1080);
                recordingFps = 30;
                previewSize = videoSize;
                prepareRecorder();
                return;
            }

            SurfaceTexture st = textureView.getSurfaceTexture();
            if (st == null) {
                fail("Preview surface went away");
                return;
            }
            st.setDefaultBufferSize(previewSize.getWidth(), previewSize.getHeight());
            applyAspect();
            previewSurface = new Surface(st);
            recorderSurface = recorder.getSurface();

            List<Surface> surfaces = new ArrayList<>();
            surfaces.add(previewSurface);
            surfaces.add(recorderSurface);
            device.createCaptureSession(surfaces, new CameraCaptureSession.StateCallback() {
                @Override
                public void onConfigured(CameraCaptureSession configured) {
                    if (stopped) {
                        try {
                            configured.close();
                        } catch (RuntimeException ignored) {
                        }
                        return;
                    }
                    session = configured;
                    try {
                        CaptureRequest.Builder builder =
                                device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD);
                        builder.addTarget(previewSurface);
                        builder.addTarget(recorderSurface);
                        builder.set(CaptureRequest.CONTROL_AF_MODE,
                                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
                        builder.set(CaptureRequest.CONTROL_AE_MODE,
                                CaptureRequest.CONTROL_AE_MODE_ON);
                        session.setRepeatingRequest(builder.build(), null, handler);
                        configureTransform();
                        recorder.start();
                        recording = true;
                        activity.runOnUiThread(listener::onRecordingStarted);
                    } catch (CameraAccessException | RuntimeException e) {
                        fail("Could not start recording: " + e.getMessage());
                    }
                }

                @Override
                public void onConfigureFailed(CameraCaptureSession configured) {
                    fail("Camera would not configure a recording session");
                }
            }, handler);
        } catch (CameraAccessException | IOException | RuntimeException e) {
            fail("Recorder setup failed: " + e.getMessage());
        }
    }

    /**
     * Opens the camera for the record screen's setup check: a live preview with
     * no recording behind it. Closing it gives the camera back immediately, so
     * nothing holds it while he is elsewhere in the app.
     */
    public void openPreview() {
        previewOnly = true;
        recording = false;
        stopped = false;
        textureView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
                open(null);
            }

            @Override
            public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {
                configureTransform();
            }

            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(SurfaceTexture surface) {
                previewFrames++;
            }
        });
        if (textureView.isAvailable()) {
            open(null);
        }
    }

    public void closePreview() {
        previewOnly = false;
        // stop() tears the session, the device and the camera thread down, which
        // is what gives the camera back to the rest of the phone.
        stop();
    }

    /** The format that will actually be recorded, once the camera has opened. */
    public String formatNote() {
        return formatNote;
    }

    private void preparePreviewSession() {
        try {
            SurfaceTexture st = textureView.getSurfaceTexture();
            if (st == null) {
                fail("Preview surface went away");
                return;
            }
            st.setDefaultBufferSize(previewSize.getWidth(), previewSize.getHeight());
            applyAspect();
            previewSurface = new Surface(st);
            List<Surface> surfaces = new ArrayList<>();
            surfaces.add(previewSurface);
            device.createCaptureSession(surfaces, new CameraCaptureSession.StateCallback() {
                @Override
                public void onConfigured(CameraCaptureSession configured) {
                    if (stopped) {
                        try {
                            configured.close();
                        } catch (RuntimeException ignored) {
                        }
                        return;
                    }
                    previewSession = configured;
                    try {
                        CaptureRequest.Builder builder =
                                device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                        builder.addTarget(previewSurface);
                        builder.set(CaptureRequest.CONTROL_AF_MODE,
                                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
                        builder.set(CaptureRequest.CONTROL_AE_MODE,
                                CaptureRequest.CONTROL_AE_MODE_ON);
                        configured.setRepeatingRequest(builder.build(), null, handler);
                        configureTransform();
                        formatNote = videoSize.getWidth() + "x" + videoSize.getHeight()
                                + "@" + recordingFps + " (preview)";
                    } catch (CameraAccessException | RuntimeException e) {
                        fail("Could not open the preview: " + e.getMessage());
                    }
                }

                @Override
                public void onConfigureFailed(CameraCaptureSession configured) {
                    fail("Camera would not configure a preview session");
                }
            }, handler);
        } catch (CameraAccessException | RuntimeException e) {
            fail("Preview setup failed: " + e.getMessage());
        }
    }

    /** Called when the phone turns, so the preview follows the display. */
    public void onDisplayChanged() {
        applyAspect();
        configureTransform();
    }

    /** Views belong to the UI thread; camera callbacks do not run there. */
    private void onUiThread(Runnable work) {
        activity.runOnUiThread(() -> {
            try {
                work.run();
            } catch (RuntimeException ignored) {
                // A preview that cannot be reshaped must never crash the screen.
            }
        });
    }

    /**
     * The view is sized to the recorded picture, never to the space available:
     * a stretched preview is what "the camera looks weird" usually means.
     */
    private void applyAspect() {
        onUiThread(this::applyAspectNow);
    }

    private void applyAspectNow() {
        if (!(textureView instanceof AutoFitTextureView) || previewSize == null) {
            return;
        }
        AutoFitTextureView view = (AutoFitTextureView) textureView;
        int rotation = displayRotation();
        if (rotation == Surface.ROTATION_0 || rotation == Surface.ROTATION_180) {
            view.setAspectRatio(previewSize.getHeight(), previewSize.getWidth());
        } else {
            view.setAspectRatio(previewSize.getWidth(), previewSize.getHeight());
        }
    }

    /**
     * The camera buffer is in sensor orientation; the display is not. Rotate and
     * scale it so the preview stands the right way up and still fills the view.
     */
    private void configureTransform() {
        onUiThread(this::configureTransformNow);
    }

    private void configureTransformNow() {
        int viewWidth = textureView.getWidth();
        int viewHeight = textureView.getHeight();
        if (previewSize == null || viewWidth == 0 || viewHeight == 0) {
            return;
        }
        int rotation = displayRotation();
        Matrix matrix = new Matrix();
        RectF viewRect = new RectF(0, 0, viewWidth, viewHeight);
        float centerX = viewRect.centerX();
        float centerY = viewRect.centerY();
        if (rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270) {
            RectF bufferRect = new RectF(0, 0, previewSize.getHeight(), previewSize.getWidth());
            bufferRect.offset(centerX - bufferRect.centerX(), centerY - bufferRect.centerY());
            matrix.setRectToRect(viewRect, bufferRect, Matrix.ScaleToFit.FILL);
            float scale = Math.max((float) viewHeight / previewSize.getHeight(),
                    (float) viewWidth / previewSize.getWidth());
            matrix.postScale(scale, scale, centerX, centerY);
            matrix.postRotate(90 * (rotation - 2), centerX, centerY);
        } else if (rotation == Surface.ROTATION_180) {
            matrix.postRotate(180, centerX, centerY);
        }
        textureView.setTransform(matrix);
    }

    private int displayRotation() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                android.view.Display display = activity.getDisplay();
                if (display != null) {
                    return display.getRotation();
                }
            }
            WindowManager wm = (WindowManager) activity.getSystemService(Context.WINDOW_SERVICE);
            android.view.Display fallback = wm == null ? null : wm.getDefaultDisplay();
            return fallback == null ? Surface.ROTATION_0 : fallback.getRotation();
        } catch (RuntimeException e) {
            // No display attached (a background context): portrait is the safe read.
            return Surface.ROTATION_0;
        }
    }

    /**
     * The rotation to write into the file.
     *
     * This used to be computed from the live display rotation, which is read at
     * the moment recording starts. The screen is being turned to landscape
     * right then, so a read taken a beat early said "portrait" and wrote a 90
     * degree hint onto frames that were already upright: the picture then plays
     * on its side. The locked orientation is the stable answer.
     */
    static int hintFor(int sensorOrientation, int requestedOrientation, int liveRotation) {
        int degrees;
        switch (requestedOrientation) {
            case ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE:
                degrees = 90;
                break;
            case ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE:
                degrees = 270;
                break;
            case ActivityInfo.SCREEN_ORIENTATION_PORTRAIT:
                degrees = 0;
                break;
            case ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT:
                degrees = 180;
                break;
            default:
                degrees = rotationDegrees(liveRotation);
        }
        return (sensorOrientation - degrees + 360) % 360;
    }

    static int rotationDegrees(int rotation) {
        switch (rotation) {
            case Surface.ROTATION_90:
                return 90;
            case Surface.ROTATION_180:
                return 180;
            case Surface.ROTATION_270:
                return 270;
            default:
                return 0;
        }
    }

    private int orientationHint() {
        int requested = activity == null
                ? ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                : activity.getRequestedOrientation();
        return hintFor(sensorOrientation, requested, displayRotation());
    }

    public void stop() {
        stop(null);
    }

    /**
     * Close the camera on the camera thread - the same thread the callbacks run
     * on, so a stop cannot land in the middle of an open or a configure - and
     * report back on the UI thread once everything is closed, including the file.
     *
     * If a close is already in flight (a failure got there first), the caller is
     * queued and told when that close finishes, never before: the recording is
     * only playable once the recorder has been stopped.
     */
    public void stop(final Runnable onClosed) {
        synchronized (closeLock) {
            if (onClosed != null) {
                closeCompletions.add(onClosed);
            }
            if (closed) {
                deliverCompletions();
                return;
            }
            if (stopped) {
                // A close is already in flight (a failure got there first). The
                // completion stays queued and runs when that close finishes.
                return;
            }
            stopped = true;
        }
        runOnCameraThread(() -> {
            teardown();
            markClosed();
        });
    }

    /** Teardown is done: the file is finalised, so waiting callers can go. */
    private void markClosed() {
        synchronized (closeLock) {
            closed = true;
        }
        deliverCompletions();
    }

    private void deliverCompletions() {
        List<Runnable> toRun;
        synchronized (closeLock) {
            toRun = new ArrayList<>(closeCompletions);
            closeCompletions.clear();
        }
        for (Runnable done : toRun) {
            activity.runOnUiThread(done);
        }
    }

    /** Camera work runs in one place, so its resources have one owner at a time. */
    private void runOnCameraThread(Runnable work) {
        Handler h = handler;
        if (h != null && h.getLooper().getThread().isAlive()) {
            if (Looper.myLooper() == h.getLooper()) {
                work.run();
            } else {
                h.post(work);
            }
        } else {
            work.run();
        }
    }

    /**
     * Close everything exactly once: the session, the recorder (which finalises
     * the MP4), the camera device, the surfaces and the camera thread. A camera
     * left open locks the phone's camera until the app is killed.
     */
    private void teardown() {
        CameraCaptureSession closingSession = session;
        session = null;
        if (closingSession != null) {
            try {
                closingSession.stopRepeating();
            } catch (CameraAccessException | RuntimeException ignored) {
            }
            try {
                // Runs even when stopRepeating threw: a session left open holds the camera.
                closingSession.close();
            } catch (RuntimeException ignored) {
            }
        }
        // Finalise the MP4 before letting go of the recorder: stop() is what
        // makes the file playable.
        finishRecordingQuietly();
        recording = false;
        CameraDevice closingDevice = device;
        device = null;
        if (closingDevice != null) {
            try {
                closingDevice.close();
            } catch (RuntimeException ignored) {
            }
        }
        if (previewSurface != null) {
            previewSurface.release();
            previewSurface = null;
        }
        if (recorderSurface != null) {
            recorderSurface.release();
            recorderSurface = null;
        }
        if (thread != null) {
            thread.quitSafely();
            thread = null;
        }
    }

    /** Stops a live recorder so the MP4 is finalised instead of left dangling. */
    private void finishRecordingQuietly() {
        if (recorder != null && recording) {
            try {
                recorder.stop();
            } catch (RuntimeException ignored) {
                // nothing captured: the file is empty and will be ignored
            }
        }
        recording = false;
        releaseRecorder();
    }

    private void releaseRecorder() {
        if (recorder != null) {
            try {
                recorder.reset();
            } catch (RuntimeException ignored) {
            }
            recorder.release();
            recorder = null;
        }
    }

    private void fail(final String message) {
        synchronized (closeLock) {
            if (failed || stopped) {
                return;
            }
            failed = true;
            stopped = true;
        }
        runOnCameraThread(() -> {
            teardown();
            markClosed();
            activity.runOnUiThread(() -> listener.onError(message));
        });
    }
}
