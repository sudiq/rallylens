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
        shootLandscape(activity, dir + "/idle_landscape.png");
        // the filming screen as it looks once the phone has turned landscape
        java.lang.reflect.Method enter = MainActivity.class.getDeclaredMethod("enterLandscape");
        enter.setAccessible(true);
        enter.invoke(activity);
        java.lang.reflect.Field holder = MainActivity.class.getDeclaredField("previewHolder");
        holder.setAccessible(true);
        ((View) holder.get(activity)).setVisibility(View.VISIBLE);
        java.lang.reflect.Field status = MainActivity.class.getDeclaredField("statusView");
        status.setAccessible(true);
        ((TextView) status.get(activity)).setText(
                "Recording. Prop the phone at the side of the court, whole court in frame.");
        java.lang.reflect.Field rec = MainActivity.class.getDeclaredField("recordButton");
        rec.setAccessible(true);
        ((android.widget.Button) rec.get(activity)).setText("Stop");
        shootLandscape(activity, dir + "/recording_landscape.png");

        // the marking screen, with a synthetic loudness trace and three rallies
        java.io.File fake = java.io.File.createTempFile("source", ".mp4");
        android.content.Intent intent = new android.content.Intent(
                org.robolectric.RuntimeEnvironment.getApplication(), EditorActivity.class);
        intent.putExtra(EditorActivity.EXTRA_SOURCE, fake.getAbsolutePath());
        org.robolectric.android.controller.ActivityController<EditorActivity> ec =
                Robolectric.buildActivity(EditorActivity.class, intent);
        ec.get().setTheme(android.R.style.Theme_Material_NoActionBar);
        EditorActivity editor = ec.setup().get();

        int frames = 9000;
        float[] loud = new float[frames];
        java.util.Random rnd = new java.util.Random(4);
        for (int i = 0; i < frames; i++) {
            double t = i / 100.0;
            double base = -46 + 6 * Math.sin(t * 0.7) + rnd.nextGaussian() * 3;
            boolean rally = (t > 12 && t < 26) || (t > 40 && t < 52) || (t > 68 && t < 80);
            loud[i] = (float) (rally ? base + 18 + rnd.nextGaussian() * 4 : base);
        }
        List<Double> hits = new ArrayList<>();
        double[][] rallyHits = {{12.6, 14.1, 15.4, 17.0, 18.2, 19.6, 21.0, 22.4, 24.1, 25.2},
                {40.4, 41.9, 43.2, 44.8, 46.0, 47.4, 48.9, 50.2},
                {68.3, 69.8, 71.2, 72.9, 74.1, 75.6, 77.0, 78.4}};
        for (double[] r : rallyHits) {
            for (double h : r) hits.add(h);
        }
        List<TimelineView.Clip> marked = new ArrayList<>();
        marked.add(new TimelineView.Clip(10.6, 27.7));
        marked.add(new TimelineView.Clip(38.4, 52.2));
        List<TimelineView.Clip> suggested = new ArrayList<>();
        suggested.add(new TimelineView.Clip(10.6, 27.7));
        suggested.add(new TimelineView.Clip(38.4, 52.2));
        suggested.add(new TimelineView.Clip(66.3, 80.4));
        editor.fillForTest(loud, hits, 90.0, marked, suggested);
        shoot(editor, dir + "/editor.png");
        System.out.println("wrote screens to " + dir);
    }

    private void shootLandscape(Activity activity, String path) throws Exception {
        shoot(activity, path, 2160, 1080);
    }

    private void shoot(Activity activity, String path) throws Exception {
        shoot(activity, path, 1080, 2160);
    }

    private void shoot(Activity activity, String path, int w, int h) throws Exception {
        View root = activity.getWindow().getDecorView();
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
