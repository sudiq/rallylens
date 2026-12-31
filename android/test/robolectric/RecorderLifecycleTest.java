package com.sudiq.rallylens;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.util.Size;
import android.view.TextureView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Camera callbacks run off the UI thread and outlive the button presses that
 * started them, so the recorder has to be safe to stop at any point and must
 * never touch a view from the camera thread.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
public class RecorderLifecycleTest {

    private static class RecordingListener implements Camera2Recorder.Listener {
        final List<String> started = new ArrayList<>();
        final List<String> errors = new ArrayList<>();

        @Override
        public void onRecordingStarted() {
            started.add("started");
        }

        @Override
        public void onError(String message) {
            errors.add(message);
        }
    }

    private static AutoFitTextureView previewOf(MainActivity home) throws Exception {
        Field f = MainActivity.class.getDeclaredField("previewView");
        f.setAccessible(true);
        return (AutoFitTextureView) f.get(home);
    }

    @Test
    public void stoppingBeforeTheCameraOpensIsSafeAndSilent() throws Exception {
        MainActivity home = Robolectric.buildActivity(MainActivity.class).setup().get();
        RecordingListener listener = new RecordingListener();
        Camera2Recorder recorder = new Camera2Recorder(home, previewOf(home), listener);

        recorder.stop();
        recorder.stop();
        recorder.start(java.io.File.createTempFile("match", ".mp4"));

        ShadowLooper.idleMainLooper();
        assertFalse(recorder.isRecording());
        assertTrue("a stopped recorder must not report", listener.started.isEmpty());
        assertTrue("a stopped recorder must not report", listener.errors.isEmpty());
    }

    @Test
    public void aspectChangesAreAppliedOnTheUiThread() throws Exception {
        MainActivity home = Robolectric.buildActivity(MainActivity.class).setup().get();
        AutoFitTextureView preview = previewOf(home);
        Camera2Recorder recorder = new Camera2Recorder(home, preview, new RecordingListener());
        Field size = Camera2Recorder.class.getDeclaredField("previewSize");
        size.setAccessible(true);
        size.set(recorder, new Size(1920, 1080));

        assertEquals("default ratio before anything is applied", 16, preview.aspectWidth());

        Thread cameraThread = new Thread(recorder::onDisplayChanged);
        cameraThread.start();
        cameraThread.join();

        assertEquals("a camera-thread callback must not touch the view directly",
                16, preview.aspectWidth());

        ShadowLooper.idleMainLooper();
        assertEquals("on a portrait display the picture is 1080 by 1920",
                1080, preview.aspectWidth());
        assertEquals(1920, preview.aspectHeight());
    }

    @Test
    public void stopReportsCompletionOnceAndOnlyOnTheUiThread() throws Exception {
        MainActivity home = Robolectric.buildActivity(MainActivity.class).setup().get();
        Camera2Recorder recorder = new Camera2Recorder(home, previewOf(home), new RecordingListener());
        final int[] closed = {0};

        Thread stopper = new Thread(() -> recorder.stop(() -> closed[0]++));
        stopper.start();
        stopper.join();
        assertEquals("the screen must not be changed from the camera thread", 0, closed[0]);

        ShadowLooper.idleMainLooper();
        assertEquals("the camera is closed exactly once", 1, closed[0]);

        // A later stop still gets its completion - a screen waiting on the close
        // must never be stranded - but nothing is torn down a second time.
        recorder.stop(() -> closed[0]++);
        ShadowLooper.idleMainLooper();
        assertEquals("the later stop is still told the camera is closed", 2, closed[0]);
    }

    @Test
    public void aStopDuringAFailureWaitsForTheCloseToFinish() throws Exception {
        MainActivity home = Robolectric.buildActivity(MainActivity.class).setup().get();
        Camera2Recorder recorder = new Camera2Recorder(home, previewOf(home), new RecordingListener());

        // A failure got there first: stopped is set, teardown has not run yet.
        Field stopped = Camera2Recorder.class.getDeclaredField("stopped");
        stopped.setAccessible(true);
        stopped.set(recorder, true);

        final int[] closed = {0};
        recorder.stop(() -> closed[0]++);
        ShadowLooper.idleMainLooper();
        assertEquals("the file is not finalised yet, so the screen must not move", 0, closed[0]);

        // The close finishes (what the camera thread does after teardown).
        Method markClosed = Camera2Recorder.class.getDeclaredMethod("markClosed");
        markClosed.setAccessible(true);
        markClosed.invoke(recorder);
        ShadowLooper.idleMainLooper();
        assertEquals("the waiting screen is told once the file is closed", 1, closed[0]);
    }

    @Test
    public void thePreviewIsAViewTheRecorderCanDrive() throws Exception {
        MainActivity home = Robolectric.buildActivity(MainActivity.class).setup().get();
        assertTrue(previewOf(home) instanceof TextureView);
    }
}
