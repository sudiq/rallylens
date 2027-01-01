#!/usr/bin/env python3
"""Shot-labelling kit for RallyLens.

Takes a video and a window of it, finds the audible impacts with the same
detector the app uses, puts a body pose on every tenth of a second, and writes:

  * a CSV, one row per impact: time, whether a body was found, the crop box
    around the tracked player, wrist visibility, and how fast the arms were
    moving;
  * contact sheets: tightly cropped, correctly rotated frames either side of
    each impact, numbered so a person can call forehand, backhand, serve or
    unsure against the row in the CSV.

The point is that a human only has to look at the sheets and type a letter per
row. Nothing here decides a shot type: pose cannot see the hands on the
footage we hold, which is why the labels have to come from a person until a
clip is filmed close enough for the wrists to be visible.

Usage:
  python3 labelling_kit.py VIDEO START_S DURATION_S OUT_DIR [--per-sheet 5]

Requires: ffmpeg on PATH, numpy, opencv-python, mediapipe, and the pose model
(pose_landmarker_full.task) either beside this script or in /tmp.
"""
import argparse
import csv
import glob
import os
import subprocess
import sys

import numpy as np

POSE_MODEL_URL = ("https://storage.googleapis.com/mediapipe-models/pose_landmarker/"
                  "pose_landmarker_full/float16/1/pose_landmarker_full.task")

# The app's own settings, so a hit here means the same thing as a hit in RallyLens.
FRAME_MS = 10.0
SAMPLE_RATE = 48000
PRE_EMPHASIS = 0.97
ONSET_ABOVE_RECENT_DB = 12.0
MIN_RISE_DB = 6.0
REFRACTORY_S = 0.25
FPS = 10.0


def extract_audio(video, out_path):
    subprocess.run(["ffmpeg", "-nostdin", "-v", "error", "-y", "-i", video,
                    "-vn", "-ac", "1", "-ar", str(SAMPLE_RATE), "-f", "f32le", out_path],
                   check=True)
    return np.fromfile(out_path, dtype=np.float32)


def envelope(samples):
    hp = samples.copy()
    hp[1:] = samples[1:] - PRE_EMPHASIS * samples[:-1]
    frame = int(SAMPLE_RATE * FRAME_MS / 1000)
    n = len(hp) // frame
    return (hp[:n * frame].astype(np.float64) ** 2).reshape(n, frame).mean(axis=1)


def impacts(power):
    """Frame indices of audible impacts, exactly as StrikeDetector.findStrikes does it."""
    db = 10.0 * np.log10(np.maximum(power, 1e-12))
    recent = max(2, int(round(0.10 * 1000 / FRAME_MS)))
    refractory = max(1, int(round(REFRACTORY_S * 1000 / FRAME_MS)))
    csum = np.concatenate(([0.0], np.cumsum(power)))
    hits, last = [], -10 ** 9
    for i in range(len(db)):
        count = min(i, recent)
        mean_power = (csum[i] - csum[i - count]) / count if count > 0 else power[i]
        recent_db = 10.0 * np.log10(max(mean_power, 1e-12))
        rise = db[i] - db[i - 1] if i > 0 else 0.0
        if (db[i] >= -60.0 and db[i] - recent_db >= ONSET_ABOVE_RECENT_DB
                and rise >= MIN_RISE_DB and i - last >= refractory):
            stop = min(len(db) - 1, i + 3)
            best = i + int(np.argmax(db[i:stop + 1]))
            hits.append(best)
            last = best
    return np.array(hits) * FRAME_MS / 1000.0


def frames(video, start, duration, out_dir):
    os.makedirs(out_dir, exist_ok=True)
    for old in glob.glob(os.path.join(out_dir, "f_*.jpg")):
        os.remove(old)
    subprocess.run(["ffmpeg", "-nostdin", "-v", "error", "-y", "-ss", str(start),
                    "-t", str(duration), "-i", video, "-vf", f"fps={FPS:g}", "-q:v", "3",
                    os.path.join(out_dir, "f_%05d.jpg")], check=True)
    return sorted(glob.glob(os.path.join(out_dir, "f_*.jpg")))


