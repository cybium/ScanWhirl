"""Generate fictional workshop handouts for ScanWhirl Add Photos / Crop proof.

No dependencies, external assets, document scans, devices, or source-tree changes.
Coordinates in the generated manifest are zero-based; boxes are left/top inclusive.
"""
import argparse
import hashlib
import json
import struct
import zlib
from pathlib import Path

W, H = 800, 1080
PAPER = (253, 251, 245)
INK = (24, 38, 53)
SOFT = (68, 79, 92)
LINE = (210, 216, 215)
FILL = (235, 239, 237)
WHITE = (255, 255, 255)
A_TONE = (19, 103, 116)
B_TONE = (48, 69, 146)
C_TONE = (117, 63, 111)
CUT_LEFT = (214, 42, 81)
CUT_BOTTOM = (211, 121, 17)
KEEP_TOP = (18, 138, 81)
KEEP_RIGHT = (22, 46, 71)

# Original 5x7 capitals, each digit is one mask for a row. No font loading.
GLYPHS = {
    "A": (14, 17, 17, 31, 17, 17, 17), "B": (30, 17, 17, 30, 17, 17, 30),
    "C": (14, 17, 16, 16, 16, 17, 14), "D": (30, 17, 17, 17, 17, 17, 30),
    "E": (31, 16, 16, 30, 16, 16, 31), "F": (31, 16, 16, 30, 16, 16, 16),
    "G": (14, 17, 16, 23, 17, 17, 15), "H": (17, 17, 17, 31, 17, 17, 17),
    "I": (14, 4, 4, 4, 4, 4, 14), "J": (7, 2, 2, 2, 2, 18, 12),
    "K": (17, 18, 20, 24, 20, 18, 17), "L": (16, 16, 16, 16, 16, 16, 31),
    "M": (17, 27, 21, 21, 17, 17, 17), "N": (17, 17, 25, 21, 19, 17, 17),
    "O": (14, 17, 17, 17, 17, 17, 14), "P": (30, 17, 17, 30, 16, 16, 16),
    "Q": (14, 17, 17, 17, 21, 18, 13), "R": (30, 17, 17, 30, 20, 18, 17),
    "S": (15, 16, 16, 14, 1, 1, 30), "T": (31, 4, 4, 4, 4, 4, 4),
    "U": (17, 17, 17, 17, 17, 17, 14), "V": (17, 17, 17, 17, 17, 10, 4),
    "W": (17, 17, 17, 21, 21, 27, 17), "X": (17, 17, 10, 4, 10, 17, 17),
    "Y": (17, 17, 10, 4, 4, 4, 4), "Z": (31, 1, 2, 4, 8, 16, 31),
    "0": (14, 17, 19, 21, 25, 17, 14), "1": (4, 12, 4, 4, 4, 4, 14),
    "2": (14, 17, 1, 2, 4, 8, 31), "3": (30, 1, 1, 14, 1, 1, 30),
    "4": (2, 6, 10, 18, 31, 2, 2), "5": (31, 16, 16, 30, 1, 1, 30),
    "6": (14, 16, 16, 30, 17, 17, 14), "7": (31, 1, 2, 4, 8, 8, 8),
    "8": (14, 17, 17, 14, 17, 17, 14), "9": (14, 17, 17, 15, 1, 1, 14),
    "/": (1, 1, 2, 4, 8, 16, 16), "-": (0, 0, 0, 14, 0, 0, 0),
    ".": (0, 0, 0, 0, 0, 12, 12), " ": (0, 0, 0, 0, 0, 0, 0),
}

PAGES = (
    ("A", "Measure twice", A_TONE, (
        ("A / CHECK THE PLAN", "WRITE ONE ASSUMPTION BEFORE YOU MEASURE."),
        ("A / PICK TWO POINTS", "MARK BOTH ENDS WITH A SHORT PENCIL LINE."),
        ("A / COMPARE THE READINGS", "REPEAT THE SAME STEP FROM THE FAR END."),
    )),
    ("B", "Read the edges", B_TONE, (
        ("B / FIND THE WHOLE SHEET", "KEEP THE BRACKET IN THE UPPER RIGHT."),
        ("B / LEAVE ROOM AT THE TOP", "USE THE INSIDE EDGE OF EACH GUIDE."),
        ("B / CHECK WHAT CHANGED", "THE TRAINING MARKS ARE NOT THE HANDOUT."),
    )),
    ("C", "Record the result", C_TONE, (
        ("C / PICK THE FINAL VERSION", "GIVE THE VERSION A SHORT UNIQUE TITLE."),
        ("C / ADD ONE MEASUREMENT", "PUT THE UNIT BESIDE THE NUMBER."),
        ("C / FILE THE RESULT", "KEEP THE THREE HANDOUTS IN ORDER."),
    )),
)

