#!/bin/bash
# Runs on a CI emulator: cold-start timing of the previous and new APK, upgrade, UI smoke test.
set -u
P=ir.aqa.livesub
start_times() {
  local t=()
  for i in $(seq 1 9); do
    adb shell am force-stop $P; sleep 2
    t+=($(adb shell am start -W -n $P/.MainActivity | tr -d '\r' | awk '/TotalTime/{print $2}'))
  done
  printf '%s\n' "${t[@]}" | sort -n | sed -n 5p
}
mem() { sleep 3; adb shell dumpsys meminfo $P | awk '/TOTAL PSS:/{print $3} /TOTAL:/{print $2}' | head -1; }
adb install old.apk >/dev/null
start_times >/dev/null
echo "RESULT old start_ms=$(start_times) pss_kb=$(mem) apk=$(stat -c %s old.apk)"
adb uninstall $P >/dev/null; adb install prev.apk >/dev/null
if adb install -r livesub.apk; then echo "RESULT upgrade_from_previous=ok"; else echo "RESULT upgrade_from_previous=failed"; adb uninstall $P; adb install livesub.apk || exit 1; fi
start_times >/dev/null
echo "RESULT new start_ms=$(start_times) pss_kb=$(mem) apk=$(stat -c %s livesub.apk)"
adb logcat -c
# random taps, swipes and rotations must not crash the app
adb shell monkey -p $P --pct-syskeys 0 --pct-appswitch 0 -s 7 --throttle 60 600 >/dev/null
adb shell settings put system accelerometer_rotation 0
adb shell settings put system user_rotation 1; sleep 2; adb shell settings put system user_rotation 0; sleep 2
if adb logcat -d | grep -A12 "FATAL EXCEPTION" | grep -B3 -A9 "$P"; then echo "RESULT crash=yes"; exit 1; fi
echo "RESULT crash=none"
adb shell am force-stop $P; adb shell am start -W -n $P/.MainActivity >/dev/null; sleep 4
adb exec-out screencap -p > screen.png
