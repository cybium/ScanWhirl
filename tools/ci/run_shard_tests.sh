#!/usr/bin/env bash
# Run ONE shard of :app:testDebugUnitTest with the gate's exact retry semantics.
#
# Used by .github/workflows/gate-sharded.yml and .semaphore/semaphore.yml AFTER
# tools/ci/shard.init.gradle has been passed via --init-script. gate.yml is unchanged and never
# calls this script.
#
# Env: SHARD_TOTAL, SHARD_INDEX (0-based; Semaphore's 1-based SEMAPHORE_JOB_INDEX minus one).
# The retries are the gate's own and nothing more:
#   * Robolectric's "JniConstants: Class not found" native abort -> retry the shard ONCE;
#   * only the known runner-sensitive classes failed -> re-run just those once.
# A real failure is never retried, and .ci/no-retry disables both.
set -uo pipefail

: "${SHARD_TOTAL:?SHARD_TOTAL is required}"
: "${SHARD_INDEX:?SHARD_INDEX is required}"

FILTER=""
if [ -f .ci/test-filter.txt ]; then
  FILTER=$(head -n1 .ci/test-filter.txt | tr -d '\r')
  echo "test filter: $FILTER"
fi
ARGS=()
if [ -n "$FILTER" ]; then
  IFS=',' read -ra PATS <<< "$FILTER"
  for p in "${PATS[@]}"; do
    p="$(echo "$p" | xargs)"
    [ -n "$p" ] && ARGS+=(--tests "$p")
  done
fi

run_tests() {
  ./gradlew :app:testDebugUnitTest -PtestBuild -PtestHeap=4g -PtestForkEvery=200 \
    --init-script tools/ci/shard.init.gradle \
    --continue --no-daemon -q "${ARGS[@]}" 2>&1 | tee -a tests.log
  return ${PIPESTATUS[0]}
}

: > tests.log
run_tests
code=$?

# Robolectric's native graphics runtime sometimes aborts a whole test JVM
# ("JniConstants: Class not found: java/nio/DoubleBuffer", exit 134). That is a test-infrastructure
# crash, not a test result: retry ONCE, and only for that exact signature.
if [ $code -ne 0 ] && [ ! -f .ci/no-retry ] && grep -q "JniConstants: Class not found" tests.log; then
  echo "::warning::Robolectric native runtime abort (DoubleBuffer) - retrying shard ${SHARD_INDEX} once"
  rm -rf app/build/test-results/testDebugUnitTest
  run_tests
  code=$?
fi

# Known runner-sensitive tests (wall-clock budget on a shared runner, a deliberate OOM probe, a
# timing-sensitive export check). If they are the ONLY failing classes, re-run just those classes
# once and keep every other result from the shard run. Any other failure is never retried.
if [ $code -ne 0 ] && [ ! -f .ci/no-retry ]; then
  FLAKY=$(python3 - <<'PY'
import glob, xml.etree.ElementTree as ET
known = {"ScanEnhanceQualityTest", "PageNormalizationTest", "ExportHygieneTest"}
failing = set()
for f in glob.glob("app/build/test-results/testDebugUnitTest/*.xml"):
    r = ET.parse(f).getroot()
    if int(r.get("failures", 0)) + int(r.get("errors", 0)) > 0:
        failing.add(r.get("name"))
short = {n.split(".")[-1] for n in failing}
print(",".join(sorted(failing)) if failing and short <= known else "")
PY
)
  if [ -n "$FLAKY" ]; then
    echo "::warning::only known runner-sensitive tests failed ($FLAKY) - re-running just those once"
    rm -rf /tmp/keep && mkdir -p /tmp/keep && cp -r app/build/test-results/testDebugUnitTest /tmp/keep/
    RARGS=()
    IFS=',' read -ra FL <<< "$FLAKY"
    for c in "${FL[@]}"; do RARGS+=(--tests "$c"); done
    ./gradlew :app:testDebugUnitTest -PtestBuild -PtestHeap=4g \
      --init-script tools/ci/shard.init.gradle \
      --continue --no-daemon -q "${RARGS[@]}" 2>&1 | tee -a tests.log
    code=${PIPESTATUS[0]}
    cp app/build/test-results/testDebugUnitTest/*.xml /tmp/keep/testDebugUnitTest/ 2>/dev/null || true
    rm -rf app/build/test-results/testDebugUnitTest && cp -r /tmp/keep/testDebugUnitTest app/build/test-results/
  fi
fi

if [ ! -f shard-classes.txt ]; then
  echo "::error::shard-classes.txt was not written - shard.init.gradle did not run"
  exit 1
fi
echo "shard ${SHARD_INDEX}/${SHARD_TOTAL} finished with exit ${code}"
exit $code
