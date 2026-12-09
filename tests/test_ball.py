"""Synthetic checks for ball candidate detection and trajectory tracking."""
import cv2
import numpy as np

from rallylens.ball import candidates_from_frames
from rallylens.track import filter_flights, track_window, track_rally

BALL_BGR = (60, 220, 230)  # tennis yellow-green in BGR


def make_frame(ball_xy=None, seed=0):
    rng = np.random.default_rng(seed)
    frame = rng.integers(90, 110, (240, 320, 3), dtype=np.uint8)  # noisy grey court
    if ball_xy is not None:
        cv2.circle(frame, (int(ball_xy[0]), int(ball_xy[1])), 5, BALL_BGR, -1)
    return frame


def flight(n, p0=(30, 200), v=(22, -9), g=1.1):
    return [(p0[0] + v[0] * t, p0[1] + v[1] * t + 0.5 * g * t * t) for t in range(n)]


def test_candidates_find_moving_yellow_blob():
    pos = flight(3)
    prev, cur, nxt = (make_frame(pos[i], seed=i) for i in range(3))
    cands = candidates_from_frames(prev, cur, nxt)
    assert cands, "no candidates at all"
    x, y, s = max(cands, key=lambda c: c[2])
    assert abs(x - pos[1][0]) < 6 and abs(y - pos[1][1]) < 6


def test_candidates_ignore_static_yellow_blob():
    # a yellow cone sitting still must not be a candidate
    frames = [make_frame((160, 120), seed=7) for _ in range(3)]
    assert candidates_from_frames(*frames) == []


def test_candidates_ignore_moving_nonyellow_blob():
    def frame_with_red(xy, seed):
        f = make_frame(None, seed)
        cv2.circle(f, (int(xy[0]), int(xy[1])), 6, (40, 40, 200), -1)
        return f
    pos = flight(3)
    frames = [frame_with_red(pos[i], seed=i) for i in range(3)]
    assert candidates_from_frames(*frames) == []


def test_track_window_recovers_parabola_with_gaps():
    pos = flight(20)
    cands = {t: [(x, y, 0.9)] for t, (x, y) in enumerate(pos) if t % 4 != 3}  # 25% missing
    pts = track_window(cands, 0, 19)
    assert len(pts) >= 12
    for f, x, y in pts:
        ex, ey = pos[f]
        assert abs(x - ex) < 4 and abs(y - ey) < 4


def test_filter_flights_drops_stationary_and_isolated_points():
    dense_fast = [(f, 10.0 + 20 * f, 100.0) for f in range(10)]
    stationary = [(40 + f, 500.0 + 0.1 * f, 800.0) for f in range(10)]
    isolated = [(70, 300.0, 300.0)]
    keep = filter_flights(dense_fast + stationary + isolated)
    assert len(keep) == 10 and all(y == 100.0 for _, _, y in keep)


def test_track_rally_seeds_from_strokes():
    pos = flight(12) + flight(12, p0=flight(12)[-1], v=(-20, -7))
    cands = {t: [(x, y, 0.8)] for t, (x, y) in enumerate(pos)}
    segs = track_rally(cands, [0, 12, 23])
    assert segs and sum(len(s["points"]) for s in segs) >= 15
