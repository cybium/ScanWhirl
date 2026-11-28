#!/usr/bin/env python3
"""Decide whether a failed shard run may be retried because a registry throttled a dependency.

A Maven Central 429 is infrastructure, not a test result - but the retry must be phase-gated, or it
could re-run (and overwrite the XML of) a real test failure whose message happens to contain
"Too Many Requests". This script is the single decision point, used by tools/ci/run_shard_tests.sh
and covered by tools/ci/test_retry_decision.py.

It says YES only when ALL of these hold:
  * .ci/no-retry is absent;
  * zero TEST-*.xml exist (no test produced a result, i.e. the build failed before the test task);
  * the log contains Gradle's own failure banner ("FAILURE: Build failed with an exception.");
  * a dependency-resolution line (`Could not resolve` / `Could not GET` / `Could not download`,
    optionally inside Gradle's "> ..." block) has a throttle (`429` / `Too Many Requests`) on that
    line or within the next two lines (Gradle prints the status on a following line).

A test's failure text cannot satisfy this: it never starts a line with "> Could not ...", it arrives
with a TEST-*.xml, and it does not come with Gradle's failure banner.

Usage: python3 tools/ci/retry_decision.py --log tests.log --xml-dir app/build/test-results/testDebugUnitTest
Exit 0 = retry, 1 = do not retry. Prints the reason.
"""
import argparse
import glob
import os
import re
import sys

RESOLUTION = re.compile(r"^\s*>?\s*Could not (?:resolve|GET|download)\b")
THROTTLE = re.compile(r"\b429\b|Too Many Requests", re.I)
GRADLE_BANNER = "FAILURE: Build failed with an exception."


def xml_count(xml_dir):
    return len(glob.glob(os.path.join(xml_dir, "TEST-*.xml"))) if os.path.isdir(xml_dir) else 0


def decide(log_text, results_dir, no_retry):
    """(retry: bool, reason: str)."""
    if no_retry:
        return False, ".ci/no-retry is present"
    ran = xml_count(results_dir)
    if ran:
        return False, "%d test result XML(s) exist - tests already produced results" % ran
    if GRADLE_BANNER not in log_text:
        return False, "no Gradle build-failure banner (the log is not a Gradle resolution failure)"
    lines = log_text.splitlines()
    for i, line in enumerate(lines):
        if not RESOLUTION.search(line):
            continue
        window = " ".join(lines[i:i + 3])
        if THROTTLE.search(window):
            return True, "dependency resolution throttled: " + line.strip()[:160]
    return False, "no dependency-resolution throttle in Gradle's failure"


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--log", default="tests.log")
    ap.add_argument("--xml-dir", default="app/build/test-results/testDebugUnitTest")
    ap.add_argument("--no-retry-flag", default=".ci/no-retry")
    args = ap.parse_args(argv)
    text = open(args.log, encoding="utf-8", errors="replace").read() if os.path.exists(args.log) else ""
    retry, reason = decide(text, args.xml_dir, os.path.exists(args.no_retry_flag))
    print(("RETRY " if retry else "NO-RETRY ") + reason)
    return 0 if retry else 1


if __name__ == "__main__":
    sys.exit(main())
