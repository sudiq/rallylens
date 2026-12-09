# rallylens

Tennis analytics for a single fixed phone camera: court calibration, shot timing from audio, player pose, and ball tracking. Early research code. Nothing here is a finished app yet.

## Status

| Part | State |
| --- | --- |
| Court calibration (homography from confirmed corners) | works with a manual confirm step |
| Rally and shot timing from audio | works on the test recordings |
| Near-player pose (MediaPipe, CPU) | works on the near player, far player too small |
| Stroke counting from wrist speed, camera stabilisation, hip-coherence gate | on 10 highlight clips: 12 correct, 3 false positives, about 9 missed (serves and slow defensive shots are the gaps). Precision good, recall needs work |
| Ball tracking | in progress, see `docs/FINDINGS.md` for measured results and dead ends |
| Forehand / backhand | not reliable yet |

## What is in this repo

- `rallylens/calibrate.py`: fit a court homography from clicked or confirmed image points and project court lines.
- `rallylens/track.py`: strike-seeded beam-search ball tracker over per-frame candidate detections.
- `rallylens/pose.py`: MediaPipe Pose wrapper, per-frame landmarks for the visible player.
- `rallylens/strokes.py`: stroke counting from the wrist-speed series (adaptive threshold, refractory window, hip-coherence gate).
- `rallylens/camera.py`: global camera-motion estimate (phase correlation) and stabilisation.
- `rallylens/overhead.py`: serve/smash detection from a fast downward wrist drop above the shoulders.
- `rallylens/overlay.py` + `scripts/render_overlay.py`: render a skeleton + stroke-count overlay video at source resolution.
- `docs/FINDINGS.md`: what was tried, with measured numbers.

## Licensing notes

- No license file has been chosen yet. Until the owner adds one, all rights are reserved.
- This repo contains no model weights, no video, no frames and no dependency on Ultralytics/YOLO code. A community-trained tennis-ball YOLO model used during experiments is AGPL-3.0, so it is not part of this repo and cannot ship in an app as-is.
- Calibration and tracking code depends on numpy and OpenCV only. Pose and the overlay renderer also need MediaPipe (Apache-2.0), imported lazily.

## Run the tests

    pip install numpy opencv-python pytest
    pytest tests
