package com.sudiq.rallylens;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/** The body-tracking candidates, driven by made-up landmarks: no model, no device. */
public class PoseRalliesTest {

    /** A player standing up in frame: nose at 100, ankles at 400, torso 300 px. */
    private static PoseRallies.Frame frame(double t, float leftAnkleX, float rightAnkleX,
                                           float wristY, boolean ok) {
        PoseRallies.Frame f = new PoseRallies.Frame();
        f.t = t;
        f.noseY = 100f;
        f.leftAnkleY = 400f;
        f.rightAnkleY = 400f;
        f.leftAnkleX = leftAnkleX;
        f.rightAnkleX = rightAnkleX;
        f.leftWristX = 200f;
        f.rightWristX = 260f;
        f.leftWristY = wristY;
        f.rightWristY = wristY;
        f.ok = ok;
        return f;
    }

    @Test
    public void aWristGoingUpAndDownIsAServe() {
        List<PoseRallies.Frame> frames = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            double t = i * 0.25;
            float wrist = (i >= 8 && i <= 12) ? 20f : 380f;
            frames.add(frame(t, 150f, 350f, wrist, true));
        }
        List<PoseRallies.Span> spans = PoseRallies.candidates(frames, new PoseRallies.Config());
        boolean serve = false;
        for (PoseRallies.Span s : spans) {
            if (s.kind.equals("serve")) {
                serve = true;
                assertTrue("the clip starts before the strike", s.startS <= 2.0);
                assertTrue("the clip runs past the strike", s.endS >= 3.0);
            }
        }
        assertTrue("a toss and swing should be offered", serve);
    }

    @Test
    public void wristsThatStayLowAreNotAServe() {
        List<PoseRallies.Frame> frames = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            frames.add(frame(i * 0.25, 150f, 350f, 380f, true));
        }
        for (PoseRallies.Span s : PoseRallies.candidates(frames, new PoseRallies.Config())) {
            assertTrue("no serve without an arm going up", !s.kind.equals("serve"));
        }
    }

    @Test
    public void feetTogetherForAWhileIsAReadyStance() {
        List<PoseRallies.Frame> frames = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            frames.add(frame(i * 0.25, 240f, 260f, 380f, true));
        }
        boolean ready = false;
        for (PoseRallies.Span s : PoseRallies.candidates(frames, new PoseRallies.Config())) {
            if (s.kind.equals("ready")) {
                ready = true;
                assertTrue("a stance has to last", s.endS - s.startS >= 1.9);
            }
        }
        assertTrue("feet together is a stance", ready);
    }

    @Test
    public void missingLandmarksAreIgnored() {
        List<PoseRallies.Frame> frames = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            frames.add(frame(i * 0.25, 150f, 350f, 380f, false));
        }
        assertEquals(0, PoseRallies.candidates(frames, new PoseRallies.Config()).size());
        assertEquals(0, PoseRallies.usableFrames(frames));
    }

    @Test
    public void tooFewFramesGivesNothing() {
        List<PoseRallies.Frame> frames = new ArrayList<>();
        frames.add(frame(0, 150f, 350f, 380f, true));
        assertTrue(PoseRallies.candidates(frames, new PoseRallies.Config()).isEmpty());
        assertTrue(PoseRallies.candidates(null, new PoseRallies.Config()).isEmpty());
    }
}
