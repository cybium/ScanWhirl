#!/usr/bin/env python3
"""Golden-image visual diff for ScanWhirl Robolectric render artifacts.

Compares two render trees by relative path, writes a diff PNG per pair
(changed pixels in magenta over a dimmed baseline), an HTML and a Markdown
report, and a machine-readable summary.json.

Exit codes: 0 = no change beyond tolerance, 1 = visual change, 2 = error.

Only Python + Pillow.  Never invokes Gradle, adb or an emulator.
"""

from __future__ import annotations

import argparse
import fnmatch
import json
import os
import sys
from dataclasses import dataclass, field
from datetime import datetime, timezone
from html import escape
from pathlib import Path

from PIL import Image, ImageChops, ImageDraw

IMAGE_SUFFIXES = {".png", ".jpg", ".jpeg", ".webp"}

# Report colours.
MAGENTA = (255, 0, 255)
BOX_CYAN = (0, 255, 255)
DIM_FACTOR = 0.35
UNION_BG = (10, 12, 16)

# Above this many hit pixels we skip connected-component filtering: a change
# this large is never 1-px antialiasing noise, and the flood fill would only
# burn memory/time.
MAX_CLUSTER_PIXELS = 250_000

# Defaults are calibrated in VISUALDIFF-REPORT.md: the W5d same-SHA
# re-render measurement was byte-identical (0 differing pixels), so the
# per-channel threshold only has to absorb antialiasing noise.  12 is well
# below a real palette change and well above the 0-4 channel noise measured.
DEFAULT_CHANNEL_THRESHOLD = 12
DEFAULT_MIN_CLUSTER = 6


class VDiffError(RuntimeError):
    """Fatal, user-facing error (exit code 2)."""


@dataclass
class RenderResult:
    path: str
    status: str  # same | changed | new | missing | size-changed
    changed_pixels: int = 0
    total_pixels: int = 0
    changed_pct: float = 0.0
    max_delta: int = 0
    boxes: list[list[int]] = field(default_factory=list)
    baseline_size: tuple[int, int] | None = None
    candidate_size: tuple[int, int] | None = None
    diff_rel: str | None = None
    baseline_copy: str | None = None
    candidate_copy: str | None = None
    cluster_pixels: int = 0
    error: str | None = None

    @property
    def flagged(self) -> bool:
        return self.status != "same"

    def sort_key(self):
        return (-self.changed_pixels, -self.changed_pct, self.path)


def scan_renders(root: Path) -> dict[str, Path]:
    """Map POSIX relative path -> file for every image under root."""
    root = root.expanduser()
    if not root.is_dir():
        raise VDiffError(f"not a directory: {root}")
    found: dict[str, Path] = {}
    for dirpath, dirnames, filenames in os.walk(root):
        dirnames.sort()
        for name in sorted(filenames):
            p = Path(dirpath, name)
            if p.suffix.lower() not in IMAGE_SUFFIXES:
                continue
            if not p.is_file():
                continue
            rel = p.relative_to(root).as_posix()
            found[rel] = p
    if not found:
        raise VDiffError(f"no render images under {root}")
    return found


def load_rgba(path: Path) -> Image.Image:
    try:
        with Image.open(path) as im:
            im.load()
            return im.convert("RGBA")
    except Exception as exc:  # Pillow raises many exception types
        raise VDiffError(f"cannot read image {path}: {exc}") from exc


def _channel_delta(a: Image.Image, b: Image.Image) -> Image.Image:
    """Per-pixel maximum absolute difference across R, G, B and A (mode L)."""
    diff = ImageChops.difference(a, b)
    bands = diff.split()
    out = bands[0]
    for band in bands[1:]:
        out = ImageChops.lighter(out, band)
    return out


