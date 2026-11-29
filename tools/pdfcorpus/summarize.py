#!/usr/bin/env python3
"""Summarise a pdfcorpus engine run; exit non-zero on a hostile-input failure.

Reads the pinned manifest and the runner's ``corpus-result.tsv`` and writes
``summary.txt`` with counts per class, the 20 slowest files, every crash/OOM/
timeout, every verdict failure and every file whose class differs from the
manifest's expected class.

The exit status is the CI verdict:
  1  a file crashed untyped, ran out of memory, exceeded the 30 s timeout,
     leaked plaintext without its password, exceeded the 256 MiB per-file heap
     budget, or never produced a result at all.
  2  the inputs themselves are malformed (missing/duplicate rows).
"""

from __future__ import annotations

import argparse
import os
import sys
from collections import Counter

MANIFEST_COLUMNS = ["url", "sha256", "size", "licence", "source", "expected", "notes"]
RESULT_COLUMNS = ["index", "source", "file", "expected", "result", "pages", "text",
                  "wall_ms", "peak_heap_mb", "verdict", "detail"]
TIMEOUT_MS = 30_000
HEAP_LIMIT_MB = 256


def die(msg, code=2):
    print("pdfcorpus-summary: " + msg, file=sys.stderr)
    raise SystemExit(code)


def read_tsv(path, columns):
    if not os.path.exists(path):
        die("missing results file: %s" % path, 1)
    with open(path, "r", encoding="utf-8", newline="") as f:
        lines = f.read().splitlines()
    if not lines or lines[0].split("\t") != columns:
        die("%s header must be: %s" % (path, "\\t".join(columns)))
    rows = []
    for n, line in enumerate(lines[1:], start=2):
        if not line.strip():
            continue
        parts = line.split("\t")
        if len(parts) != len(columns):
            die("%s line %d has %d columns" % (path, n, len(parts)))
        rows.append(dict(zip(columns, parts)))
    return rows


def family(result: str) -> str:
    if result.startswith("typed-refusal-"):
        return "typed-refusal"
    return result


