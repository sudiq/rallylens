"""Strike-seeded ball tracker.

Input is per-frame candidate detections (already filtered for static spots and scored by a
ball/not-ball model). Between two consecutive strike frames a beam search picks the path that
maximises detection score and velocity smoothness, allowing missed frames.
"""
import numpy as np

W_SCORE, W_ACC, W_MISS, MAX_SPEED = 1.5, 0.002, 0.25, 90.0
# W_ACC is deliberately weak: racket hits and bounces reverse the ball's
# velocity inside a window, so a strong smoothness prior rejects true flights.


def track_window(cands, f0, f1, beam=40):
    """cands: dict frame -> list of (x, y, score). Returns [(frame, x, y), ...] for observed frames."""
    states = [(0.0, [])]
    for f in range(f0, f1 + 1):
        nxt = []
        for score, path in states:
            nxt.append((score - W_MISS, path + [(f, None, None)]))
            obs = [p for p in path if p[1] is not None]
            for x, y, s in cands.get(f, []):
                total = score + W_SCORE * s
                if obs:
                    fl, xl, yl = obs[-1]
                    gap = f - fl
                    vx, vy = (x - xl) / gap, (y - yl) / gap
                    if np.hypot(vx, vy) > MAX_SPEED:
                        continue
                    if len(obs) >= 2:
                        fp, xp, yp = obs[-2]
                        gp = fl - fp
                        ax, ay = vx - (xl - xp) / gp, vy - (yl - yp) / gp
                        total -= W_ACC * (ax * ax + ay * ay)
                nxt.append((total, path + [(f, x, y)]))
        nxt.sort(key=lambda t: -t[0])
        states = nxt[:beam]
    return [(f, x, y) for f, x, y in states[0][1] if x is not None]


def filter_flights(points, max_gap=4, min_speed=14.0):
    """Keep only observed points confirmed by a fast-moving neighbour.

    Real ball flight shows up as a dense run of detections moving tens of
    px/frame. Clutter (wind-blown leaves, the ball resting in the hand)
    is either isolated or nearly stationary, so requiring both a neighbour
    within max_gap frames and a local speed of at least min_speed px/frame
    removes it."""
    keep = []
    for k, (f, x, y) in enumerate(points):
        ok = False
        for j in (k - 1, k + 1):
            if 0 <= j < len(points):
                g, u, v = points[j]
                gap = abs(g - f)
                if 0 < gap <= max_gap and np.hypot(u - x, v - y) / gap >= min_speed:
                    ok = True
                    break
        if ok:
            keep.append((f, x, y))
    return keep


def track_rally(cands, strike_frames, min_speed=14.0):
    out = []
    for a, b in zip(strike_frames, strike_frames[1:]):
        if b - a >= 4:
            pts = filter_flights(track_window(cands, a, b), min_speed=min_speed)
            out.append({"f0": a, "f1": b, "points": pts})
    return out
