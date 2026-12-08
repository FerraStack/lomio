#!/usr/bin/env bash
# Temporary (probe branch only): the same model and prompt on the base and head builds, on one
# emulator, configurations interleaved, each measurement in a fresh process.
set -euo pipefail
OUT=perf-out
mkdir -p "$OUT"
adb wait-for-device
adb shell settings put global hide_error_dialogs 1 || true
adb push "$MODEL" /data/local/tmp/e2e-vision.gguf
adb shell chmod 644 /data/local/tmp/e2e-vision.gguf
{
  echo "runner image: ${ImageOS:-?} ${ImageVersion:-?}"
  echo "runner CPU: $(lscpu | sed -n 's/^Model name: *//p'), $(nproc) vCPU, $(free -m | awk '/^Mem:/{print $2}') MiB"
  echo "emulator: API $(adb shell getprop ro.build.version.sdk | tr -d '\r') x86_64, $(adb shell nproc | tr -d '\r') cores, $(adb shell head -1 /proc/meminfo | tr -d '\r')"
  echo "model: $(basename "$MODEL_URL") sha256 $(sha256sum "$MODEL" | cut -c1-16)…"
  echo "context 8192, threads 2, batch 512, runs per configuration $RUNS; bench pp512/tg128 x3; chat prompt greedy, up to 64 tokens"
  echo "base $BASE_SHA, head $GITHUB_SHA (probe commit on top of the PR head)"
} | tee "$OUT/conditions.txt"

configs=("before auto f16" "after auto f16" "after auto q8_0" "after on f16" "after off f16")
installed=""
for run in $(seq 1 "$RUNS"); do
  order=("${configs[@]}")
  # Alternate the direction so slow drift of the runner doesn't favour one end.
  if ((run % 2 == 0)); then
    order=()
    for ((i = ${#configs[@]} - 1; i >= 0; i--)); do order+=("${configs[i]}"); done
  fi
  for cfg in "${order[@]}"; do
    read -r build flash kv <<<"$cfg"
    if [ "$build" != "$installed" ]; then
      adb install -r "apk/app-$build.apk" >/dev/null
      [ -n "$installed" ] || adb install -r apk/test.apk >/dev/null
      installed=$build
    fi
    adb shell am force-stop dev.lomio
    adb logcat -c || true
    adb shell am instrument -w -r -e class dev.lomio.PerfProbeTest -e build "$build" -e run "$run" \
      -e flash "$flash" -e kv "$kv" dev.lomio.test/androidx.test.runner.AndroidJUnitRunner >"$OUT/instrument.txt"
    if ! grep -qE "^OK \(1 test\)" "$OUT/instrument.txt"; then
      cat "$OUT/instrument.txt"
      adb logcat -d | grep -E "lomio|llama|AndroidRuntime|Fatal" | tail -60
      exit 1
    fi
    adb logcat -d -s lomio-perf:I | grep RESULT | sed 's/.*RESULT //' | tr -d '\r' | tee -a "$OUT/results.txt"
  done
done

python3 -I - "$OUT/results.txt" >"$OUT/summary.md" <<'PY'
import statistics, sys
rows = {}
for line in open(sys.argv[1]):
    d = dict(kv.split("=", 1) for kv in line.split())
    rows.setdefault((d["build"], d["flash"], d["kv"]), []).append(d)
def cell(rs, key, scale=1.0):
    v = [float(r[key]) * scale for r in rs]
    return f"{statistics.median(v):.1f} ({min(v):.1f}–{max(v):.1f})"
print("| build | flash attention | cache | runs | chat prompt t/s | chat reply t/s | bench pp t/s | bench tg t/s | peak RSS MiB |")
print("|---|---|---|---|---|---|---|---|---|")
for (build, flash, kv), rs in sorted(rows.items(), key=lambda x: (x[0][0] != "before", x[0][2], x[0][1])):
    print(f"| {'main' if build == 'before' else 'PR'} | {flash} | {kv} | {len(rs)} | {cell(rs,'chatPp')} | {cell(rs,'chatTg')} | {cell(rs,'benchPp')} | {cell(rs,'benchTg')} | {cell(rs,'peakKb',1/1024)} |")
PY
cat "$OUT/summary.md"
cat "$OUT/conditions.txt" "$OUT/summary.md" >>"${GITHUB_STEP_SUMMARY:-/dev/null}"
