"""Stroke counting from a player's wrist trajectory.

A groundstroke shows as a sharp peak in wrist speed. Slower hand movements
(picking up a ball, adjusting grip) stay under the peak threshold. The
threshold adapts to the fastest movement in the window so it follows the
player, not an absolute number: thr = max(MIN_SPEED, PEAK_FRAC * max speed).
"""
import numpy as np

LEFT_WRIST, RIGHT_WRIST = 15, 16
MIN_SPEED = 3.0      # torso-lengths per second; below this is never a stroke.
                     # Torso units are body-scale invariant: the same swing reads
                     # the same speed whether the player is near or far.
PEAK_FRAC = 0.7      # a stroke peaks at >= this fraction of the fastest movement
REFRACTORY_S = 0.8   # two strokes cannot be closer than this
MIN_VIS = 0.25       # wrist visibility needed to trust a position


def torso_length(landmarks):
    """Median shoulder-to-hip distance in the units of the input coords
    (normalised 0..1 or pixels). The scale ruler for speed thresholds."""
    sh = (landmarks[:, 11, :2] + landmarks[:, 12, :2]) / 2
    hp = (landmarks[:, 23, :2] + landmarks[:, 24, :2]) / 2
    d = np.linalg.norm(sh - hp, axis=1)
    d = d[~np.isnan(d)]
    return float(np.median(d)) if len(d) else np.nan


def wrist_series(landmarks):
    """Per-frame wrist xy (normalised), picking the better-visible wrist per frame.

    Gaps and low-visibility frames are interpolated; result is smoothed.
    Returns (xy (n,2), valid (n,) bool).
    """
    lw, rw = landmarks[:, LEFT_WRIST, :], landmarks[:, RIGHT_WRIST, :]
    w = np.where((rw[:, 3] >= lw[:, 3])[:, None], rw, lw)
    xy, vis = w[:, :2].astype(np.float64), w[:, 3]
    valid = (vis > MIN_VIS) & ~np.isnan(xy).any(axis=1)
    n = len(xy)
    idx = np.arange(n)
    for c in range(2):
        m = valid
        if m.sum() >= 2:
            xy[~m, c] = np.interp(idx[~m], idx[m], xy[m, c])
    k = 5
    pad = np.pad(xy, ((k // 2, k // 2), (0, 0)), mode="edge")
    xy = np.stack([pad[:, c] for c in range(2)], axis=1)
    xy = np.apply_along_axis(lambda a: np.convolve(a, np.ones(k) / k, "valid"), 0, xy)
    return xy, valid


def wrist_speed(xy, fps):
    v = np.gradient(xy, axis=0) * fps
    return np.hypot(v[:, 0], v[:, 1])


def _sliding_max(x, w):
    from numpy.lib.stride_tricks import sliding_window_view
    pad = w // 2
    xp = np.pad(x, pad, mode="edge")
    return sliding_window_view(xp, w).max(axis=1)


def find_strokes(speed, fps, min_speed=MIN_SPEED, peak_frac=PEAK_FRAC,
                 refractory_s=REFRACTORY_S, valid_mask=None, support_s=0.2,
                 window_s=None):
    """Frame indices of stroke peaks in a wrist-speed series.

    The threshold adapts to the fastest movement within window_s around each
    frame, so one very fast motion in a clip does not raise the bar for the
    rest of it. valid_mask (optional): True where the measurement is
    trustworthy (e.g. camera not moving). A peak is rejected when any frame
    within support_s around it is untrustworthy.
    """
    n = len(speed)
    if n == 0:
        return []
    if valid_mask is None:
        valid_mask = np.ones(n, bool)
    sup = max(1, int(support_s * fps))
    if window_s is None:
        base = float(speed[valid_mask].max() if valid_mask.any() else speed.max())
        thr_curve = np.full(n, max(min_speed, peak_frac * base))
    else:
        win = max(3, int(window_s * fps) | 1)
        local = _sliding_max(np.where(valid_mask, speed, 0.0), win)
        thr_curve = np.maximum(min_speed, peak_frac * local)
    refr = int(refractory_s * fps)
    peaks, suppressed = [], np.zeros(n, bool)
    for i in np.argsort(-speed):
        if suppressed[i]:
            continue
        if speed[i] < thr_curve[i]:
            continue
        lo, hi = max(0, i - 3), min(n, i + 4)
        if speed[i] < speed[lo:hi].max() - 1e-9:
            continue
        if not valid_mask[max(0, i - sup):min(n, i + sup + 1)].all():
            continue
        peaks.append(int(i))
        suppressed[max(0, i - refr):min(n, i + refr + 1)] = True
    return sorted(peaks)


def hip_center(landmarks):
    """Hip-centre xy per frame (normalised), gaps interpolated."""
    hip = np.nanmean(landmarks[:, [23, 24], :2], axis=1)
    n = len(hip)
    idx = np.arange(n)
    for c in range(2):
        col = hip[:, c].astype(np.float64)
        m = ~np.isnan(col)
        if m.sum() >= 2:
            col[~m] = np.interp(idx[~m], idx[m], col[m])
        hip[:, c] = col
    return hip
