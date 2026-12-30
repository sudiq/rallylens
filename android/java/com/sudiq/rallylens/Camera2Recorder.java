package com.sudiq.rallylens;

import android.app.Activity;
import android.content.Context;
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
import android.util.Size;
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
    private Size videoSize = new Size(1920, 1080);
    private Size previewSize = new Size(1280, 720);
    private int sensorOrientation;
    private boolean recording;
    private File pendingOutput;

    public Camera2Recorder(Activity activity, TextureView textureView, Listener listener) {
        this.activity = activity;
        this.textureView = textureView;
        this.listener = listener;
    }

    public boolean isRecording() {
        return recording;
    }

    public void start(final File output) {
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
            }

            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(SurfaceTexture surface) {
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
                videoSize = pick(map.getOutputSizes(MediaRecorder.class), 1920, 1080);
                previewSize = pick(map.getOutputSizes(SurfaceTexture.class), 1280, 720);
            }
            manager.openCamera(cameraId, stateCallback, handler);
        } catch (CameraAccessException | SecurityException | IllegalArgumentException e) {
            fail("Camera would not open: " + e.getMessage());
        }
    }

    private static Size pick(Size[] sizes, int wantW, int wantH) {
        if (sizes == null || sizes.length == 0) {
            return new Size(wantW, wantH);
        }
        Size best = sizes[0];
        long want = (long) wantW * wantH;
        long bestScore = Long.MAX_VALUE;
        for (Size s : sizes) {
            long area = (long) s.getWidth() * s.getHeight();
            if (s.getWidth() > wantW || s.getHeight() > wantH) {
                continue;
            }
            long score = Math.abs(area - want);
            if (score < bestScore) {
                bestScore = score;
                best = s;
            }
        }
        return best;
    }

    private final CameraDevice.StateCallback stateCallback = new CameraDevice.StateCallback() {
        @Override
        public void onOpened(CameraDevice camera) {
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
        try {
            File out = pendingOutput;
            recorder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                    ? new MediaRecorder(activity) : new MediaRecorder();
            recorder.setAudioSource(MediaRecorder.AudioSource.CAMCORDER);
            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
            recorder.setVideoSize(videoSize.getWidth(), videoSize.getHeight());
            recorder.setVideoFrameRate(30);
            recorder.setVideoEncodingBitRate(10_000_000);
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            recorder.setAudioSamplingRate(48000);
            recorder.setAudioChannels(1);
            recorder.setAudioEncodingBitRate(96_000);
            recorder.setOrientationHint(orientationHint());
            recorder.setOutputFile(out.getAbsolutePath());
            recorder.prepare();

            SurfaceTexture st = textureView.getSurfaceTexture();
            if (st == null) {
                fail("Preview surface went away");
                return;
            }
            st.setDefaultBufferSize(previewSize.getWidth(), previewSize.getHeight());
            previewSurface = new Surface(st);
            recorderSurface = recorder.getSurface();

            List<Surface> surfaces = new ArrayList<>();
            surfaces.add(previewSurface);
            surfaces.add(recorderSurface);
            device.createCaptureSession(surfaces, new CameraCaptureSession.StateCallback() {
                @Override
                public void onConfigured(CameraCaptureSession configured) {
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

    private int orientationHint() {
        int rotation = 0;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            rotation = activity.getDisplay() == null ? 0 : activity.getDisplay().getRotation();
        } else {
            rotation = ((WindowManager) activity.getSystemService(Context.WINDOW_SERVICE))
                    .getDefaultDisplay().getRotation();
        }
        int degrees = 0;
        switch (rotation) {
            case Surface.ROTATION_90:
                degrees = 90;
                break;
            case Surface.ROTATION_180:
                degrees = 180;
                break;
            case Surface.ROTATION_270:
                degrees = 270;
                break;
            default:
                degrees = 0;
        }
        return (sensorOrientation - degrees + 360) % 360;
    }

    public void stop() {
        recording = false;
        try {
            if (session != null) {
                session.stopRepeating();
                session.close();
                session = null;
            }
        } catch (CameraAccessException | RuntimeException ignored) {
        }
        try {
            if (recorder != null) {
                recorder.stop();
            }
        } catch (RuntimeException ignored) {
            // stop() throws when nothing was captured; the file is then empty
        }
        releaseRecorder();
        if (device != null) {
            device.close();
            device = null;
        }
        if (previewSurface != null) {
            previewSurface.release();
            previewSurface = null;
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

    private void fail(String message) {
        activity.runOnUiThread(() -> listener.onError(message));
    }
}
