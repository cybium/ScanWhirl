#!/usr/bin/env python3
"""Merge every shard's gate-result/ evidence tree into one, before the verdict, on green AND red.

RenderMatrix / W5d render tests write gate-result/<name>-renders/** at the workspace root of their
shard job. The gate must ship those renders in the `gate-result` artifact even when the verdict is
red (that is exactly when a render regression is being investigated), so this runs as its own
`if: always()` step before the verdict, and writes its collision findings to a file the verdict
reads.

A same-named path with different bytes is a collision: it is reported (and the verdict fails) and
the first copy is kept. Identical bytes are allowed and copied once. A symlinked file or directory
is refused explicitly (the old `cp -a` preserved symlinks; we do not want evidence that is not the
bytes the test wrote).

Usage: python3 tools/ci/merge_evidence.py --results-dir shards --dest gate-result --problems evidence-problems.txt
Exit 0 = merge complete (collisions included, they are the verdict's business); 1 = merge impossible.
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
    ap.add_argument("--shards", type=int, default=None)
    args = ap.parse_args(argv)
    try:
        total = args.shards or int(os.environ.get("SHARD_TOTAL", "4"))
    except ValueError:
        print("merge_evidence: SHARD_TOTAL is not an integer")
        return 1
    shard_dirs = [sv.shard_dir_for(args.results_dir, i) for i in range(total)]
    try:
        problems, count = sv.merge_evidence(shard_dirs, args.dest)
    except OSError as exc:
        print("merge_evidence: cannot write %s: %s" % (args.dest, exc))
        return 1
    with open(args.problems, "w", encoding="utf-8", newline="\n") as fh:
        for problem in problems:
            fh.write(problem + "\n")
    print("merged %d evidence file(s) from %d shard dir(s); %d collision(s)"
          % (count, len(shard_dirs), len(problems)))
    for problem in problems:
        print("COLLISION", problem)
    return 0


if __name__ == "__main__":
    sys.exit(main())
