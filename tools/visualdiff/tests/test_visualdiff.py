#!/usr/bin/env python3
"""Tests for tools/visualdiff.  Run with:  python -I tests/test_visualdiff.py"""

from __future__ import annotations

import contextlib
import io
import json
import os
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from PIL import Image, ImageDraw  # noqa: E402

import baseline  # noqa: E402
import determinism  # noqa: E402
import vdiff  # noqa: E402


def screen(button_x: int = 20, text_color=(20, 60, 90)):
    """A small synthetic screen: header, body lines, one filled button."""
    image = Image.new("RGB", (160, 120), (245, 245, 245))
    draw = ImageDraw.Draw(image)
    draw.rectangle((10, 8, 150, 22), fill=text_color)
    for y in (34, 44, 54):
        draw.rectangle((10, y, 110, y + 5), fill=(90, 90, 90))
    draw.rectangle((button_x, 80, button_x + 100, 108), fill=(0, 120, 130))
    draw.rectangle((button_x + 12, 90, button_x + 70, 98), fill=(255, 255, 255))
    return image


def write(path: Path, image: Image.Image) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    image.save(path)


class VDiffTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        self.base = self.root / "base"
        self.cand = self.root / "cand"
        write(self.base / "w5d" / "settings.png", screen())
        write(self.cand / "w5d" / "settings.png", screen())

    def tearDown(self):
        self.tmp.cleanup()

    def run_vdiff(self, out_name="out", **kwargs):
        out = self.root / out_name
        argv = [str(self.base), str(self.cand), "--out", str(out)]
        for key, value in kwargs.items():
            if isinstance(value, bool):
                if value:
                    argv.append(f"--{key.replace('_', '-')}")
            else:
                argv += [f"--{key.replace('_', '-')}", str(value)]
        with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
            code = vdiff.main(argv)
        return code, out

    def test_identical_is_clean(self):
        code, out = self.run_vdiff()
        self.assertEqual(code, 0)
        summary = json.loads((out / "summary.json").read_text())
        self.assertEqual(summary["verdict"], "CLEAN")
        self.assertEqual(summary["counts"]["same"], 1)
        self.assertTrue((out / "report.html").is_file())
        self.assertTrue((out / "report.md").is_file())

    def test_moved_button_is_flagged_with_box(self):
        write(self.cand / "w5d" / "settings.png", screen(button_x=24))
        code, out = self.run_vdiff()
        self.assertEqual(code, 1)
        summary = json.loads((out / "summary.json").read_text())
        result = summary["results"][0]
        self.assertEqual(result["status"], "changed")
        self.assertGreater(result["changed_pct"], 0.5)
        self.assertTrue(result["boxes"])
        # The moved 100x28 button: boxes must overlap x=20..124, y=80..108.
        self.assertTrue(
            any(b[0] < 124 and 20 < b[2] and b[1] < 108 and 80 < b[3] for b in result["boxes"])
        )
        diff = Image.open(out / result["diff"]).convert("RGB")
        magenta = sum(1 for p in diff.getdata() if p == (255, 0, 255))
        self.assertGreater(magenta, 100)

    def test_text_colour_change_is_flagged(self):
        write(self.cand / "w5d" / "settings.png", screen(text_color=(200, 0, 0)))
        code, out = self.run_vdiff()
        self.assertEqual(code, 1)
        result = json.loads((out / "summary.json").read_text())["results"][0]
        self.assertEqual(result["status"], "changed")

    def test_isolated_antialiasing_pixels_are_ignored(self):
        image = screen()
        pixels = image.load()
        for i in range(1, 40):
            x = (i * 7) % 155 + 2
            y = (i * 11) % 115 + 2
            p = pixels[x, y]
            pixels[x, y] = (min(255, p[0] + 60), min(255, p[1] + 60), min(255, p[2] + 60))
        write(self.cand / "w5d" / "settings.png", image)
        code, out = self.run_vdiff()
        self.assertEqual(code, 0)
        result = json.loads((out / "summary.json").read_text())["results"][0]
        self.assertEqual(result["status"], "same")

    def test_small_channel_jitter_ignored(self):
        image = screen()
        pixels = image.load()
        for y in range(0, 120, 2):
            for x in range(0, 160, 2):
                p = pixels[x, y]
                pixels[x, y] = tuple(min(255, c + 4) for c in p)
        write(self.cand / "w5d" / "settings.png", image)
        code, _ = self.run_vdiff()
        self.assertEqual(code, 0)

    def test_threshold_zero_flags_jitter(self):
        image = screen()
        pixels = image.load()
        pixels[0, 0] = (250, 250, 250)
        write(self.cand / "w5d" / "settings.png", image)
        code, _ = self.run_vdiff(threshold=0, min_cluster=1)
        self.assertEqual(code, 1)

    def test_new_missing_and_size_changed(self):
        write(self.base / "extra.png", screen())
        write(self.cand / "fresh.png", screen())
        write(self.cand / "w5d" / "settings.png", screen().resize((170, 120)))
        code, out = self.run_vdiff()
        self.assertEqual(code, 1)
        summary = json.loads((out / "summary.json").read_text())
        statuses = {r["path"]: r["status"] for r in summary["results"]}
        self.assertEqual(statuses["extra.png"], "missing")
        self.assertEqual(statuses["fresh.png"], "new")
        self.assertEqual(statuses["w5d/settings.png"], "size-changed")
        self.assertEqual(summary["counts"]["missing"], 1)
        self.assertEqual(summary["counts"]["new"], 1)
        self.assertEqual(summary["counts"]["size-changed"], 1)

    def test_report_sorted_by_change_size(self):
        write(self.base / "small.png", screen())
        write(self.cand / "small.png", screen(text_color=(200, 0, 0)))
        write(self.base / "big.png", screen())
        big = screen()
        ImageDraw.Draw(big).rectangle((10, 28, 150, 74), fill=(220, 40, 80))
        write(self.cand / "big.png", big)
        code, out = self.run_vdiff()
        self.assertEqual(code, 1)
        results = json.loads((out / "summary.json").read_text())["results"]
        flagged = [r for r in results if r["status"] != "same"]
        self.assertEqual(flagged[0]["path"], "big.png")
        self.assertEqual(
            [r["changed_pixels"] for r in flagged],
            sorted((r["changed_pixels"] for r in flagged), reverse=True),
        )
        self.assertIn("big.png", (out / "report.md").read_text())

    def test_missing_directory_is_error(self):
        with contextlib.redirect_stderr(io.StringIO()):
            code = vdiff.main([str(self.root / "nope"), str(self.cand), "--out", str(self.root / "o")])
        self.assertEqual(code, 2)

    def test_empty_directory_is_error(self):
        empty = self.root / "empty"
        empty.mkdir()
        with contextlib.redirect_stderr(io.StringIO()):
            code = vdiff.main([str(empty), str(self.cand), "--out", str(self.root / "o")])
        self.assertEqual(code, 2)

    def test_ignore_glob(self):
        write(self.cand / "w5d" / "settings.png", screen(button_x=24))
        code, out = self.run_vdiff(ignore="w5d/*")
        self.assertEqual(code, 0)


class BaselineTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        self.store = self.root / "store"
        self.candidate = self.root / "candidate"
        write(self.candidate / "w5d-renders" / "a.png", screen())
        write(self.candidate / "w5d-renders" / "b.png", screen(button_x=30))
        (self.candidate / "w5d-renders" / "manifest.txt").write_text("a.png\n")
        self.review = self.root / "REVIEW.md"
        self.review.write_text("# Approved\nlooks good\n", encoding="utf-8")

    def tearDown(self):
        self.tmp.cleanup()

    def promote(self, **overrides):
        kwargs = dict(
            source=self.candidate,
            lane="w5d",
            sha="9b66f939",
            review=self.review,
            store=self.store,
            run_id="46178316058",
        )
        kwargs.update(overrides)
        return baseline.promote(**kwargs)

    def test_promote_manifest_and_list(self):
        dest = self.promote()
        self.assertEqual(dest, self.store / "w5d" / "9b66f939")
        self.assertTrue((dest / "renders" / "w5d-renders" / "a.png").is_file())
        self.assertTrue((dest / "APPROVED.md").is_file())
        manifest = json.loads((dest / "manifest.json").read_text())
        self.assertEqual(manifest["sha"], "9b66f939")
        self.assertEqual(manifest["image_count"], 2)
        self.assertEqual(manifest["file_count"], 3)  # two images + manifest.txt
        import hashlib

        digest = hashlib.sha256((dest / "renders" / "w5d-renders" / "a.png").read_bytes()).hexdigest()
        entry = [f for f in manifest["files"] if f["path"].endswith("a.png")][0]
        self.assertEqual(entry["sha256"], digest)
        self.assertEqual(manifest["review"]["sha256"],
                         hashlib.sha256((dest / "APPROVED.md").read_bytes()).hexdigest())

        with contextlib.redirect_stdout(io.StringIO()) as buf:
            self.assertEqual(baseline.list_baselines(self.store), 0)
        self.assertIn("9b66f939", buf.getvalue())

    def test_verify_detects_tampering(self):
        dest = self.promote()
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(baseline.verify_baseline(dest), 0)
        target = dest / "renders" / "w5d-renders" / "a.png"
        target.write_bytes(target.read_bytes() + b"x")
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(baseline.verify_baseline(dest), 1)

    def test_existing_baseline_requires_force(self):
        self.promote()
        with self.assertRaises(baseline.BaselineError):
            self.promote()
        self.promote(force=True)

    def test_missing_review_rejected(self):
        with self.assertRaises(baseline.BaselineError):
            self.promote(review=self.root / "nope.md")

    def test_lane_traversal_rejected(self):
        with self.assertRaises(baseline.BaselineError):
            self.promote(lane="../escape")
        with self.assertRaises(baseline.BaselineError):
            self.promote(sha="..\\escape")

    def test_empty_candidate_rejected(self):
        empty = self.root / "empty"
        empty.mkdir()
        with self.assertRaises(baseline.BaselineError):
            self.promote(source=empty)

    def test_cli_exit_codes(self):
        with contextlib.redirect_stdout(io.StringIO()):
            code = baseline.main([
                "promote", "--from", str(self.candidate), "--lane", "w5d",
                "--sha", "abc123", "--review", str(self.review), "--store", str(self.store),
            ])
        self.assertEqual(code, 0)
        with contextlib.redirect_stdout(io.StringIO()):
            code = baseline.main(["list", "--store", str(self.store)])
        self.assertEqual(code, 0)
        with contextlib.redirect_stderr(io.StringIO()):
            code = baseline.main(["promote", "--from", str(self.candidate), "--lane", "w5d",
                                  "--sha", "abc123", "--review", str(self.review)])
        self.assertEqual(code, 2)


class DeterminismTests(unittest.TestCase):
    def test_identical_trees_are_byte_identical(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            write(root / "a" / "x.png", screen())
            write(root / "b" / "x.png", screen())
            report = determinism.run(root / "a", root / "b", 12, 6)
            self.assertEqual(report["counts"]["byte-identical"], 1)
            self.assertEqual(report["real_differences"], 0)

    def test_shift_is_reported_different(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            write(root / "a" / "x.png", screen())
            write(root / "b" / "x.png", screen(button_x=24))
            report = determinism.run(root / "a", root / "b", 12, 6)
            self.assertEqual(report["counts"]["different"], 1)
            self.assertEqual(report["real_differences"], 1)

    def test_subthreshold_noise_is_aa_only(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            image = screen()
            pixels = image.load()
            pixels[5, 5] = (pixels[5, 5][0] + 5, pixels[5, 5][1], pixels[5, 5][2])
            write(root / "a" / "x.png", screen())
            write(root / "b" / "x.png", image)
            report = determinism.run(root / "a", root / "b", 12, 6)
            self.assertEqual(report["counts"]["aa-only"], 1)
            self.assertEqual(report["real_differences"], 0)


if __name__ == "__main__":
    unittest.main(verbosity=2)
