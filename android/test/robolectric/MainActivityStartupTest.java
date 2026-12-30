package com.sudiq.rallylens;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.content.Intent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.TextView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowActivity;

import java.util.ArrayList;
import java.util.List;

/**
 * Starts the app on a Robolectric JVM: onCreate, onStart, onResume, the whole
 * programmatic UI, and the two button paths that do not need a camera.
 * Catches the crashes that would greet a first install.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
public class MainActivityStartupTest {

    @Test
    public void activityStartsAndBuildsItsScreen() {
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class);
        MainActivity activity = controller.setup().get();
        assertNotNull(activity);

        List<Button> buttons = new ArrayList<>();
        List<TextView> texts = new ArrayList<>();
        collect(activity.findViewById(android.R.id.content), buttons, texts);

        assertTrue("expected at least three buttons, got " + buttons.size(), buttons.size() >= 3);
        List<String> labels = new ArrayList<>();
        for (Button b : buttons) {
            labels.add(String.valueOf(b.getText()));
        }
        assertTrue("Record button missing: " + labels, labels.contains("Record"));
        assertTrue("Pick a video button missing: " + labels, labels.contains("Pick a video"));
        assertTrue("Save clips button missing: " + labels, labels.contains("Save clips"));

        boolean hasHint = false;
        for (TextView t : texts) {
            if (String.valueOf(t.getText()).contains("Record a match")) {
                hasHint = true;
            }
        }
        assertTrue("status text was never set", hasHint);
    }

    @Test
    public void pickAVideoOpensTheDocumentPicker() {
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class);
        MainActivity activity = controller.setup().get();

        Button pick = findButton(activity, "Pick a video");
        assertNotNull(pick);
        pick.performClick();

        ShadowActivity shadow = org.robolectric.Shadows.shadowOf(activity);
        Intent started = shadow.getNextStartedActivity();
        assertNotNull("no intent was started", started);
        assertTrue("wrong action: " + started.getAction(),
                Intent.ACTION_OPEN_DOCUMENT.equals(started.getAction()));
        assertTrue("wrong type: " + started.getType(), "video/*".equals(started.getType()));
    }

    @Test
    public void recordWithoutPermissionDoesNotCrash() {
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class);
        MainActivity activity = controller.setup().get();

        Button record = findButton(activity, "Record");
        assertNotNull(record);
        record.performClick();
        // No permissions granted: the app must ask rather than crash.
        assertTrue("activity finished unexpectedly", !activity.isFinishing());
    }

    @Test
    public void resultsScreenListsTheRalliesItFound() throws Exception {
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class);
        MainActivity activity = controller.setup().get();

        java.io.File clip = java.io.File.createTempFile("rally-01", ".mp4");
        List<java.io.File> clips = new ArrayList<>();
        clips.add(clip);
        List<StrikeDetector.Rally> rallies = new ArrayList<>();
        rallies.add(new StrikeDetector.Rally(8.0, 22.5, 6, 10.0, 20.0));

        java.lang.reflect.Method show = MainActivity.class.getDeclaredMethod(
                "showResults", java.io.File.class, List.class, List.class, int.class, double.class);
        show.setAccessible(true);
        show.invoke(activity, clip, rallies, clips, 6, 600.0);

        List<Button> buttons = new ArrayList<>();
        List<TextView> texts = new ArrayList<>();
        collect(activity.findViewById(android.R.id.content), buttons, texts);

        boolean row = false;
        boolean summary = false;
        for (TextView t : texts) {
            String value = String.valueOf(t.getText());
            if (value.contains("Rally 1") && value.contains("6 hits")) {
                row = true;
            }
            if (value.contains("1 rallies from 6 strikes")) {
                summary = true;
            }
        }
        assertTrue("no rally row was drawn", row);
        assertTrue("summary line missing", summary);

        Button save = findButton(activity, "Save clips");
        assertNotNull(save);
        assertTrue("Save clips should be enabled once there are clips", save.isEnabled());
    }

    private static Button findButton(Activity activity, String label) {
        List<Button> buttons = new ArrayList<>();
        collect(activity.findViewById(android.R.id.content), buttons, new ArrayList<>());
        for (Button b : buttons) {
            if (label.contentEquals(b.getText())) {
                return b;
            }
        }
        return null;
    }

    private static void collect(View view, List<Button> buttons, List<TextView> texts) {
        if (view == null) {
            return;
        }
        if (view instanceof Button) {
            buttons.add((Button) view);
        } else if (view instanceof TextView) {
            texts.add((TextView) view);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                collect(group.getChildAt(i), buttons, texts);
            }
        }
    }
}
