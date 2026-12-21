#!/usr/bin/env bash
# Only invoked by the hosted emulator workflow, never against a local device.
set -euo pipefail
export PYTHONDONTWRITEBYTECODE=1
test "${GITHUB_ACTIONS:-}" = true
test "${RUNNER_ENVIRONMENT:-}" = github-hosted
test "${GITHUB_REPOSITORY:-}" = cybium/ScanWhirl
test "${GITHUB_EVENT_NAME:-}" = push
test "${GITHUB_REF:-}" = refs/heads/review/muse-cohort-a-exact-native-v2
ptr="$GITHUB_WORKSPACE/tools/muse_cohort_a_exact"
job="$RUNNER_TEMP/cohort-a-exact"
readarray -t pins < <(python3 -c 'import json,sys; d=json.load(open(sys.argv[1])); print(d["product_sha"]); print(d["apk_sha256"]); print(d["stock_run"]); print(d["wrapper_sha"]); print(d["apk_bytes"])' "$job/appearance-pins.json")
test "${#pins[@]}" = 5
product="${pins[0]}"
digest="${pins[1]}"
stock="${pins[2]}"
test "${pins[3]}" = "$GITHUB_SHA"
[[ "$product" =~ ^[a-f0-9]{40}$ && "$digest" =~ ^[a-f0-9]{64}$ && "$stock" =~ ^[0-9]+$ && "${pins[4]}" =~ ^[0-9]+$ ]]
export APK="$job/app-debug.apk"
test "$(stat -c %s "$APK")" = "${pins[4]}"
printf '%s  %s\n' "$digest" "$APK" | sha256sum -c -
aapt="$(find "$ANDROID_SDK_ROOT/build-tools" -name aapt2 -type f | sort -V | tail -n 1)"
did="$("$aapt" dump badging "$APK")"
grep -q "^package: name='com.scanwhirl.app.test' " <<< "$did"
unset did

# Unlike filtering only emulators, this also refuses a stray attached or offline device.
mapfile -t devices < <(adb devices | awk 'NR > 1 && NF {print $1 " " $2}')
test "${#devices[@]}" = 1
[[ "${devices[0]}" =~ ^(emulator-[0-9]+)\ device$ ]]
export ANDROID_SERIAL="${BASH_REMATCH[1]}"
test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = "$API_LEVEL"
pkgs="$(adb shell pm list packages com.scanwhirl.app | tr -d '\r')"
if grep -Eq '^package:com\.scanwhirl\.app(\.test)?$' <<< "$pkgs"; then
  echo 'Refuse preexisting app on disposable profile'; exit 49
fi

case "$LEG/$API_LEVEL" in
  light/35)
    work="$job/appearance-product"
    git worktree add --detach "$work" "$product"
    # No public camera, network account, direct DB import or APK replacement. Only this test APK.
    # ADB prints its installation mode before the terminal package-manager result.
    if ! installed="$(adb install -r "$APK" | tr -d '\r')"; then
      echo 'Exact test APK install command failed'; exit 51
    fi
    if [[ "$(tail -n 1 <<< "$installed")" != Success ]]; then
      echo 'Test APK install did not end in an exact Success line'; exit 51
    fi
    echo 'Test APK installed; checking the installed base bytes next'
    adb shell settings put system font_scale 1.0
    python3 -B "$ptr/seed_appearance.py"
    python3 -B "$ptr/appearance_library_probe.py" --apk "$APK" \
      --pins "$job/appearance-pins.json" --reports "$RUNNER_TEMP/cohort-a-stock-$stock" \
      --source "$work" --output "$job/native-raw"
    ;;
  small24/24)
    work="$RUNNER_TEMP/muse-cohort-a-result-product"
    git worktree add --detach "$work" "$product"
    export EXPECT_DP_WIDTH=320 ATLAS_JOURNEYS=w5b_results ATLAS_SCOPE=full ATLAS_MAX_MINUTES=18
    export MUSE_COHORT_PRODUCT="$product" MUSE_COHORT_APK_SHA256="$digest"
    export LEG_SETUP='adb shell wm size 640x1136; adb shell wm density 320'
    export OUT="$job/native-raw"
    python3 -B "$job/result-adapter/prepare_result_overlay.py" "$work"
    # This is the actual exact product's stock 7fd3cbe-style install path. Its PNGs may
    # be 768x1280 while WM hierarchy is 640x1136; check bounds in XML, not raw samples.
    bash "$work/tools/e2e/atlas.sh" >"$job/atlas-internal.log" 2>&1
    ;;
  *) echo 'Unknown hosted cohort scope'; exit 50 ;;
esac
python3 -B "$ptr/verify_native.py"
