package com.sudiq.rallylens;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.util.Size;
import android.view.View;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/** The picture shape: preview and recording must agree, and the view must not stretch. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
public class CameraGeometryTest {

    @Test
    public void previewIsCentredInItsSpace() throws Exception {
        MainActivity home = org.robolectric.Robolectric.buildActivity(MainActivity.class).setup().get();
        java.lang.reflect.Field f = MainActivity.class.getDeclaredField("previewView");
        f.setAccessible(true);
        View preview = (View) f.get(home);
        android.widget.FrameLayout.LayoutParams params =
                (android.widget.FrameLayout.LayoutParams) preview.getLayoutParams();
        assertEquals("a letterboxed preview must be centred, not pinned to a corner",
                android.view.Gravity.CENTER, params.gravity);
    }

    @Test
    public void videoSizePrefers1080p16by9() {
        Size[] supported = {
                new Size(3840, 2160), new Size(1920, 1080), new Size(1440, 1080),
                new Size(1280, 720), new Size(640, 480)
        };
        Size chosen = CameraSizes.chooseVideoSize(supported);
        assertEquals(1920, chosen.getWidth());
        assertEquals(1080, chosen.getHeight());
    }

    @Test
    public void previewTakesTheSameShapeAsTheRecording() {
        Size video = new Size(1920, 1080);
        Size[] previews = {
                new Size(1440, 1080),   // 4:3, would show a different frame
                new Size(1280, 720),    // 16:9, right shape
                new Size(1920, 1080)
        };
        Size chosen = CameraSizes.choosePreviewSize(previews, video);
        assertEquals("preview must be 16:9 like the video", 16.0 / 9.0,
                chosen.getWidth() / (double) chosen.getHeight(), 0.02);
        assertEquals(1920, chosen.getWidth());
    }

    @Test
    public void previewFallsBackToTheClosestShapeWhenThereIsNoMatch() {
        Size video = new Size(1920, 1080);
        Size[] previews = {new Size(1440, 1080), new Size(640, 480)};
        Size chosen = CameraSizes.choosePreviewSize(previews, video);
        assertTrue("should still return one of the supported sizes",
                chosen.equals(previews[0]) || chosen.equals(previews[1]));
    }

    @Test
    public void thePreviewViewKeepsItsAspectRatio() {
        AutoFitTextureView view = new AutoFitTextureView(RuntimeEnvironment.getApplication());
        view.setAspectRatio(9, 16); // portrait picture
        int widthSpec = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY);
        int heightSpec = View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.AT_MOST);
        view.measure(widthSpec, heightSpec);
        assertEquals("height is the limit, so width shrinks to keep 9:16",
                675, view.getMeasuredWidth());
        assertEquals(1200, view.getMeasuredHeight());
    }

    @Test
    public void thePreviewViewFitsWhenHeightIsTheLimit() {
        AutoFitTextureView view = new AutoFitTextureView(RuntimeEnvironment.getApplication());
        view.setAspectRatio(16, 9);
        int widthSpec = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY);
        int heightSpec = View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.AT_MOST);
        view.measure(widthSpec, heightSpec);
        assertEquals(1080, view.getMeasuredWidth());
        assertEquals("16:9 at 1080 wide is 608 tall", 607, view.getMeasuredHeight());
    }
}
