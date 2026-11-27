import numpy as np

from rallylens.calibrate import COURT_POINTS_M, fit_homography, project, to_court
from rallylens.track import track_window


def test_homography_round_trip():
    h_true = np.array([[60.0, 5.0, 1000.0], [2.0, 20.0, 700.0], [0.0, 0.0005, 1.0]])
    pts = {}
    for name, (x, y) in COURT_POINTS_M.items():
        q = h_true @ np.array([x, y, 1.0])
        pts[name] = (q[0] / q[2], q[1] / q[2])
    h = fit_homography(pts)
    px = project(h, (1.0, 2.0))
    back = to_court(h, px)
    assert abs(back[0] - 1.0) < 1e-6 and abs(back[1] - 2.0) < 1e-6


def test_tracker_follows_smooth_path_over_clutter():
    cands = {}
    for f in range(0, 20):
        cands[f] = [(100 + 10 * f, 300 - 5 * f, 0.9), (50 + 3 * ((f * 7) % 11), 500, 0.5)]
    path = track_window(cands, 0, 19)
    assert len(path) >= 15
    assert all(abs(y - (300 - 5 * f)) < 1 for f, x, y in path if y < 450)