def expected_matches(expected: str, result: str, verdict_detail: str) -> bool:
    if expected == result:
        return True
    # any typed refusal satisfies a manifest expectation of a typed refusal
    if expected.startswith("typed-refusal-") and result.startswith("typed-refusal-"):
        return True
    # an encrypted fixture that refuses the empty password, then opens with its
    # published password, is recorded as open with the password check noted.
    if expected == "encrypted-needs-password" and result == "open":
        return "no-password-check=passed" in verdict_detail
    return False


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--manifest", required=True)
    ap.add_argument("--results", required=True)
    ap.add_argument("--out", required=True)
    args = ap.parse_args()

    manifest = read_tsv(args.manifest, MANIFEST_COLUMNS)
    results = read_tsv(args.results, RESULT_COLUMNS)

    by_index = {}
    for row in results:
        key = row["index"]
        if key in by_index:
            die("duplicate result row for index %s" % key)
        by_index[key] = row

    missing = [str(i) for i in range(len(manifest)) if str(i) not in by_index]
    extra = [k for k in by_index if not k.isdigit() or int(k) >= len(manifest)]

    counts = Counter(row["result"] for row in results)
    verdicts = Counter(row["verdict"] for row in results)

    crashes = [r for r in results if r["result"] == "crash"]
    ooms = [r for r in results if r["result"] == "oom"]
    timeouts = [r for r in results if r["result"] == "timeout"
                or (r["wall_ms"].isdigit() and int(r["wall_ms"]) > TIMEOUT_MS)]
    leaks = [r for r in results if "plaintext-leak" in r["detail"]]
    over_heap = [r for r in results if r["peak_heap_mb"].isdigit()
                 and int(r["peak_heap_mb"]) > HEAP_LIMIT_MB]
    failed = [r for r in results if r["verdict"] != "pass"]

    mismatches = []
    for row in results:
        expected = row["expected"]
        if not expected_matches(expected, row["result"], row["detail"]):
            mismatches.append(row)

    slow = sorted([r for r in results if r["wall_ms"].isdigit()],
                  key=lambda r: int(r["wall_ms"]), reverse=True)[:20]

    out = []
    out.append("PDF corpus engine run")
    out.append("manifest rows: %d   result rows: %d   missing: %d   extra: %d"
               % (len(manifest), len(results), len(missing), len(extra)))
    out.append("")
    out.append("Results by class")
    for name, n in sorted(counts.items(), key=lambda kv: (-kv[1], kv[0])):
        out.append("  %-28s %4d" % (name, n))
    out.append("  %-28s %4d" % ("VERDICT pass", verdicts.get("pass", 0)))
    out.append("  %-28s %4d" % ("VERDICT fail", verdicts.get("fail", 0)))
    out.append("")

    # The two headline deltas between the merged engine and the W7b-1 adapter.
    expected_open = [r for r in results if r["expected"] == "open"]
    open_refused = [r for r in expected_open if r["result"].startswith("typed-refusal-")]
    encrypted = [r for r in results if r["expected"] == "encrypted-needs-password"]
    encrypted_opened = [r for r in encrypted if r["result"] == "open"]
    out.append("Expected-open refusals: %d / %d (target < 10)"
               % (len(open_refused), len(expected_open)))
    for r in open_refused:
        out.append("  #%s %-24s %s" % (r["index"], r["result"], r["file"]))
    out.append("Encrypted fixtures opened with published password: %d / %d"
               % (len(encrypted_opened), len(encrypted)))
    heap_row = max(results, key=lambda r: int(r["peak_heap_mb"])
                   if r["peak_heap_mb"].isdigit() else -1)
    out.append("Max per-file heap: %s MiB (%s)"
               % (heap_row["peak_heap_mb"], heap_row["file"]))
    text_refused = [r for r in results if "text-refusal:" in r["detail"]]
    perm_refused = [r for r in text_refused if "not permitted by this PDF" in r["detail"]]
    out.append("Text extraction refused: %d (%d by PDF permission bits)"
               % (len(text_refused), len(perm_refused)))
    for r in text_refused:
        out.append("  #%s %-24s %s :: %s"
                   % (r["index"], r["result"], r["file"], r["detail"].strip()))
    out.append("")
    out.append("20 slowest files")
    out.append("  %-8s %-7s %-24s %s" % ("ms", "heapMB", "result", "file"))
    for r in slow:
        out.append("  %-8s %-7s %-24s %s" % (r["wall_ms"], r["peak_heap_mb"], r["result"], r["file"]))
    out.append("")
    out.append("Crashes (%d)" % len(crashes))
    for r in crashes:
        out.append("  #%s %s :: %s" % (r["index"], r["file"], r["detail"]))
    out.append("OOM (%d)" % len(ooms))
    for r in ooms:
        out.append("  #%s %s :: %s" % (r["index"], r["file"], r["detail"]))
    out.append("Timeouts > %d ms (%d)" % (TIMEOUT_MS, len(timeouts)))
    for r in timeouts:
        out.append("  #%s %s :: %s ms" % (r["index"], r["file"], r["wall_ms"]))
    out.append("Plaintext leak without password (%d)" % len(leaks))
    for r in leaks:
        out.append("  #%s %s :: %s" % (r["index"], r["file"], r["detail"]))
    out.append("Over %d MiB per-file heap (%d)" % (HEAP_LIMIT_MB, len(over_heap)))
    for r in over_heap:
        out.append("  #%s %s :: %s MiB" % (r["index"], r["file"], r["peak_heap_mb"]))
    out.append("Missing results (%d)" % len(missing))
    for key in missing[:40]:
        out.append("  #%s %s" % (key, manifest[int(key)]["url"]))
    out.append("Verdict failures (%d)" % len(failed))
    for r in failed:
        out.append("  #%s %-24s %s :: %s" % (r["index"], r["result"], r["file"], r["detail"]))
    out.append("Expected-class mismatches (%d)" % len(mismatches))
    out.append("  expected family -> actual")
    for r in mismatches:
        out.append("  #%s expected=%-24s actual=%-24s %s"
                   % (r["index"], r["expected"], r["result"], r["file"]))
    out.append("")
    out.append("Encrypted fixtures (%d) — empty password must be refused, published password must open"
               % sum(1 for r in results if r["expected"] == "encrypted-needs-password"))
    for r in results:
        if r["expected"] == "encrypted-needs-password":
            out.append("  #%s %-18s %s :: %s"
                       % (r["index"], r["result"], r["file"], r["detail"].strip()))
    out.append("")

    hard_fail = bool(crashes or ooms or timeouts or leaks or over_heap or missing or failed or extra)
    out.append("RESULT: " + ("FAIL" if hard_fail else "PASS"))
    if hard_fail:
        out.append("fail-closed: %d crash, %d oom, %d timeout, %d leak, %d over-heap, "
                   "%d failed verdict, %d missing, %d extra"
                   % (len(crashes), len(ooms), len(timeouts), len(leaks),
                      len(over_heap), len(failed), len(missing), len(extra)))
    text = "\n".join(out) + "\n"
    with open(args.out, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)
    sys.stdout.write(text)
    return 1 if hard_fail else 0


if __name__ == "__main__":
    sys.exit(main())
