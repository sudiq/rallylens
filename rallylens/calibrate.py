"""Court calibration: fit a homography from confirmed image points to court metres."""
import json
import sys

import cv2
import numpy as np

# Court plan in metres. Origin is the net centre, x to the right, y toward the near camera side.
COURT_POINTS_M = {
    "far_left_doubles_corner": (-5.485, -11.885),
    "far_right_doubles_corner": (5.485, -11.885),
    "net_center": (0.0, 0.0),
    "far_left_singles_service_corner": (-4.115, -6.4),
    "far_right_singles_service_corner": (4.115, -6.4),
    "near_left_singles_service_corner": (-4.115, 6.4),
    "near_right_singles_service_corner": (4.115, 6.4),
    "left_net_post": (-6.399, 0.0),
    "right_net_post": (6.399, 0.0),
}


def fit_homography(image_points):
    """image_points: dict name -> (x, y) pixels, using names from COURT_POINTS_M.

    Needs at least four points. Returns a 3x3 matrix mapping court metres to image pixels.
    """
    names = [n for n in image_points if n in COURT_POINTS_M]
    if len(names) < 4:
        raise ValueError("need at least 4 known court points")
    src = np.array([COURT_POINTS_M[n] for n in names], dtype=np.float64)
    dst = np.array([image_points[n] for n in names], dtype=np.float64)
    h, _ = cv2.findHomography(src, dst, cv2.RANSAC)
    if h is None:
        raise ValueError("homography fit failed")
    return h


def project(h, xy):
    """Project a court point (metres) to image pixels."""
    q = h @ np.array([xy[0], xy[1], 1.0])
    return (float(q[0] / q[2]), float(q[1] / q[2]))


def to_court(h, px):
    """Map an image pixel back to court metres."""
    q = np.linalg.inv(h) @ np.array([px[0], px[1], 1.0])
    return (float(q[0] / q[2]), float(q[1] / q[2]))


def court_lines():
    return [
        [(-5.485, -11.885), (5.485, -11.885), (5.485, 11.885), (-5.485, 11.885), (-5.485, -11.885)],
        [(-4.115, -11.885), (-4.115, 11.885)],
        [(4.115, -11.885), (4.115, 11.885)],
        [(-4.115, -6.4), (4.115, -6.4)],
        [(-4.115, 6.4), (4.115, 6.4)],
        [(0, -6.4), (0, 6.4)],
        [(-6.399, 0), (6.399, 0)],
    ]


def draw_overlay(image, h):
    out = image.copy()
    for line in court_lines():
        pts = [project(h, p) for p in line]
        for a, b in zip(pts, pts[1:]):
            cv2.line(out, (int(a[0]), int(a[1])), (int(b[0]), int(b[1])), (0, 255, 255), 2)
    return out


if __name__ == "__main__":
    # usage: python -m rallylens.calibrate points.json frame.jpg overlay.jpg
    pts = json.load(open(sys.argv[1]))
    h = fit_homography({k: tuple(v) for k, v in pts.items()})
    cv2.imwrite(sys.argv[3], draw_overlay(cv2.imread(sys.argv[2]), h))
    print(h)