# B coordinates in the original file. A same-size but misplaced crop cannot pass.
TARGET_B = (112, 64, 768, 970)
MARKS = {
    "page_band": ((590, 130), B_TONE),
    "keep_green_top": ((670, 97), KEEP_TOP),
    "keep_green_turn": ((718, 112), KEEP_TOP),
    "keep_navy_right": ((731, 163), KEEP_RIGHT),
    "cut_pink_left": ((56, 551), CUT_LEFT),
    "cut_amber_bottom": ((367, 1019), CUT_BOTTOM),
}
MARK_BOXES = {
    "keep_green_top": (643, 79, 736, 119),
    "keep_green_turn": (699, 119, 736, 149),
    "keep_navy_right": (714, 149, 751, 183),
    "cut_pink_left": (28, 504, 84, 620),
    "cut_amber_bottom": (294, 994, 494, 1044),
}
# Interior sample for the green joint above the bend.
MARKS["keep_green_turn"] = ((718, 130), KEEP_TOP)

class Raster:
    def __init__(self, width=W, height=H):
        self.w, self.h = width, height
        self.rgb = bytearray(bytes(PAPER) * (width * height))

    def rect(self, x0, y0, x1, y1, rgb):
        if not (0 <= x0 < x1 <= self.w and 0 <= y0 < y1 <= self.h):
            raise ValueError(("rectangle outside the sheet", x0, y0, x1, y1))
        run = bytes(rgb) * (x1 - x0)
        for y in range(y0, y1):
            offset = 3 * (y * self.w + x0)
            self.rgb[offset:offset + len(run)] = run

    def text(self, x, y, label, scale=2, rgb=INK):
        for c in label.upper():
            for row, bits in enumerate(GLYPHS[c]):
                for col in range(5):
                    if bits & (16 >> col):
                        u, v = x + col * scale, y + row * scale
                        self.rect(u, v, u + scale, v + scale, rgb)
            x += 6 * scale

    def sample(self, x, y):
        i = 3 * (y * self.w + x)
        return tuple(self.rgb[i:i + 3])

    def crop(self, box):
        x0, y0, x1, y1 = box
        part = Raster(x1 - x0, y1 - y0)
        for y in range(part.h):
            offset = 3 * ((y0 + y) * self.w + x0)
            part.rgb[y * part.w * 3:(y + 1) * part.w * 3] = self.rgb[offset:offset + 3 * part.w]
        return part

def handout(index):
    key, title, tone, blocks = PAGES[index]
    r = Raster()
    r.rect(136, 118, 618, 184, tone)
    r.text(158, 141, "WORKSHOP 17 / FIELD NOTES", 2, WHITE)
    r.text(140, 221, title, 5)
    r.text(142, 275, f"PRACTICE HANDOUT / {key}{index + 1}", 2, SOFT)
    r.rect(140, 315, 652, 319, tone)
    for i, (heading, line) in enumerate(blocks):
        y = 350 + i * 148
        r.rect(140, y, 160, y + 38, tone)
        r.text(176, y + 4, heading, 3)
        r.text(176, y + 51, line, 2, SOFT)
        r.rect(176, y + 91, 656, y + 93, LINE)
    r.rect(140, 796, 657, 894, FILL)
    r.text(155, 814, "ONE THING TO KEEP", 2, INK)
    r.rect(155, 864, 637, 866, LINE)
    r.text(142, 916, f"PRACTICE MATERIAL / PAGE {index + 1} OF 3", 2, SOFT)
    if key == "B":
        for name, box in MARK_BOXES.items():
            r.rect(*box, MARKS[name][1])
        # These rails make the left and bottom marks recognisable as trim guides.
        r.rect(55, 620, 61, 669, CUT_LEFT)
        r.rect(248, 1016, 294, 1022, CUT_BOTTOM)
    else:
        # Distinct, non-overlapping companion shapes for the surrounding sheets.
        if key == "A":
            r.rect(668, 120, 733, 156, tone)
            r.rect(699, 156, 733, 198, tone)
        else:
            r.rect(664, 121, 699, 190, tone)
            r.rect(699, 156, 740, 190, tone)
    return r

def chunk(tag, data):
    return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data))

