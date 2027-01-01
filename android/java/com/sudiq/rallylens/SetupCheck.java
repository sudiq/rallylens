package com.sudiq.rallylens;

/**
 * The record screen's setup check: is the camera really set up the way the
 * footage needs? Advisory only — it never stops a recording, it tells him what
 * to fix and chimes once when everything is right.
 *
 * The order is the order that saves time: the format first (everything depends
 * on it), then whether the phone is actually delivering that rate, then the
 * framing, then the light.
 */
final class SetupCheck {

    enum State { CHECKING, OK, FIX }

    static final class Row {
        final String label;
        State state = State.CHECKING;
        String detail = "";
        String fix = "";

        Row(String label) {
            this.label = label;
        }
    }

    /** What the camera says it is doing, and what the preview actually delivers. */
    final Row format = new Row("Camera format");
    final Row rate = new Row("Frame rate");
    final Row framing = new Row("Court in frame");
    final Row light = new Row("Light");

    private long greenSince = -1;
    private boolean chimed;
    private boolean wasAllGreen;

    int width;
    int height;
    int requestedFps;
    int supportedWidth;
    int supportedHeight;
    int supportedFps;
    double deliveredFps = -1;
    double courtFraction = -1;
    double meanLuma = -1;
    double clippedFraction = -1;

    /** The spec the footage needs, in the order it matters. */
    static final int TARGET_WIDTH = 3840;
    static final int TARGET_HEIGHT = 2160;
    static final int TARGET_FPS = 60;
    static final double MIN_COURT_FRACTION = 0.30;
    static final double MIN_LUMA = 35;
    static final double MAX_LUMA = 205;
    static final double MAX_CLIPPED = 0.18;

    void setFormat(int width, int height, int requestedFps,
                   int supportedWidth, int supportedHeight, int supportedFps) {
        this.width = width;
        this.height = height;
        this.requestedFps = requestedFps;
        this.supportedWidth = supportedWidth;
        this.supportedHeight = supportedHeight;
        this.supportedFps = supportedFps;
        boolean big = width >= TARGET_WIDTH && height >= TARGET_HEIGHT;
        boolean fast = requestedFps >= TARGET_FPS;
        if (big && fast) {
            format.state = State.OK;
            format.detail = "4K · 60";
            format.fix = "";
        } else {
            format.state = State.FIX;
            format.detail = shortSide(width, height) + " · " + requestedFps;
            StringBuilder fix = new StringBuilder();
            if (!big && supportedWidth >= TARGET_WIDTH) {
                fix.append("This phone can do 4K; the app is recording smaller.");
            } else if (!big) {
                fix.append("This phone tops out below 4K.");
            }
            if (!fast) {
                if (fix.length() > 0) {
                    fix.append(" ");
                }
                fix.append(supportedFps >= TARGET_FPS
                        ? "It can hold 60 fps; the app is asking for " + requestedFps + "."
                        : "This phone tops out at " + supportedFps + " fps.");
            }
            format.fix = fix.toString();
        }
    }

    void setRate(double fps) {
        deliveredFps = fps;
        if (fps < 0) {
            rate.state = State.CHECKING;
            rate.detail = "measuring";
            rate.fix = "";
            return;
        }
        rate.detail = Math.round(fps) + " fps";
        // Asking for 60 and getting most of it is fine; getting two thirds is
        // the phone throttling, which is worth saying out loud.
        if (requestedFps <= 0 || fps >= requestedFps * 0.85) {
            rate.state = State.OK;
            rate.fix = "";
        } else {
            rate.state = State.FIX;
            rate.fix = "Asking for " + requestedFps + " and getting " + Math.round(fps)
                    + ": the phone is throttling. Let it cool, or lower the rate.";
        }
    }

    void setFraming(double fraction, boolean horizonFound) {
        courtFraction = fraction;
        if (fraction < 0) {
            framing.state = State.CHECKING;
            framing.detail = "looking for the court";
            framing.fix = "";
            return;
        }
        framing.detail = Math.round(fraction * 100) + "% of the frame";
        if (fraction >= MIN_COURT_FRACTION && horizonFound) {
            framing.state = State.OK;
            framing.fix = "";
        } else {
            framing.state = State.FIX;
            framing.fix = fraction < MIN_COURT_FRACTION
                    ? "Step back or tilt down: the court fills too little of the frame."
                    : "Tilt up: the far end of the court is cut off.";
        }
    }

    void setLight(double luma, double clipped) {
        meanLuma = luma;
        clippedFraction = clipped;
        if (luma < 0) {
            light.state = State.CHECKING;
            light.detail = "measuring";
            light.fix = "";
            return;
        }
        light.detail = Math.round(luma) + " / 255";
        if (luma < MIN_LUMA) {
            light.state = State.FIX;
            light.fix = "Too dark for the ball to show; move to better light or open the exposure.";
        } else if (luma > MAX_LUMA || clipped > MAX_CLIPPED) {
            light.state = State.FIX;
            light.fix = "Blown out; the court lines will wash away. Turn away from the sun.";
        } else {
            light.state = State.OK;
            light.fix = "";
        }
    }

    boolean allGreen() {
        return format.state == State.OK && rate.state == State.OK
                && framing.state == State.OK && light.state == State.OK;
    }

    boolean anyFix() {
        return format.state == State.FIX || rate.state == State.FIX
                || framing.state == State.FIX || light.state == State.FIX;
    }

    /**
     * True exactly once, after everything has been right for a moment: a chime
     * on every flicker would be noise, and one before it settles would lie.
     */
    boolean chimeDue(long nowMs) {
        if (!allGreen()) {
            greenSince = -1;
            wasAllGreen = false;
            return false;
        }
        if (!wasAllGreen) {
            wasAllGreen = true;
            greenSince = nowMs;
            return false;
        }
        if (!chimed && nowMs - greenSince >= 1500) {
            chimed = true;
            return true;
        }
        return false;
    }

    /** After a fix, the chime is allowed again. */
    void rearm() {
        chimed = false;
        greenSince = -1;
        wasAllGreen = false;
    }

    boolean hasChimed() {
        return chimed;
    }

    private static String shortSide(int width, int height) {
        int longSide = Math.max(width, height);
        if (longSide >= 3840) {
            return "4K";
        }
        if (longSide >= 2560) {
            return "1440p";
        }
        if (longSide >= 1920) {
            return "1080p";
        }
        if (longSide >= 1280) {
            return "720p";
        }
        return longSide + "p";
    }
}
