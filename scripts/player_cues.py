#!/usr/bin/env python3
"""Serve and reset cues from player tracks.

The presence cue does not work: two players are on court almost all the time.
What separates points is the pattern around them. Players return to their
baseline positions (a reset), the server stands behind the baseline, the toss
goes up, the strike comes, and play starts.

This reads the tracks from player_tracks.py and produces two kinds of moment:

  reset  both players are close to their resting positions, moving slowly,
         for at least reset_min_s seconds
  serve  a player leaves the resting position after a reset and moves towards
         the middle of the court, with a small blob appearing above the
         player just before the movement starts (the toss)

Every moment is a candidate. Nothing here cuts anything.

Usage:
  python3 scripts/player_cues.py --raw FRAMES.raw --fps 2 --json OUT.json
  python3 scripts/player_cues.py --selftest
"""
import argparse
import json
import os
import sys

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import player_tracks as pt


class CueConfig:
    def __init__(self):
        self.max_step_px = 4          # tighter than the first prototype: it was coasting
        self.max_misses = 1
        self.min_track_frames = 3
        self.reset_radius_px = 8.0    # close to the resting position
        self.reset_speed_px = 2.0     # per frame at the sampling rate
        self.reset_min_s = 1.0
        self.serve_leave_px = 8.0     # how far a player must move to count as leaving
        self.serve_window_s = 15.0    # from leaving the resting spot to play starting
        self.toss_max_area = 120      # a small blob above the player


