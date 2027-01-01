package com.sudiq.rallylens;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Intent;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.view.TextureView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/** The marking screen: the playhead has to follow taps and to follow playback. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE, qualifiers = "w411dp-h891dp-xxhdpi")
public class EditorPlayheadTest {

    private static EditorActivity editor() throws Exception {
        File source = File.createTempFile("match", ".mp4");
        Intent intent = new Intent(RuntimeEnvironment.getApplication(), EditorActivity.class);
        intent.putExtra(EditorActivity.EXTRA_SOURCE, source.getAbsolutePath());
        EditorActivity activity = Robolectric.buildActivity(EditorActivity.class, intent).setup().get();

        float[] loud = new float[3000];
        List<Double> hits = new ArrayList<>();
        hits.add(10.0);
        hits.add(20.0);
        activity.fillForTest(loud, hits, 30.0, new ArrayList<>(), new ArrayList<>());
        return activity;
    }

    private static TimelineView timelineOf(EditorActivity activity) throws Exception {
        Field f = EditorActivity.class.getDeclaredField("timeline");
        f.setAccessible(true);
        return (TimelineView) f.get(activity);
    }

    private static TextureView videoOf(EditorActivity activity) throws Exception {
        Field f = EditorActivity.class.getDeclaredField("video");
        f.setAccessible(true);
        return (TextureView) f.get(activity);
    }

    private static void playFrom(EditorActivity activity, int ms) throws Exception {
        Field f = EditorActivity.class.getDeclaredField("testPositionMs");
        f.setAccessible(true);
        f.setInt(activity, ms);
    }

    private static void layout(EditorActivity activity, TimelineView timeline) {
        View root = activity.getWindow().getDecorView();
        root.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(2160, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, 1080, 2160);
    }

    @Test
    public void tappingTheTimelineMovesThePlayhead() throws Exception {
        EditorActivity activity = editor();
        TimelineView timeline = timelineOf(activity);
        layout(activity, timeline);
        assertTrue("the timeline needs a width to map a tap", timeline.getWidth() > 0);

        long now = SystemClock.uptimeMillis();
        float x = timeline.getWidth() * 0.5f;
        timeline.dispatchTouchEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x, 10f, 0));
        timeline.dispatchTouchEvent(MotionEvent.obtain(now, now + 10, MotionEvent.ACTION_UP, x, 10f, 0));

        assertEquals("a tap in the middle seeks to the middle", 15.0, timeline.playheadSeconds(), 0.5);
    }

    @Test
    public void thePlayheadFollowsPlayback() throws Exception {
        EditorActivity activity = editor();
        TimelineView timeline = timelineOf(activity);
        playFrom(activity, 7000);

        Method toggle = EditorActivity.class.getDeclaredMethod("togglePlay");
        toggle.setAccessible(true);
        toggle.invoke(activity);

        ShadowLooper.idleMainLooper();

        assertEquals("the playhead moves with the video", 7.0, timeline.playheadSeconds(), 0.2);
    }

    @Test
    public void theVideoIsCentredInItsBox() throws Exception {
        EditorActivity activity = editor();
        TextureView video = videoOf(activity);
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) video.getLayoutParams();
        assertEquals("a portrait clip must not sit in a corner", android.view.Gravity.CENTER,
                params.gravity);
    }
}
