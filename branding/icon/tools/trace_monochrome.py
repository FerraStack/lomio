#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Traces the monochrome (themed) layer from the operator's source artwork.

The mark is the set of source pixels whose colour lies at least THRESHOLD away from
the background colour. The glow falls off smoothly and stays below that distance, while
the mark's edges are sharp, so the outline follows the artwork. The star is a hole
because its colour is close to the background, so it drops out of the mask. The mask is
traced with marching squares on the colour distance (sub-pixel crossings), simplified with
Ramer-Douglas-Peucker and written as one even-odd path in 108 dp coordinates. One mask
gives one path, so no shapes overlap and no seams show between them.

The mapping from source pixels to dp is the one render_from_source.sh uses for the
foreground PNG, so the outline and the bitmap line up exactly.

usage: trace_monochrome.py SOURCE.png OUT.svg
Needs python3 and ImageMagick (magick); no third-party packages.
"""
import math
import os
import subprocess
import sys

SOURCE_SIZE = 2048          # the operator's art is 2048 x 2048 px
FG_PX = 432                 # foreground PNG: 432 px for the 108 dp canvas (4 px/dp)
FG_N = 356                  # the artwork is resized to FG_N x FG_N px inside the canvas
FG_OFF = (38, 29)           # its top-left corner on the foreground canvas, in px
BG = (5, 4, 7)              # the source background colour, #050407
THRESHOLD = 126.0           # colour distance from BG: above the glow (max ~116), below the dark facets (~134)
SIMPLIFY_PX = 0.5           # RDP tolerance in source pixels
FILL_MAX = 400              # background pockets below this area (px) are facet seams: filled
SPECK_MIN = 200             # foreground islands below this area (px) are dropped
CLOSE_PX = 4                # closing radius (px) that bridges facet seams open to the glow
TRACE_BOX = (340, 440, 1720, 1720)  # the mark lies inside this box of source pixels
KEYHOLE_PX = (1199.5, 904.3)  # centre of the keyhole disc in source pixels (measured)
KEYHOLE_CUT_PX = 66         # radius inside the disc (the disc itself is about 74 px)
STAR_LEVEL = 200.0          # inside the keyhole, pixels darker than this are the star
CENTRE_DP = (54.0, 54.0)
SAFE_RADIUS_DP = 33.0       # the 66 dp safe circle


def to_dp(u, v):
    """Continuous source coordinates (pixel i spans [i, i+1)) -> 108 dp canvas."""
    scale = FG_N / SOURCE_SIZE
    px_per_dp = FG_PX / 108.0
    return ((FG_OFF[0] + u * scale) / px_per_dp, (FG_OFF[1] + v * scale) / px_per_dp)


def read_rgb(path):
    out = subprocess.run(["magick", path, "-depth", "8", "rgb:-"], check=True, capture_output=True).stdout
    if len(out) != SOURCE_SIZE * SOURCE_SIZE * 3:
        raise SystemExit(f"{path}: expected {SOURCE_SIZE}x{SOURCE_SIZE} RGB, got {len(out)} bytes")
    return out


def distance_field(rgb):
    """Colour distance from BG for every source pixel, row-major, as a flat list."""
    br, bg, bb = BG
    sqrt = math.sqrt
    field = [0.0] * (SOURCE_SIZE * SOURCE_SIZE)
    for i in range(SOURCE_SIZE * SOURCE_SIZE):
        j = 3 * i
        dr = rgb[j] - br
        dg = rgb[j + 1] - bg
        db = rgb[j + 2] - bb
        field[i] = sqrt(dr * dr + dg * dg + db * db)
    return field


# Marching-squares segments per corner pattern. Corners: TL=8, TR=4, BR=2, BL=1 (1 = inside).
# Edges: T top, R right, B bottom, L left. Saddles 5 and 10 are split into two segments.
SEGMENTS = {
    1: [("B", "L")], 2: [("R", "B")], 3: [("L", "R")], 4: [("T", "R")],
    5: [("T", "R"), ("B", "L")], 6: [("T", "B")], 7: [("T", "L")], 8: [("T", "L")],
    9: [("T", "B")], 10: [("T", "L"), ("R", "B")], 11: [("T", "R")], 12: [("L", "R")],
    13: [("R", "B")], 14: [("B", "L")],
}


def cut_star(field, level):
    """Makes the star a hole. Inside the keyhole disc, the star is the dark brown shape; its
    arms are lighter than its core, so it is cut at STAR_LEVEL, not at the mask threshold.
    The keyhole itself is bright (distance about 300) and stays."""
    cx, cy = KEYHOLE_PX
    r2 = KEYHOLE_CUT_PX * KEYHOLE_CUT_PX
    x0, x1 = int(cx - KEYHOLE_CUT_PX), int(cx + KEYHOLE_CUT_PX) + 1
    y0, y1 = int(cy - KEYHOLE_CUT_PX), int(cy + KEYHOLE_CUT_PX) + 1
    for y in range(y0, y1):
        for x in range(x0, x1):
            if (x + 0.5 - cx) ** 2 + (y + 0.5 - cy) ** 2 <= r2:
                i = y * SOURCE_SIZE + x
                if field[i] < STAR_LEVEL:
                    field[i] = level - 1.0


def clean_mask(field, level, box):
    """Removes speckles and fills pinholes in the thresholded mask, in place.

    Dark facet seams inside the mark fall below the threshold and would cut pinholes in
    the outline; enclosed background pockets smaller than FILL_MAX px are filled. Foreground
    islands smaller than SPECK_MIN px are dropped. The opening of the aperture and the star
    are far larger than FILL_MAX, so they stay holes. Background touching the box edge is
    outside the mark and is never filled.
    """
    x0, y0, x1, y1 = box
    W = SOURCE_SIZE
    seen = bytearray(W * W)
    for sy in range(y0, y1):
        for sx in range(x0, x1):
            start = sy * W + sx
            if seen[start]:
                continue
            inside = field[start] >= level
            stack = [start]
            seen[start] = 1
            cells = []
            touches_edge = False
            while stack:
                c = stack.pop()
                cells.append(c)
                cx, cy = c % W, c // W
                if cx == x0 or cx == x1 - 1 or cy == y0 or cy == y1 - 1:
                    touches_edge = True
                for n in ((c - 1) if cx > x0 else -1, (c + 1) if cx < x1 - 1 else -1,
                          (c - W) if cy > y0 else -1, (c + W) if cy < y1 - 1 else -1):
                    if n >= 0 and not seen[n] and ((field[n] >= level) == inside):
                        seen[n] = 1
                        stack.append(n)
            if inside and len(cells) < SPECK_MIN:
                for c in cells:
                    field[c] = level - 1.0
            elif not inside and not touches_edge and len(cells) < FILL_MAX:
                for c in cells:
                    field[c] = level + 1.0


def close_gaps(field, level):
    """Morphological closing of the mask (ImageMagick, disk of CLOSE_PX): fills dark channels
    narrower than about twice that radius that open onto the glow, e.g. facet seams on the ring
    edge. Only pixels below the threshold can change, and they are set just inside it."""
    n = SOURCE_SIZE * SOURCE_SIZE
    binary = bytes(255 if v >= level else 0 for v in field)
    closed = subprocess.run(
        ["magick", "-size", f"{SOURCE_SIZE}x{SOURCE_SIZE}", "-depth", "8", "gray:-",
         "-morphology", "Close", f"Disk:{CLOSE_PX}", "-depth", "8", "gray:-"],
        input=binary, check=True, capture_output=True).stdout
    if len(closed) != n:
        raise SystemExit("morphology output has the wrong size")
    for i in range(n):
        if closed[i] and field[i] < level:
            field[i] = level + 1.0


def trace_loops(field, level, box):
    """Closed contours of field >= level inside box (x0, y0, x1, y1), cells [x0,x1) x [y0,y1)."""
    x0, y0, x1, y1 = box
    W = SOURCE_SIZE
    value = [v - level for v in field]
    coords = {}
    adjacency = {}

    def point(key):
        if key in coords:
            return coords[key]
        kind, x, y = key
        if kind == "h":
            a, b = (x, y), (x + 1, y)
        else:
            a, b = (x, y), (x, y + 1)
        fa = value[a[1] * W + a[0]]
        fb = value[b[1] * W + b[0]]
        t = fa / (fa - fb)
        p = (a[0] + t * (b[0] - a[0]), a[1] + t * (b[1] - a[1]))
        coords[key] = p
        return p

    for y in range(y0, y1):
        for x in range(x0, x1):
            i = y * W + x
            index = ((value[i] >= 0) << 3) | ((value[i + 1] >= 0) << 2) \
                | ((value[i + W + 1] >= 0) << 1) | ((value[i + W] >= 0) << 0)
            if index in (0, 15):
                continue
            edges = {
                "T": ("h", x, y), "B": ("h", x, y + 1),
                "L": ("v", x, y), "R": ("v", x + 1, y),
            }
            for e1, e2 in SEGMENTS[index]:
                k1, k2 = edges[e1], edges[e2]
                point(k1)
                point(k2)
                adjacency.setdefault(k1, []).append(k2)
                adjacency.setdefault(k2, []).append(k1)

    loops = []
    seen = set()
    for start in adjacency:
        if start in seen:
            continue
        loop = []
        prev, cur = None, start
        while True:
            loop.append(coords[cur])
            seen.add(cur)
            nbrs = adjacency[cur]
            nxt = nbrs[0] if nbrs[0] != prev else nbrs[1]
            if nxt == start:
                break
            prev, cur = cur, nxt
        loops.append(loop)
    return loops


def _perp(p, a, b):
    ax, ay = a
    bx, by = b
    px, py = p
    dx, dy = bx - ax, by - ay
    if dx == 0 and dy == 0:
        return math.hypot(px - ax, py - ay)
    return abs(dy * (px - ax) - dx * (py - ay)) / math.hypot(dx, dy)


def rdp(points, eps):
    """Ramer-Douglas-Peucker on an open polyline; keeps both ends."""
    keep = [False] * len(points)
    keep[0] = keep[-1] = True
    stack = [(0, len(points) - 1)]
    while stack:
        a, b = stack.pop()
        best, best_d = -1, 0.0
        for i in range(a + 1, b):
            d = _perp(points[i], points[a], points[b])
            if d > best_d:
                best, best_d = i, d
        if best >= 0 and best_d > eps:
            keep[best] = True
            stack.append((a, best))
            stack.append((best, b))
    return [p for p, k in zip(points, keep) if k]


def simplify_loop(loop, eps):
    """Simplify a closed loop: split it at the point farthest from loop[0]."""
    p0 = loop[0]
    far = max(range(1, len(loop)), key=lambda i: (loop[i][0] - p0[0]) ** 2 + (loop[i][1] - p0[1]) ** 2)
    first = rdp(loop[: far + 1], eps)
    second = rdp(loop[far:] + [p0], eps)
    return first[:-1] + second[:-1]


def path_data(loops):
    parts = []
    for loop in loops:
        pts = [to_dp(u + 0.5, v + 0.5) for (u, v) in loop]  # pixel centres
        parts.append("M " + " L ".join(f"{x:.2f},{y:.2f}" for x, y in pts) + " Z")
    return " ".join(parts)


def main(argv):
    if len(argv) != 3:
        print(__doc__, file=sys.stderr)
        return 2
    source, out = argv[1], argv[2]
    rgb = read_rgb(source)
    field = distance_field(rgb)
    cut_star(field, THRESHOLD)
    clean_mask(field, THRESHOLD, TRACE_BOX)
    close_gaps(field, THRESHOLD)
    loops = trace_loops(field, THRESHOLD, TRACE_BOX)
    loops = [simplify_loop(loop, SIMPLIFY_PX) for loop in loops if len(loop) >= 3]
    d = path_data(loops)
    radius = max(math.hypot(x - CENTRE_DP[0], y - CENTRE_DP[1])
                 for loop in loops for (x, y) in (to_dp(u + 0.5, v + 0.5) for (u, v) in loop))
    if radius > SAFE_RADIUS_DP:
        raise SystemExit(f"monochrome outline reaches {radius:.2f} dp, outside the 66 dp safe circle")
    svg = ('<svg xmlns="http://www.w3.org/2000/svg" width="108" height="108" viewBox="0 0 108 108">'
           '<title>Lomio themed (monochrome) layer</title>'
           f'<path d="{d}" fill="#000000" fill-rule="evenodd"/></svg>\n')
    with open(out, "w", encoding="utf-8") as fh:
        fh.write(svg)
    print(f"loops {len(loops)} points {sum(len(l) for l in loops)} max radius {radius:.2f} dp",
          file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
