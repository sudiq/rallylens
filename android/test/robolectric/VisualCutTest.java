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

    /**
     * Values are the fraction of the court that changed, 0 to 1: about 0.02 is
     * a still court, 0.3 is a rally, 0.9 is somebody walking past the lens.
     */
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
                {0.02, 5}, {0.30, 8}, {0.02, 5}
        });
        List<VisualCut.Span> spans = VisualCut.points(motion, new VisualCut.Config());
        assertEquals("one point", 1, spans.size());
        assertTrue("starts around five seconds", Math.abs(spans.get(0).startS - 5.0) < 1.0);
        assertTrue("ends around thirteen", Math.abs(spans.get(0).endS - 13.0) < 1.5);
    }

    @Test
    public void aShortBlipIsNotAPoint() {
        float[] motion = series(new double[][]{
                {0.02, 10}, {0.30, 1}, {0.02, 10}
        });
        assertEquals("a quarter of a second of movement is not a rally",
                0, VisualCut.points(motion, new VisualCut.Config()).size());
    }

    @Test
    public void aBallBeingCollectedDoesNotSplitThePoint() {
        float[] motion = series(new double[][]{
                {0.02, 5}, {0.30, 4}, {0.02, 1}, {0.30, 4}, {0.02, 5}
        });
        List<VisualCut.Span> spans = VisualCut.points(motion, new VisualCut.Config());
        assertEquals("a one second lull inside a rally keeps it one point", 1, spans.size());
        assertTrue("and the point is the whole span", spans.get(0).endS - spans.get(0).startS > 8.0);
    }

    @Test
    public void somebodyWalkingPastTheLensIsNotAPoint() {
        float[] motion = series(new double[][]{
                {0.02, 4}, {0.95, 3}, {0.02, 4}, {0.30, 6}, {0.02, 4}
        });
        List<VisualCut.Span> spans = VisualCut.points(motion, new VisualCut.Config());
        assertEquals("one point, and it is the rally", 1, spans.size());
        assertTrue("the point starts after the walk-past, not on it",
                spans.get(0).startS >= 10.0);
    }

    @Test
    public void aPointMustStartFromAPause() {
        // Busy from the first sample: this is the middle of something, and a cut
        // that starts mid-rally is worse than no cut.
        float[] motion = series(new double[][]{{0.30, 10}, {0.02, 5}});
        assertEquals("no point without stillness before it",
                0, VisualCut.points(motion, new VisualCut.Config()).size());
    }

    @Test
    public void pointsRunFromOneServeToTheNext() {
        List<VisualCut.Span> spans = VisualCut.pointsFromServes(
                new double[]{5, 40, 80}, 100, new VisualCut.Config());
        assertEquals("three serves, three points", 3, spans.size());
        assertEquals("starts just before the serve", 4.4, spans.get(0).startS, 0.01);
        assertEquals("ends just before the next serve", 39.6, spans.get(0).endS, 0.01);
        assertEquals("the last point runs to the end of the clip", 100, spans.get(2).endS, 0.01);
    }

    @Test
    public void servesOutOfOrderStillGiveOrderedPoints() {
        List<VisualCut.Span> spans = VisualCut.pointsFromServes(
                new double[]{80, 5, 40}, 100, new VisualCut.Config());
        assertEquals(3, spans.size());
        assertTrue(spans.get(0).startS < spans.get(1).startS);
        assertTrue(spans.get(1).startS < spans.get(2).startS);
    }

    @Test
    public void aDeadStillVideoSuggestsNothing() {
        float[] motion = series(new double[][]{{0.01, 30}});
        assertEquals("no movement, no guesses", 0, VisualCut.points(motion, new VisualCut.Config()).size());
    }

    @Test
    public void severalPointsAreFoundInOrder() {
        float[] motion = series(new double[][]{
                {0.02, 4}, {0.30, 6}, {0.02, 4}, {0.30, 6}, {0.02, 4}, {0.30, 6}, {0.02, 4}
        });
        List<VisualCut.Span> spans = VisualCut.points(motion, new VisualCut.Config());
        assertEquals("three points", 3, spans.size());
        for (int i = 1; i < spans.size(); i++) {
            assertTrue("in order", spans.get(i).startS > spans.get(i - 1).endS);
        }
    }
}
