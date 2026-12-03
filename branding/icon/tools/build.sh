#!/bin/sh
# Rebuilds the Android launcher assets from the Ember Glow SVG sources in branding/icon/:
# converts the three layer SVGs to VectorDrawables, re-renders the 512 px store icon from
# icon.svg (visible 72 dp window) and copies it to the fastlane store listing.
# Needs python3 and rsvg-convert (librsvg).
# usage (from the repo root): branding/icon/tools/build.sh
set -eu
export PYTHONDONTWRITEBYTECODE=1
TOOLS=$(cd "$(dirname "$0")" && pwd)
ICON=$TOOLS/..
RES=${RES:-$ICON/../../android/app/src/main/res}
for layer in background foreground monochrome; do
  python3 "$TOOLS/svg2vd.py" "$ICON/ic_launcher_$layer.svg" "$RES/drawable/ic_launcher_$layer.xml" \
    "Converted from branding/icon/ic_launcher_$layer.svg by branding/icon/tools/build.sh; edit the SVG, not this file."
done
tmp=$(mktemp -d)
# icon.svg is the full 108 dp canvas; the store icon is its 72 dp visible window.
sed 's/width="108" height="108" viewBox="0 0 108 108"/width="512" height="512" viewBox="18 18 72 72"/' \
  "$ICON/icon.svg" > "$tmp/icon-window.svg"
rsvg-convert "$tmp/icon-window.svg" -o "$ICON/icon-512.png"
rm -rf "$tmp"
FASTLANE=${FASTLANE:-$ICON/../../fastlane/metadata/android/en-US/images}
if [ -d "$FASTLANE" ]; then
  cp "$ICON/icon-512.png" "$FASTLANE/icon.png"
fi