def _components(hits: list[int], width: int):
    """8-connected components of a set of pixel indices -> (indices, bbox)."""
    remaining = set(hits)
    comps = []
    while remaining:
        seed = remaining.pop()
        stack = [seed]
        comp = [seed]
        x0 = x1 = seed % width
        y0 = y1 = seed // width
        while stack:
            q = stack.pop()
            x = q % width
            y = q // width
            if x < x0:
                x0 = x
            elif x > x1:
                x1 = x
            if y < y0:
                y0 = y
            elif y > y1:
                y1 = y
            for dy in (-1, 0, 1):
                for dx in (-1, 0, 1):
                    if dx == 0 and dy == 0:
                        continue
                    nx = x + dx
                    ny = y + dy
                    if nx < 0 or ny < 0:
                        continue
                    n = ny * width + nx
                    if n in remaining:
                        remaining.remove(n)
                        stack.append(n)
                        comp.append(n)
        comps.append((comp, (x0, y0, x1 + 1, y1 + 1)))
    return comps


def _merge_boxes(boxes: list[list[int]], gap: int = 3, limit: int = 200):
    """Merge boxes that touch once grown by `gap`; keep the biggest `limit`."""
    boxes = [list(b) for b in boxes]
    merged = True
    while merged and len(boxes) > 1:
        merged = False
        out: list[list[int]] = []
        for box in boxes:
            placed = False
            for other in out:
                if (
                    box[0] <= other[2] + gap
                    and other[0] <= box[2] + gap
                    and box[1] <= other[3] + gap
                    and other[1] <= box[3] + gap
                ):
                    other[0] = min(other[0], box[0])
                    other[1] = min(other[1], box[1])
                    other[2] = max(other[2], box[2])
                    other[3] = max(other[3], box[3])
                    placed = True
                    merged = True
                    break
            if not placed:
                out.append(box)
        boxes = out
        if len(boxes) > 5000:  # pathological noise; stop merging
            break
    boxes.sort(key=lambda b: (b[2] - b[0]) * (b[3] - b[1]), reverse=True)
    return boxes[:limit]


def _mask_from_hits(hits: list[int], size: tuple[int, int]) -> Image.Image:
    mask = Image.new("L", size, 0)
    if hits:
        data = bytearray(size[0] * size[1])
        for i in hits:
            data[i] = 255
        mask = Image.frombytes("L", size, bytes(data))
    return mask


def _dim(image: Image.Image) -> Image.Image:
    return image.convert("RGB").point(lambda v: int(v * DIM_FACTOR))


def _diff_canvas(
    base: Image.Image,
    candidate: Image.Image,
    mask: Image.Image,
    boxes: list[list[int]],
) -> Image.Image:
    """Magenta changes over the dimmed baseline, cyan region outlines."""
    width = max(base.width, candidate.width)
    height = max(base.height, candidate.height)
    if base.size == candidate.size:
        dim = _dim(base)
    else:
        dim = Image.new("RGB", (width, height), UNION_BG)
        dim.paste(_dim(base), (0, 0))
    dim.paste(Image.new("RGB", (width, height), MAGENTA), (0, 0), mask)
    draw = ImageDraw.Draw(dim)
    for box in boxes[:60]:
        # Outline just outside the region so the magenta change pixels stay
        # visible even for 4-px-wide moved edges.
        draw.rectangle(
            (max(0, box[0] - 1), max(0, box[1] - 1), min(width - 1, box[2]), min(height - 1, box[3])),
            outline=BOX_CYAN,
            width=1,
        )
    return dim


def _thumb(source: Path, dest: Path, width: int = 360) -> str:
    dest.parent.mkdir(parents=True, exist_ok=True)
    with Image.open(source) as im:
        im = im.convert("RGB")
        ratio = width / max(1, im.width)
        height = max(1, int(im.height * ratio))
        im.resize((width, height), Image.LANCZOS).save(dest, "PNG", optimize=True)
    return dest.as_posix()


