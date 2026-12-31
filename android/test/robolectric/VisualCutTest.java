package com.sudiq.rallylens;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.List;

/** The picture-only pass: still, busy, still - that is a point. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
public class VisualCutTest {

    private static final double FPS = 4.0;

    /** quiet seconds, then busy seconds, then quiet again, and so on. */
    private static float[] series(double[][] sections) {
        int total = 0;
        for (double[] s : sections) {
            total += (int) Math.round(s[1] * FPS);
        }
        float[] out = new float[total];
        int i = 0;
        for (double[] s : sections) {
            int count = (int) Math.round(s[1] * FPS);
            for (int k = 0; k < count; k++) {
                out[i++] = (float) s[0];
            }
        }
        return out;
    }

    @Test
    public void onePointIsFoundBetweenTwoQuietStretches() {
        float[] motion = series(new double[][]{
                {1.0, 5}, {12.0, 8}, {1.0, 5}
        });
        List<VisualCut.Span> spans = VisualCut.points(motion, new VisualCut.Config());
        assertEquals("one point", 1, spans.size());
        assertTrue("starts around five seconds", Math.abs(spans.get(0).startS - 5.0) < 1.0);
        assertTrue("ends around thirteen", Math.abs(spans.get(0).endS - 13.0) < 1.5);
    }

    @Test
    public void aShortBlipIsNotAPoint() {
        float[] motion = series(new double[][]{
                {1.0, 10}, {12.0, 1}, {1.0, 10}
        });
        assertEquals("a quarter of a second of movement is not a rally",
                0, VisualCut.points(motion, new VisualCut.Config()).size());
    }

    @Test
    public void aBallBeingCollectedDoesNotSplitThePoint() {
        float[] motion = series(new double[][]{
                {1.0, 5}, {12.0, 4}, {1.0, 1}, {12.0, 4}, {1.0, 5}
        });
        List<VisualCut.Span> spans = VisualCut.points(motion, new VisualCut.Config());
        assertEquals("a one second lull inside a rally keeps it one point", 1, spans.size());
        assertTrue("and the point is the whole span", spans.get(0).endS - spans.get(0).startS > 8.0);
    }

    @Test
    public void aDeadStillVideoSuggestsNothing() {
        float[] motion = series(new double[][]{{0.2, 30}});
        assertEquals("no movement, no guesses", 0, VisualCut.points(motion, new VisualCut.Config()).size());
    }

    @Test
    public void severalPointsAreFoundInOrder() {
        float[] motion = series(new double[][]{
                {1.0, 4}, {12.0, 6}, {1.0, 4}, {12.0, 6}, {1.0, 4}, {12.0, 6}, {1.0, 4}
        });
        List<VisualCut.Span> spans = VisualCut.points(motion, new VisualCut.Config());
        assertEquals("three points", 3, spans.size());
        for (int i = 1; i < spans.size(); i++) {
            assertTrue("in order", spans.get(i).startS > spans.get(i - 1).endS);
        }
    }
}
