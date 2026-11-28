#!/usr/bin/env python3
"""Merge every shard's evidence into one workspace tree, before the verdict, on green AND red.

RenderMatrix / W5d render tests write gate-result/<name>-renders/** at the workspace root of their
shard job; the tests also write JUnit XML and W5e `*-renders` under
app/build/test-results/testDebugUnitTest/. The gate must ship all of it in the `gate-result` artifact
even when the verdict is red (that is exactly when a render or test regression is being investigated),
so this runs as its own `if: always()` step before the verdict.

It never "succeeds quietly": every collision, symlink and merge error is written to the problems file,
and shard_verdict.run() turns each line into a GATE FAIL reason. It exits 0 when the merge ran (the
verdict decides) and 2 only when it cannot write the problems file at all.

Usage: python3 tools/ci/merge_evidence.py --results-dir shards --dest gate-result \
         --problems evidence-problems.txt --shards 4
--shards (or SHARD_TOTAL from the workflow) is required: the shard count comes from the matrix.
"""
import argparse
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import shard_verdict as sv  # noqa: E402


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--results-dir", default="shards")
    ap.add_argument("--dest", default=sv.EVIDENCE_DIR)
    ap.add_argument("--problems", default="evidence-problems.txt")
    ap.add_argument("--test-results", default=sv.MERGED_DIR,
                    help="also merge the shards' test-results tree here (XMLs + *-renders)")
    ap.add_argument("--shards", type=int, default=None,
                    help="number of shards (default: $SHARD_TOTAL); there is no hardcoded count")
    args = ap.parse_args(argv)
    raw = args.shards if args.shards is not None else os.environ.get("SHARD_TOTAL", "")
    try:
        total = int(raw)
    except (TypeError, ValueError):
        total = 0
    if total < 2:
        print("merge_evidence: SHARD_TOTAL/--shards must be the matrix size (>= 2), got %r" % (raw,))
        return 2
    shard_dirs = [sv.shard_dir_for(args.results_dir, i) for i in range(total)]

    problems = []
    count = 0
    xml_count = 0
    try:
        problems, count = sv.merge_evidence(shard_dirs, args.dest)
    except Exception as exc:  # noqa: BLE001 - a merge failure is the verdict's business
        problems.append("evidence merge failed (%s): %s: %s" % (args.dest, type(exc).__name__, exc))
    if args.test_results:
        try:
            xml_count, xml_problems = sv.merge_test_results(args.test_results, shard_dirs)
            problems += xml_problems
        except Exception as exc:  # noqa: BLE001
            problems.append("test-results merge failed (%s): %s: %s"
                            % (args.test_results, type(exc).__name__, exc))

    try:
        with open(args.problems, "w", encoding="utf-8", newline="\n") as fh:
            for problem in problems:
                fh.write(problem + "\n")
    except OSError as exc:
        print("merge_evidence: cannot write %s: %s" % (args.problems, exc))
        return 2

    print("merged %d evidence file(s) and %d XML(s) from %d shard dir(s); %d problem(s)"
          % (count, xml_count, total, len(problems)))
    for problem in problems:
        print("PROBLEM", problem)
    return 0


if __name__ == "__main__":
    sys.exit(main())
