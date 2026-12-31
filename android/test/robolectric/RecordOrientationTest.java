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

    /** The real screen, with a disk that has room on it. */
    public static class TestHome extends MainActivity {
        @Override
        long freeBytes() {
            return 8L * 1024 * 1024 * 1024;
        }
    }
}
