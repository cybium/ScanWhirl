#!/usr/bin/env bash
set -euo pipefail
test "${GITHUB_ACTIONS:-}" = true
test "${RUNNER_ENVIRONMENT:-}" = github-hosted
test "${GITHUB_REPOSITORY:-}" = cybium/ScanWhirl
test "${GITHUB_REF:-}" = refs/heads/review/muse-review-handoff-stable-stages
test "$LEG/$API_LEVEL/$EXPECT_DP_WIDTH/$ATLAS_JOURNEYS" = light/35/411/muse_review_handoff
readonly tools="$GITHUB_WORKSPACE/tools/muse_review_handoff_stable"
readonly work="$MUSE_STABLE_PRODUCT_WORK"
readonly fail="$RUNNER_TEMP/muse-handoff-stable-failure.txt"
export OUT="$RUNNER_TEMP/muse-handoff-stable-raw"
export APK="$MUSE_STABLE_APK"
export PYTHONDONTWRITEBYTECODE=1
test ! -e "$OUT" && test ! -e "$fail"
python3 -B "$tools/stable_checks.py" prepare
export PYTHONPATH="$work/tools/e2e:$work/tools/e2e/journeys"

if ! bash "$work/tools/e2e/atlas.sh" >/dev/null 2>&1; then
  phase=""
  phase_file="$OUT/stable-view-phase.txt"
  if [[ -f "$phase_file" && ! -L "$phase_file" && $(wc -c < "$phase_file") -le 60 ]]; then
    IFS= read -r phase < "$phase_file" || true
  fi
  case "$phase" in
    view_pdf_precondition) category=enabled_view_pdf_precondition_unverified ;;
    checked_view_pdf_input) category=checked_view_pdf_input_unconfirmed ;;
    reader_not_observed) category=checked_view_pdf_reader_not_observed ;;
    reader_observed) category=reader_pixels_or_library_return_unverified ;;
    reader_*) category=reader_checkpoint_unverified ;;
    *) category=native_fixture_or_save_unverified ;;
  esac
  printf '%s\n' "$category" > "$fail"
  exit 42
fi
if ! python3 -B "$tools/stable_checks.py" verify; then
  printf '%s\n' independent_native_artifact_verification_failed > "$fail"
  exit 43
fi
