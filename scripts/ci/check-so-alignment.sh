#!/usr/bin/env bash
# Fails unless every native library in an APK has all its LOAD segments aligned to 16 KB or more
# (required for 16 KB page devices). A llama.cpp bump can add a library that lacks the flag.
# usage: check-so-alignment.sh <apk>
set -euo pipefail

apk=$1
dir=$(mktemp -d)
trap 'rm -rf "$dir"' EXIT
unzip -q "$apk" 'lib/*.so' -d "$dir" || { echo "::error::can't extract native libraries from $apk"; exit 1; }

count=0
bad=0
while IFS= read -r so; do
  count=$((count + 1))
  aligns=$(readelf -lW "$so" | awk '$1 == "LOAD" { print $NF }')
  if [ -z "$aligns" ]; then
    echo "::error::no LOAD segment read from ${so#"$dir"/}"
    bad=1
  fi
  for align in $aligns; do
    if [ "$((align))" -lt 16384 ]; then
      echo "::error::${so#"$dir"/} has a LOAD segment aligned to $align, less than 16 KB"
      bad=1
      break
    fi
  done
done < <(find "$dir/lib" -name '*.so' | LC_ALL=C sort)

[ "$count" -gt 0 ] || { echo "::error::no native libraries read from $apk"; exit 1; }
[ "$bad" -eq 0 ] || exit 1
echo "16 KB alignment: all $count native libraries OK"
