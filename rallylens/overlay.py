"""Render a skeleton + stroke-count overlay video, SwingVision-app style.

draw_overlays(frame, landmarks_row, stroke_count) draws in place.
render_overlay_video(input, output) runs pose + stroke detection and writes
an mp4 at the source resolution and frame rate (video only, no audio).
"""
import cv2
import numpy as np

# Torso, arms and legs only: face landmarks add noise on a small player.
CONNECTIONS = [
    (11, 12), (11, 23), (12, 24), (23, 24),          # torso
    (11, 13), (13, 15), (12, 14), (14, 16),          # arms
    (23, 25), (25, 27), (24, 26), (26, 28),          # legs
    (27, 31), (28, 32), (15, 19), (16, 20),          # lower arms/feet hints
]
LINE = (255, 255, 255)
DOT = (0, 220, 255)
CHIP = (20, 120, 60)


def draw_skeleton(frame, row, min_vis=0.4):
    h, w = frame.shape[:2]
    pts = {}
    for k in range(33):
        x, y, _, v = row[k]
        if not np.isnan(x) and v > min_vis:
            pts[k] = (int(x * w), int(y * h))
    for a, b in CONNECTIONS:
        if a in pts and b in pts:
            cv2.line(frame, pts[a], pts[b], LINE, 3, cv2.LINE_AA)
    joints = {k for pair in CONNECTIONS for k in pair}
    for k in joints:
        if k in pts:
            cv2.circle(frame, pts[k], 5, DOT, -1, cv2.LINE_AA)


def draw_panel(frame, stroke_count):
    h, w = frame.shape[:2]
    # brand chip, top left
    cv2.rectangle(frame, (16, 16), (220, 64), CHIP, -1)
    cv2.putText(frame, "RALLYLENS", (28, 50), cv2.FONT_HERSHEY_SIMPLEX, 0.9, (255, 255, 255), 2, cv2.LINE_AA)
    # stats panel, bottom
    ph = 130
    panel = frame[h - ph:h].copy()
    cv2.rectangle(panel, (0, 0), (w, ph), (15, 15, 15), -1)
    cv2.addWeighted(panel, 0.75, frame[h - ph:h], 0.25, 0, frame[h - ph:h])
    cv2.putText(frame, "STROKES", (28, h - 72), cv2.FONT_HERSHEY_SIMPLEX, 0.8, (180, 180, 180), 2, cv2.LINE_AA)
    cv2.putText(frame, str(stroke_count), (28, h - 18), cv2.FONT_HERSHEY_SIMPLEX, 1.6, (255, 255, 255), 3, cv2.LINE_AA)


def render_overlay_video(input_path, output_path, landmarks=None, progress=None):
    from .pose import extract_pose
    from .strokes import wrist_series, wrist_speed, find_strokes

    cap = cv2.VideoCapture(input_path)
    fps = cap.get(cv2.CAP_PROP_FPS)
    w = int(cap.get(cv2.CAP_PROP_FRAME_WIDTH))
    h = int(cap.get(cv2.CAP_PROP_FRAME_HEIGHT))
    if landmarks is None:
        landmarks, fps = extract_pose(input_path)
    xy, _ = wrist_series(landmarks)
    speed = wrist_speed(xy, fps)
    strokes = set(find_strokes(speed, fps))

    vw = cv2.VideoWriter(output_path, cv2.VideoWriter_fourcc(*"mp4v"), fps, (w, h))
    count, i = 0, 0
    while True:
        ok, frame = cap.read()
        if not ok:
            break
        if i in strokes:
            count += 1
        if i < len(landmarks) and not np.isnan(landmarks[i, 0, 0]):
            draw_skeleton(frame, landmarks[i])
        draw_panel(frame, count)
        vw.write(frame)
        if progress and i % 100 == 0:
            progress(i)
        i += 1
    cap.release()
    vw.release()
    return {"frames": i, "strokes": sorted(strokes), "fps": fps}
