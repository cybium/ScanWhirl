#!/usr/bin/env bash
# GitHub-hosted only. Never touch a desktop emulator or physical device.
set -euo pipefail
test "${GITHUB_ACTIONS:-}" = true
test "${RUNNER_ENVIRONMENT:-}" = github-hosted
test "${GITHUB_REPOSITORY:-}" = cybium/ScanWhirl
test "${GITHUB_REF:-}" = "refs/heads/review/muse-filter-native-${MUSE_FILTER_EXPECTED_SHA:0:7}"
case "$LEG/$ATLAS_JOURNEYS/$API_LEVEL/$EXPECT_DP_WIDTH" in
  light/scan_review/35/411|small24/j34_editor/24/320) ;;
  *) echo 'Unreviewed synthetic supplemental leg'; exit 41 ;;
esac
readonly ptr="$GITHUB_WORKSPACE/tools/muse_filter_proof"
readonly work="$RUNNER_TEMP/muse-filter-product-$LEG"
readonly verified="$RUNNER_TEMP/verified-muse-filter-$LEG"
export OUT="$RUNNER_TEMP/muse-filter-native-raw-$LEG"
export APK="$GITHUB_WORKSPACE/verified-existing-test-apk/app-debug.apk"
export PYTHONDONTWRITEBYTECODE=1
test ! -e "$work" && test ! -e "$OUT" && test ! -e "$verified"
printf '%s  %s\n' "$MUSE_FILTER_APK_SHA256" "$APK" | sha256sum -c -
git worktree add --detach "$work" "$MUSE_FILTER_EXPECTED_SHA"
python3 "$ptr/prepare_overlay.py" "$work"
# Unchanged stock launcher requires one disposable qemu emulator, installs only
# the pinned test APK, and generates the synthetic fixtures inside its own walk.
bash "$work/tools/e2e/atlas.sh"
PYTHONPATH="$work/tools/e2e" python3 "$ptr/verify_evidence.py" "$work" "$OUT" "$verified"