def compare_pair(
    rel: str,
    baseline_path: Path | None,
    candidate_path: Path | None,
    out_dir: Path,
    threshold: int,
    min_cluster: int,
    write_copies: bool,
) -> RenderResult:
    diff_rel = f"diffs/{Path(rel).with_suffix('.png').as_posix()}"

    if baseline_path is None:
        image = load_rgba(candidate_path)  # type: ignore[arg-type]
        result = RenderResult(
            path=rel,
            status="new",
            changed_pixels=image.width * image.height,
            total_pixels=image.width * image.height,
            changed_pct=100.0,
            candidate_size=image.size,
        )
        if write_copies:
            result.candidate_copy = f"pairs/new/{rel}"
            _copy_file(candidate_path, out_dir / result.candidate_copy)  # type: ignore[arg-type]
        return result

    if candidate_path is None:
        image = load_rgba(baseline_path)
        result = RenderResult(
            path=rel,
            status="missing",
            changed_pixels=image.width * image.height,
            total_pixels=image.width * image.height,
            changed_pct=100.0,
            baseline_size=image.size,
        )
        if write_copies:
            result.baseline_copy = f"pairs/missing/{rel}"
            _copy_file(baseline_path, out_dir / result.baseline_copy)
        return result

    base = load_rgba(baseline_path)
    cand = load_rgba(candidate_path)
    size_changed = base.size != cand.size
    width = max(base.width, cand.width)
    height = max(base.height, cand.height)
    union_area = width * height

    if not size_changed:
        delta = _channel_delta(base, cand)
        data = delta.tobytes()
        max_delta = max(data) if data else 0
    else:
        # Compare the overlap, then force every non-overlapping pixel to count.
        overlap_w = min(base.width, cand.width)
        overlap_h = min(base.height, cand.height)
        overlap_delta = _channel_delta(
            base.crop((0, 0, overlap_w, overlap_h)),
            cand.crop((0, 0, overlap_w, overlap_h)),
        )
        delta = Image.new("L", (width, height), 255)
        delta.paste(overlap_delta, (0, 0))
        data = delta.tobytes()
        # The non-overlap area is 255 by construction; report the largest real
        # colour difference inside the overlap for the summary.
        max_delta = max(overlap_delta.tobytes()) if overlap_delta.tobytes() else 0

    hits = [i for i, v in enumerate(data) if v > threshold]
    changed_pixels = len(hits)
    boxes: list[list[int]] = []
    cluster_pixels = 0

    if size_changed:
        # Any size change is a change on its own: no AA filtering applies.
        mask = _mask_from_hits(hits, (width, height))
        boxes = [[0, 0, width, height]]
        cluster_pixels = len(hits)
    elif hits and len(hits) <= MAX_CLUSTER_PIXELS:
        comps = _components(hits, width)
        kept: list[int] = []
        raw_boxes: list[list[int]] = []
        for comp, box in comps:
            if len(comp) >= min_cluster:
                kept.extend(comp)
                raw_boxes.append(list(box))
        changed_pixels = len(kept)
        cluster_pixels = len(kept)
        boxes = _merge_boxes(raw_boxes)
        mask = _mask_from_hits(kept, (width, height))
    elif hits:
        mask = _mask_from_hits(hits, (width, height))
        boxes = [[0, 0, width, height]]
        cluster_pixels = len(hits)
    else:
        mask = Image.new("L", (width, height), 0)

    status = "size-changed" if size_changed else ("changed" if changed_pixels else "same")
    diff_path = out_dir / diff_rel
    diff_path.parent.mkdir(parents=True, exist_ok=True)
    _diff_canvas(base, cand, mask, boxes).save(diff_path, "PNG", optimize=True)

    result = RenderResult(
        path=rel,
        status=status,
        changed_pixels=changed_pixels,
        total_pixels=union_area,
        changed_pct=(100.0 * changed_pixels / union_area) if union_area else 0.0,
        max_delta=max_delta,
        boxes=boxes if status != "same" else [],
        baseline_size=base.size,
        candidate_size=cand.size,
        diff_rel=diff_rel,
        cluster_pixels=cluster_pixels,
    )
    if write_copies and result.flagged:
        result.baseline_copy = f"pairs/base/{Path(rel).with_suffix('.png').as_posix()}"
        result.candidate_copy = f"pairs/candidate/{Path(rel).with_suffix('.png').as_posix()}"
        _thumb(baseline_path, out_dir / result.baseline_copy)
        _thumb(candidate_path, out_dir / result.candidate_copy)
    return result


def _copy_file(source: Path, dest: Path) -> None:
    dest.parent.mkdir(parents=True, exist_ok=True)
    with Image.open(source) as im:
        im.convert("RGB").save(dest, "PNG", optimize=True)


