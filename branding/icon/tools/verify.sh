#!/bin/sh
# SPDX-License-Identifier: Apache-2.0
# Verifies the shipped launcher-icon resources (the ones the app uses), in four checks:
#  1. The background layer (VectorDrawable, through vd2svg.py) is the source background #050407.
#  2. The bitmap foreground (drawable-nodpi/ic_launcher_foreground.png), composited over that
#     background at the 72 dp window (288 px), is compared with icon-512.png resized to 288 px
#     (RMSE limit 0.01). The store icon is the same source at a higher resolution.
#  3. The monochrome layer (VectorDrawable) is compared with the mark mask of the bitmap
#     foreground at 432 px (RMSE limit 0.05). The outline is traced from the source mask and
#     the bitmap is a resampled copy, so their edges differ by about half a pixel; the measured
#     floor is 0.034 (README.md, "Checks").
#  4. The mark and the monochrome outline lie inside the 66 dp safe circle (bitmap_checks.py).
# Needs python3, rsvg-convert (librsvg) and ImageMagick.
# usage: branding/icon/tools/verify.sh   (no arguments; the limits are fixed)
set -eu
if [ "$#" -ne 0 ]; then
  echo "usage: verify.sh (takes no arguments; the limits are fixed)" >&2
  exit 2
fi
export PYTHONDONTWRITEBYTECODE=1
TOOLS=$(cd "$(dirname "$0")" && pwd)
ICON=$TOOLS/..
RES=${RES:-$ICON/../../android/app/src/main/res}
MAX=0.01
MONO_MAX=0.05
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
# compare exits 0 (identical), 1 (differ) or 2 (error: missing/unreadable image);
# only 0 and 1 with an output that is exactly one numeric normalised metric count as a
# measurement.
# The images are compared as copies under fixed names inside $tmp, from $tmp, so no
# caller-controlled path (a directory name with parentheses or newlines) can reach
# compare's text, where its warnings quote the file name and could pose as a metric.
# usage: metric <a.png> <b.png>; sets RAW (compare's text) and FRAC (fraction).
NUM='[0-9]+(\.[0-9]+)?([eE][-+]?[0-9]+)?'
metric() {
  if ! cp -- "$1" "$tmp/cmp-a.png" 2>/dev/null || ! cp -- "$2" "$tmp/cmp-b.png" 2>/dev/null; then
    echo "FAIL: image comparison error: cannot read an input image" >&2
    exit 1
  fi
  status=0
  # compare prints its metric on stderr; -quiet drops libpng/decoder warnings, which
  # compare would otherwise glue onto the metric with no separator.
  RAW=$(cd "$tmp" && magick compare -quiet -metric RMSE cmp-a.png cmp-b.png null: 2>&1) || status=$?
  if [ "$status" -gt 1 ]; then
    echo "FAIL: image comparison error (exit $status): $RAW" >&2
    exit 1
  fi
  # The whole output must be exactly one "<raw> (<fraction>)" record, with nothing but
  # white space before or after it: a number prepended or appended to the real metric
  # (a wrapper, a warning quoting a pair) is no measurement, so refuse instead of
  # choosing a number. Line breaks are flattened first, so two records stay two records.
  flat=$(printf '%s' "$RAW" | tr '\n\r\t' '   ')
  if ! printf '%s' "$flat" | grep -Eq "^ *$NUM \\($NUM\\) *$"; then
    echo "FAIL: expected exactly one numeric metric from compare, nothing else: $RAW" >&2
    exit 1
  fi
  FRAC=$(printf '%s' "$flat" | sed 's/.*(\(.*\)) *$/\1/')
}

# 1. Background layer: the VectorDrawable renders as the solid source background colour.
python3 "$TOOLS/vd2svg.py" "$tmp/bg.svg" 18 18 72 72 "$RES/drawable/ic_launcher_background.xml"
rsvg-convert -w 288 -h 288 "$tmp/bg.svg" -o "$tmp/bg288.png"
# Exact: the raw pixels must equal the solid colour, so any added or changed path shows.
magick "$tmp/bg288.png" -depth 8 rgb:"$tmp/bg.rgb"
magick -size 288x288 xc:'#050407' -depth 8 rgb:"$tmp/solid.rgb"
cmp -s "$tmp/bg.rgb" "$tmp/solid.rgb" \
  || { echo "FAIL: render differs: background layer is not the solid colour #050407" >&2; exit 1; }
echo "Background layer: solid #050407, pixel for pixel"

# 2. Bitmap foreground over the background, at the 72 dp window, against the store icon.
magick -quiet "$RES/drawable-nodpi/ic_launcher_foreground.png" -crop 288x288+72+72 +repage \
  "$tmp/fg288.png" 2>/dev/null \
  || { echo "FAIL: image comparison error: cannot read the foreground PNG" >&2; exit 1; }
magick -quiet "$tmp/bg288.png" "$tmp/fg288.png" -composite "$tmp/out288.png" 2>/dev/null
magick -quiet "$ICON/icon-512.png" -resize 288x288! "$tmp/ref288.png" 2>/dev/null \
  || { echo "FAIL: image comparison error: cannot read the reference icon-512.png" >&2; exit 1; }
cp "$tmp/out288.png" "${VERIFY_OUT:-$tmp/out.png}"
metric "$tmp/out288.png" "$tmp/ref288.png"
frac=$FRAC
echo "Foreground over background vs icon-512.png at 288 px: RMSE $RAW"

# 3. Monochrome outline against the mark mask of the foreground, at 432 px.
python3 "$TOOLS/vd2svg.py" "$tmp/mono.svg" 0 0 108 108 "$RES/drawable/ic_launcher_monochrome.xml"
rsvg-convert -w 432 -h 432 "$tmp/mono.svg" -o "$tmp/mono432.png"
magick "$tmp/mono432.png" -alpha extract "$tmp/mono-a.png"
python3 -I "$TOOLS/bitmap_checks.py" mask "$RES/drawable-nodpi/ic_launcher_foreground.png" "$tmp/mask.pgm" \
  || { echo "FAIL: image comparison error: cannot read the foreground PNG for the mask" >&2; exit 1; }
magick "$tmp/mask.pgm" "$tmp/mask.png"
metric "$tmp/mono-a.png" "$tmp/mask.png"
mfrac=$FRAC
echo "Monochrome outline vs foreground mark at 432 px: RMSE $RAW"

awk -v a="$frac" -v m="$MAX" 'BEGIN { exit !(a <= m) }' \
  || { echo "FAIL: render differs by more than $MAX (foreground over background vs icon-512.png)" >&2; exit 1; }
awk -v b="$mfrac" -v m="$MONO_MAX" 'BEGIN { exit !(b <= m) }' \
  || { echo "FAIL: render differs by more than $MONO_MAX (monochrome outline vs foreground mark)" >&2; exit 1; }
# 4. Safe circle: the mark and the monochrome outline inside 33 dp of the centre.
python3 -I "$TOOLS/bitmap_checks.py" safe "$RES/drawable-nodpi/ic_launcher_foreground.png" \
  "$RES/drawable/ic_launcher_monochrome.xml"

echo "OK (limits: foreground $MAX, monochrome $MONO_MAX, safe circle 33 dp)"
