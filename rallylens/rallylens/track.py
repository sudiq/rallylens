"""Strike-seeded ball tracker.

Input is per-frame candidate detections (already filtered for static spots and scored by a
ball/not-ball model). Between two consecutive strike frames a beam search picks the path that
maximises detection score and velocity smoothness, allowing missed frames.
"""
import numpy as np

W_SCORE, W_ACC, W_MISS, MAX_SPEED = 1.5, 0.01, 0.25, 90.0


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


def track_rally(cands, strike_frames):
    out = []
    for a, b in zip(strike_frames, strike_frames[1:]):
        if b - a >= 4:
            out.append({"f0": a, "f1": b, "points": track_window(cands, a, b)})
    return out
