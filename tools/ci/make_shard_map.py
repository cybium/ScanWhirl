#!/usr/bin/env python3
"""Build tools/ci/shard-map.txt: LPT bin-packing of Test classes from JUnit XML timings.

The map is a *hint*: shard.init.gradle assigns a class to the shard in the map, and only falls
back to a stable hash for classes the map does not mention. A stale map can unbalance a run but
can never move a test twice, because the universe file each job writes is checked by
tools/ci/shard_verdict.py.

Usage:
  # from a downloaded gate artifact (app/build/test-results/testDebugUnitTest)
  python tools/ci/make_shard_map.py --xml shards/app/build/test-results/testDebugUnitTest \
      --shards 4 --output tools/ci/shard-map.txt

  # the timings are from an older commit and tests were added/removed since: reconcile the map
  # with the test sources at HEAD (timed classes that no longer exist are dropped, new *Test
  # classes get the median class time so LPT still spreads them).
  python tools/ci/make_shard_map.py --xml <artifact> --shards 4 \
      --include-from-sources . --output tools/ci/shard-map.txt

--xml accepts directories, files and glob patterns and may be repeated.
"""
import argparse
import glob
import os
import re
import statistics
import sys
import xml.etree.ElementTree as ET

# app/build.gradle.kts excludes these packages from the gate (atlas renders / corpus fixtures),
# so a map must never reserve time for them.
EXCLUDED_PACKAGES = ("com.scanwhirl.app.atlas", "com.scanwhirl.app.corpus")

CLASS_RE = re.compile(
    r"^(?:@[A-Za-z_][\w.]*(?:\([^)]*\))?\s*)*"
    r"(?:(?:public|internal|private|protected|abstract|open|final|data|sealed|enum|annotation"
    r"|inner|value|expect|actual|override|operator|inline|suspend)\s+)*"
    r"(?:class|interface|object)\s+([A-Za-z_]\w*)",
    re.M,
)
PKG_RE = re.compile(r"^\s*package\s+([\w.]+)", re.M)
TESTLIKE_RE = re.compile(r"(Test|Tests|Spec)$")


def java_string_hash(text):
    """java.lang.String.hashCode(), the fallback rule in shard.init.gradle."""
    h = 0
    for ch in text:
        h = (31 * h + ord(ch)) & 0xFFFFFFFF
    if h >= 0x80000000:
        h -= 0x100000000
    return h


def shard_of(fqcn, mapped, total):
    if fqcn in mapped:
        return mapped[fqcn]
    return (java_string_hash(fqcn) & 0x7FFFFFFF) % total


def read_timings(patterns):
    """fqcn -> (seconds, tests). Duplicate suites (a retry copy) keep the larger value."""
    paths = []
    for pat in patterns:
        if os.path.isdir(pat):
            paths += glob.glob(os.path.join(pat, "**", "TEST-*.xml"), recursive=True)
        else:
            paths += glob.glob(pat, recursive=True)
    times, counts, skipped = {}, {}, []
    for path in sorted(set(paths)):
        try:
            root = ET.parse(path).getroot()
        except (ET.ParseError, OSError):
            skipped.append(path)
            continue
        name = (root.get("name") or "").split("$")[0]
        if not name:
            skipped.append(path)
            continue
        if fqcn_excluded(name):
            continue
        seconds = float(root.get("time", 0) or 0)
        tests = int(root.get("tests", 0) or 0)
        times[name] = max(times.get(name, 0.0), seconds)
        counts[name] = max(counts.get(name, 0), tests)
    return times, counts, skipped


def fqcn_excluded(fqcn):
    return any(fqcn == p or fqcn.startswith(p + ".") for p in EXCLUDED_PACKAGES)


def scan_sources(root):
    """Top-level classes declared under app/src/test (git sources, no Gradle needed)."""
    files = (glob.glob(os.path.join(root, "app", "src", "test", "**", "*.kt"), recursive=True)
             + glob.glob(os.path.join(root, "app", "src", "test", "**", "*.java"), recursive=True))
    found = set()
    for path in files:
        try:
            text = open(path, encoding="utf-8-sig", errors="replace").read()
        except OSError:
            continue
        m = PKG_RE.search(text)
        pkg = m.group(1) if m else ""
        for name in CLASS_RE.findall(text):
            fqcn = (pkg + "." + name) if pkg else name
            if not fqcn_excluded(fqcn):
                found.add(fqcn)
    return found


