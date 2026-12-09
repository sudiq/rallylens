"""Global camera-motion estimate from phase correlation.

camera_motion(video_path) -> per-frame shift magnitude in pixels (at source
scale). Frames where the whole scene translates are camera pans/walks; wrist
speed measured in image space is not trustworthy there.
"""
import cv2
import numpy as np

DOWNSCALE = 4


def camera_motion(video_path, progress=None):
    cap = cv2.VideoCapture(video_path)
    if not cap.isOpened():
        raise ValueError(f"cannot open {video_path}")
    prev = None
    shifts = []
    i = 0
    while True:
        ok, frame = cap.read()
        if not ok:
            break
        g = cv2.cvtColor(frame, cv2.COLOR_BGR2GRAY)
        g = cv2.resize(g, (g.shape[1] // DOWNSCALE, g.shape[0] // DOWNSCALE)).astype(np.float32)
        g *= cv2.createHanningWindow(g.shape[::-1], cv2.CV_32F)
        if prev is not None:
            (dx, dy), _ = cv2.phaseCorrelate(prev, g)
            shifts.append((dx * DOWNSCALE, dy * DOWNSCALE))
        else:
            shifts.append((0.0, 0.0))
        prev = g
        if progress and i % 200 == 0:
            progress(i)
        i += 1
    cap.release()
    return np.array(shifts, dtype=np.float32)  # (n, 2): per-frame dx, dy in source pixels


def moving_frames(shifts, thresh_px=6.0):
    """Boolean mask: True where the camera is moving at that frame."""
    return np.hypot(shifts[:, 0], shifts[:, 1]) > thresh_px


def cut_frames(shifts, thresh_px=60.0):
    """Boolean mask: True where the frame-to-frame shift is so large it is a
    scene cut, not motion. Phase correlation is meaningless across a cut."""
    return np.hypot(shifts[:, 0], shifts[:, 1]) > thresh_px


def stabilize_xy(xy, frame_size, shifts):
    """Express normalised wrist positions in stabilised pixel coordinates by
    undoing the global translation. Returns pixel xy (n, 2)."""
    w, h = frame_size
    xy_px = xy * np.array([w, h])
    return xy_px + np.cumsum(shifts, axis=0)
