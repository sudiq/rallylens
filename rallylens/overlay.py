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


TRAIL = (60, 200, 255)   # warm yellow-orange, distinct from the white skeleton
BALL = (40, 40, 240)     # red dot on the current ball position


def draw_track(frame, segments, i, trail=22):
    """Ball trajectory: a fading trail of recent positions plus a dot at the
    latest one. segments: [{"f0", "f1", "points": [(frame, x, y), ...]}].
    Only the segment covering frame i is drawn, so separate flights are
    never joined by a straight line across the court."""
    seg = next((s for s in segments if s["f0"] <= i <= s["f1"]), None)
    if seg is None:
        return
    pts = [(x, y) for f, x, y in seg["points"] if f <= i and i - f <= trail * 2][-trail:]
    for k, (a, b) in enumerate(zip(pts, pts[1:])):
        fade = (k + 1) / len(pts)
        col = tuple(int(c * fade) for c in TRAIL)
        cv2.line(frame, (int(a[0]), int(a[1])), (int(b[0]), int(b[1])), col, 3, cv2.LINE_AA)
    if pts:
        cv2.circle(frame, (int(pts[-1][0]), int(pts[-1][1])), 7, BALL, -1, cv2.LINE_AA)
        cv2.circle(frame, (int(pts[-1][0]), int(pts[-1][1])), 9, (255, 255, 255), 2, cv2.LINE_AA)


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


def detect_strokes(landmarks, fps, camera_shifts=None, frame_size=None):
    """Groundstroke + overhead stroke frames for a clip.

    With camera_shifts (per-frame global translation in pixels) the wrist
    speed is computed in stabilised coordinates, so a panning or tracking
    camera does not fake or hide a swing. Frames around scene cuts are
    excluded from both detectors.
    """
    from .strokes import wrist_series, wrist_speed, find_strokes, hip_center, torso_length
    from .overhead import find_overhead_strokes
    from .camera import cut_frames, stabilize_xy

    xy, _ = wrist_series(landmarks)
    n = len(xy)
    valid = np.ones(n, bool)
    torso = torso_length(landmarks)  # normalised units; body-scale ruler
    if camera_shifts is not None and frame_size is not None:
        cuts = cut_frames(camera_shifts)
        xy = stabilize_xy(xy, frame_size, camera_shifts)
        speed = wrist_speed(xy, fps) / (torso * max(frame_size))  # torso lengths/s
        hip = stabilize_xy(hip_center(landmarks), frame_size, camera_shifts)
        hip_spd = wrist_speed(hip, fps) / (torso * max(frame_size))
        for c in np.where(cuts)[0]:
            speed[max(0, c - 2):min(n, c + 3)] = 0.0
            valid[max(0, c - 1):min(n, c + 2)] = False
    else:
        speed = wrist_speed(xy, fps) / torso
        hip_spd = wrist_speed(hip_center(landmarks), fps) / torso

    def real_person(p):
        # A true swing happens on a coherent skeleton: the hips stay slow.
        # A fast-moving hip centre means the detector teleported onto
        # background clutter, or the player left the frame.
        lo, hi = max(0, p - 4), min(n, p + 5)
        return hip_spd[lo:hi].max() < 8.0  # torso lengths/s

    ground = [p for p in find_strokes(speed, fps, valid_mask=valid, support_s=0.15)
              if real_person(p)]
    overhead = find_overhead_strokes(landmarks, fps)
    sup = max(1, int(0.15 * fps))
    overhead = [p for p in overhead
                if valid[max(0, p - sup):min(n, p + sup + 1)].all() and real_person(p)]
    # merge, keeping refractory between the two detectors
    merged = sorted(set(ground) | set(overhead))
    out, last = [], -10 ** 9
    for p in merged:
        if p - last >= 0.5 * fps:
            out.append(p)
            last = p
    return out


def render_overlay_video(input_path, output_path, landmarks=None, camera_shifts=None,
                         ball=False, progress=None):
    from .pose import extract_pose
    from .camera import camera_motion

    cap = cv2.VideoCapture(input_path)
    fps = cap.get(cv2.CAP_PROP_FPS)
    w = int(cap.get(cv2.CAP_PROP_FRAME_WIDTH))
    h = int(cap.get(cv2.CAP_PROP_FRAME_HEIGHT))
    n_frames = int(cap.get(cv2.CAP_PROP_FRAME_COUNT))
    if landmarks is None:
        landmarks, fps = extract_pose(input_path)
    if camera_shifts is None:
        camera_shifts = camera_motion(input_path)
    strokes = set(detect_strokes(landmarks, fps, camera_shifts, frame_size=(w, h)))

    track_segments = []
    if ball:
        from .ball import ball_candidates
        from .track import track_rally
        from .strokes import torso_length
        cands = ball_candidates(input_path, shifts=camera_shifts)
        # stroke frames seed the flight windows; clip ends close the first/last
        seeds = sorted({0, n_frames - 1} | strokes)
        # flight filter in px/frame, from a body-scale floor of 2 torso lengths/s
        torso_px = torso_length(landmarks) * max(w, h)
        min_speed_px = 2.0 * torso_px / fps if torso_px == torso_px else 14.0
        track_segments = track_rally(cands, seeds, min_speed=min_speed_px)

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
        if ball and track_segments:
            draw_track(frame, track_segments, i)
        draw_panel(frame, count)
        vw.write(frame)
        if progress and i % 100 == 0:
            progress(i)
        i += 1
    cap.release()
    vw.release()
    return {"frames": i, "strokes": sorted(strokes), "fps": fps,
            "ball_points": sum(len(s["points"]) for s in track_segments)}