def lpt(items, total):
    """items: list of (fqcn, seconds). Returns (assign dict, bins [seconds], counts [n])."""
    bins = [0.0] * total
    counts = [0] * total
    assign = {}
    for fqcn, seconds in sorted(items, key=lambda kv: (-kv[1], kv[0])):
        i = min(range(total), key=lambda k: (bins[k], k))
        assign[fqcn] = i
        bins[i] += seconds
        counts[i] += 1
    return assign, bins, counts


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--xml", action="append", required=True, metavar="PATH",
                    help="test-results dir, an XML file, or a glob (repeatable)")
    ap.add_argument("--shards", type=int, default=4, help="number of shards (default 4)")
    ap.add_argument("--output", default="tools/ci/shard-map.txt")
    ap.add_argument("--include-from-sources", metavar="REPO_ROOT", default=None,
                    help="drop timings of classes that no longer exist in app/src/test and add new "
                         "*Test classes at the median class time")
    ap.add_argument("--missing-time", type=float, default=None,
                    help="seconds for a class with no timing (default: median class time)")
    ap.add_argument("--estimate", action="store_true",
                    help="print the LPT estimate for 2..8 shards and exit without writing")
    args = ap.parse_args(argv)

    if args.shards < 2:
        ap.error("--shards must be >= 2")

    times, counts, skipped = read_timings(args.xml)
    if not times:
        ap.error("no readable TEST-*.xml under %s" % args.xml)
    for path in skipped[:5]:
        print("warning: unreadable %s" % path, file=sys.stderr)

    universe = None
    added, dropped = [], []
    if args.include_from_sources:
        universe = scan_sources(args.include_from_sources)
        dropped = sorted(set(times) - universe)
        new = sorted(c for c in universe - set(times) if TESTLIKE_RE.search(c.split(".")[-1]))
        default_time = args.missing_time if args.missing_time is not None else statistics.median(times.values())
        for fqcn in new:
            times[fqcn] = default_time
            counts[fqcn] = 0
        added = new
        for fqcn in dropped:
            del times[fqcn]
            counts.pop(fqcn, None)
        print("reconciled with sources: %d timed classes, %d dropped (gone), %d added (new, %.1fs each)"
              % (len(times), len(dropped), len(added), default_time))
        for fqcn in dropped:
            print("  dropped %s" % fqcn)

    total_time = sum(times.values())
    print("classes=%d total test time=%.1f min (%.0f s)" % (len(times), total_time / 60.0, total_time))

    if args.estimate:
        print("%6s %5s %9s %9s %9s" % ("shards", "cls", "max min", "mean min", "imbalance"))
        for n in (2, 3, 4, 5, 6, 8):
            _, bins, cnts = lpt(times.items(), n)
            print("%6d %5d %9.1f %9.1f %8.0f%%"
                  % (n, len(times), max(bins) / 60.0, (total_time / n) / 60.0,
                     100.0 * (max(bins) - total_time / n) / (total_time / n)))
        return 0

    assign, bins, cnts = lpt(times.items(), args.shards)
    for fqcn in sorted(assign):
        if not (0 <= assign[fqcn] < args.shards):
            raise SystemExit("internal error: shard out of range for %s" % fqcn)

    lines = [
        "# ScanWhirl gate shard assignment - generated by tools/ci/make_shard_map.py, do not edit.",
        "# LPT (longest processing time first) over JUnit XML class times; unlisted classes fall",
        "# back to (name.hashCode() & 0x7fffffff) %% %d in tools/ci/shard.init.gradle." % args.shards,
        "# shards=%d classes=%d timed_test_time=%.1f min" % (args.shards, len(assign), total_time / 60.0),
        "# out of scope (excluded by app/build.gradle.kts): %s" % ", ".join(EXCLUDED_PACKAGES),
    ]
    if dropped or added:
        lines.append("# reconciled with app/src/test: %d stale entries dropped, %d new classes added"
                     % (len(dropped), len(added)))
    for fqcn in sorted(assign):
        lines.append("%s\t%d" % (fqcn, assign[fqcn]))

    out_dir = os.path.dirname(args.output)
    if out_dir:
        os.makedirs(out_dir, exist_ok=True)
    with open(args.output, "w", encoding="utf-8", newline="\n") as fh:
        fh.write("\n".join(lines) + "\n")

    print("wrote %s" % args.output)
    print("%6s %6s %8s %9s %8s" % ("shard", "cls", "tests", "time min", "est min"))
    for i in range(args.shards):
        members = [c for c in assign if assign[c] == i]
        print("%6d %6d %8d %9.1f %8.1f"
              % (i, len(members), sum(counts[c] for c in members), bins[i] / 60.0, bins[i] / 60.0))
    print("LPT max=%.1f min min=%.1f min (ideal %.1f min)"
          % (max(bins) / 60.0, min(bins) / 60.0, total_time / args.shards / 60.0))
    if len(assign) != len(set(assign)):
        raise SystemExit("internal error: duplicate class in map")
    return 0


if __name__ == "__main__":
    sys.exit(main())
