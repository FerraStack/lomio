#!/usr/bin/env bash
# Fails unless a release APK ships native libraries for arm64-v8a only, holds the engine and
# does not package the OpenCL link stub. Prints the lib/ entries it read.
# usage: check-release-libs.sh <apk>
set -euo pipefail

apk=$1
entries=$(unzip -Z1 "$apk")
libs=$(grep '^lib/' <<< "$entries" | LC_ALL=C sort || true)
printf '%s\n' "$libs"

bad=0
for so in liblomio_jni.so libllama.so; do
  if ! grep -qx "lib/arm64-v8a/$so" <<< "$libs"; then
    echo "::error::Expected lib/arm64-v8a/$so in APK."
    bad=1
  fi
done
if grep -q 'libOpenCL\.so$' <<< "$entries"; then
  echo "::error::OpenCL stub libOpenCL.so must not be packaged in the APK."
  bad=1
fi
# Any other lib/<abi>/ folder lets a device without the engine install the app.
other=$(grep -v '^lib/arm64-v8a/' <<< "$libs" || true)
if [[ -n "$other" ]]; then
  echo "::error::Release APK must hold arm64-v8a native libraries only, also found: $(tr '\n' ' ' <<< "$other")"
  bad=1
fi

[[ "$bad" -eq 0 ]] || exit 1
echo "release native libraries: arm64-v8a only, engine present, no libOpenCL.so"
