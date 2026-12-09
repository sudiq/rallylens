import numpy as np

from rallylens.strokes import find_strokes, wrist_speed, wrist_series


def _speed_signal(fps, n, peaks, peak_height=2.0, width=4.0, noise=0.05):
    t = np.arange(n) / fps
    s = np.full(n, noise)
    for p in peaks:
        s += peak_height * np.exp(-0.5 * ((np.arange(n) - p) / width) ** 2)
    return s


def test_find_strokes_counts_peaks():
    fps = 30.0
    peaks = [50, 150, 300]
    speed = _speed_signal(fps, 400, peaks)
    found = find_strokes(speed, fps)
    assert len(found) == 3
    for f, p in zip(found, peaks):
        assert abs(f - p) <= 4


def test_find_strokes_rejects_slow_motion():
    fps = 30.0
    speed = _speed_signal(fps, 400, [100, 250], peak_height=2.0)
    speed[200] = 0.4  # ball-pickup speed, well under the adaptive threshold
    found = find_strokes(speed, fps)
    assert len(found) == 2
    assert all(abs(f - 200) > 10 for f in found)


def test_find_strokes_refractory():
    fps = 30.0
    speed = _speed_signal(fps, 400, [100, 108, 300])  # 100 and 108 inside 0.8 s
    found = find_strokes(speed, fps)
    assert len(found) == 2


def test_wrist_series_interpolates_gaps():
    lm = np.full((20, 33, 4), np.nan, dtype=np.float32)
    for i in range(20):
        lm[i, 15] = (0.5 + i * 0.01, 0.5, 0.0, 0.9)   # left wrist
        lm[i, 16] = (0.1, 0.1, 0.0, 0.1)              # right wrist, low vis
    lm[8:12, 15, 3] = 0.05                            # visibility gap
    xy, valid = wrist_series(lm)
    assert xy.shape == (20, 2)
    assert valid.sum() == 16
    # interpolated x stays on the trend through the gap
    assert abs(xy[10, 0] - (0.5 + 10 * 0.01)) < 0.02


def test_wrist_speed_units():
    fps = 30.0
    n = 60
    xy = np.stack([np.linspace(0, 0.6, n), np.zeros(n)], axis=1)  # 0.6 u over 2 s = 0.3 u/s
    speed = wrist_speed(xy, fps)
    assert abs(np.median(speed) - 0.3) < 0.05


def test_hip_center_interpolates():
    from rallylens.strokes import hip_center
    lm = np.full((10, 33, 4), np.nan, dtype=np.float32)
    for i in range(10):
        lm[i, 23] = (0.5 + i * 0.01, 0.6, 0.0, 0.9)
        lm[i, 24] = (0.52 + i * 0.01, 0.6, 0.0, 0.9)
    lm[5, 23] = lm[5, 24] = (np.nan, np.nan, np.nan, np.nan)
    hip = hip_center(lm)
    assert hip.shape == (10, 2)
    assert abs(hip[5, 0] - (0.51 + 5 * 0.01)) < 0.02
