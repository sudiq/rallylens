#!/usr/bin/env python3
"""Player tracks from a downscaled grey frame series.

The motion cutter (VisualCut) cannot tell a rally from a walk-back: it counts
changed blocks. This pass looks for people instead. It keeps a background
model, pulls out blobs, associates them into tracks that have to survive
several frames, and only then reports where players are.

Nothing here decides a cut. It produces tracks and two cues (a serve start and
a walk-back reset) that a later stage can combine with the motion signal.

Usage:
  python3 scripts/player_tracks.py --selftest
  python3 scripts/player_tracks.py --raw FRAMES.raw --fps 2 --json OUT.json

The raw file is 8-bit grey frames, width*height bytes each, row major.
"""
import argparse
import json
import sys

import numpy as np
from scipy import ndimage


class Config:
    def __init__(self, width=160, height=90, fps=2.0):
        self.width = width
        self.height = height
        self.fps = fps
        self.threshold = 10          # grey levels above background to count as foreground
        self.min_area = 8            # smaller than this is noise at this scale
        self.max_area = 2500         # bigger than this is a person filling the frame or a cut
        self.alpha = 0.03            # background learning rate
        self.min_track_frames = 3    # a blob must survive this many frames to be a player
        self.max_step_px = 8         # how far a player can move between frames
        self.scene_change_fraction = 0.4  # one blob covering this much of the frame is a cut


def blobs(frame, background, cfg, mask=None):
    """Foreground blobs for one frame, biggest first."""
    shift = float(np.median(frame - background))
    raw = np.abs((frame - shift) - background) > cfg.threshold
    if raw.mean() > cfg.scene_change_fraction:
        return [], True
    fg = ndimage.binary_opening(raw, np.ones((2, 2)))
    if mask is not None:
        fg = fg & mask
    lab, k = ndimage.label(fg)
    out = []
    if not k:
        return out, False
    sizes = ndimage.sum(fg, lab, range(1, k + 1))
    slices = ndimage.find_objects(lab)
    cut = False
    for sl, size in zip(slices, sizes):
        if size > cfg.scene_change_fraction * cfg.width * cfg.height:
            cut = True
            continue
        if size < cfg.min_area or size > cfg.max_area:
            continue
        y0, y1 = sl[0].start, sl[0].stop
        x0, x1 = sl[1].start, sl[1].stop
        out.append({"x0": int(x0), "x1": int(x1), "y0": int(y0), "y1": int(y1),
                    "area": int(size), "cx": (x0 + x1) / 2.0, "cy": (y0 + y1) / 2.0})
    out.sort(key=lambda b: -b["area"])
    return out, cut


class Track:
    _next_id = 1

    def __init__(self, blob, frame_index):
        self.id = Track._next_id
        Track._next_id += 1
        self.cx = blob["cx"]
        self.cy = blob["cy"]
        self.age = 1
        self.misses = 0
        self.first_frame = frame_index
        self.last_frame = frame_index
        self.boxes = [(blob["x0"], blob["y0"], blob["x1"], blob["y1"])]

    def update(self, blob, frame_index):
        self.cx = blob["cx"]
        self.cy = blob["cy"]
        self.age += 1
        self.misses = 0
        self.last_frame = frame_index
        self.boxes.append((blob["x0"], blob["y0"], blob["x1"], blob["y1"]))

    def to_dict(self):
        return {"id": self.id, "age": self.age, "first": self.first_frame,
                "last": self.last_frame, "cx": round(self.cx, 1), "cy": round(self.cy, 1)}


