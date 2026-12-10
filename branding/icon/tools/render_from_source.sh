#!/bin/sh
# SPDX-License-Identifier: Apache-2.0
# Renders the launcher-icon masters from the operator's source art (2048 x 2048 PNG),
# by cropping and resizing only, so the glow and highlights stay in the bitmaps:
#   ic_launcher_foreground.png  432 x 432 px (4 px per dp on the 108 dp canvas). The source
#                               is resized to 356 px and placed at (38,29); the rest is
#                               transparent, and the background layer shows through.
#   icon-512.png                The 72 dp window (dp 18..90) cropped from the source, 512 px.
#   ic_launcher_monochrome.svg  Vector outline traced from the source mask (trace_monochrome.py).
#   icon.svg                    Background colour plus the foreground PNG, 108 x 108.
# usage: branding/icon/tools/render_from_source.sh SOURCE.png   (the source is not in the repo)
# Needs python3 and ImageMagick (magick).
set -eu
if [ "$#" -ne 1 ]; then
  echo "usage: render_from_source.sh SOURCE.png" >&2
  exit 2
fi
export PYTHONDONTWRITEBYTECODE=1
TOOLS=$(cd "$(dirname "$0")" && pwd)
ICON=$TOOLS/..
SRC=$1
magick -size 432x432 xc:none \( "$SRC" -resize 356x356! \) -geometry +38+29 -composite \
  PNG32:"$ICON/ic_launcher_foreground.png"
magick "$SRC" -crop 1657x1657+196+247 +repage -resize 512x512! PNG24:"$ICON/icon-512.png"
python3 -I "$TOOLS/trace_monochrome.py" "$SRC" "$ICON/ic_launcher_monochrome.svg"
cat > "$ICON/icon.svg" <<'EOF'
<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="108" height="108" viewBox="0 0 108 108"><title>Lomio adaptive icon, composed (operator logo)</title><rect width="108" height="108" fill="#050407"/><image xlink:href="ic_launcher_foreground.png" x="0" y="0" width="108" height="108"/></svg>
EOF
