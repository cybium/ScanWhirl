#!/usr/bin/env bash
set -euo pipefail
test "${GITHUB_ACTIONS:-}" = true
test "${GITHUB_REPOSITORY:-}" = cybium/ScanWhirl
test "${GITHUB_REF:-}" = refs/heads/review/muse-tool-order-native
test "$TOOL_ORDER_STOCK_RUN" = 51088418215
test "$TOOL_ORDER_PRODUCT_SHA" = a55cd3dc0ce9290144b3d0170d0e577e62dbd7bc
test "$LEG/$API_LEVEL/$ATLAS_JOURNEYS" = light/35/tool_order_native
readonly helper="$GITHUB_WORKSPACE/tools/muse_tool_order_native"
readonly checkout="$RUNNER_TEMP/tool-order-stock"
export APK="$GITHUB_WORKSPACE/tool-order-official-apk/app-debug.apk"
export OUT="$RUNNER_TEMP/tool-order-raw"
export ATLAS_MAX_MINUTES=18
readonly ready="$RUNNER_TEMP/tool-order-verified"
test ! -e "$checkout" && test ! -e "$OUT" && test ! -e "$ready"
printf '%s  %s\n' "$TOOL_ORDER_APK_SHA256" "$APK" | sha256sum -c
git worktree add --detach "$checkout" "$TOOL_ORDER_PRODUCT_SHA"
python3 "$helper/tool_order_overlay.py" prepare "$checkout"
bash "$checkout/tools/e2e/atlas.sh"
printf '%s  %s\n' "$TOOL_ORDER_APK_SHA256" "$APK" | sha256sum -c
python3 "$helper/tool_order_overlay.py" summary "$OUT" "$ready"
