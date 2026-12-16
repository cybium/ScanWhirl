#!/usr/bin/env python3
"""Theme proof contact sheets for the multi-screen theme matrix (dev tool, never shipped).

Reads the render tree produced by
app/src/test/java/com/scanwhirl/app/ui/ThemeScreenMatrixRenderTest.kt

    theme-matrix/<def-id>/<light|dark>/<library|tools|settings|viewer>.png

and writes one sheet per theme def:

    contact-<def-id>.png
    +-----------+--------+----------+--------+
    | library   | tools  | settings | viewer |  <- 24 px column header
    | Signature Teal - light                 |  <- 28 px row label
    |  [ 360 px wide cell ] x 4              |
    | Signature Teal - dark                  |
    |  [ 360 px wide cell ] x 4              |
    +-----------+--------+----------+--------+

Light is the top row, dark the bottom row; columns are library, tools, settings,
viewer in that order. Every cell is the screenshot scaled to 360 px wide
(aspect kept). A missing cell is a grey placeholder labelled "missing".
Output is deterministic for the same input: sorted def ids, fixed layout, no
timestamps. Requires Pillow (a dev-only dependency; the app never ships it).

Usage:
    python tools/ci/theme_contact_sheet.py <theme-matrix-dir> [--out <dir>]

<theme-matrix-dir> is the downloaded `gate-result/renders/theme-matrix`, or the
local `build/renders/theme-matrix` mirror. --out defaults to the input dir.
"""
import argparse
import sys
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

SCREENS = ["library", "tools", "settings", "viewer"]
MODES = ["light", "dark"]
CELL_W = 360
HEADER_H = 24
LABEL_H = 28

BG = (238, 238, 238)
PLACEHOLDER = (170, 170, 170)
INK = (20, 20, 20)
# Pillow >= 9.1 moved the filter constants under Image.Resampling.
RESAMPLE = getattr(Image, "Resampling", Image).LANCZOS

# English theme names (mirrors values/strings_sw_theme.xml); an unknown id
# falls back to the id itself so a new def still gets a readable label.
DEF_NAMES = {
    "signature": "Signature Teal",
    "midnight": "Midnight Ink",
    "graphite": "Graphite Mono",
    "sepia": "Paper Sepia",
    "forest": "Forest",
    "amber": "Amber Sunset",
    "rose": "Rose Desk",
    "arctic": "Arctic",
    "amoled": "AMOLED Black",
    "auto": "Auto",
}


def scaled(path):
    """The screenshot at CELL_W wide, aspect kept (Lanczos: deterministic)."""
    with Image.open(path) as img:
        img.load()
        # ARGB_8888 bitmaps come back as RGBA PNGs; the sheet is RGB.
        rgb = img.convert("RGB")
    height = max(1, round(rgb.height * CELL_W / rgb.width))
    return rgb.resize((CELL_W, height), RESAMPLE)


def build_sheet(def_id, def_dir, out_dir):
    """One contact-<def>.png for [def_dir]; returns the written path."""
    cells = {}
    for mode in MODES:
        for screen in SCREENS:
            png = def_dir / mode / ("%s.png" % screen)
            cells[(mode, screen)] = scaled(png) if png.is_file() else None
    heights = [img.height for img in cells.values() if img is not None]
    # One cell height for the whole sheet so the two rows line up.
    cell_h = max(heights) if heights else round(1600 * CELL_W / 720)

    width = CELL_W * len(SCREENS)
    height = HEADER_H + len(MODES) * (LABEL_H + cell_h)
    sheet = Image.new("RGB", (width, height), BG)
    draw = ImageDraw.Draw(sheet)
    font = ImageFont.load_default()

    def text_y(strip_h):
        # The default bitmap font is ~11 px tall; centre it in the strip.
        return max(0, (strip_h - 11) // 2)

    for i, screen in enumerate(SCREENS):
        draw.text((i * CELL_W + 6, text_y(HEADER_H)), screen, fill=INK, font=font)

    name = DEF_NAMES.get(def_id, def_id)
    y = HEADER_H
    for mode in MODES:
        draw.text((6, y + text_y(LABEL_H)), "%s - %s" % (name, mode), fill=INK, font=font)
        y += LABEL_H
        for i, screen in enumerate(SCREENS):
            cell = cells[(mode, screen)]
            x = i * CELL_W
            if cell is None:
                draw.rectangle([x, y, x + CELL_W - 1, y + cell_h - 1], fill=PLACEHOLDER)
                draw.text((x + 6, y + 6), "missing", fill=INK, font=font)
            else:
                sheet.paste(cell, (x, y))
        y += cell_h

    out = Path(out_dir) / ("contact-%s.png" % def_id)
    sheet.save(out, format="PNG")
    return out


def main(argv=None):
    ap = argparse.ArgumentParser(
        description="Theme contact sheets from the multi-screen theme matrix."
    )
    ap.add_argument("matrix_dir", help="theme-matrix render dir (def/mode/screen.png)")
    ap.add_argument("--out", default=None, help="output dir (default: the input dir)")
    args = ap.parse_args(argv)

    matrix = Path(args.matrix_dir)
    if not matrix.is_dir():
        ap.error("no such directory: %s" % matrix)
    def_ids = sorted(
        d.name for d in matrix.iterdir()
        if d.is_dir() and ((d / "light").is_dir() or (d / "dark").is_dir())
    )
    if not def_ids:
        print("no theme defs found under %s" % matrix, file=sys.stderr)
        return 1
    out_dir = Path(args.out) if args.out else matrix
    out_dir.mkdir(parents=True, exist_ok=True)
    for def_id in def_ids:
        print("wrote %s" % build_sheet(def_id, matrix / def_id, out_dir))
    return 0


if __name__ == "__main__":
    sys.exit(main())
