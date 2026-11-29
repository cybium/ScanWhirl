#!/usr/bin/env python3
"""Negative and noise controls for vdiff, run against a real gate render.

1. SHIFT: find a solid rectangular UI element (a button/card) and move its
   pixels 4 px.  vdiff must flag the change and place a box over the moved
   element.
2. TEXT COLOUR: find a dense text patch and recolour its foreground pixels.
   vdiff must flag the change.
3. NOISE: jitter every pixel by <= 3 channel levels and sprinkle isolated
   1-px +40 spikes (antialiasing-like noise that the minimum-cluster filter
   must drop).  vdiff must NOT flag it.
4. RERUN (optional, --rerun-dir): compare the same commit's render from two
   gate runs.  Reports whether the re-render is byte/pixel identical.

Usage:
  python -I controls.py --render <png> --out <dir> [--rerun-dir <dir>]
"""

from __future__ import annotations

import argparse
import json
import os
import random
import shutil
import sys
from pathlib import Path

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from PIL import Image, ImageDraw, ImageFilter  # noqa: E402

import vdiff  # noqa: E402


class ControlError(RuntimeError):
    pass


def _color_key(pixel: tuple[int, int, int]) -> tuple[int, int, int]:
    return (pixel[0] // 16, pixel[1] // 16, pixel[2] // 16)


def find_solid_block(image: Image.Image, min_w: int = 60, min_h: int = 24):
    """Largest near-uniform saturated block (button/card), or None.

    Works on row runs of one colour: UI fills produce long runs, text and
    photos produce short ones, so this finds a real control surface without
    knowing the screen.
    """
    image = image.convert("RGB")
    width, height = image.size
    data = image.tobytes()
    stride = width * 3
    row_runs = []
    for y in range(height):
        base = y * stride
        start = 0
        prev = data[base : base + 3]
        for x in range(1, width + 1):
            if x == width:
                same = False
            else:
                off = base + x * 3
                cur = data[off : off + 3]
                same = (
                    abs(cur[0] - prev[0]) <= 4
                    and abs(cur[1] - prev[1]) <= 4
                    and abs(cur[2] - prev[2]) <= 4
                )
            if not same:
                length = x - start
                if length >= min_w:
                    color = (data[base + start * 3], data[base + start * 3 + 1], data[base + start * 3 + 2])
                    row_runs.append((y, start, x, color))
                if x < width:
                    start = x
                    prev = data[base + x * 3 : base + x * 3 + 3]

    # Grow rectangles across consecutive rows with the same colour bucket.
    active = {}  # bucket -> list of [x0, x1, y0, y_last, px, color]
    finished = []
    for y, x0, x1, color in row_runs:
        bucket = _color_key(color)
        candidates = active.get(bucket, [])
        kept = []
        for rect in candidates:
            if y - rect[3] <= 1:
                kept.append(rect)
            else:
                finished.append(rect)
        active[bucket] = kept
        candidates = kept
        match = None
        for rect in candidates:
            overlap = min(rect[1], x1) - max(rect[0], x0)
            if overlap >= 0.8 * min(rect[1] - rect[0], x1 - x0):
                match = rect
                break
        if match is None:
            candidates.append([x0, x1, y, y, x1 - x0, color])
            active[bucket] = candidates
        else:
            match[0] = min(match[0], x0)
            match[1] = max(match[1], x1)
            match[3] = y
            match[4] += x1 - x0
    for candidates in active.values():
        finished.extend(candidates)

    corners = [
        image.getpixel((0, 0)),
        image.getpixel((width - 1, 0)),
        image.getpixel((0, height - 1)),
        image.getpixel((width - 1, height - 1)),
    ]
    background = max(set(corners), key=corners.count)

    best = None
    for x0, x1, y0, y1, pixels, color in finished:
        w = x1 - x0
        h = y1 - y0 + 1
        area = w * h
        fill = pixels / float(area) if area else 0.0
        if w < min_w or h < min_h or w > 0.9 * width:
            continue
        if area > 0.35 * width * height or pixels < 3000:
            continue
        # Rounded corners and a label inside reduce the fill ratio; 0.45 is
        # still a solid control surface.
        if fill < 0.45:
            continue
        if x0 < 8 or y0 < 8 or x1 > width - 8 or y1 > height - 8:
            continue
        distance = sum(abs(color[i] - background[i]) for i in range(3))
        if distance < 40:
            continue
        # Prefer wide elements (buttons/rows) over tall ones (cards/toggles).
        score = pixels * (1.6 if w >= 1.4 * h else 1.0)
        if best is None or score > best[5]:
            best = ((x0, y0, x1, y1), color, w, h, pixels, score)
    if best is None:
        return None
    return best[0]


def shift_block(image: Image.Image, box, dx: int = 4) -> tuple[Image.Image, tuple[int, int, int, int]]:
    width, height = image.size
    x0, y0, x1, y1 = box
    if x1 + dx >= width - 1:
        dx = -dx
    patch = image.crop(box)
    ring = []
    for x in range(max(0, x0 - 4), min(width, x1 + 4)):
        for y in (max(0, y0 - 4), min(height - 1, y1 + 4)):
            ring.append(image.getpixel((x, y)))
    for y in range(max(0, y0 - 4), min(height, y1 + 4)):
        for x in (max(0, x0 - 4), min(width - 1, x1 + 4)):
            ring.append(image.getpixel((x, y)))
    ring.sort(key=lambda p: sum(p))
    fill = ring[len(ring) // 2] if ring else (0, 0, 0)
    out = image.copy()
    ImageDraw.Draw(out).rectangle(box, fill=fill)
    out.paste(patch, (x0 + dx, y0))
    return out, (x0 + min(0, dx), y0, x1 + max(0, dx), y1)


def find_text_patch(image: Image.Image, patch_w: int = 200, patch_h: int = 56):
    """Patch with the most edge energy in the top half (a text line)."""
    rgb = image.convert("RGB")
    edges = rgb.convert("L").filter(ImageFilter.FIND_EDGES)
    width, height = rgb.size
    patch_w = min(patch_w, width)
    patch_h = min(patch_h, height)
    best = None
    step = 8
    for y in range(0, max(1, height // 2), step):
        for x in range(0, max(1, width - patch_w), step):
            crop = edges.crop((x, y, x + patch_w, y + patch_h))
            score = sum(crop.histogram()[24:])  # edge pixels, not flat fill
            if best is None or score > best[0]:
                best = (score, x, y)
    if best is None or best[0] == 0:
        return None
    _, x, y = best
    return (x, y, min(x + patch_w, width), min(y + patch_h, height))


def recolour_text(image: Image.Image, box) -> Image.Image:
    out = image.copy()
    patch = out.crop(box).convert("RGB")
    colors = patch.getcolors(maxcolors=1 << 20) or []
    background = max(colors, key=lambda c: c[0])[1] if colors else (255, 255, 255)
    pixels = patch.load()
    width, height = patch.size
    for y in range(height):
        for x in range(width):
            p = pixels[x, y]
            if sum(abs(p[i] - background[i]) for i in range(3)) > 60:
                pixels[x, y] = (255, 0, 0)
    out.paste(patch, (box[0], box[1]))
    return out


def jitter_noise(image: Image.Image, seed: int = 7) -> Image.Image:
    rng = random.Random(seed)
    out = image.copy()
    pixels = out.load()
    width, height = out.size
    for y in range(0, height, 3):
        for x in range(0, width, 3):
            p = pixels[x, y]
            pixels[x, y] = tuple(
                max(0, min(255, p[i] + rng.randint(-3, 3))) for i in range(3)
            )
    # Isolated single-pixel antialiasing spikes: 1-px clusters, dropped by
    # --min-cluster 6, larger than --threshold 12 per channel.
    for _ in range(400):
        x = rng.randrange(width)
        y = rng.randrange(height)
        p = pixels[x, y]
        delta = rng.choice((-40, 40))
        pixels[x, y] = tuple(max(0, min(255, p[i] + delta)) for i in range(3))
    return out


def _prepare(out: Path, name: str, image: Image.Image) -> Path:
    folder = out / name
    if folder.exists():
        shutil.rmtree(folder)
    folder.mkdir(parents=True)
    image.save(folder / "render.png")
    return folder


def _diff(base_dir: Path, cand_dir: Path, report: Path, threshold: int, min_cluster: int):
    return vdiff.run(base_dir, cand_dir, report, threshold=threshold, min_cluster=min_cluster)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="vdiff negative and noise controls.")
    parser.add_argument("--render", type=Path, required=True, help="a real gate render PNG")
    parser.add_argument("--out", type=Path, required=True, help="evidence directory")
    parser.add_argument("--rerun-render", type=Path,
                        help="the same render PNG from another gate run of the same commit")
    parser.add_argument("--threshold", type=int, default=vdiff.DEFAULT_CHANNEL_THRESHOLD)
    parser.add_argument("--min-cluster", type=int, default=vdiff.DEFAULT_MIN_CLUSTER)
    args = parser.parse_args(argv)

    out = args.out
    out.mkdir(parents=True, exist_ok=True)
    results = {"render": str(args.render), "threshold": args.threshold,
               "min_cluster": args.min_cluster, "controls": {}}

    try:
        with Image.open(args.render) as im:
            source = im.convert("RGBA")
    except Exception as exc:
        print(f"controls: error: cannot read {args.render}: {exc}", file=sys.stderr)
        return 2

    base_dir = _prepare(out, "base", source)
    box = find_solid_block(source)
    if box is None:
        print("controls: error: could not locate a solid button/card in the render", file=sys.stderr)
        return 2
    shifted, expected = shift_block(source, box, dx=4)
    cand_dir = _prepare(out, "shift", shifted)
    shift_results = _diff(base_dir, cand_dir, out / "report-shift", args.threshold, args.min_cluster)
    shift_flagged = shift_results[0].status != "same"
    near = any(
        b[0] < expected[2] + 24 and expected[0] < b[2] + 24
        and b[1] < expected[3] + 24 and expected[1] < b[3] + 24
        for b in shift_results[0].boxes
    )
    results["controls"]["shift_4px"] = {
        "source_box": list(box),
        "expected_box": list(expected),
        "flagged": shift_flagged,
        "status": shift_results[0].status,
        "changed_pct": round(shift_results[0].changed_pct, 4),
        "boxes": shift_results[0].boxes,
        "box_near_expected": near,
    }
    print(f"SHIFT  4px block {box}: {'FLAGGED' if shift_flagged else 'MISSED'} "
          f"({shift_results[0].changed_pct:.3f}%, box near expected: {near})")

    text_box = find_text_patch(source)
    text_flagged = False
    if text_box is None:
        results["controls"]["text_colour"] = {"skipped": "no text patch found"}
        print("TEXT   skipped: no text patch found")
    else:
        recoloured = recolour_text(source, text_box)
        cand_text = _prepare(out, "text", recoloured)
        text_results = _diff(base_dir, cand_text, out / "report-text", args.threshold, args.min_cluster)
        text_flagged = text_results[0].status != "same"
        results["controls"]["text_colour"] = {
            "patch": list(text_box),
            "flagged": text_flagged,
            "status": text_results[0].status,
            "changed_pct": round(text_results[0].changed_pct, 4),
            "boxes": text_results[0].boxes,
        }
        print(f"TEXT  recolour {text_box}: {'FLAGGED' if text_flagged else 'MISSED'} "
              f"({text_results[0].changed_pct:.3f}%)")

    noise = jitter_noise(source)
    cand_noise = _prepare(out, "noise", noise)
    noise_results = _diff(base_dir, cand_noise, out / "report-noise", args.threshold, args.min_cluster)
    noise_flagged = noise_results[0].status != "same"
    results["controls"]["aa_noise"] = {
        "flagged": noise_flagged,
        "status": noise_results[0].status,
        "changed_pct": round(noise_results[0].changed_pct, 4),
        "max_delta": noise_results[0].max_delta,
    }
    print(f"NOISE jitter +1px spikes: {'FLAGGED (bad)' if noise_flagged else 'IGNORED (good)'} "
          f"max delta {noise_results[0].max_delta}")

    rerun_ok = None
    if args.rerun_render:
        with Image.open(args.rerun_render) as im:
            rerun_image = im.convert("RGBA")
        rerun_dir = _prepare(out, "rerun", rerun_image)
        rerun_results = _diff(base_dir, rerun_dir, out / "report-rerun", args.threshold, args.min_cluster)
        rerun_ok = len(rerun_results) == 1 and rerun_results[0].status == "same"
        results["controls"]["rerun_same_sha"] = {
            "rerun_render": str(args.rerun_render),
            "status": rerun_results[0].status if len(rerun_results) == 1 else "path-mismatch",
            "flagged": not rerun_ok,
            "changed_pixels": rerun_results[0].changed_pixels if len(rerun_results) == 1 else None,
        }
        print(f"RERUN same SHA: {'CLEAN' if rerun_ok else 'FLAGGED'}")

    passed = shift_flagged and text_flagged and not noise_flagged and (rerun_ok is not False)
    results["passed"] = passed
    (out / "controls.json").write_text(json.dumps(results, indent=2) + "\n", encoding="utf-8")
    print(f"CONTROLS {'PASS' if passed else 'FAIL'}")
    return 0 if passed else 1


if __name__ == "__main__":
    sys.exit(main())