def _box_text(boxes: list[list[int]]) -> str:
    if not boxes:
        return "-"
    shown = []
    for b in boxes[:5]:
        shown.append(f"({b[0]},{b[1]}) {b[2] - b[0]}x{b[3] - b[1]}")
    if len(boxes) > 5:
        shown.append(f"+{len(boxes) - 5} more")
    return "; ".join(shown)


def _fmt_pct(value: float) -> str:
    if value == 0:
        return "0"
    if value < 0.01:
        return f"{value:.4f}"
    return f"{value:.2f}"


def write_reports(
    out_dir: Path,
    baseline_dir: Path,
    candidate_dir: Path,
    results: list[RenderResult],
    threshold: int,
    min_cluster: int,
) -> None:
    results = sorted(results, key=RenderResult.sort_key)
    counts = {k: 0 for k in ("same", "changed", "new", "missing", "size-changed")}
    for r in results:
        counts[r.status] += 1
    flagged = [r for r in results if r.flagged]
    verdict = "CHANGES" if flagged else "CLEAN"
    generated = datetime.now(timezone.utc).strftime("%Y-%m-%d %H:%M UTC")

    summary = {
        "schema": 1,
        "tool": "tools/visualdiff/vdiff.py",
        "generated_at": generated,
        "baseline": str(baseline_dir),
        "candidate": str(candidate_dir),
        "threshold": threshold,
        "min_cluster": min_cluster,
        "verdict": verdict,
        "counts": counts,
        "flagged": len(flagged),
        "results": [
            {
                "path": r.path,
                "status": r.status,
                "changed_pixels": r.changed_pixels,
                "total_pixels": r.total_pixels,
                "changed_pct": round(r.changed_pct, 6),
                "max_delta": r.max_delta,
                "boxes": r.boxes,
                "baseline_size": list(r.baseline_size) if r.baseline_size else None,
                "candidate_size": list(r.candidate_size) if r.candidate_size else None,
                "diff": r.diff_rel,
                "baseline_copy": r.baseline_copy,
                "candidate_copy": r.candidate_copy,
            }
            for r in results
        ],
    }
    (out_dir / "summary.json").write_text(json.dumps(summary, indent=2) + "\n", encoding="utf-8")

    rows = []
    for r in flagged:
        size = ""
        if r.status == "size-changed":
            size = f"{r.baseline_size} -> {r.candidate_size}"
        elif r.candidate_size:
            size = f"{r.candidate_size[0]}x{r.candidate_size[1]}"
        rows.append(
            "<tr>"
            f"<td><code>{escape(r.path)}</code></td>"
            f"<td class=\"st-{escape(r.status)}\">{escape(r.status.upper())}</td>"
            f"<td class=\"num\">{_fmt_pct(r.changed_pct)}%</td>"
            f"<td class=\"num\">{r.changed_pixels:,}</td>"
            f"<td class=\"num\">{r.max_delta}</td>"
            f"<td>{escape(size)}</td>"
            f"<td class=\"boxes\">{escape(_box_text(r.boxes))}</td>"
            "</tr>"
        )

    details = []
    for r in flagged:
        images = []
        for label, src in (("baseline", r.baseline_copy), ("candidate", r.candidate_copy)):
            if src:
                images.append(
                    f'<figure><a href="{escape(src)}"><img loading="lazy" '
                    f'src="{escape(src)}" alt="{label}"></a><figcaption>{label}</figcaption></figure>'
                )
        if r.diff_rel:
            images.append(
                f'<figure class="wide"><a href="{escape(r.diff_rel)}"><img loading="lazy" '
                f'src="{escape(r.diff_rel)}" alt="diff"></a>'
                "<figcaption>diff: magenta = changed, cyan = changed region</figcaption></figure>"
            )
        box_lines = "".join(
            f"<li>x={b[0]} y={b[1]} w={b[2] - b[0]} h={b[3] - b[1]}</li>" for b in r.boxes[:20]
        )
        details.append(
            f'<section class="pair"><h3>{escape(r.path)} '
            f'<span class="st-{escape(r.status)}">{escape(r.status.upper())}</span></h3>'
            f"<p>{_fmt_pct(r.changed_pct)}% changed ({r.changed_pixels:,} px), "
            f"max channel delta {r.max_delta}</p>"
            f'<div class="images">{"".join(images)}</div>'
            + (f'<details><summary>Changed boxes ({len(r.boxes)})</summary><ul>{box_lines}</ul></details>' if box_lines else "")
            + "</section>"
        )

    html_doc = f"""<!doctype html>
<html lang="en"><head><meta charset="utf-8">
<title>visualdiff {escape(verdict)}</title>
<style>
body{{font:14px/1.45 system-ui,sans-serif;margin:24px;background:#101418;color:#e6edf3}}
h1{{margin:0 0 4px}} .sub{{color:#8b949e;margin:0 0 18px}}
.badge{{display:inline-block;padding:2px 10px;border-radius:10px;font-weight:600}}
.badge.clean{{background:#1a7f37}} .badge.changes{{background:#b62324}}
table{{border-collapse:collapse;width:100%;margin:16px 0}}
th,td{{border-bottom:1px solid #30363d;padding:6px 8px;text-align:left;vertical-align:top}}
th{{background:#161b22;position:sticky;top:0}} .num{{text-align:right;font-variant-numeric:tabular-nums}}
code{{font:12px ui-monospace,Consolas,monospace}}
.st-changed,.st-size-changed{{color:#ff7b72;font-weight:600}}
.st-new{{color:#d29922;font-weight:600}} .st-missing{{color:#a371f7;font-weight:600}}
.pair{{border:1px solid #30363d;border-radius:8px;padding:12px;margin:18px 0;background:#0d1117}}
.images{{display:flex;gap:12px;align-items:flex-start;flex-wrap:wrap}}
figure{{margin:0}} figure img{{max-width:360px;max-height:520px;border:1px solid #30363d}}
figure.wide img{{max-width:520px;max-height:700px}}
figcaption{{color:#8b949e;font-size:12px;margin-top:3px}}
.boxes{{font-size:12px;color:#8b949e}} .ok{{color:#3fb950}}
</style></head><body>
<h1>ScanWhirl visual diff <span class="badge {verdict.lower()}">{verdict}</span></h1>
<p class="sub">baseline <code>{escape(str(baseline_dir))}</code> &rarr; candidate
<code>{escape(str(candidate_dir))}</code> &middot; {generated} &middot; threshold
{threshold}/255 per channel &middot; minimum cluster {min_cluster} px</p>
<p>{len(results)} renders: <span class="ok">{counts['same']} same</span>,
{counts['changed']} changed, {counts['size-changed']} size-changed,
{counts['new']} new, {counts['missing']} missing.</p>
<table><thead><tr><th>render</th><th>status</th><th>changed %</th><th>changed px</th>
<th>max &Delta;</th><th>size</th><th>changed regions</th></tr></thead>
<tbody>{''.join(rows) or '<tr><td colspan="7" class="ok">No visual changes beyond tolerance.</td></tr>'}</tbody></table>
{''.join(details)}
</body></html>
"""
    (out_dir / "report.html").write_text(html_doc, encoding="utf-8")

    md = [
        f"# Visual diff: {verdict}",
        "",
        f"- baseline: `{baseline_dir}`",
        f"- candidate: `{candidate_dir}`",
        f"- generated: {generated}",
        f"- tolerance: per-channel threshold {threshold}/255, minimum cluster {min_cluster} px",
        f"- renders: {len(results)} ({counts['same']} same, {counts['changed']} changed, "
        f"{counts['size-changed']} size-changed, {counts['new']} new, {counts['missing']} missing)",
        "",
    ]
    if flagged:
        md += [
            "| render | status | changed % | changed px | max delta | changed regions | diff |",
            "|---|---|---:|---:|---:|---|---|",
        ]
        for r in flagged:
            diff_link = f"[png]({r.diff_rel})" if r.diff_rel else "-"
            md.append(
                f"| `{r.path}` | {r.status.upper()} | {_fmt_pct(r.changed_pct)}% | "
                f"{r.changed_pixels:,} | {r.max_delta} | {_box_text(r.boxes)} | {diff_link} |"
            )
    else:
        md.append("No visual changes beyond tolerance.")
    md += ["", "Review only the flagged rows. Magenta marks changed pixels; cyan outlines changed regions.", ""]
    (out_dir / "report.md").write_text("\n".join(md), encoding="utf-8")