def pose_over(paths, model_path):
    import cv2
    import mediapipe as mp
    from mediapipe.tasks import python as mptasks
    from mediapipe.tasks.python import vision

    base = mptasks.BaseOptions(model_asset_path=model_path)
    options = vision.PoseLandmarkerOptions(base_options=base,
                                           running_mode=vision.RunningMode.IMAGE,
                                           num_poses=3)
    landmarker = vision.PoseLandmarker.create_from_options(options)
    out = []
    try:
        for path in paths:
            img = cv2.imread(path)
            if img is None:
                out.append(None)
                continue
            result = landmarker.detect(mp.Image(image_format=mp.ImageFormat.SRGB,
                                               data=img[:, :, ::-1].copy()))
            best = None
            if result.pose_landmarks:
                def area(p):
                    ys = [q.y for q in p]
                    xs = [q.x for q in p]
                    return (max(ys) - min(ys)) * (max(xs) - min(xs))
                best = max(result.pose_landmarks, key=area)
            out.append([[q.x, q.y, q.visibility] for q in best] if best else None)
    finally:
        landmarker.close()
    return out


def nearest(poses, t, radius=2):
    """Frame index for a time given in seconds from the start of the window."""
    i = int(round(t * FPS))
    for k in range(0, radius + 1):
        for j in (i - k, i + k):
            if 0 <= j < len(poses) and poses[j]:
                return j
    return None


MIN_VISIBILITY = 0.3


def arm_speed(poses, t):
    """Image units per second, or None when the arms are not visible enough to say.

    A missing observation is not the same as a still player, and landmarks with
    near-zero visibility are noise rather than a position.
    """
    a = nearest(poses, t - 0.2)
    b = nearest(poses, t + 0.2)
    if a is None or b is None:
        return None
    pa, pb = poses[a], poses[b]
    for p in (pa, pb):
        for i in (13, 14, 15, 16):
            if p[i][2] < MIN_VISIBILITY:
                return None
    return sum(((pa[i][0] - pb[i][0]) ** 2 + (pa[i][1] - pb[i][1]) ** 2) ** 0.5
               for i in (13, 14, 15, 16)) / 0.4


