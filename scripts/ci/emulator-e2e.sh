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

# A dialog that is already up survives the setting above and Back. It covers the screen and keeps the
# keyboard away, so the UI tests would fail minutes later: restart the launcher, or stop here.
LAUNCHER=com.google.android.apps.nexuslauncher

# Prints the focused window and any ANR window on one line; fails when adb does not tell the focus.
# Not the full `dumpsys window`: its "last ANR" section can name a dialog that is already gone.
window_state() {
  local displays windows
  displays=$(timeout 15 adb shell dumpsys window displays) || return 1
  windows=$(timeout 15 adb shell dumpsys window windows) || return 1
  grep -q "mCurrentFocus=" <<<"$displays" || return 1
  {
    grep "mCurrentFocus=" <<<"$displays"
    grep -E "Window #[0-9]+ Window\{.*Application Not Responding" <<<"$windows" || true
  } | tr -d '\r' | sed 's/^ *//' | paste -sd ' ' -
}

# Taps the dialog's "Close app" button, or "Wait", where uiautomator sees it.
tap_anr_button() {
  local xml button x1 y1 x2 y2
  timeout 15 adb shell rm -f /sdcard/anr.xml || return 1
  timeout 30 adb shell uiautomator dump /sdcard/anr.xml >/dev/null || return 1
  xml=$(timeout 15 adb exec-out cat /sdcard/anr.xml | sed 's/>/>\n/g') || return 1
  for button in "Close app" "Wait"; do
    read -r x1 y1 x2 y2 < <(sed -nE \
      "s/.* text=\"$button\".* bounds=\"\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]\".*/\1 \2 \3 \4/p" <<<"$xml") || continue
    echo "ANR dialog: tapping \"$button\""
    timeout 15 adb shell input tap $(((x1 + x2) / 2)) $(((y1 + y2) / 2))
    return
  done
  return 1
}

ensure_no_anr_dialog() { # when (for the log)
  local state deadline
  if ! state=$(window_state); then
    echo "ANR dialog: unknown ($1): dumpsys window did not report the focus"
    return 0
  fi
  if ! grep -q "Application Not Responding" <<<"$state"; then
    echo "ANR dialog: absent ($1) $state"
    return 0
  fi
  echo "ANR dialog: present ($1) $state"
  tap_anr_button || echo "ANR dialog: could not tap Close app or Wait"
  timeout 15 adb shell am force-stop "$LAUNCHER" || true
  timeout 15 adb shell input keyevent KEYCODE_HOME || true
  deadline=$((SECONDS + ${ANR_WAIT_SECONDS:-60}))
  while :; do
    if state=$(window_state) && ! grep -q "Application Not Responding" <<<"$state" \
      && grep -qF "$LAUNCHER/" <<<"$state"; then
      echo "ANR dialog: recovered ($1) $state"
      return 0
    fi
    ((SECONDS < deadline)) || break
    sleep 2
  done
  # An empty state means the last read failed: the dialog is not known to be gone.
  if [ -n "$state" ] && ! grep -q "Application Not Responding" <<<"$state"; then
    echo "ANR dialog: gone ($1), but the launcher did not take the focus; continuing: $state"
    return 0
  fi
  echo "ANR dialog: last window state: ${state:-unreadable}"
  echo "::error::emulator launcher ANR dialog still showing; not a lomio test failure"
  exit 1
}
ensure_no_anr_dialog "after boot"

# Presses Back only when an ANR dialog has focus (Back = "Wait": the other app keeps running).
dismiss_anr() {
  if adb shell dumpsys window 2>/dev/null | grep -E "mCurrentFocus=.*Application Not Responding" > /dev/null; then
    adb shell input keyevent KEYCODE_BACK || true
    sleep 1
  fi
}

# CI's minified smoke (E2E_MINIFIED=1, job minified-smoke): the R8 build with its own application ID, driven
# through the UI by scripts/ci/minified-smoke.py instead of the instrumentation tests below. The same emulator,
# ANR and logcat checks apply. The debug path below is unchanged.
if [ "${E2E_MINIFIED:-0}" = 1 ]; then
  ensure_no_anr_dialog "before the smoke"
  set +e
  python3 -I -B scripts/ci/minified-smoke.py run --apk-dir "${E2E_SMOKE_APK_DIR:?}" --model "$MODEL" --out "$OUT/minified"
  status=$?
  set -e
  # The driver saved the full logcat. A missing, empty or unreadable file must fail the job, not pass it.
  log="$OUT/minified/logcat.txt"
  if [ ! -s "$log" ] || ! grep -qE "Start proc [0-9]+:dev\.lomio\.smoke/" "$log"; then
    echo "::error::$log does not show dev.lomio.smoke starting (missing, empty or unreadable)"
    status=1
  fi
  # A crash of the smoke process, or an ANR of it (with or without an activity name), fails the job.
  if grep -A3 "FATAL EXCEPTION" "$log" | grep -q "Process: dev.lomio.smoke" \
    || grep -qE "ANR in dev\.lomio\.smoke" "$log" \
    || grep -qE "Fatal signal [0-9]+.*\(dev\.lomio\.smoke" "$log"; then
    echo "::error::crash or ANR of dev.lomio.smoke found in logcat"
    status=1
  fi
  exit $status
