#!/usr/bin/env bash
# Runs inside reactivecircus/android-emulator-runner. Installs the debug + test APKs, takes a
# launch screenshot, runs every instrumentation test with a tiny GGUF and fails on any crash in
# logcat. Outputs land in ./e2e-out (uploaded as an artifact by CI).
set -euo pipefail

APK=apk/app-debug.apk
TEST_APK=apk/app-debug-androidTest.apk
MODEL=${E2E_MODEL:?path to the tiny GGUF}
VISION_MODEL=${E2E_VISION_MODEL:?path to the vision GGUF}
VISION_MMPROJ=${E2E_VISION_MMPROJ:?path to the vision projector GGUF}
OUT=e2e-out
mkdir -p "$OUT"

adb wait-for-device
adb logcat -c || true
# The busy CI emulator's own apps (e.g. Pixel Launcher) sometimes ANR; don't let their
# "isn't responding" dialogs cover our screenshots. The tests also dismiss one if it still
# shows (E2eShots.capture).
adb shell settings put global hide_error_dialogs 1 || true

# Presses Back only when an ANR dialog has focus (Back = "Wait": the other app keeps running).
dismiss_anr() {
  if adb shell dumpsys window 2>/dev/null | grep -E "mCurrentFocus=.*Application Not Responding" > /dev/null; then
    adb shell input keyevent KEYCODE_BACK || true
    sleep 1
  fi
}

adb install -r "$APK"
adb install -r "$TEST_APK"

# 1. Launch screenshot (fresh install, no models).
adb shell am start -W -n dev.lomio/.MainActivity
sleep 6
dismiss_anr
adb exec-out screencap -p > "$OUT/emulator_launch.png"
adb shell am force-stop dev.lomio

# 2. End-to-end chat with the real native engine, then the Storage screen on real files.
adb push "$MODEL" /data/local/tmp/e2e-model.gguf
adb shell chmod 644 /data/local/tmp/e2e-model.gguf
adb push "$VISION_MODEL" /data/local/tmp/e2e-vision.gguf
adb push "$VISION_MMPROJ" /data/local/tmp/e2e-vision-mmproj.gguf
adb shell chmod 644 /data/local/tmp/e2e-vision.gguf /data/local/tmp/e2e-vision-mmproj.gguf
set +e
# Every instrumentation test in the test APK: the UI chat flow, a 20-round streaming stress test
# and engine-level checks.
# (ExitNoticeRestartTest kills its own process on purpose: it runs on its own, below.)
adb shell am instrument -w -r -e notClass dev.lomio.ExitNoticeRestartTest \
  dev.lomio.test/androidx.test.runner.AndroidJUnitRunner | tee "$OUT/instrumentation.txt"
set -e

# Every PNG the tests saved, so a new screenshot needs no change here.
for shot in $(adb shell ls /data/local/tmp/e2e/ 2>/dev/null | tr -d '\r' | grep '\.png$' | sed 's/\.png$//'); do
  adb pull "/data/local/tmp/e2e/$shot.png" "$OUT/$shot.png" || echo "missing screenshot: $shot"
done

adb logcat -d > "$OUT/logcat-full.txt" || true
grep -E "lomio|llama\.cpp|AndroidRuntime|DEBUG|libc|FATAL|Fatal signal|TestRunner" "$OUT/logcat-full.txt" > "$OUT/logcat-filtered.txt" || true

status=0
# Only crashes of our process count (the emulator's own system apps crash now and then).
if grep -A3 "FATAL EXCEPTION" "$OUT/logcat-full.txt" | grep -q "Process: dev.lomio" \
  || grep -qE "Fatal signal [0-9]+.*\(dev\.lomio" "$OUT/logcat-full.txt"; then
  echo "::error::crash found in logcat"
  grep -nE -A20 "FATAL EXCEPTION|Fatal signal [0-9]+" "$OUT/logcat-full.txt" | head -80
  status=1
fi
# Prompt cache TTFT measurement (PromptCacheTtftTest) into the job summary.
if grep -q "lomio-e2e-cache.*RESULT" "$OUT/logcat-full.txt"; then
  line=$(grep "lomio-e2e-cache.*RESULT" "$OUT/logcat-full.txt" | tail -1 | sed 's/.*RESULT //')
  echo "Prompt cache: $line"
  [ -n "${GITHUB_STEP_SUMMARY:-}" ] && echo "**Prompt cache:** $line" >> "$GITHUB_STEP_SUMMARY"
fi
if ! grep -qE "^OK \([0-9]+ tests?\)" "$OUT/instrumentation.txt"; then
  echo "::error::end-to-end instrumentation test failed"
  status=1
fi

# 3. Exit notices across real process restarts. Phase A records its baseline and then dies of SIGABRT;
# B and C are new processes that read the system's real exit history and the stored state from disk.
# This is after the crash scan above on purpose: phase A's death is a crash of our process.
exit_phase() { # phase letter, test method, output file
  adb shell am instrument -w -r -e class "dev.lomio.ExitNoticeRestartTest#$2" -e exitRestartPhase "$1" \
    dev.lomio.test/androidx.test.runner.AndroidJUnitRunner | tee "$3"
}
set +e
exit_phase A phaseA_baselineThenDieOfSigabrt "$OUT/exit-restart-A.txt" >/dev/null 2>&1
sleep 8 # the system records the exit a moment after the process is gone
exit_phase B phaseB_theNewExitIsShownEvenThoughItsTimeIsBeforeEveryKnownOne "$OUT/exit-restart-B.txt"
exit_phase C phaseC_theSameExitIsNotShownAgainAfterAnotherRestart "$OUT/exit-restart-C.txt"
set -e
for p in B C; do
  if ! grep -qE "^OK \([0-9]+ tests?\)" "$OUT/exit-restart-$p.txt"; then
    echo "::error::exit notice restart phase $p failed"
    adb logcat -d | grep -E "lomio-exit-restart" | tail -40 || true
    status=1
  fi
done
adb logcat -d | grep -E "lomio-exit-restart" > "$OUT/exit-restart-logcat.txt" || true
exit $status
