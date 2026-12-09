#!/usr/bin/env python3
"""Render a skeleton + stroke-count overlay video from a tennis clip.

Usage: python scripts/render_overlay.py INPUT.mp4 OUTPUT.mp4 [--ball]
Writes an mp4 (video only) at the source resolution and frame rate.
--ball adds ball-candidate detection and a trajectory trail overlay.
"""
import sys
import os

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from rallylens.overlay import render_overlay_video


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    if len(args) != 2:
        print(__doc__)
        return 1
    src, dst = args
    info = render_overlay_video(src, dst, ball="--ball" in sys.argv,
                                progress=lambda i: print(f"\r{i} frames", end="", flush=True))
    print(f"\n{info['frames']} frames, {len(info['strokes'])} strokes at frames {info['strokes']}, "
          f"{info['ball_points']} ball track points")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
