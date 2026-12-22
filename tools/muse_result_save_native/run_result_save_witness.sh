#!/usr/bin/env bash
# One authorized synthetic native check; no build or device-side data injection.
set -euo pipefail
test "${GITHUB_ACTIONS:-}" = true
test "${RUNNER_ENVIRONMENT:-}" = github-hosted
test "${RUNNER_OS:-}" = Linux
test "${GITHUB_EVENT_NAME:-}" = push
test "${GITHUB_REPOSITORY:-}" = cybium/ScanWhirl
test "${GITHUB_REF:-}" = refs/heads/review/muse-result-finish-save-native
test "${LEG:-}/${API_LEVEL:-}/${ATLAS_JOURNEYS:-}" = light/35/result_save_native
test "${RESULT_SAVE_STOCK:-}" = 51172039608
test "${RESULT_SAVE_PRODUCT_SHA:-}" = ff5a02d5e164e42670c6d6f2e78daac4e59ab125
[[ "${GITHUB_SHA:-}" =~ ^[0-9a-f]{40}$ ]]
[[ "${RESULT_SAVE_APK_SHA256:-}" =~ ^[0-9a-f]{64}$ ]]
[[ "${RESULT_SAVE_APK_BYTES:-}" =~ ^[1-9][0-9]{7}$ ]]
readonly helper="$GITHUB_WORKSPACE/tools/muse_result_save_native"
readonly checkout="$RUNNER_TEMP/result-save-exact"
readonly ready="$RUNNER_TEMP/result-save-verified"
export APK="$RUNNER_TEMP/result-save-official-apk/app-debug.apk"
export OUT="$RUNNER_TEMP/result-save-raw"
export ATLAS_MAX_MINUTES=16
test ! -e "$checkout" && test ! -L "$checkout"
test ! -e "$OUT" && test ! -L "$OUT"
test ! -e "$ready" && test ! -L "$ready"
test ! -e "$RUNNER_TEMP/result-save-private" && test ! -L "$RUNNER_TEMP/result-save-private"
test ! -e "$RUNNER_TEMP/result-save-verified.stage" && test ! -L "$RUNNER_TEMP/result-save-verified.stage"
test -f "$APK" && test ! -L "$APK"
printf '%s  %s\n' "$RESULT_SAVE_APK_SHA256" "$APK" | sha256sum -c -
test "$(wc -c < "$APK")" -eq "$RESULT_SAVE_APK_BYTES"
test "$(git -C "$GITHUB_WORKSPACE" rev-parse HEAD)" = "$GITHUB_SHA"
test "$(git -C "$GITHUB_WORKSPACE" rev-parse HEAD^)" = "$RESULT_SAVE_PRODUCT_SHA"
test -z "$(git -C "$GITHUB_WORKSPACE" status --porcelain)"
mapfile -t devices < <(adb devices | awk 'NR > 1 && NF {print $1 " " $2}')
test "${#devices[@]}" -eq 1
[[ "${devices[0]}" =~ ^(emulator-[0-9]+)\ device$ ]]
export ANDROID_SERIAL="${BASH_REMATCH[1]}"
test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 35
test -z "$(adb shell pm list packages com.scanwhirl.app | tr -d '\r')"
git -C "$GITHUB_WORKSPACE" worktree add --detach "$checkout" "$RESULT_SAVE_PRODUCT_SHA"
python3 -B "$helper/result_save_overlay.py" prepare "$checkout"
bash "$checkout/tools/e2e/atlas.sh"
printf '%s  %s\n' "$RESULT_SAVE_APK_SHA256" "$APK" | sha256sum -c -
test "$(wc -c < "$APK")" -eq "$RESULT_SAVE_APK_BYTES"
python3 -B "$helper/result_save_overlay.py" verify "$OUT" "$ready"
