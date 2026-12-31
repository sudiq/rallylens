package com.sudiq.rallylens;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.content.Intent;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/** The flow: home hands the file to the editor, and marking produces rallies. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
public class FlowTest {

    @Test
    public void homeHandsTheFileToTheEditor() throws Exception {
        MainActivity home = Robolectric.buildActivity(MainActivity.class).setup().get();
        File source = File.createTempFile("match", ".mp4");

        Method openEditor = MainActivity.class.getDeclaredMethod("openEditor", File.class);
        openEditor.setAccessible(true);
        openEditor.invoke(home, source);

        Intent started = Shadows.shadowOf((Activity) home).getNextStartedActivity();
        assertNotNull("no editor was started", started);
        assertEquals(EditorActivity.class.getName(), started.getComponent().getClassName());
        assertEquals(source.getAbsolutePath(), started.getStringExtra(EditorActivity.EXTRA_SOURCE));
    }

    @Test
    public void markingProducesRalliesAndCutsAreInOrder() throws Exception {
        File source = File.createTempFile("match", ".mp4");
        Intent intent = new Intent(org.robolectric.RuntimeEnvironment.getApplication(),
                EditorActivity.class);
        intent.putExtra(EditorActivity.EXTRA_SOURCE, source.getAbsolutePath());
        EditorActivity editor = Robolectric.buildActivity(EditorActivity.class, intent).setup().get();

        List<Double> hits = new ArrayList<>();
        hits.add(12.5);
        hits.add(14.0);
        float[] loud = new float[9000];
        editor.fillForTest(loud, hits, 90.0, new ArrayList<>(), new ArrayList<>());

        Method seek = EditorActivity.class.getDeclaredMethod("seekTo", double.class);
        Method setIn = EditorActivity.class.getDeclaredMethod("setIn");
        Method setOut = EditorActivity.class.getDeclaredMethod("setOut");
        seek.setAccessible(true);
        setIn.setAccessible(true);
        setOut.setAccessible(true);

        seek.invoke(editor, 10.0);
        setIn.invoke(editor);
        seek.invoke(editor, 25.0);
        setOut.invoke(editor);

        Field clipsField = EditorActivity.class.getDeclaredField("clips");
        clipsField.setAccessible(true);
        List<?> clips = (List<?>) clipsField.get(editor);
        assertEquals("one rally should be marked", 1, clips.size());
        TimelineView.Clip clip = (TimelineView.Clip) clips.get(0);
        assertEquals(10.0, clip.startS, 0.001);
        assertEquals(25.0, clip.endS, 0.001);

        // marking out of order still gives a forward range
        seek.invoke(editor, 5.0);
        setIn.invoke(editor);
        seek.invoke(editor, 40.0);
        setOut.invoke(editor);
        clips = (List<?>) clipsField.get(editor);
        assertEquals(2, clips.size());
        for (Object o : clips) {
            TimelineView.Clip c = (TimelineView.Clip) o;
            assertTrue("a clip cannot run backwards", c.endS > c.startS);
        }
    }
}
