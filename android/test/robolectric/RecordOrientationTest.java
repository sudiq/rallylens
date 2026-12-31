package com.sudiq.rallylens;

import static org.junit.Assert.assertEquals;

import android.content.pm.ActivityInfo;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowApplication;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** Filming turns the screen landscape, and hands rotation back afterwards. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
public class RecordOrientationTest {

    private static Button findRecordButton(View view) {
        if (view instanceof Button && "Record".equals(((Button) view).getText().toString())) {
            return (Button) view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                Button found = findRecordButton(group.getChildAt(i));
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    @Test
    public void recordTurnsTheScreenLandscapeAndStopHandsItBack() throws Exception {
        ShadowApplication app = Shadows.shadowOf(RuntimeEnvironment.getApplication());
        app.grantPermissions(android.Manifest.permission.CAMERA,
                android.Manifest.permission.RECORD_AUDIO);
        // Enough free space that the recording is allowed to start.
        TestHome home = Robolectric.buildActivity(TestHome.class).setup().get();
        Button record = findRecordButton(home.getWindow().getDecorView());
        assertEquals("no record button on the home screen", true, record != null);

        record.performClick();
        Field statusField = MainActivity.class.getDeclaredField("statusView");
        statusField.setAccessible(true);
        String status = ((android.widget.TextView) statusField.get(home)).getText().toString();
        assertEquals("filming must turn the screen landscape (status was: " + status + ")",
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, home.getRequestedOrientation());

        Method leave = MainActivity.class.getDeclaredMethod("leaveLandscape");
        leave.setAccessible(true);
        leave.invoke(home);
        assertEquals("rotation goes back to the phone after filming",
                ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, home.getRequestedOrientation());
    }

    @Test
    public void stoppingWhileTheCameraIsStillOpeningCancelsCleanly() throws Exception {
        ShadowApplication app = Shadows.shadowOf(RuntimeEnvironment.getApplication());
        app.grantPermissions(android.Manifest.permission.CAMERA,
                android.Manifest.permission.RECORD_AUDIO);

        TestHome home = Robolectric.buildActivity(TestHome.class).setup().get();
        Button record = findRecordButton(home.getWindow().getDecorView());
        record.performClick();

        Field stopField = MainActivity.class.getDeclaredField("stopButton");
        stopField.setAccessible(true);
        ((Button) stopField.get(home)).performClick();

        Field normalField = MainActivity.class.getDeclaredField("normalLayer");
        normalField.setAccessible(true);
        Field filmingField = MainActivity.class.getDeclaredField("filmingLayer");
        filmingField.setAccessible(true);
        Field statusField = MainActivity.class.getDeclaredField("statusView");
        statusField.setAccessible(true);

        assertEquals("the filming screen goes away",
                View.GONE, ((View) filmingField.get(home)).getVisibility());
        assertEquals("the home screen comes back",
                View.VISIBLE, ((View) normalField.get(home)).getVisibility());
        assertEquals("rotation goes back to the phone",
                ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, home.getRequestedOrientation());
        assertEquals("Nothing was recorded.",
                ((android.widget.TextView) statusField.get(home)).getText().toString());
        assertEquals("no editor for a recording that never happened",
                null, Shadows.shadowOf((android.app.Activity) home).getNextStartedActivity());
    }

    @Test
    public void stoppingDuringOpeningKeepsFootageThatAlreadyExists() throws Exception {
        ShadowApplication app = Shadows.shadowOf(RuntimeEnvironment.getApplication());
        app.grantPermissions(android.Manifest.permission.CAMERA,
                android.Manifest.permission.RECORD_AUDIO);

        TestHome home = Robolectric.buildActivity(TestHome.class).setup().get();
        Button record = findRecordButton(home.getWindow().getDecorView());
        record.performClick();

        // The camera got as far as writing a file before the stop landed.
        java.io.File written = java.io.File.createTempFile("match", ".mp4");
        java.io.FileOutputStream out = new java.io.FileOutputStream(written);
        out.write(new byte[]{0, 0, 0, 24, 'f', 't', 'y', 'p'});
        out.close();
        Field current = MainActivity.class.getDeclaredField("currentRecording");
        current.setAccessible(true);
        current.set(home, written);

        Field stopField = MainActivity.class.getDeclaredField("stopButton");
        stopField.setAccessible(true);
        ((Button) stopField.get(home)).performClick();

        android.content.Intent started = Shadows.shadowOf((android.app.Activity) home).getNextStartedActivity();
        assertEquals("his footage must not be thrown away",
                written.getAbsolutePath(), started == null ? null
                        : started.getStringExtra(EditorActivity.EXTRA_SOURCE));
    }

    @Test
    public void aSecondStopWhileClosingChangesNothing() throws Exception {
        ShadowApplication app = Shadows.shadowOf(RuntimeEnvironment.getApplication());
        app.grantPermissions(android.Manifest.permission.CAMERA,
                android.Manifest.permission.RECORD_AUDIO);

        TestHome home = Robolectric.buildActivity(TestHome.class).setup().get();
        java.io.File written = java.io.File.createTempFile("match", ".mp4");
        java.io.FileOutputStream out = new java.io.FileOutputStream(written);
        out.write(new byte[]{0, 0, 0, 24, 'f', 't', 'y', 'p'});
        out.close();
        Field current = MainActivity.class.getDeclaredField("currentRecording");
        current.setAccessible(true);
        current.set(home, written);

        // A close is already in flight (the camera takes a moment to let go).
        Field closingField = MainActivity.class.getDeclaredField("closing");
        closingField.setAccessible(true);
        closingField.set(home, true);

        Method stop = MainActivity.class.getDeclaredMethod("stopRecording");
        stop.setAccessible(true);
        stop.invoke(home);

        assertEquals("no second screen change while the camera is still closing",
                null, Shadows.shadowOf((android.app.Activity) home).getNextStartedActivity());
    }

    /** The real screen, with a disk that has room on it. */
    public static class TestHome extends MainActivity {
        @Override
        long freeBytes() {
            return 8L * 1024 * 1024 * 1024;
        }
    }
}
