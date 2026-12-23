#!/usr/bin/env bash
# Read-only single-fixture witness on one hosted emulator.
set -euo pipefail
test "$GITHUB_ACTIONS/$RUNNER_ENVIRONMENT/$RUNNER_OS" = true/github-hosted/Linux
readonly source="$GITHUB_WORKSPACE/tools/muse_document_actions_native"
readonly checkout="$RUNNER_TEMP/document-actions-exact"
export APK="$RUNNER_TEMP/document-actions-official-apk/app-debug.apk"
export OUT="$RUNNER_TEMP/document-actions-raw"
export ATLAS_MAX_MINUTES=13
mapfile -t devices < <(adb devices | awk 'NR>1 && NF {print $1 " " $2}')
test "${#devices[@]}" -eq 1
[[ "${devices[0]}" =~ ^(emulator-[0-9]+)\ device$ ]]
export ANDROID_SERIAL="${BASH_REMATCH[1]}"
test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 35
test -z "$(adb shell pm list packages com.scanwhirl.app | tr -d '\r')"
for dir in "$checkout" "$OUT" "$RUNNER_TEMP/document-actions-verified"; do
  test ! -e "$dir" && test ! -L "$dir"
done
git -C "$GITHUB_WORKSPACE" worktree add --detach "$checkout" "$DOCUMENT_ACTIONS_PRODUCT"
test "$(git -C "$checkout" rev-parse HEAD)" = "$DOCUMENT_ACTIONS_PRODUCT"
test -z "$(git -C "$checkout" status --porcelain)"
test ! -e "$checkout/tools/e2e/journeys/document_actions_native.py"
test ! -L "$checkout/tools/e2e/journeys/document_actions_native.py"
cp -n -- "$source/document_actions_native.py" "$checkout/tools/e2e/journeys/document_actions_native.py"
diff -u <(printf '%s\n' '?? tools/e2e/journeys/document_actions_native.py') <(git -C "$checkout" status --porcelain)
bash "$checkout/tools/e2e/atlas.sh"
printf '%s  %s\n' "$DOCUMENT_ACTIONS_APK_SHA256" "$APK" | sha256sum -c -
test "$(wc -c < "$APK")" -eq "$DOCUMENT_ACTIONS_APK_BYTES"
python3 -B "$source/verify.py"
