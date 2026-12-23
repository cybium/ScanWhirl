#!/usr/bin/env bash
set -euo pipefail
test "${GITHUB_ACTIONS:-}" = true
test "${RUNNER_ENVIRONMENT:-}" = github-hosted
test "${GITHUB_REPOSITORY:-}" = cybium/ScanWhirl
test "${GITHUB_EVENT_NAME:-}" = push
test "${GITHUB_REF:-}" = refs/heads/review/muse-staged-crop-edge
lane="$RUNNER_TEMP/staged-crop-edge-proof"
export APK="$lane/app-debug.apk" OUT="$lane/raw"
readarray -t pins < <(python3 -c 'import json,sys; p=json.load(open(sys.argv[1])); print(p["product"]);print(p["apk_sha256"]);print(p["apk_bytes"])' "$lane/one-stock.json")
test "${#pins[@]}" = 3
test "$(stat -c %s "$APK")" = "${pins[2]}"
printf '%s  %s\n' "${pins[1]}" "$APK" | sha256sum -c -
aapt="$(find "$ANDROID_SDK_ROOT/build-tools" -name aapt2 -type f | sort -V | tail -n 1)"
badging="$("$aapt" dump badging "$APK")"
grep -q "^package: name='com.scanwhirl.app.test' " <<< "$badging"
mapfile -t devices < <(adb devices | awk 'NR > 1 && NF {print $1 " " $2}')
test "${#devices[@]}" = 1
[[ "${devices[0]}" =~ ^(emulator-[0-9]+)\ device$ ]]
export ANDROID_SERIAL="${BASH_REMATCH[1]}"
test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 35
packages="$(adb shell pm list packages com.scanwhirl.app | tr -d '\r')"
if grep -Eq '^package:com\.scanwhirl\.app(\.test)?$' <<< "$packages"; then
  echo 'Refusing a nonfresh test profile'; exit 49
fi
git worktree add --detach "$lane/product" "${pins[0]}"
installed="$(adb install "$APK" | tr -d '\r')"
test "$(tail -n 1 <<< "$installed")" = Success
adb shell settings put system font_scale 1.0
export LEG=light API_LEVEL=35 ATLAS_JOURNEYS=muse_staged_crop_edge ATLAS_MAX_MINUTES=18
python3 -B "$GITHUB_WORKSPACE/tools/muse_staged_crop_edge/witness.py"