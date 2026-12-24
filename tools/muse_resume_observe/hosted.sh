#!/usr/bin/env bash
set -euo pipefail
test "$GITHUB_ACTIONS" = true
test "$RUNNER_ENVIRONMENT" = github-hosted
test "$GITHUB_REPOSITORY" = cybium/ScanWhirl
test "$GITHUB_EVENT_NAME" = push
test "$GITHUB_REF" = refs/heads/review/muse-new-import-resume-stock-e0
lane="$RUNNER_TEMP/new-import-resume"
export APK="$lane/app-debug.apk" OUT="$lane/raw" LEG=light API_LEVEL=35 EXPECT_DP_WIDTH=411
export PYTHONDONTWRITEBYTECODE=1
test "$(stat -c %s "$APK")" = 58982132
printf '%s  %s\n' 63f2c1ad3a788131c7a50589f37ede9e1cde2a17628c5b3decc2c88577834e16 "$APK" | sha256sum -c -
tool="$(find "$ANDROID_SDK_ROOT/build-tools" -name aapt2 -type f | sort -V | tail -1)"
badging="$("$tool" dump badging "$APK")"
grep -q "^package: name='com\.scanwhirl\.app\.test' " <<<"$badging"
grep -qx application-debuggable <<<"$badging"
mapfile -t devices < <(adb devices | awk 'NR>1 && NF {print $1 " " $2}')
test "${#devices[@]}" = 1
[[ "${devices[0]}" =~ ^(emulator-[0-9]+)\ device$ ]]
export ANDROID_SERIAL="${BASH_REMATCH[1]}"
test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 35
test -z "$(adb shell pm list packages com.scanwhirl.app | tr -d '\r')"
test "$(adb install "$APK" | tr -d '\r' | tail -1)" = Success
adb shell settings put system font_scale 1.0
# The exact stock Atlas emulator bootstrap, before app actions or fixtures.
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0
adb shell settings put global hide_error_dialogs 1
adb shell cmd window user-rotation free || true
python3 -B tools/muse_resume_observe/witness.py
