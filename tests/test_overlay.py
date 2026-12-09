import numpy as np

from rallylens.overlay import detect_strokes


def _clip_with_stroke(n=200, fps=30.0, stroke_frame=100, teleport=False):
    """Synthetic landmarks: still player, one fast wrist swing at stroke_frame.

    With teleport=True the whole skeleton jumps mid-window (detection noise),
    which must be rejected by the hip gate.
    """
    lm = np.zeros((n, 33, 4), dtype=np.float32)
    lm[:, :, 3] = 0.9
    lm[:, 23, :2] = (0.5, 0.6)
    lm[:, 24, :2] = (0.52, 0.6)
    lm[:, 11, :2] = (0.5, 0.45)
    lm[:, 12, :2] = (0.52, 0.45)
    lm[:, 15, :2] = (0.45, 0.55)
    lm[:, 16, :2] = (0.55, 0.55)
    i = stroke_frame
    lm[i - 1:i + 2, 16, 0] += 0.3  # one-frame wrist flick
    if teleport:
        lm[i - 1:i + 2, :, 0] += 0.4  # whole skeleton jumps
    return lm, fps


def test_detects_swing():
    lm, fps = _clip_with_stroke()
    found = detect_strokes(lm, fps)
    assert len(found) == 1
    assert abs(found[0] - 100) <= 3


def test_rejects_teleport():
    lm, fps = _clip_with_stroke(teleport=True)
    found = detect_strokes(lm, fps)
    assert found == []