def run(
    baseline_dir: Path,
    candidate_dir: Path,
    out_dir: Path,
    threshold: int = DEFAULT_CHANNEL_THRESHOLD,
    min_cluster: int = DEFAULT_MIN_CLUSTER,
    ignore: list[str] | None = None,
    write_copies: bool = True,
) -> list[RenderResult]:
    if not 0 <= threshold <= 255:
        raise VDiffError("--threshold must be between 0 and 255")
    if min_cluster < 1:
        raise VDiffError("--min-cluster must be at least 1")

    baseline = scan_renders(baseline_dir)
    candidate = scan_renders(candidate_dir)

    def ignored(rel: str) -> bool:
        return any(fnmatch.fnmatch(rel, pat) for pat in (ignore or []))

    paths = sorted(p for p in set(baseline) | set(candidate) if not ignored(p))
    if not paths and (ignore or []):
        # Everything was explicitly ignored: an empty, clean report is the
        # honest answer.  Truly empty input trees already failed in scan_renders.
        out_dir.mkdir(parents=True, exist_ok=True)
        write_reports(out_dir, baseline_dir, candidate_dir, [], threshold, min_cluster)
        return []

    out_dir.mkdir(parents=True, exist_ok=True)
    results = [
        compare_pair(
            rel,
            baseline.get(rel),
            candidate.get(rel),
            out_dir,
            threshold,
            min_cluster,
            write_copies,
        )
        for rel in paths
    ]
    write_reports(out_dir, baseline_dir, candidate_dir, results, threshold, min_cluster)
    return results


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="vdiff.py",
        description="Golden-image visual diff for ScanWhirl render artifacts.",
    )
    parser.add_argument("baseline_dir", type=Path, help="approved baseline render tree")
    parser.add_argument("candidate_dir", type=Path, help="new render tree (gate-result)",)
    parser.add_argument("--out", type=Path, required=True, help="report directory (created)")
    parser.add_argument(
        "--threshold",
        type=int,
        default=DEFAULT_CHANNEL_THRESHOLD,
        help=f"per-channel difference threshold 0-255 (default {DEFAULT_CHANNEL_THRESHOLD})",
    )
    parser.add_argument(
        "--min-cluster",
        type=int,
        default=DEFAULT_MIN_CLUSTER,
        help=f"ignore changed clusters smaller than this many pixels (default {DEFAULT_MIN_CLUSTER})",
    )
    parser.add_argument(
        "--ignore",
        action="append",
        default=[],
        metavar="GLOB",
        help="ignore relative paths matching GLOB (repeatable)",
    )
    parser.add_argument("--no-copies", action="store_true", help="do not copy baseline/candidate thumbnails")
    parser.add_argument("--quiet", action="store_true", help="only print the one-line verdict")
    return parser


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    try:
        results = run(
            args.baseline_dir,
            args.candidate_dir,
            args.out,
            threshold=args.threshold,
            min_cluster=args.min_cluster,
            ignore=args.ignore,
            write_copies=not args.no_copies,
        )
    except VDiffError as exc:
        print(f"vdiff: error: {exc}", file=sys.stderr)
        return 2
    except OSError as exc:
        print(f"vdiff: error: {exc}", file=sys.stderr)
        return 2

    flagged = [r for r in results if r.flagged]
    if not args.quiet:
        for r in flagged:
            print(
                f"{r.status.upper():12} {r.path}  {_fmt_pct(r.changed_pct)}% "
                f"({r.changed_pixels:,} px, max delta {r.max_delta})"
            )
    verdict = "CHANGES" if flagged else "CLEAN"
    print(
        f"vdiff: {verdict}: {len(results)} renders, {len(flagged)} flagged; "
        f"report {args.out / 'report.html'}"
    )
    return 1 if flagged else 0


if __name__ == "__main__":
    sys.exit(main())
