package com.sudiq.rallylens;

import android.content.Context;
import android.util.AttributeSet;
import android.view.TextureView;

/**
 * A TextureView that keeps one aspect ratio, so the camera preview is never
 * stretched to fit the space it happens to be given.
 */
public final class AutoFitTextureView extends TextureView {

    private int ratioWidth = 16;
    private int ratioHeight = 9;

    public AutoFitTextureView(Context context) {
        super(context);
    }

    public AutoFitTextureView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    /** Aspect of the picture itself, width by height. */
    public void setAspectRatio(int width, int height) {
        if (width <= 0 || height <= 0) {
            return;
        }
        ratioWidth = width;
        ratioHeight = height;
        requestLayout();
    }

    int aspectWidth() {
        return ratioWidth;
    }

    int aspectHeight() {
        return ratioHeight;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        int width = MeasureSpec.getSize(widthMeasureSpec);
        int height = MeasureSpec.getSize(heightMeasureSpec);
        if (ratioWidth == 0 || ratioHeight == 0) {
            setMeasuredDimension(width, height);
            return;
        }
        // Fit INSIDE the space given, never bigger: a view that grows past its
        // parent gets clipped, which reads as a zoomed-in camera.
        double boxRatio = (double) width / Math.max(1, height);
        double pictureRatio = (double) ratioWidth / ratioHeight;
        if (boxRatio > pictureRatio) {
            setMeasuredDimension((int) (height * pictureRatio), height);
        } else {
            setMeasuredDimension(width, (int) (width / pictureRatio));
        }
    }
}