def png(r):
    stride = r.w * 3
    rows = b"".join(b"\0" + r.rgb[i:i + stride] for i in range(0, len(r.rgb), stride))
    # Canonical zlib stream using stored blocks. Pin the actual decoded
    # artwork without assuming the runner's compressor matches this host.
    packed = bytearray(b"\x78\x01")
    for start in range(0, len(rows), 32768):
        piece = rows[start:start + 32768]
        packed += bytes([int(start + len(piece) == len(rows))])
        packed += struct.pack("<HH", len(piece), 0xffff ^ len(piece)) + piece
    packed += struct.pack(">I", zlib.adler32(rows))
    return (b"\x89PNG\r\n\x1a\n"
            + chunk(b"IHDR", struct.pack(">IIBBBBB", r.w, r.h, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", packed) + chunk(b"IEND", b""))

def decode_for_check(data):
    assert data[:8] == b"\x89PNG\r\n\x1a\n"
    pos, pieces = 8, []
    width = height = 0
    while pos < len(data):
        count, tag = struct.unpack_from(">I4s", data, pos)
        body = data[pos + 8:pos + 8 + count]
        crc = struct.unpack_from(">I", data, pos + 8 + count)[0]
        assert zlib.crc32(tag + body) == crc
        if tag == b"IHDR":
            width, height, depth, mode, c, f, i = struct.unpack(">IIBBBBB", body)
            assert (depth, mode, c, f, i) == (8, 2, 0, 0, 0)
        elif tag == b"IDAT":
            pieces.append(body)
        elif tag == b"IEND":
            assert count == 0 and pos + 12 == len(data)
            break
        pos += 12 + count
    raw = zlib.decompress(b"".join(pieces))
    stride = width * 3 + 1
    assert len(raw) == stride * height and all(raw[y * stride] == 0 for y in range(height))
    r = Raster(width, height)
    r.rgb[:] = b"".join(raw[i + 1:i + stride] for i in range(0, len(raw), stride))
    return r

def count_color(r, color):
    # Aligned triples only, not a substring in an adjacent RGB pixel.
    return sum(pixel == color for pixel in zip(r.rgb[::3], r.rgb[1::3], r.rgb[2::3]))

def offset(pt, crop):
    return pt[0] - crop[0], pt[1] - crop[1]

def checks(pngs):
    assert len(set(pngs)) == len(PAGES)
    decoded = [decode_for_check(b) for b in pngs]
    for i, r in enumerate(decoded):
        assert (r.w, r.h) == (W, H)
        assert r.sample(590, 130) == PAGES[i][2]
        assert png(handout(i)) == pngs[i]
    b = decoded[1]
    for (point, color) in MARKS.values():
        assert b.sample(*point) == color
    good = b.crop(TARGET_B)
    assert (good.w, good.h) == (656, 906)
    for name, (point, color) in MARKS.items():
        if name.startswith("cut_"):
            assert count_color(good, color) == 0
        else:
            assert good.sample(*offset(point, TARGET_B)) == color
    wrong = b.crop((0, 120, 656, 1026))
    assert (wrong.w, wrong.h) == (good.w, good.h)
    assert count_color(wrong, CUT_LEFT) > 0 and count_color(wrong, CUT_BOTTOM) > 0
    assert count_color(wrong, KEEP_RIGHT) == 0

def manifest(pngs):
    x0, y0, x1, y1 = TARGET_B
    return {
        "fixture": "workshop-17-crop-registration-v1",
        "fictional": True,
        "image_size_px": [W, H],
        "page_order_for_proof": ["01-A-measure.png", "02-B-edges.png", "03-C-record.png"],
        "sha256_png": {name: hashlib.sha256(data).hexdigest() for name, data in zip(NAMES, pngs)},
        "unique_band_probe_xy": [590, 130],
        "unique_band_rgb_in_file_order": [item[2] for item in PAGES],
        "crop_page": "02-B-edges.png",
        "expected_B_reference_crop_xyxy": TARGET_B,
        "expected_output_size_px": [x1 - x0, y1 - y0],
        "actual_gesture_tolerance_suggestion_source_pixels": 12,
        "probe_center_sample_square_px": 13,
        "page_B_marks": {
            label: {"source_xy": xy, "rgb": rgb, "source_box_xyxy": MARK_BOXES.get(label),
                    "expected_output_xy": None if label.startswith("cut_") else offset(xy, TARGET_B)}
            for label, (xy, rgb) in MARKS.items()
        },
        "checks": {
            "sha_is_for_lossless_input_png_only": True,
            "same_size_wrong_placement_rejected_by_markers": True,
            "colors_in_rendered_or_reencoded_outputs_are_approximate": True,
        },
    }

NAMES = ("01-A-measure.png", "02-B-edges.png", "03-C-record.png")

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path, help="Write to a NEW output directory; omit for dry check.")
    args = parser.parse_args()
    tiles = [png(handout(i)) for i in range(len(PAGES))]
    checks(tiles)
    metadata = json.dumps(manifest(tiles), indent=2, sort_keys=True) + "\n"
    if args.out is not None:
        args.out.mkdir(parents=False, exist_ok=False)
        for name, data in zip(NAMES, tiles):
            (args.out / name).write_bytes(data)
        (args.out / "registration.json").write_text(metadata, encoding="utf-8", newline="\n")
    else:
        print(metadata, end="")

if __name__ == "__main__":
    main()