def track_series(frames, cfg, mask=None):
    """Blobs and persistent tracks for a whole frame series."""
    # A median over the whole clip is the court itself: players move, so they do
    # not survive the median. A window taken from the start would keep a player
    # who happens to stand still in those frames.
    step = max(1, len(frames) // 300)
    background = np.median(frames[::step], axis=0)
    live = []
    per_frame = []
    for i, frame in enumerate(frames):
        found, cut = blobs(frame, background, cfg, mask)
        if cut:
            background = frame.copy()
            live = []
            per_frame.append({"frame": i, "cut": True, "tracks": []})
            continue
        used = set()
        for tr in live:
            best, best_d = None, cfg.max_step_px
            for j, b in enumerate(found):
                if j in used:
                    continue
                d = ((b["cx"] - tr.cx) ** 2 + (b["cy"] - tr.cy) ** 2) ** 0.5
                if d < best_d:
                    best, best_d = j, d
            if best is None:
                tr.misses += 1
            else:
                used.add(best)
                tr.update(found[best], i)
        for j, b in enumerate(found):
            if j not in used:
                live.append(Track(b, i))
        live = [t for t in live if t.misses <= cfg.min_track_frames]
        confirmed = [t for t in live if t.age >= cfg.min_track_frames and t.misses == 0]
        per_frame.append({"frame": i, "cut": False,
                          "tracks": [t.to_dict() for t in confirmed]})
        # Only quiet pixels learn. A player standing still must not melt into the
        # background, or the tracker loses exactly the resting players the cues need.
        quiet = np.abs(frame - background) <= cfg.threshold
        background = np.where(quiet,
                              background * (1 - cfg.alpha) + frame * cfg.alpha,
                              background)
    return per_frame


def activity_mask(frames, cfg, keep_fraction=0.85):
    """A court mask: the region where tracked blobs actually spend their time."""
    per_frame = track_series(frames, cfg)
    counts = np.zeros((cfg.height, cfg.width), dtype=np.float64)
    for fr in per_frame:
        for t in fr["tracks"]:
            x, y = int(t["cx"]), int(t["cy"])
            counts[max(0, y - 4):y + 5, max(0, x - 4):x + 5] += 1
    if counts.sum() == 0:
        return np.ones((cfg.height, cfg.width), dtype=bool)
    flat = np.sort(counts.ravel())[::-1]
    total = flat.sum()
    cum = np.cumsum(flat)
    idx = int(np.searchsorted(cum, keep_fraction * total))
    cutoff = flat[min(idx, len(flat) - 1)]
    mask = counts >= max(cutoff, 1e-9)
    return ndimage.binary_dilation(mask, np.ones((3, 3)))


def player_state(per_frame, cfg):
    """How many confirmed players are on court, per frame."""
    return [{"frame": fr["frame"], "t": round(fr["frame"] / cfg.fps, 2),
             "players": len(fr["tracks"]), "cut": fr["cut"]}
            for fr in per_frame]


def cues(per_frame, cfg):
    """Serve starts and walk-back resets from the player count.

    A point needs two players; the gaps where the count drops are the resets.
    This is deliberately simple and meant to be combined with the motion signal,
    not used alone.
    """
    states = player_state(per_frame, cfg)
    starts, ends = [], []
    active = False
    quiet_run = 0
    for s in states:
        if s["players"] >= 2:
            quiet_run = 0
            if not active:
                starts.append(s["frame"] / cfg.fps)
                active = True
        else:
            quiet_run += 1
            if active and quiet_run >= max(2, int(cfg.fps)):
                ends.append(s["frame"] / cfg.fps)
                active = False
    if active and states:
        ends.append(states[-1]["frame"] / cfg.fps)
    spans = []
    for s, e in zip(starts, ends):
        if e > s:
            spans.append({"start_s": round(s, 2), "end_s": round(e, 2)})
    return spans


def selftest():
    """Two players moving, one flash, one cut. Checks the pass finds what it should."""
    cfg = Config(width=64, height=36, fps=2.0)
    n = 60
    rng = np.random.RandomState(7)
    base = 100 + rng.randint(-3, 3, size=(cfg.height, cfg.width)).astype(np.float32)
    frames = []
    for i in range(n):
        f = base.copy()
        ax = 8 + i // 3
        bx = 46 - i // 4
        f[20:30, ax:ax + 4] = 200        # player A
        f[14:26, bx:bx + 3] = 200        # player B
        if i == 25:
            f[2:6, 2:6] = 230            # a one-frame flash: must not become a player
        if i == 40:
            noise = np.random.RandomState(99).randint(40, 90, size=(cfg.height, cfg.width))
            f = noise.astype(np.float32)  # a cut to a different scene: tracks must drop
        frames.append(f)
    frames = np.array(frames)
    per_frame = track_series(frames, cfg)
    counts = [len(fr["tracks"]) for fr in per_frame if not fr["cut"]]
    ok_players = counts.count(2) >= 30
    flash_frame = per_frame[26]
    flash_ids = [t["id"] for t in flash_frame["tracks"]]
    ok_flash = len(flash_ids) == 2          # the flash is not confirmed as a third player
    ok_cut = per_frame[40]["cut"] is True
    spans = cues(per_frame, cfg)
    ok_spans = len(spans) >= 1
    print("frames with exactly two players:", counts.count(2), "of", len(counts))
    print("flash rejected:", ok_flash, "cut detected:", ok_cut, "spans:", len(spans))
    assert ok_players, "two players were not tracked"
    assert ok_flash, "the one-frame flash became a player"
    assert ok_cut, "the cut was not detected"
    assert ok_spans, "no spans produced"
    print("selftest ok")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--selftest", action="store_true")
    ap.add_argument("--raw")
    ap.add_argument("--fps", type=float, default=2.0)
    ap.add_argument("--width", type=int, default=160)
    ap.add_argument("--height", type=int, default=90)
    ap.add_argument("--json")
    args = ap.parse_args()
    if args.selftest:
        selftest()
        return
    if not args.raw:
        ap.error("--raw or --selftest")
    cfg = Config(args.width, args.height, args.fps)
    data = np.fromfile(args.raw, dtype=np.uint8)
    n = data.size // (cfg.width * cfg.height)
    frames = data[:n * cfg.width * cfg.height].reshape(n, cfg.height, cfg.width).astype(np.float32)
    per_frame = track_series(frames, cfg)
    states = player_state(per_frame, cfg)
    durations = []
    for fr in per_frame:
        for t in fr["tracks"]:
            durations.append(round((t["last"] - t["first"] + 1) / cfg.fps, 2))
    out = {"frames": n, "fps": cfg.fps, "config": cfg.__dict__,
           "states": states,
           "track_durations_s": sorted(durations, reverse=True)[:50],
           "spans": cues(per_frame, cfg)}
    text = json.dumps(out)
    if args.json:
        open(args.json, "w").write(text)
    print("frames", n, "spans", len(out["spans"]),
          "frames with two players", sum(1 for s in out["states"] if s["players"] >= 2))


if __name__ == "__main__":
    main()
