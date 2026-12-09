"""Tennis ball candidate detection with classical CV (numpy + OpenCV only).

The ball is small, fast and motion-blurred, so no single cue is enough.
Candidates come from the intersection of two masks per frame:

  motion: min(|t - t-1|, |t - t+1|) after warping the neighbours by the
          estimated camera shift, so a moving ball stands out even while
          a handheld camera drifts;
  colour: an HSV window around tennis-ball yellow-green.

Blobs are filtered by area and solidity and scored 0..1. The output feeds
rallylens.track, which links candidates into a trajectory.
"""
import cv2
import numpy as np

# HSV window for a tennis ball in daylight (OpenCV hue is 0..179).
HUE_LO, HUE_HI = 18, 45
SAT_LO, VAL_LO = 55, 80  # blurred ball drops to sat ~65 against sky/trees
# Blob geometry at 1080x1920: far-court ball ~6 px across, near-court ~22 px.
AREA_LO, AREA_HI = 8, 900
SOLIDITY_LO = 0.55
MOTION_T = 12  # greyscale difference threshold


def _warp(frame, dx, dy):
    m = np.float32([[1, 0, -dx], [0, 1, -dy]])
    return cv2.warpAffine(frame, m, (frame.shape[1], frame.shape[0]),
                          flags=cv2.INTER_LINEAR, borderMode=cv2.BORDER_REPLICATE)


def _colour_mask(hsv):
    return cv2.inRange(hsv, (HUE_LO, SAT_LO, VAL_LO), (HUE_HI, 255, 255))


MIN_SCORE = 0.40  # below this a blob is more likely clutter than ball


def candidates_from_frames(prev, cur, nxt, shift_prev=(0.0, 0.0), shift_next=(0.0, 0.0)):
    """One frame's candidates. prev/nxt are warped into cur's coordinates with
    the camera shifts (dx, dy) of cur relative to each neighbour.
    Returns [(x, y, score), ...] with x, y in pixels.

    Blobs must pass both gates: motion (frame differencing) and ball colour.
    A tossed ball at its apex is nearly stationary and drops out here; the
    tracker bridges those few frames from the flight on either side."""
    g = cv2.cvtColor(cur, cv2.COLOR_BGR2GRAY)
    motion = np.full(g.shape, 255, np.uint8)
    if prev is not None:
        gp = _warp(cv2.cvtColor(prev, cv2.COLOR_BGR2GRAY), *shift_prev)
        motion = np.minimum(motion, cv2.absdiff(g, gp))
    if nxt is not None:
        gn = _warp(cv2.cvtColor(nxt, cv2.COLOR_BGR2GRAY), *shift_next)
        motion = np.minimum(motion, cv2.absdiff(g, gn))
    moving = (motion > MOTION_T).astype(np.uint8) * 255
    moving = cv2.morphologyEx(moving, cv2.MORPH_CLOSE, np.ones((3, 3), np.uint8))

    hsv = cv2.cvtColor(cur, cv2.COLOR_BGR2HSV)
    colour = cv2.dilate(_colour_mask(hsv), np.ones((5, 5), np.uint8))  # small colour halo

    mask = cv2.bitwise_and(moving, colour)
    out = []
    for c in cv2.findContours(mask, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)[0]:
        area = cv2.contourArea(c)
        if not AREA_LO <= area <= AREA_HI:
            continue
        hull = cv2.convexHull(c)
        solidity = area / max(cv2.contourArea(hull), 1.0)
        if solidity < SOLIDITY_LO:
            continue
        (x, y), r = cv2.minEnclosingCircle(c)
        blob = np.zeros(mask.shape, np.uint8)
        cv2.circle(blob, (int(x), int(y)), max(int(r) + 2, 3), 255, -1)
        purity = cv2.countNonZero(cv2.bitwise_and(_colour_mask(hsv), blob)) / max(cv2.countNonZero(blob), 1)
        strength = float(np.clip(motion[blob > 0].mean() / 60.0, 0, 1))
        score = float(np.clip(0.45 * purity + 0.35 * strength + 0.20 * solidity, 0, 1))
        if score >= MIN_SCORE:
            out.append((x, y, score))
    return out


STATIC_CELL = 16      # px; occupancy grid cell for static-spot suppression
STATIC_FRAMES = 0.06  # a cell holding a candidate in more than this fraction of
                      # frames is background clutter (fence edges, buildings),
                      # not a ball: a real ball never revisits one pixel


def _pass_candidates(video_path, shifts, progress=None):
    cap = cv2.VideoCapture(video_path)
    if not cap.isOpened():
        raise ValueError(f"cannot open {video_path}")
    cands, t = {}, 0
    prev = cur = None
    while True:
        ok, nxt = cap.read()
        if not ok:
            nxt = None
        if cur is not None:
            # camera shift of t relative to t-1 is -shifts[t]; to t+1 is +shifts[t+1]
            sp = tuple(-shifts[t]) if prev is not None and t < len(shifts) else (0.0, 0.0)
            sn = tuple(shifts[t + 1]) if nxt is not None and t + 1 < len(shifts) else (0.0, 0.0)
            c = candidates_from_frames(prev, cur, nxt, sp, sn)
            if c:
                cands[t] = c
            t += 1
            if progress and t % 100 == 0:
                progress(t)
        if nxt is None:
            break
        prev, cur = cur, nxt
    cap.release()
    return cands, t


def ball_candidates(video_path, shifts=None, progress=None):
    """Per-frame ball candidates for a whole clip.

    shifts: optional (n, 2) per-frame camera translation in source pixels,
    as returned by rallylens.camera.camera_motion. Returns
    dict frame_index -> [(x, y, score), ...].

    Two passes: the first also builds an occupancy map used to suppress
    static spots that mimic a ball on every frame."""
    if shifts is None:
        from .camera import camera_motion
        shifts = camera_motion(video_path)
    cands, n = _pass_candidates(video_path, shifts, progress)
    if not cands or n == 0:
        return cands
    hits = {}
    for pts in cands.values():
        for cell in {(int(x) // STATIC_CELL, int(y) // STATIC_CELL) for x, y, _ in pts}:
            hits[cell] = hits.get(cell, 0) + 1
    hot = {c for c, k in hits.items() if k > STATIC_FRAMES * n}
    if not hot:
        return cands
    return {t: [p for p in pts if (int(p[0]) // STATIC_CELL, int(p[1]) // STATIC_CELL) not in hot]
            for t, pts in cands.items() if
            [p for p in pts if (int(p[0]) // STATIC_CELL, int(p[1]) // STATIC_CELL) not in hot]}
