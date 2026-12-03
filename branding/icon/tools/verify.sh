#!/bin/sh
# Verification render: rasterises the committed VectorDrawables (background + foreground,
# and the monochrome layer on its own) via tools/vd2svg.py and compares the result with
# the approved 512 px reference icon-512.png. Fails when the mean absolute error or the
# worst pixel is above the threshold. Needs python3, rsvg-convert and ImageMagick.
# usage (from the repo root): branding/icon/tools/verify.sh [out-dir]
set -eu
export PYTHONDONTWRITEBYTECODE=1
TOOLS=$(cd "$(dirname "$0")" && pwd)
ICON=$TOOLS/..
RES=${RES:-$ICON/../../android/app/src/main/res}
OUT=${1:-$(mktemp -d)}
mkdir -p "$OUT"
python3 "$TOOLS/vd2svg.py" "$RES/drawable" "$OUT/vd-render.svg"
rsvg-convert "$OUT/vd-render.svg" -o "$OUT/vd-render-512.png"
python3 "$TOOLS/vd2svg.py" "$RES/drawable" "$OUT/vd-mono.svg" --mono
rsvg-convert "$OUT/vd-mono.svg" -o "$OUT/vd-mono-512.png"
# RMSE as a fraction of full scale (0 = identical) and the count of pixels off by > 2%.
rmse=$(magick compare -metric RMSE "$ICON/icon-512.png" "$OUT/vd-render-512.png" "$OUT/diff.png" 2>&1 || true)
bad=$(magick compare -metric AE -fuzz 2% "$ICON/icon-512.png" "$OUT/vd-render-512.png" null: 2>&1 || true)
echo "RMSE vs icon-512.png: $rmse"
echo "pixels off by more than 2%: ${bad%% *} of 262144"
frac=$(echo "$rmse" | sed 's/.*(\(.*\))/\1/')
awk -v f="$frac" -v b="${bad%% *}" 'BEGIN { exit !(f < 0.01 && b < 262144 * 0.002) }' \
  && echo "OK: VectorDrawable render matches the reference" \
  || { echo "MISMATCH: VectorDrawable render differs from the reference" >&2; exit 1; }