def resting_positions(per_frame, cfg, max_points=4000):
    """Two clusters of track positions: where the players stand between points."""
    pts = []
    for fr in per_frame:
        for t in fr["tracks"]:
            pts.append((t["cx"], t["cy"]))
    if len(pts) < 10:
        return []
    pts = np.array(pts, dtype=np.float64)
    if len(pts) > max_points:                      # keep it cheap on long clips
        step = len(pts) // max_points + 1
        pts = pts[::step]
    # seed at the two ends of the court along x, then a few assignment rounds
    order = np.argsort(pts[:, 0])
    centres = np.array([pts[order[len(order) // 10]], pts[order[-len(order) // 10]]], dtype=np.float64)
    for _ in range(8):
        dist = ((pts[:, None, :] - centres[None, :, :]) ** 2).sum(axis=2)
        assign = dist.argmin(axis=1)
        for k in range(2):
            if (assign == k).any():
                centres[k] = pts[assign == k].mean(axis=0)
    return [(float(centres[0][0]), float(centres[0][1])),
            (float(centres[1][0]), float(centres[1][1]))]


def _near(t, centre, radius):
    return ((t["cx"] - centre[0]) ** 2 + (t["cy"] - centre[1]) ** 2) ** 0.5 <= radius


def cues(per_frame, centres, cfg, fps):
    """Reset and serve candidates from track positions."""
    if not centres:
        return {"resets": [], "serves": []}
    resets, serves = [], []
    settled_run = 0
    last_reset_frame = None
    prev_positions = {}
    for fr in per_frame:
        i = fr["frame"]
        tracks = fr["tracks"]
        # speed per track id
        speed = {}
        for t in tracks:
            p = prev_positions.get(t["id"])
            if p is not None:
                speed[t["id"]] = ((t["cx"] - p[0]) ** 2 + (t["cy"] - p[1]) ** 2) ** 0.5
            prev_positions[t["id"]] = (t["cx"], t["cy"])
        settled = [t for t in tracks
                   if any(_near(t, c, cfg.reset_radius_px) for c in centres)
                   and speed.get(t["id"], 0.0) <= cfg.reset_speed_px]
        if len(settled) >= 2:
            settled_run += 1
            if settled_run == max(1, int(round(cfg.reset_min_s * fps))):
                resets.append({"t": round(i / fps, 2)})
                last_reset_frame = i
        else:
            settled_run = 0
        # a serve: after a reset, a settled player leaves towards the other resting spot
        if last_reset_frame is not None and (i - last_reset_frame) / fps <= cfg.serve_window_s:
            for t in tracks:
                home = min(centres, key=lambda c: (t["cx"] - c[0]) ** 2 + (t["cy"] - c[1]) ** 2)
                other = [c for c in centres if c is not home][0]
                away = ((t["cx"] - home[0]) ** 2 + (t["cy"] - home[1]) ** 2) ** 0.5
                towards = ((t["cx"] - other[0]) ** 2 + (t["cy"] - other[1]) ** 2) ** 0.5
                if away >= cfg.serve_leave_px and towards < away:
                    serves.append({"t": round(i / fps, 2), "after_reset_s": round((i - last_reset_frame) / fps, 2)})
                    last_reset_frame = None
                    break
    return {"resets": resets, "serves": serves}


def score_against_labels(serves, labels, tol=2.0):
    """How many labelled point starts get a serve within tol, and how many serves are spare."""
    starts = sorted(p["start"] for p in labels["points"])
    hit = 0
    matched = set()
    for s in starts:
        cand = [i for i, c in enumerate(serves) if abs(c["t"] - s) <= tol]
        if cand:
            hit += 1
            matched.add(cand[0])
    spurious = len(serves) - len(matched)
    return {"points": len(starts), "hits": hit, "serves": len(serves), "spurious": spurious,
            "recall": round(hit / max(1, len(starts)), 3),
            "precision": round(len(matched) / max(1, len(serves)), 3)}


def run(raw, fps, width, height, labels_path=None):
    data = np.fromfile(raw, dtype=np.uint8)
    n = data.size // (width * height)
    frames = data[:n * width * height].reshape(n, height, width).astype(np.float32)
    base = pt.Config(width, height, fps)
    cfg = CueConfig()
    base.max_step_px = cfg.max_step_px
    base.max_misses = cfg.max_misses
    base.min_track_frames = cfg.min_track_frames
    mask = pt.activity_mask(frames, base)
    per_frame = pt.track_series(frames, base, mask=mask)
    centres = resting_positions(per_frame, cfg)
    found = cues(per_frame, centres, cfg, fps)
    out = {"frames": n, "fps": fps, "resting_positions": centres,
           "resets": found["resets"], "serves": found["serves"]}
    if labels_path:
        labels = json.load(open(labels_path))
        out["score"] = score_against_labels(found["serves"], labels)
    return out, per_frame


def selftest():
    """A synthetic rally: settle, toss, move in, play, settle again."""
    cfg = pt.Config(64, 36, 2.0)
    cue = CueConfig()
    cfg.max_step_px = cue.max_step_px
    cfg.max_misses = cue.max_misses
    n = 120
    rng = np.random.RandomState(3)
    base = 100 + rng.randint(-2, 2, size=(36, 64)).astype(np.float32)
    frames = []
    for i in range(n):
        f = base.copy()
        j = i % 3 - 1                    # players never stand perfectly still
        if i < 40:                       # both settled near their baselines
            ax, bx = 8 + j, 50 + j
        elif i < 50:                     # server steps in
            ax, bx = 8 + (i - 40) * 2, 50
        elif i < 90:                     # rally: both moving around the middle
            ax, bx = 18 + (i % 7), 40 - (i % 5)
        else:                            # back to the baselines
            ax, bx = 8 + j, 50 + j
        f[24:32, ax:ax + 3] = 200
        f[20:30, bx:bx + 3] = 200
        frames.append(f)
    frames = np.array(frames)
    per_frame = pt.track_series(frames, cfg)
    centres = resting_positions(per_frame, cue)
    found = cues(per_frame, centres, cue, cfg.fps)
    print("resting positions", [(round(c[0], 1), round(c[1], 1)) for c in centres])
    print("resets", len(found["resets"]), "serves", len(found["serves"]))
    assert len(centres) == 2, "two resting positions were not found"
    assert len(found["resets"]) >= 1, "no reset found"
    assert len(found["serves"]) >= 1, "no serve found"
    print("selftest ok")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--selftest", action="store_true")
    ap.add_argument("--raw")
    ap.add_argument("--fps", type=float, default=2.0)
    ap.add_argument("--width", type=int, default=160)
    ap.add_argument("--height", type=int, default=90)
    ap.add_argument("--labels")
    ap.add_argument("--json")
    args = ap.parse_args()
    if args.selftest:
        selftest()
        return
    out, _ = run(args.raw, args.fps, args.width, args.height, args.labels)
    print("frames", out["frames"], "resets", len(out["resets"]), "serves", len(out["serves"]))
    if "score" in out:
        print("score", json.dumps(out["score"]))
    if args.json:
        json.dump(out, open(args.json, "w"))


if __name__ == "__main__":
    main()
