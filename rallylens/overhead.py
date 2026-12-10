"""Overhead swings (serves, smashes): a different signature from groundstrokes.

Groundstrokes show as horizontal wrist-speed peaks. Serves and smashes are a
fast vertical drop of the hitting wrist from above shoulder height. We detect
a downward wrist-speed peak while the wrist is above the shoulder line.
"""
import numpy as np

LEFT_WRIST, RIGHT_WRIST = 15, 16
LEFT_SHOULDER, RIGHT_SHOULDER = 11, 12
MIN_DROP_SPEED = 6.0   # torso-lengths per second, downward
ABOVE_MARGIN = 0.25    # wrist must be this many torso lengths above the shoulder line
REFRACTORY_S = 0.8


def find_overhead_strokes(landmarks, fps, min_drop_speed=MIN_DROP_SPEED,
                          above_margin=ABOVE_MARGIN, refractory_s=REFRACTORY_S):
    """Frame indices of overhead swing contacts (approximate)."""
    lw, rw = landmarks[:, LEFT_WRIST, :], landmarks[:, RIGHT_WRIST, :]
    ls, rs = landmarks[:, LEFT_SHOULDER, :], landmarks[:, RIGHT_SHOULDER, :]
    n = len(landmarks)
    idx = np.arange(n)

    def series(j):
        xy, vis = j[:, :2].astype(np.float64), j[:, 3]
        m = (vis > 0.25) & ~np.isnan(xy).any(axis=1)
        for c in range(2):
            if m.sum() >= 2:
                xy[~m, c] = np.interp(idx[~m], idx[m], xy[m, c])
        return xy, m

    lwx, _ = series(lw); rwx, _ = series(rw)
    lsx, _ = series(ls); rsx, _ = series(rs)
    # body-scale invariance: express heights in torso lengths
    from .strokes import torso_length
    torso = torso_length(landmarks)
    if np.isnan(torso) or torso <= 0:
        return []
    lwx = lwx / torso; rwx = rwx / torso
    shoulder_y = (lsx[:, 1] + rsx[:, 1]) / 2 / torso

    candidates = []
    for wxy in (lwx, rwx):
        vy = np.gradient(wxy[:, 1]) * fps   # image y grows downward
        above = wxy[:, 1] < shoulder_y - above_margin
        score = np.where(above, vy, 0.0)    # fast downward while high
        candidates.append(score)
    score = np.maximum(*candidates)

    thr = min_drop_speed
    refr = int(refractory_s * fps)
    peaks, suppressed = [], np.zeros(n, bool)
    for i in np.argsort(-score):
        if suppressed[i]:
            continue
        if score[i] < thr:
            break
        lo, hi = max(0, i - 3), min(n, i + 4)
        if score[i] < score[lo:hi].max() - 1e-9:
            continue
        peaks.append(int(i))
        suppressed[max(0, i - refr):min(n, i + refr + 1)] = True
    return sorted(peaks)
