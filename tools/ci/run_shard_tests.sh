#!/usr/bin/env bash
# Run ONE shard of :app:testDebugUnitTest with the gate's exact retry semantics.
#
# Called by .github/workflows/gate.yml (and the benchmark pipelines on sem/**) AFTER the shard
# assignment was loaded through --init-script tools/ci/shard.init.gradle.
#
# Env: SHARD_TOTAL, SHARD_INDEX (0-based; Semaphore's 1-based SEMAPHORE_JOB_INDEX minus one).
# Retries are the gate's own and nothing more:
#   * dependency resolution (`:app:ciResolveTestDeps`, no tests run) is retried up to 3 times with
#     backoff - a Maven 429 belongs there and can never mask a test outcome;
#   * Robolectric's "JniConstants: Class not found" native abort -> retry the shard ONCE;
#   * only the known runner-sensitive classes failed -> re-run just those once.
# The test task itself is never retried for a network error. .ci/no-retry disables the two test
# retries (never the dependency resolution, which runs before any test).
# A TARGETED run (.ci/test-filter.txt) whose shard contains none of the filtered classes is not a
# failure: Gradle says "No tests found for given includes" and this script treats that as an empty
# shard so the targeted run can still report TARGETED PASS/FAIL for the classes it did select.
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

# A header keeps the log useful on a green run (`-q` prints nothing when every test passes) and
# records which shard/filter produced it.
{
  echo "ScanWhirl gate shard ${SHARD_INDEX}/${SHARD_TOTAL}"
  echo "started: $(date -u '+%Y-%m-%dT%H:%M:%SZ')  filter: ${FILTER:-<none>}  commit: $(git rev-parse --short HEAD 2>/dev/null || echo unknown)"
} > tests.log

# 1. Resolve the unit-test runtime classpath as its own step, with backoff. A Maven 429/5xx or a
#    flaky mirror fails here - before any test exists - so retrying it cannot mask a test result.
#    After this step the test task resolves from the local cache.
RESOLVE_LOG=$(mktemp)
resolve_deps() {
  : > "$RESOLVE_LOG"
  ./gradlew :app:ciResolveTestDeps -PtestBuild -PtestHeap=4g \
    --init-script tools/ci/shard.init.gradle \
    --no-daemon -q 2>&1 | tee -a tests.log "$RESOLVE_LOG"
  return ${PIPESTATUS[0]}
}
attempt=0
while ! resolve_deps; do
  attempt=$((attempt + 1))
  if [ "$attempt" -ge 4 ]; then
    echo "::error::dependency resolution failed after 4 attempts (no test ran)"
    rm -f "$RESOLVE_LOG"
    exit 1
  fi
  # Retry only a network/resolution failure; a compile or configuration error is deterministic.
  if ! python3 tools/ci/resolve_retry.py --log "$RESOLVE_LOG"; then
    echo "::error::dependency resolution failed with a non-network error - not retrying"
    rm -f "$RESOLVE_LOG"
    exit 1
  fi
  backoff=$((20 * attempt * attempt))
  echo "::warning::dependency resolution failed (attempt ${attempt}/4) - retrying in ${backoff}s"
  sleep "$backoff"
done
rm -f "$RESOLVE_LOG"
echo "dependency resolution ok" | tee -a tests.log

# 2. The test task. Never retried for a network error: only the two known infrastructure signatures
#    below are retried, exactly as in the unsharded gate.
run_tests
code=$?

# A targeted run may legitimately have none of the filtered classes in this shard.
if [ $code -ne 0 ] && [ -n "$FILTER" ] && grep -q "No tests found for given includes" tests.log; then
  echo "targeted: shard ${SHARD_INDEX}/${SHARD_TOTAL} has none of the filtered classes (empty shard)"
  code=0
fi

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