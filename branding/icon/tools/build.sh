#!/bin/sh
# SPDX-License-Identifier: Apache-2.0
# Regenerates the Android launcher-icon resources from the masters in branding/icon/:
#   background, monochrome: SVG -> VectorDrawable (drawable/, through svg2vd.py)
#   foreground: the bitmap ic_launcher_foreground.png is copied to drawable-nodpi/
# The masters are rendered from the operator's source art by render_from_source.sh (see README.md).
# Needs python3. usage (from anywhere): branding/icon/tools/build.sh
set -eu
export PYTHONDONTWRITEBYTECODE=1
TOOLS=$(cd "$(dirname "$0")" && pwd)
ICON=$TOOLS/..
RES=${RES:-$ICON/../../android/app/src/main/res}
for layer in background monochrome; do
  python3 "$TOOLS/svg2vd.py" "$ICON/ic_launcher_$layer.svg" "$RES/drawable/ic_launcher_$layer.xml" \
    "Generated from branding/icon/ic_launcher_$layer.svg by branding/icon/tools/build.sh; edit the SVG, not this file."
done
mkdir -p "$RES/drawable-nodpi"
cp "$ICON/ic_launcher_foreground.png" "$RES/drawable-nodpi/ic_launcher_foreground.png"
