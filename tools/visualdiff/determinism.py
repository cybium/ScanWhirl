#!/usr/bin/env python3
"""Determinism check for Robolectric renders published by the gate.

Compares two render trees (typically two gate runs of the same commit) and
classifies each pair as:

  byte-identical   same file bytes (sha256)
  pixel-identical  different bytes, identical decoded pixels (PNG metadata only)
  aa-only          pixels differ but only by small antialiasing deltas that
                   vdiff's threshold + minimum cluster absorb
  different        a real visual difference (outside the noise tolerance)
  size-changed     width/height differ
  new / missing    one side absent

Prints a Markdown summary and optionally writes JSON.  Exit code 1 when a
real (non-noise) difference exists, else 0; exit 2 on error.

Usage:
  python -I determinism.py <dir_a> <dir_b> [--json out.json]
                           [--threshold 12] [--min-cluster 6]
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import sys
from dataclasses import dataclass
from datetime import datetime, timezone
from pathlib import Path

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import vdiff  # noqa: E402


@dataclass
class Pair:
    path: str
    verdict: str
    max_delta: int = 0
    differing_pixels: int = 0
    flagged_pixels: int = 0
    flagged_pct: float = 0.0
    sha_a: str = ""
    sha_b: str = ""
    size_a: tuple[int, int] | None = None
    size_b: tuple[int, int] | None = None


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def classify(a: Path | None, b: Path | None, threshold: int, min_cluster: int) -> Pair:
    rel = ""  # caller overwrites with the tree-relative path
    if a is None or b is None:
        return Pair(path=rel, verdict="missing" if b is None else "new")
    sha_a, sha_b = sha256(a), sha256(b)
    if sha_a == sha_b:
        return Pair(path=rel, verdict="byte-identical", sha_a=sha_a, sha_b=sha_b)
    image_a = vdiff.load_rgba(a)
    image_b = vdiff.load_rgba(b)
    pair = Pair(
        path=rel,
        verdict="pixel-identical",
        sha_a=sha_a,
        sha_b=sha_b,
        size_a=image_a.size,
        size_b=image_b.size,
    )
    if image_a.size != image_b.size:
        pair.verdict = "size-changed"
        return pair
    delta = vdiff._channel_delta(image_a, image_b)
    data = delta.tobytes()
    pair.max_delta = max(data) if data else 0
    if pair.max_delta == 0:
        return pair
    hits = [i for i, v in enumerate(data) if v > threshold]
    pair.differing_pixels = sum(1 for v in data if v)
    if not hits:
        pair.verdict = "aa-only"
        return pair
    # Apply vdiff's minimum-cluster filter to see whether vdiff would flag it.
    comps = vdiff._components(hits, image_a.width)
    kept = sum(len(comp) for comp, _ in comps if len(comp) >= min_cluster)
    pair.flagged_pixels = kept
    pair.flagged_pct = 100.0 * kept / (image_a.width * image_a.height)
    pair.verdict = "aa-only" if kept == 0 else "different"
    return pair


def run(dir_a: Path, dir_b: Path, threshold: int, min_cluster: int) -> dict:
    files_a = vdiff.scan_renders(dir_a)
    files_b = vdiff.scan_renders(dir_b)
    paths = sorted(set(files_a) | set(files_b))
    pairs = []
    for rel in paths:
        pair = classify(files_a.get(rel), files_b.get(rel), threshold, min_cluster)
        pair.path = rel
        pairs.append(pair)

    counts = {
        "byte-identical": 0,
        "pixel-identical": 0,
        "aa-only": 0,
        "different": 0,
        "size-changed": 0,
        "new": 0,
        "missing": 0,
    }
    for p in pairs:
        counts[p.verdict] += 1
    real = counts["different"] + counts["size-changed"] + counts["new"] + counts["missing"]
    non_byte = [p for p in pairs if p.verdict != "byte-identical"]
    return {
        "schema": 1,
        "tool": "tools/visualdiff/determinism.py",
        "generated_at": datetime.now(timezone.utc).strftime("%Y-%m-%d %H:%M UTC"),
        "dir_a": str(dir_a),
        "dir_b": str(dir_b),
        "threshold": threshold,
        "min_cluster": min_cluster,
        "total": len(pairs),
        "counts": counts,
        "real_differences": real,
        "max_delta_any": max((p.max_delta for p in pairs), default=0),
        "max_delta_non_byte": max((p.max_delta for p in non_byte), default=0),
        "pairs": [
            {
                "path": p.path,
                "verdict": p.verdict,
                "max_delta": p.max_delta,
                "differing_pixels": p.differing_pixels,
                "flagged_pixels": p.flagged_pixels,
                "flagged_pct": round(p.flagged_pct, 6),
                "sha_a": p.sha_a,
                "sha_b": p.sha_b,
                "size_a": list(p.size_a) if p.size_a else None,
                "size_b": list(p.size_b) if p.size_b else None,
            }
            for p in pairs
        ],
    }


def print_markdown(report: dict) -> None:
    c = report["counts"]
    print(f"# Render determinism: {report['dir_a']} vs {report['dir_b']}")
    print()
    print(f"- renders compared: {report['total']}")
    print(f"- byte-identical: {c['byte-identical']}")
    print(f"- pixel-identical (bytes differ, pixels same): {c['pixel-identical']}")
    print(f"- AA-only (below tolerance): {c['aa-only']}")
    print(f"- different / size-changed / new / missing: "
          f"{c['different']} / {c['size-changed']} / {c['new']} / {c['missing']}")
    print(f"- largest channel delta: {report['max_delta_any']} "
          f"(across files whose bytes differ: {report['max_delta_non_byte']})")
    print()
    noisy = [p for p in report["pairs"] if p["verdict"] not in ("byte-identical", "pixel-identical")]
    if noisy:
        print("| render | verdict | max delta | differing px | vdiff px |")
        print("|---|---|---:|---:|---:|")
        for p in noisy[:40]:
            print(f"| `{p['path']}` | {p['verdict']} | {p['max_delta']} | "
                  f"{p['differing_pixels']} | {p['flagged_pixels']} |")
        if len(noisy) > 40:
            print(f"| ... {len(noisy) - 40} more | | | | |")
    else:
        print("All compared renders are byte-identical (or pixel-identical).")
    print()
    print("Verdict:", "REAL DIFFERENCES" if report["real_differences"] else "DETERMINISTIC")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Check Robolectric render determinism.")
    parser.add_argument("dir_a", type=Path)
    parser.add_argument("dir_b", type=Path)
    parser.add_argument("--json", type=Path, help="write the full result as JSON")
    parser.add_argument("--threshold", type=int, default=vdiff.DEFAULT_CHANNEL_THRESHOLD)
    parser.add_argument("--min-cluster", type=int, default=vdiff.DEFAULT_MIN_CLUSTER)
    args = parser.parse_args(argv)
    try:
        report = run(args.dir_a, args.dir_b, args.threshold, args.min_cluster)
    except (vdiff.VDiffError, OSError) as exc:
        print(f"determinism: error: {exc}", file=sys.stderr)
        return 2
    if args.json:
        args.json.parent.mkdir(parents=True, exist_ok=True)
        args.json.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print_markdown(report)
    return 1 if report["real_differences"] else 0


if __name__ == "__main__":
    sys.exit(main())
