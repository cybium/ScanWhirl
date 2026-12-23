#!/usr/bin/env bash
# This isolated proof never runs against real/device-connected Android.
set -euo pipefail
test "${GITHUB_ACTIONS:-}" = true
test "${RUNNER_ENVIRONMENT:-}" = github-hosted
test "${GITHUB_REPOSITORY:-}" = cybium/ScanWhirl
test "${GITHUB_EVENT_NAME:-}" = push
test "${GITHUB_REF:-}" = refs/heads/review/muse-passport-atlas-pace-native
lane="$RUNNER_TEMP/passport-native-proof"
here="$GITHUB_WORKSPACE/tools/muse_passport_native"
export APK="$lane/app-debug.apk" OUT="$lane/raw"
readarray -t pins < <(python3 -c 'import json,sys; s=json.load(open(sys.argv[1])); print(s["product"]); print(s["apk_sha256"]); print(s["apk_bytes"])' "$lane/one-stock.json")
test "${#pins[@]}" = 3
export MUSE_FEATURE_PRODUCT_SHA="${pins[0]}" MUSE_FEATURE_APK_SHA256="${pins[1]}"
test "$(stat -c %s "$APK")" = "${pins[2]}"
printf '%s  %s\n' "$MUSE_FEATURE_APK_SHA256" "$APK" | sha256sum -c -
aapt="$(find "$ANDROID_SDK_ROOT/build-tools" -name aapt2 -type f | sort -V | tail -n 1)"
badging="$("$aapt" dump badging "$APK")"
grep -q "^package: name='com.scanwhirl.app.test' " <<< "$badging"
unset badging

mapfile -t devices < <(adb devices | awk 'NR > 1 && NF {print $1 " " $2}')
test "${#devices[@]}" = 1
[[ "${devices[0]}" =~ ^(emulator-[0-9]+)\ device$ ]]
export ANDROID_SERIAL="${BASH_REMATCH[1]}"
test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1
case "${LEG:-}:${API_LEVEL:-}" in
  light:35|hindi:35|small24:24) ;;
  *) echo 'Unsupported profile'; exit 52 ;;
esac
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = "$API_LEVEL"
packages="$(adb shell pm list packages com.scanwhirl.app | tr -d '\r')"
if grep -Eq '^package:com\.scanwhirl\.app(\.test)?$' <<< "$packages"; then
  echo 'Refusing a nonfresh test profile'; exit 49
fi
git worktree add --detach "$lane/product" "$MUSE_FEATURE_PRODUCT_SHA"
installed="$(adb install "$APK" | tr -d '\r')"
test "$(tail -n 1 <<< "$installed")" = Success
adb shell settings put system font_scale 1.0
case "$LEG" in
  hindi) adb shell cmd locale set-app-locales com.scanwhirl.app.test --locales hi-IN ;;
  small24) adb shell wm size 640x1136; adb shell wm density 320 ;;
esac
export MUSE_PASSPORT_PRODUCT_TREE="$lane/product" ATLAS_JOURNEYS=passport_native ATLAS_MAX_MINUTES=18
python3 -B "$here/exercise.py"
