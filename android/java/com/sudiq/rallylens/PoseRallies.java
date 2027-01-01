package com.sudiq.rallylens;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Turns body landmarks into rally candidates: the moment a serve starts, and
 * the stretch where the player stands ready between points.
 *
 * <p>This is deliberately dumb and honest. It only looks at a wrist going above
 * the head and coming down again, and at the feet being close together and
 * still. Nothing here decides what a rally is; it offers spans on the timeline
 * that the person marking can keep or ignore. Every threshold is in units of
 * the player's own torso length, so it does not care how far away the phone is.
 */
public final class PoseRallies {

    private PoseRallies() {
    }

    /** One sampled frame of landmarks, in the video's own pixel coordinates. */
    public static final class Frame {
        public double t;
        public float noseY;
        public float leftAnkleX;
        public float leftAnkleY;
        public float rightAnkleX;
        public float rightAnkleY;
        public float leftWristX;
        public float leftWristY;
        public float rightWristX;
        public float rightWristY;
        /** False when too few landmarks were visible to say anything. */
        public boolean ok;
    }

    /** A stretch of the recording worth offering. */
    public static final class Span {
        public final double startS;
        public final double endS;
        /** "serve" when a serve was seen, "ready" for a stance between points. */
        public final String kind;

        public Span(double startS, double endS, String kind) {
            this.startS = startS;
            this.endS = endS;
            this.kind = kind;
        }

        @Override
        public String toString() {
            return kind + " " + Math.round(startS) + "-" + Math.round(endS);
        }
    }

    public static final class Config {
        /** A wrist this far above the nose, in torso lengths, counts as the toss arm up. */
        public double armAboveHead = 0.2;
        /** The arm has to come down within this many seconds or it was not a serve. */
        public double maxArmSeconds = 4.0;
        /** Seconds kept before the swing, so the clip starts before the ball is struck. */
        public double serveLeadS = 2.5;
        /** Seconds kept after the swing. */
        public double serveTailS = 4.0;
        /** Ankles closer than this, in torso lengths, count as a set stance. */
        public double stanceWidth = 0.55;
        /** A stance has to hold this long to be worth offering. */
        public double stanceSeconds = 2.0;
        /** Below this many pixels of torso the frame is too small to trust. */
        public double minTorso = 12;
        /** Two candidates closer than this are treated as one. */
        public double mergeSeconds = 3.0;
    }

    public static List<Span> candidates(List<Frame> frames, Config cfg) {
        List<Span> out = new ArrayList<>();
        if (frames == null || frames.size() < 3) {
            return out;
        }

        // Serve: the toss arm goes up, then comes down. The clip starts before
        // the strike, because a rally clip that begins on the contact frame
        // misses the serve itself.
        double armedAt = -1;
        for (Frame f : frames) {
            if (f == null || !f.ok) {
                continue;
            }
            double torso = torsoOf(f);
            if (torso < cfg.minTorso) {
                continue;
            }
            float wristUp = Math.min(f.leftWristY, f.rightWristY);
            boolean armIsUp = (f.noseY - wristUp) > cfg.armAboveHead * torso;
            if (armIsUp) {
                if (armedAt < 0) {
                    armedAt = f.t;
                }
            } else if (armedAt >= 0) {
                if (f.t - armedAt <= cfg.maxArmSeconds) {
                    out.add(new Span(armedAt - cfg.serveLeadS, f.t + cfg.serveTailS, "serve"));
                }
                armedAt = -1;
            }
        }

        // Ready stance: feet together and still for a couple of seconds. These
        // are the gaps between points, offered so a long recording can be
        // skipped through rather than watched.
        double stanceFrom = -1;
        for (Frame f : frames) {
            if (f == null || !f.ok) {
                stanceFrom = -1;
                continue;
            }
            double torso = torsoOf(f);
            if (torso < cfg.minTorso) {
                stanceFrom = -1;
                continue;
            }
            boolean feetTogether = Math.abs(f.leftAnkleX - f.rightAnkleX) < cfg.stanceWidth * torso;
            if (feetTogether) {
                if (stanceFrom < 0) {
                    stanceFrom = f.t;
                }
            } else {
                if (stanceFrom >= 0 && f.t - stanceFrom >= cfg.stanceSeconds) {
                    out.add(new Span(stanceFrom, f.t, "ready"));
                }
                stanceFrom = -1;
            }
        }
        if (stanceFrom >= 0) {
            double end = frames.get(frames.size() - 1).t;
            if (end - stanceFrom >= cfg.stanceSeconds) {
                out.add(new Span(stanceFrom, end, "ready"));
            }
        }

        return merge(out, cfg.mergeSeconds);
    }

    /** Frames where the pose was visible, for a quick count of how much was usable. */
    public static int usableFrames(List<Frame> frames) {
        int n = 0;
        for (Frame f : frames) {
            if (f != null && f.ok) {
                n++;
            }
        }
        return n;
    }

    private static double torsoOf(Frame f) {
        double ankleMid = (f.leftAnkleY + f.rightAnkleY) / 2.0;
        return Math.abs(f.noseY - ankleMid);
    }

    /**
     * Keeps the earliest start and latest end of anything that overlaps, so a
     * serve is never split in two by a stance that begins a second later.
     */
    private static List<Span> merge(List<Span> spans, double mergeSeconds) {
        List<Span> sorted = new ArrayList<>(spans);
        Collections.sort(sorted, (a, b) -> Double.compare(a.startS, b.startS));
        List<Span> merged = new ArrayList<>();
        for (Span s : sorted) {
            if (merged.isEmpty()) {
                merged.add(s);
                continue;
            }
            Span last = merged.get(merged.size() - 1);
            if (s.startS <= last.endS + mergeSeconds) {
                double start = Math.min(last.startS, s.startS);
                double end = Math.max(last.endS, s.endS);
                String kind = last.kind.equals("serve") || s.kind.equals("serve") ? "serve" : last.kind;
                merged.set(merged.size() - 1, new Span(start, end, kind));
            } else {
                merged.add(s);
            }
        }
        return merged;
    }
}
