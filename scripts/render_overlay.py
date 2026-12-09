#!/usr/bin/env python3
"""Render a skeleton + stroke-count overlay video from a tennis clip.

Usage: python scripts/render_overlay.py INPUT.mp4 OUTPUT.mp4
Writes an mp4 (video only) at the source resolution and frame rate.
"""
import sys
import os

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from rallylens.overlay import render_overlay_video


def main():
    if len(sys.argv) != 3:
        print(__doc__)
        return 1
    src, dst = sys.argv[1], sys.argv[2]
    info = render_overlay_video(src, dst, progress=lambda i: print(f"\r{i} frames", end="", flush=True))
    print(f"\n{info['frames']} frames, {len(info['strokes'])} strokes at frames {info['strokes']}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
