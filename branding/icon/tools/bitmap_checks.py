#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Checks for the bitmap foreground (drawable-nodpi/ic_launcher_foreground.png), used by verify.sh.

mask FG.png OUT.pgm
    Writes the mark mask as an 8-bit grey PGM (432 x 432). A pixel is mark when its colour lies
    away from the background colour #050407 by more than the threshold of trace_monochrome.py
    (the glow stays below it). The edge is a soft ramp across that threshold, so the mask
    matches an anti-aliased outline rather than a hard cut.

safe FG.png MONO.xml
    Exits 1 unless every mark pixel and every vertex of the monochrome outline lies inside
    the 66 dp safe circle (radius 33 dp about the centre of the 108 dp canvas). Prints both
    maxima otherwise.

Needs python3 and ImageMagick (magick); no third-party packages.
"""
import math
import re
import subprocess
import sys

CANVAS_PX = 432          # the foreground PNG: 432 x 432 px for 108 dp (4 px per dp)
PX_PER_DP = 4.0
CENTRE_DP = 54.0
SAFE_RADIUS_DP = 33.0
BG = (5, 4, 7)           # #050407
RAMP_LO, RAMP_HI = 121.0, 131.0   # soft edge around the threshold 126 of trace_monochrome.py


def read_rgba(path):
    size = subprocess.run(["magick", "-quiet", path, "-format", "%w %h", "info:"],
                          check=True, capture_output=True, text=True).stdout.split()
    if size != [str(CANVAS_PX), str(CANVAS_PX)]:
        raise SystemExit(f"FAIL: foreground PNG must be {CANVAS_PX} x {CANVAS_PX} px, got {' x '.join(size)}")
    return subprocess.run(["magick", "-quiet", path, "-depth", "8", "rgba:-"],
                          check=True, capture_output=True).stdout


def coverage(raw):
    """Per-pixel mark coverage in [0, 1], row-major."""
    br, bg, bb = BG
    out = [0.0] * (CANVAS_PX * CANVAS_PX)
    for i in range(CANVAS_PX * CANVAS_PX):
        r, g, b, a = raw[4 * i], raw[4 * i + 1], raw[4 * i + 2], raw[4 * i + 3]
        d = math.sqrt((r - br) ** 2 + (g - bg) ** 2 + (b - bb) ** 2)
        ramp = min(1.0, max(0.0, (d - RAMP_LO) / (RAMP_HI - RAMP_LO)))
        out[i] = ramp * (a / 255.0)
    return out


def write_mask(cov, path):
    body = bytes(int(round(255 * c)) for c in cov)
    with open(path, "wb") as fh:
        fh.write(f"P5\n{CANVAS_PX} {CANVAS_PX}\n255\n".encode("ascii") + body)


def max_mark_radius(cov):
    best = 0.0
    for i, c in enumerate(cov):
        if c >= 0.5:
            x, y = i % CANVAS_PX, i // CANVAS_PX
            px = (x + 0.5) / PX_PER_DP - CENTRE_DP
            py = (y + 0.5) / PX_PER_DP - CENTRE_DP
            best = max(best, math.hypot(px, py))
    return best


def max_outline_radius(xml_path):
    with open(xml_path, encoding="utf-8") as fh:
        text = fh.read()
    best = 0.0
    for data in re.findall(r'android:pathData="([^"]*)"', text):
        for x, y in re.findall(r"(-?\d+(?:\.\d+)?),(-?\d+(?:\.\d+)?)", data):
            best = max(best, math.hypot(float(x) - CENTRE_DP, float(y) - CENTRE_DP))
    if best == 0.0:
        raise SystemExit(f"FAIL: no path coordinates found in {xml_path}")
    return best


def main(argv):
    if len(argv) == 4 and argv[1] == "mask":
        write_mask(coverage(read_rgba(argv[2])), argv[3])
        return 0
    if len(argv) == 4 and argv[1] == "safe":
        mark = max_mark_radius(coverage(read_rgba(argv[2])))
        outline = max_outline_radius(argv[3])
        print(f"safe circle: mark {mark:.2f} dp, monochrome outline {outline:.2f} dp "
              f"(limit {SAFE_RADIUS_DP:g} dp)")
        if mark > SAFE_RADIUS_DP or outline > SAFE_RADIUS_DP:
            print(f"FAIL: outside the 66 dp safe circle (mark {mark:.2f}, outline {outline:.2f})",
                  file=sys.stderr)
            return 1
        return 0
    print(__doc__, file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv))
