"""Player pose extraction with MediaPipe Pose (CPU).

extract_pose(video_path) -> (landmarks, fps)
landmarks: float32 array (n_frames, 33, 4) with x, y (normalised), z, visibility.
Rows are NaN on frames where no pose was found.
"""
import cv2
import numpy as np


def extract_pose(video_path, model_complexity=0, min_confidence=0.5, progress=None):
    import mediapipe as mp  # imported lazily so the rest of the package stays numpy/cv2-only

    cap = cv2.VideoCapture(video_path)
    if not cap.isOpened():
        raise ValueError(f"cannot open {video_path}")
    fps = cap.get(cv2.CAP_PROP_FPS)
    n = int(cap.get(cv2.CAP_PROP_FRAME_COUNT))
    out = np.full((n, 33, 4), np.nan, dtype=np.float32)
    pose = mp.solutions.pose.Pose(
        static_image_mode=False,
        model_complexity=model_complexity,
        min_detection_confidence=min_confidence,
        min_tracking_confidence=min_confidence,
    )
    i = 0
    while True:
        ok, frame = cap.read()
        if not ok:
            break
        r = pose.process(cv2.cvtColor(frame, cv2.COLOR_BGR2RGB))
        if r.pose_landmarks:
            for k, lm in enumerate(r.pose_landmarks.landmark):
                out[i, k] = (lm.x, lm.y, lm.z, lm.visibility)
        if progress and i % 100 == 0:
            progress(i, n)
        i += 1
    cap.release()
    pose.close()
    return out[:i], fps
