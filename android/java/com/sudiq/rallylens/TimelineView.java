package com.sudiq.rallylens;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * The timeline: a loudness trace with the detected hits marked on it, a
 * filmstrip of frames, the rallies already marked, and a playhead.
 *
 * Tap anywhere to move the playhead. Drag the edge of the selected rally to
 * move that edge. The playhead and the rally edges are drawn differently on
 * purpose: one is where you are looking, the other is what you keep.
 */
public final class TimelineView extends View {

    public static final class Clip {
        public double startS;
        public double endS;

        public Clip(double startS, double endS) {
            this.startS = startS;
            this.endS = endS;
        }
    }

    public interface Listener {
        void onSeek(double seconds);

        void onClipChanged(int index);
    }

    private static final int BG = 0xFF10141A;
    private static final int TRACE = 0xFF2B3A46;
    private static final int TRACE_HOT = 0xFF7FE0C0;
    private static final int HIT = 0xFFFFD166;
    private static final int KEPT = 0x66C6FF00;
    private static final int KEPT_EDGE = 0xFFC6FF00;
    private static final int SUGGEST = 0x33FFFFFF;
    private static final int PLAYHEAD = 0xFFFFFFFF;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final List<Clip> clips = new ArrayList<>();
    private final List<double[]> suggestions = new ArrayList<>();
    private final List<Double> hits = new ArrayList<>();
    private final List<Bitmap> frames = new ArrayList<>();

    private float[] trace = new float[0];
    private double durationS = 1;
    private double playheadS = 0;
    private int selected = -1;
    private boolean draggingLeft;
    private boolean draggingRight;
    private Listener listener;

    private final float handleTouchDp = 22f;
    private final float density;

    public TimelineView(Context context) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        textPaint.setColor(0xFF9AA7B4);
        textPaint.setTextSize(11 * density);
        setBackgroundColor(BG);
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public void setData(float[] loudnessDb, List<Double> hitTimes, double durationSeconds) {
        this.trace = loudnessDb == null ? new float[0] : loudnessDb;
        this.hits.clear();
        if (hitTimes != null) {
            this.hits.addAll(hitTimes);
        }
        this.durationS = Math.max(0.1, durationSeconds);
        invalidate();
    }

    public void setSuggestions(List<Clip> suggested) {
        suggestions.clear();
        for (Clip c : suggested) {
            suggestions.add(new double[]{c.startS, c.endS});
        }
        invalidate();
    }

    public void setFrames(List<Bitmap> bitmaps) {
        frames.clear();
        frames.addAll(bitmaps);
        invalidate();
    }

    public void setClips(List<Clip> newClips) {
        clips.clear();
        clips.addAll(newClips);
        if (selected >= clips.size()) {
            selected = clips.isEmpty() ? -1 : clips.size() - 1;
        }
        invalidate();
    }

    public void setPlayhead(double seconds) {
        playheadS = Math.max(0, Math.min(durationS, seconds));
        invalidate();
    }

    double playheadSeconds() {
        return playheadS;
    }

    public int selectedClip() {
        return selected;
    }

    public void select(int index) {
        selected = index;
        invalidate();
    }

    private float xFor(double seconds) {
        return (float) (seconds / durationS * getWidth());
    }