def crop(img, landmarks, margin=1.9, rotate="none"):
    import cv2
    h, w = img.shape[:2]
    xs = [p[0] * w for p in landmarks]
    ys = [p[1] * h for p in landmarks]
    cx, cy = (min(xs) + max(xs)) / 2, (min(ys) + max(ys)) / 2
    side = max(max(xs) - min(xs), max(ys) - min(ys)) * margin
    a = int(max(0, cx - side / 2))
    b = int(max(0, cy - side / 2))
    c = int(min(w, a + side))
    d = int(min(h, b + side))
    patch = img[b:d, a:c]
    if patch.size == 0:
        return None
    # Turning is a property of the file, not of its shape: a genuinely portrait
    # clip must not be turned just because it is taller than it is wide.
    if rotate == "ccw":
        patch = cv2.rotate(patch, cv2.ROTATE_90_COUNTERCLOCKWISE)
    elif rotate == "cw":
        patch = cv2.rotate(patch, cv2.ROTATE_90_CLOCKWISE)
    return patch


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("video")
    ap.add_argument("start", type=float)
    ap.add_argument("duration", type=float)
    ap.add_argument("out_dir")
    ap.add_argument("--per-sheet", type=int, default=5)
    ap.add_argument("--rotate", choices=("none", "auto", "cw", "ccw"), default="none",
                    help="turn frames before cropping; auto reads the file's rotation tag")
    ap.add_argument("--manual", default=None,
                    help="CSV of extra times to include (events the detector missed), one per line")
    args = ap.parse_args()

    model_path = os.path.join(os.path.dirname(os.path.abspath(__file__)),
                              "pose_landmarker_full.task")
    if not os.path.exists(model_path):
        model_path = "/tmp/pose_full.task"
    if not os.path.exists(model_path):
        print(f"pose model missing: download {POSE_MODEL_URL} to {model_path}", file=sys.stderr)
        return 2

    import cv2

    rotate = args.rotate
    if rotate == "auto":
        try:
            probe = subprocess.run(["ffprobe", "-v", "error", "-select_streams", "v:0",
                                    "-show_entries", "stream_side_data=rotation",
                                    "-of", "csv=p=0", args.video],
                                   capture_output=True, text=True, check=True).stdout
            rotate = "ccw" if "-90" in probe or "270" in probe else "cw" if "90" in probe else "none"
        except Exception:
            rotate = "none"

    os.makedirs(args.out_dir, exist_ok=True)
    wav = os.path.join(args.out_dir, "audio.f32")
    samples = extract_audio(args.video, wav)
    times = [t for t in impacts(envelope(samples)) if args.start <= t <= args.start + args.duration]
    print(f"{len(times)} detected impacts in {args.start:.0f}-{args.start + args.duration:.0f}s")
    # The detector is a hint generator: anything it missed has to be addable by hand.
    if args.manual:
        with open(args.manual) as fh:
            extra = [float(line.strip().split(",")[0]) for line in fh
                     if line.strip() and not line.startswith("t")]
        before = len(times)
        times = sorted(times + [t for t in extra if args.start <= t <= args.start + args.duration])
        print(f"{len(times) - before} manual times added")

    paths = frames(args.video, args.start, args.duration, os.path.join(args.out_dir, "frames"))
    poses = pose_over(paths, model_path)
    found = sum(1 for p in poses if p)
    print(f"pose on {found} of {len(poses)} frames")

    rows = []
    for n, t in enumerate(times, start=1):
        idx = nearest(poses, t - args.start)
        speed = arm_speed(poses, t - args.start)
        row = {"n": n, "t": round(float(t), 2), "pose": "yes" if idx is not None else "no",
               "crop": "", "wrist_vis": "",
               "arm_speed": "" if speed is None else round(speed, 2),
               "label": ""}
        if idx is not None:
            p = poses[idx]
            h, w = cv2.imread(paths[idx]).shape[:2]
            xs = [q[0] * w for q in p]
            ys = [q[1] * h for q in p]
            row["crop"] = f"{int(min(xs))},{int(min(ys))},{int(max(xs))},{int(max(ys))}"
            row["wrist_vis"] = round(min(p[15][2], p[16][2]), 2)
        rows.append(row)

    csv_path = os.path.join(args.out_dir, "impacts.csv")
    with open(csv_path, "w", newline="") as fh:
        writer = csv.DictWriter(fh, fieldnames=list(rows[0].keys()) if rows else
                                ["n", "t", "pose", "crop", "wrist_vis", "arm_speed", "label"])
        writer.writeheader()
        writer.writerows(rows)
    print(f"wrote {csv_path}")
    for r in rows[:5]:
        print(r)

    # Contact sheets: a person labels each row by looking at one strip.
    for sheet in range(0, len(rows), args.per_sheet):
        strips = []
        for r in rows[sheet:sheet + args.per_sheet]:
            cells = []
            for offset in (-0.3, -0.2, -0.1, 0.0, 0.1, 0.2, 0.3):
                # The exact frame for this offset, never the nearest one repeated:
                # two cells showing the same picture at different times is a lie
                # about what the player was doing.
                j = int(round((r["t"] + offset - args.start) * FPS))
                patch = None
                if 0 <= j < len(paths) and poses[j]:
                    patch = crop(cv2.imread(paths[j]), poses[j], rotate=rotate)
                if patch is None:
                    patch = np.zeros((240, 180, 3), np.uint8)
                    cv2.putText(patch, "no frame", (30, 120), cv2.FONT_HERSHEY_SIMPLEX,
                                0.5, (90, 90, 90), 1)
                patch = cv2.resize(patch, (180, 240))
                cv2.putText(patch, f"{offset:+.1f}", (4, 14), cv2.FONT_HERSHEY_SIMPLEX,
                            0.4, (0, 255, 0), 1)
                cells.append(patch)
            strip = np.hstack(cells)
            cv2.putText(strip, f"#{r['n']} t={r['t']:.1f}s vis={r['wrist_vis']} sp={r['arm_speed'] or 'unknown'}",
                        (6, 236), cv2.FONT_HERSHEY_SIMPLEX, 0.5, (0, 255, 255), 2)
            strips.append(strip)
        if strips:
            path = os.path.join(args.out_dir, f"sheet_{sheet // args.per_sheet + 1}.jpg")
            cv2.imwrite(path, np.vstack(strips))
            print(f"wrote {path}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
