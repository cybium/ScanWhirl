#!/usr/bin/env bash
# Only the minted diagnostic test APK and unchanged stock fictional seeds.
set -euo pipefail
test "${GITHUB_ACTIONS:-}" = true
test "${RUNNER_ENVIRONMENT:-}" = github-hosted
test "${GITHUB_REPOSITORY:-}" = cybium/ScanWhirl
test "${GITHUB_REF:-}" = refs/heads/review/muse-review-handoff-reasons-c1cd923
test "$LEG/$API_LEVEL/$EXPECT_DP_WIDTH/$ATLAS_JOURNEYS" = light/35/411/muse_review_handoff_reasons
readonly tools="$GITHUB_WORKSPACE/tools/muse_review_handoff_reasons"
readonly work="$RUNNER_TEMP/muse-review-handoff-reasons-work"
readonly public="$RUNNER_TEMP/muse-review-handoff-reasons-public"
export OUT="$RUNNER_TEMP/muse-review-handoff-reasons-raw"
export APK="$MUSE_REASONS_APK"
export PYTHONDONTWRITEBYTECODE=1

test ! -e "$work" && test ! -e "$OUT" && test ! -e "$public"
git worktree add --detach "$work" "$GITHUB_SHA" >/dev/null 2>&1
python3 -B "$tools/reasons_checks.py" prepare "$work"
export PYTHONPATH="$work/tools/e2e"
# The pinned action still inspects exact raw native pixels in disposable scratch.
# Suppress the private transcript; never archive UI XML/PNG or raw process logs.
outcome=failed
if bash "$work/tools/e2e/atlas.sh" >/dev/null 2>&1; then
  outcome=passed
fi
python3 -B "$tools/reasons_checks.py" collect "$OUT" "$public" "$outcome"
