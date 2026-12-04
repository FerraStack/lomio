#!/bin/sh
# Verification render: rasterises the committed VectorDrawables via tools/vd2svg.py and
# compares them with the approved sources: background + foreground against the 512 px
# reference icon-512.png, and the monochrome layer on its own against
# ic_launcher_monochrome.svg (black on white, same 72 dp window). Fails when either
# comparison is above the threshold, or when a drawable uses a property the renderer
# cannot show (vd2svg.py rejects those). Needs python3, rsvg-convert and ImageMagick.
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
rsvg-convert -b white "$OUT/vd-mono.svg" -o "$OUT/vd-mono-512.png"
# Approved monochrome layer, rendered over the same 72 dp window.
sed 's/width="108" height="108" viewBox="0 0 108 108"/width="512" height="512" viewBox="18 18 72 72"/' \
  "$ICON/ic_launcher_monochrome.svg" > "$OUT/ref-mono.svg"
rsvg-convert -b white "$OUT/ref-mono.svg" -o "$OUT/ref-mono-512.png"

# RMSE as a fraction of full scale (0 = identical) and the count of pixels off by > 2%.
# compare <reference> <render> prints "<rmse> (<fraction>)" / "<count>" on stderr.
check() {
  name=$1; ref=$2; img=$3
  rmse=$(magick compare -metric RMSE "$ref" "$img" "$OUT/diff-$name.png" 2>&1 || true)
  bad=$(magick compare -metric AE -fuzz 2% "$ref" "$img" null: 2>&1 || true)
  echo "$name: RMSE $rmse; pixels off by more than 2%: ${bad%% *} of 262144"
  frac=$(echo "$rmse" | sed 's/.*(\(.*\))/\1/')
  awk -v f="$frac" -v b="${bad%% *}" 'BEGIN { exit !(f < 0.01 && b < 262144 * 0.002) }' || {
    echo "MISMATCH: the $name render differs from the approved source" >&2
    failed=1
  }
}
failed=0
check color "$ICON/icon-512.png" "$OUT/vd-render-512.png"
check monochrome "$OUT/ref-mono-512.png" "$OUT/vd-mono-512.png"
[ "$failed" = 0 ] && echo "OK: VectorDrawable renders match the approved sources"
exit "$failed"