    private double secondsFor(float x) {
        return Math.max(0, Math.min(durationS, x / Math.max(1f, getWidth()) * durationS));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        float filmH = h * 0.52f;
        float traceTop = filmH + 4 * density;
        float traceH = h - traceTop - 16 * density;

        // filmstrip
        if (!frames.isEmpty()) {
            float cellW = w / (float) frames.size();
            for (int i = 0; i < frames.size(); i++) {
                Bitmap b = frames.get(i);
                if (b == null) {
                    continue;
                }
                rect.set(i * cellW, 0, (i + 1) * cellW, filmH);
                canvas.drawBitmap(b, null, rect, paint);
            }
        } else {
            paint.setColor(0xFF1A2029);
            rect.set(0, 0, w, filmH);
            canvas.drawRect(rect, paint);
        }

        // suggestions (what the detector thinks) sit under everything as faint blocks
        paint.setColor(SUGGEST);
        for (double[] s : suggestions) {
            rect.set(xFor(s[0]), 0, xFor(s[1]), filmH);
            canvas.drawRect(rect, paint);
        }

        // loudness trace
        paint.setColor(TRACE);
        rect.set(0, traceTop, w, traceTop + traceH);
        canvas.drawRect(rect, paint);
        if (trace.length > 1) {
            paint.setColor(TRACE_HOT);
            paint.setStrokeWidth(1.2f * density);
            int cols = Math.min((int) w, trace.length);
            for (int c = 0; c < cols; c++) {
                int from = (int) ((long) c * trace.length / cols);
                int to = (int) ((long) (c + 1) * trace.length / cols);
                float peak = -120;
                for (int i = from; i < Math.max(from + 1, to); i++) {
                    peak = Math.max(peak, trace[i]);
                }
                float norm = Math.max(0, Math.min(1, (peak + 70) / 60f));
                float x = c;
                canvas.drawLine(x, traceTop + traceH, x, traceTop + traceH - norm * traceH, paint);
            }
        }

        // detected hits as ticks on the trace
        paint.setColor(HIT);
        for (double t : hits) {
            float x = xFor(t);
            canvas.drawRect(x - density, traceTop, x + density, traceTop + 6 * density, paint);
        }

        // marked rallies
        for (int i = 0; i < clips.size(); i++) {
            Clip c = clips.get(i);
            float left = xFor(c.startS);
            float right = xFor(c.endS);
            paint.setColor(KEPT);
            rect.set(left, filmH * 0.08f, right, filmH * 0.92f);
            canvas.drawRoundRect(rect, 4 * density, 4 * density, paint);
            paint.setColor(KEPT_EDGE);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth((i == selected ? 2.4f : 1.2f) * density);
            canvas.drawRoundRect(rect, 4 * density, 4 * density, paint);
            paint.setStyle(Paint.Style.FILL);
            if (i == selected) {
                // grab handles
                paint.setColor(KEPT_EDGE);
                rect.set(left - 3 * density, filmH * 0.02f, left + 3 * density, filmH * 0.98f);
                canvas.drawRoundRect(rect, 3 * density, 3 * density, paint);
                rect.set(right - 3 * density, filmH * 0.02f, right + 3 * density, filmH * 0.98f);
                canvas.drawRoundRect(rect, 3 * density, 3 * density, paint);
            }
        }

        // playhead last, so it is never hidden
        float px = xFor(playheadS);
        paint.setColor(PLAYHEAD);
        canvas.drawRect(px - 1.2f * density, 0, px + 1.2f * density, h, paint);
        paint.setColor(0xFF0E1116);
        canvas.drawCircle(px, 6 * density, 4 * density, paint);
        paint.setColor(PLAYHEAD);
        canvas.drawCircle(px, 6 * density, 2.6f * density, paint);

        String stamp = clock(playheadS) + " / " + clock(durationS);
        float tw = textPaint.measureText(stamp);
        canvas.drawText(stamp, w - tw - 4 * density, h - 4 * density, textPaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        double t = secondsFor(event.getX());
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                draggingLeft = false;
                draggingRight = false;
                if (selected >= 0 && selected < clips.size()) {
                    Clip c = clips.get(selected);
                    float lx = xFor(c.startS);
                    float rx = xFor(c.endS);
                    if (Math.abs(event.getX() - lx) < handleTouchDp * density) {
                        draggingLeft = true;
                        return true;
                    }
                    if (Math.abs(event.getX() - rx) < handleTouchDp * density) {
                        draggingRight = true;
                        return true;
                    }
                }
                // tapping inside a rally selects it
                for (int i = clips.size() - 1; i >= 0; i--) {
                    Clip c = clips.get(i);
                    if (t >= c.startS && t <= c.endS) {
                        selected = i;
                        if (listener != null) {
                            listener.onClipChanged(i);
                        }
                        break;
                    }
                }
                playheadS = t;
                if (listener != null) {
                    listener.onSeek(t);
                }
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (draggingLeft && selected >= 0 && selected < clips.size()) {
                    Clip c = clips.get(selected);
                    c.startS = Math.min(t, c.endS - 1);
                    if (listener != null) {
                        listener.onClipChanged(selected);
                    }
                    invalidate();
                    return true;
                }
                if (draggingRight && selected >= 0 && selected < clips.size()) {
                    Clip c = clips.get(selected);
                    c.endS = Math.max(t, c.startS + 1);
                    if (listener != null) {
                        listener.onClipChanged(selected);
                    }
                    invalidate();
                    return true;
                }
                playheadS = t;
                if (listener != null) {
                    listener.onSeek(t);
                }
                invalidate();
                return true;
            }
            default:
                draggingLeft = false;
                draggingRight = false;
                return true;
        }
    }

    public static String clock(double seconds) {
        int total = (int) Math.round(Math.max(0, seconds));
        return String.format(java.util.Locale.UK, "%d:%02d", total / 60, total % 60);
    }
}
