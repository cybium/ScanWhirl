#!/usr/bin/env bash
set -euo pipefail
test "$GITHUB_ACTIONS" = true
test "$GITHUB_REPOSITORY" = cybium/ScanWhirl
test "$GITHUB_REF" = refs/heads/review/muse-result-proof-controls-followup
test "$RESULT_PROOF_STOCK_RUN" = 51138071945
test "$RESULT_PROOF_PRODUCT_SHA" = a94d0e4cb0a29371879b84a300470ddba33be4ef
test "$LEG/$API_LEVEL/$ATLAS_JOURNEYS" = light/35/result_proof_native
readonly helper="$GITHUB_WORKSPACE/tools/muse_result_proof_native"
readonly checkout="$RUNNER_TEMP/result-controls-exact"
export APK="$RUNNER_TEMP/result-controls-official-apk/app-debug.apk"
export OUT="$RUNNER_TEMP/result-controls-raw"
export ATLAS_MAX_MINUTES=16
readonly ready="$RUNNER_TEMP/result-controls-verified"
test ! -e "$checkout" && test ! -e "$OUT" && test ! -e "$ready"
printf '%s  %s\n' "$RESULT_PROOF_APK_SHA256" "$APK" | sha256sum -c
test "$(wc -c <"$APK")" -eq "$RESULT_PROOF_APK_BYTES"
git worktree add --detach "$checkout" "$RESULT_PROOF_PRODUCT_SHA"
python3 "$helper/result_proof_overlay.py" prepare "$checkout"
bash "$checkout/tools/e2e/atlas.sh"
printf '%s  %s\n' "$RESULT_PROOF_APK_SHA256" "$APK" | sha256sum -c
python3 "$helper/result_proof_overlay.py" verify "$OUT" "$ready"
