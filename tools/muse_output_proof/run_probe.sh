#!/usr/bin/env bash
# Only stock APK and seeded fixtures on one hosted qemu emulator.
set -euo pipefail
test "${GITHUB_ACTIONS:-}" = true
test "${RUNNER_ENVIRONMENT:-}" = github-hosted
test "${GITHUB_REPOSITORY:-}" = cybium/ScanWhirl
test "${GITHUB_REF:-}" = refs/heads/review/muse-output-actions-08f912d
case "$LEG/$API_LEVEL/$EXPECT_DP_WIDTH/$ATLAS_JOURNEYS" in
  light/35/411/muse_feature_actions|small24/24/320/muse_feature_actions) ;;
  *) echo 'Unexpected synthetic proof profile' >&2; exit 41 ;;
esac
readonly tools="$GITHUB_WORKSPACE/tools/muse_output_proof"
readonly work="$RUNNER_TEMP/muse-output-work-$LEG"
readonly verified="$RUNNER_TEMP/muse-output-verified-$LEG"
readonly diagnostic="$RUNNER_TEMP/muse-output-diagnostic-$LEG"
export OUT="$RUNNER_TEMP/muse-output-raw-$LEG"
export APK="$RUNNER_TEMP/muse-existing-test-apk/app-debug.apk"
export PYTHONDONTWRITEBYTECODE=1

test ! -e "$work" && test ! -e "$OUT" && test ! -e "$verified" && test ! -e "$diagnostic"
python3 -B "$tools/proof_checks.py" apk "$(dirname "$APK")"
git worktree add --detach "$work" "$MUSE_FEATURE_PRODUCT_SHA"
python3 -B "$tools/proof_checks.py" prepare "$work"
export PYTHONPATH="$work/tools/e2e"
if bash "$work/tools/e2e/atlas.sh" && python3 -B "$tools/proof_checks.py" verify "$work" "$OUT" "$verified"; then
  echo 'Exact synthetic UI evidence verified; not release evidence'
else
  python3 -B "$tools/proof_checks.py" diagnostic "$OUT" "$diagnostic" || true
  echo 'Proof failed; any retained captures are diagnostic only' >&2
  exit 42
fi
