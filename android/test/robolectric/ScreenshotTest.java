package com.sudiq.rallylens;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Renders the app's screen to a PNG with Robolectric's native graphics, so the
 * UI can be looked at without a phone.
 *
 *   -Dshot.dir=/tmp/shots  where to write the images
 */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 34, manifest = Config.NONE, qualifiers = "w411dp-h891dp-xxhdpi")
public class ScreenshotTest {

    @Test
    public void renderIdleAndResults() throws Exception {
        String dir = System.getProperty("shot.dir", "/tmp/shots");
        //noinspection ResultOfMethodCallIgnored
        new File(dir).mkdirs();

        org.robolectric.android.controller.ActivityController<MainActivity> controller =
                Robolectric.buildActivity(MainActivity.class);
        controller.get().setTheme(android.R.style.Theme_Material_NoActionBar);
        MainActivity activity = controller.setup().get();
        shoot(activity, dir + "/idle.png");

        java.io.File clip = java.io.File.createTempFile("rally-01", ".mp4");
        List<java.io.File> clips = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            clips.add(clip);
        }
        List<StrikeDetector.Rally> rallies = new ArrayList<>();
        rallies.add(new StrikeDetector.Rally(8.0, 22.5, 6, 10.0, 20.0));
        rallies.add(new StrikeDetector.Rally(40.0, 49.0, 4, 42.0, 47.0));
        rallies.add(new StrikeDetector.Rally(70.0, 96.0, 11, 72.0, 94.0));
        rallies.add(new StrikeDetector.Rally(120.0, 133.0, 5, 122.0, 131.0));

        java.lang.reflect.Method show = MainActivity.class.getDeclaredMethod(
                "showResults", java.io.File.class, List.class, List.class, int.class, double.class);
        show.setAccessible(true);
        show.invoke(activity, clip, rallies, clips, 26, 900.0);

        shoot(activity, dir + "/results.png");
        System.out.println("wrote screens to " + dir);
    }

    private void shoot(Activity activity, String path) throws Exception {
        View root = activity.getWindow().getDecorView();
        int w = 1080;
        int h = 2160;
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, w, h);
        Bitmap bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        canvas.drawColor(0xFF000000);
        root.draw(canvas);
        try (FileOutputStream out = new FileOutputStream(path)) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
        System.out.println("shot " + path + " " + w + "x" + h);
    }
}