fi

adb install -r "$APK"
adb install -r "$TEST_APK"

# 1. Launch screenshot (fresh install, no models).
adb shell am start -W -n dev.lomio.debug/dev.lomio.MainActivity
sleep 6
dismiss_anr
adb exec-out screencap -p > "$OUT/emulator_launch.png"
adb shell am force-stop dev.lomio.debug

# 2. End-to-end chat with the real native engine, then the Storage screen on real files.
adb push "$MODEL" /data/local/tmp/e2e-model.gguf
adb shell chmod 644 /data/local/tmp/e2e-model.gguf
adb push "$VISION_MODEL" /data/local/tmp/e2e-vision.gguf
adb push "$VISION_MMPROJ" /data/local/tmp/e2e-vision-mmproj.gguf
adb shell chmod 644 /data/local/tmp/e2e-vision.gguf /data/local/tmp/e2e-vision-mmproj.gguf
ensure_no_anr_dialog "before tests"
set +e
# Every instrumentation test in the test APK: the UI chat flow, a 20-round streaming stress test
# and engine-level checks.
# (ExitNoticeRestartTest kills its own process on purpose: it runs on its own, below.)
adb shell am instrument -w -r -e notClass dev.lomio.ExitNoticeRestartTest \
  dev.lomio.debug.test/androidx.test.runner.AndroidJUnitRunner | tee "$OUT/instrumentation.txt"
set -e

# Every PNG the tests saved, so a new screenshot needs no change here.
for shot in $(adb shell ls /data/local/tmp/e2e/ 2>/dev/null | tr -d '\r' | grep '\.png$' | sed 's/\.png$//'); do
  adb pull "/data/local/tmp/e2e/$shot.png" "$OUT/$shot.png" || echo "missing screenshot: $shot"
done

adb logcat -d > "$OUT/logcat-full.txt" || true
grep -E "lomio|llama\.cpp|AndroidRuntime|DEBUG|libc|FATAL|Fatal signal|TestRunner" "$OUT/logcat-full.txt" > "$OUT/logcat-filtered.txt" || true

status=0
# Only crashes of our process count (the emulator's own system apps crash now and then).
if grep -A3 "FATAL EXCEPTION" "$OUT/logcat-full.txt" | grep -q "Process: dev.lomio.debug" \
  || grep -qE "Fatal signal [0-9]+.*\(dev\.lomio\.debug" "$OUT/logcat-full.txt"; then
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
    dev.lomio.debug.test/androidx.test.runner.AndroidJUnitRunner | tee "$3"
}
# Phase B needs the system's record of phase A's death, which is written a moment after the process is
# gone (and may first say "signaled" before the crash report arrives). Waits until the exit history
# holds a native crash (reason=5) for the pid phase A logged, for at most EXIT_RECORD_TRIES seconds.
wait_for_exit_record() {
  local pid="" i
  for ((i = 0; i < ${EXIT_RECORD_TRIES:-60}; i++)); do
    pid=$(adb logcat -d -s lomio-exit-restart:I | sed -n 's/.*A: dying now (pid \([0-9][0-9]*\)).*/\1/p' | tail -1)
    # In `dumpsys activity exit-info` a record's pid line is followed by its process/reason line.
    if [ -n "$pid" ] && adb shell dumpsys activity exit-info dev.lomio.debug | tr -d '\r' \
      | grep -A1 -E " pid=$pid " | grep -E " reason=5 " >/dev/null; then
      echo "exit of pid $pid recorded as a native crash after ${i}s"
      return 0
    fi
    sleep 1
  done
  echo "::error::no native crash record for phase A (pid '${pid}') after ${EXIT_RECORD_TRIES:-60}s"
  adb shell dumpsys activity exit-info dev.lomio.debug | head -60
  return 1
}
set +e
exit_phase A phaseA_baselineThenDieOfSigabrt "$OUT/exit-restart-A.txt" >/dev/null 2>&1
wait_for_exit_record || status=1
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
