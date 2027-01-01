package com.sudiq.rallylens;

import static org.junit.Assert.assertEquals;

import android.content.pm.ActivityInfo;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/**
 * The length shown on the Mark the rallies screen and the turn applied to the
 * picture. Both were wrong on a 30 minute recording: the timeline said one
 * second and the picture lay on its side.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
public class DurationRotationTest {

    @Test
    public void playerSayingOneSecondLosesToTheFile() {
        // The reported bug: a 30 minute file, the player answering 1.0 s.
        assertEquals(1830.0, EditorActivity.chooseDuration(1.0, 1830.0), 0.001);
    }

    @Test
    public void playerSayingNothingFallsBackToTheFile() {
        assertEquals(1830.0, EditorActivity.chooseDuration(0.0, 1830.0), 0.001);
        assertEquals(1830.0, EditorActivity.chooseDuration(-1.0, 1830.0), 0.001);
    }

    @Test
    public void playerAndFileAgreeingIsKept() {
        assertEquals(75.5, EditorActivity.chooseDuration(75.5, 75.5), 0.001);
        // Within a second the player's own answer stands: the file can round.
        assertEquals(75.2, EditorActivity.chooseDuration(75.2, 75.5), 0.001);
    }

    @Test
    public void fileSayingNothingLeavesThePlayer() {
        assertEquals(12.0, EditorActivity.chooseDuration(12.0, 0.0), 0.001);
    }


    @Test
    public void recordingHintFollowsTheLockedOrientation() {
        // Rear camera sensor at 90 degrees, screen locked to landscape: the
        // frames are already upright, so the hint must be zero even if the
        // display still reads portrait at that instant.
        assertEquals(0, Camera2Recorder.hintFor(90, ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, 0));
        assertEquals(0, Camera2Recorder.hintFor(90, ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, 1));
        assertEquals(180, Camera2Recorder.hintFor(90, ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE, 1));
        assertEquals(90, Camera2Recorder.hintFor(90, ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, 0));
        assertEquals(0, Camera2Recorder.hintFor(90, ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, 1));
    }

    @Test
    public void rotationIsNormalisedToAQuarterTurn() {
        assertEquals(0, EditorActivity.normaliseRotation(0));
        assertEquals(90, EditorActivity.normaliseRotation(90));
        assertEquals(270, EditorActivity.normaliseRotation(270));
        assertEquals(180, EditorActivity.normaliseRotation(180));
        assertEquals(0, EditorActivity.normaliseRotation(360));
        assertEquals(90, EditorActivity.normaliseRotation(450));
        assertEquals(270, EditorActivity.normaliseRotation(-90));
        assertEquals(0, EditorActivity.normaliseRotation(17));
    }
}
