"""Retain only the targeted native PNG/XML pairs and a reproducible receipt."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import struct
import subprocess
import sys
import xml.etree.ElementTree as ET

import copy_name_probe as compact
import filter_native_probe as modern
from prepare_overlay import rewritten
from provenance import read_pins, require

LIGHT = {
    "grey-preview-not-applied": "ScanReviewActivity",
    "original-same-frame": "ScanReviewActivity",
    "grey-restored-same-frame": "ScanReviewActivity",
    "cancel-returned-unsaved": "ScanReviewActivity",
    "undo-restored-unsaved": "ScanReviewActivity",
}
SMALL24 = {
    "copy-name-before-any-edit": "StampEditorActivity",
    "j34-receipt": "StampEditorActivity",
    "j34-hide-result": "ToolResultActivity",
}


def sha(data):
    return hashlib.sha256(data).hexdigest()


def read_json(path):
    return json.loads(path.read_text(encoding="utf-8"))


def git(work, *args):
    return subprocess.check_output(["git", "-C", str(work), *args])


def canonical_harness(work, pins, report, leg):
    product = pins["product_sha"]
    root = "tools/e2e"
    tracked = git(work, "ls-tree", "-r", "--name-only", product, f"{root}/journeys").decode().splitlines()
    expected = {p for p in tracked if p.endswith(".py")} | {
        f"{root}/atlas.py", f"{root}/atlas.sh", f"{root}/uitool.py",
        f"{root}/make_pdf.py", f"{root}/test_atlas.py", ".github/workflows/atlas.yml", ".circleci/config.yml",
    }
    files = report["provenance"]["files"]
    require(set(files) == expected, "Report did not describe the exact known stock harness")
    hook = "scan_review.py" if leg == "light" else "j34_editor.py"
    target = f"{root}/journeys/{hook}"
    for name in sorted(expected):
        original = git(work, "show", f"{product}:{name}")
        data = rewritten(original.decode("utf-8").replace("\r\n", "\n").replace("\r", "\n"), leg)[0].encode() if name == target else original
        require(files[name] == sha(data) == sha((work / name).read_bytes()), f"Unexpected harness at {name}")
    return files


def captured(report, out, wanted):
    indexed = {}
    for slug, activity in wanted.items():
        rows = [r for r in report["screens"] if r.get("slug") == slug]
        require(len(rows) == 1, f"Ambiguous or missing native capture: {slug}")
        row = rows[0]
        require(row.get("capture_status") == "ok" and not row.get("secure") and
                activity in row.get("window", "") and modern.APP + "/" in row["window"],
                f"Not exact app-owned, unprotected synthetic capture: {slug}")
        paths = []
        for extension in ("png", "xml"):
            filename = row[extension]
            require(Path(filename).name == filename and filename.endswith("." + extension),
                    "Non-native artifact path")
            path = out / filename
            require(path.is_file() and not path.is_symlink(), "Native evidence file missing")
            paths.append(path)
        png, xml = paths
        png_bytes = png.read_bytes()
        require(len(png_bytes) > 1024 and png_bytes[:8] == b"\x89PNG\r\n\x1a\n",
                "PNG not captured or badly formed")
        size = list(struct.unpack(">II", png_bytes[16:24]))
        indexed[slug] = {"row": row, "png": png, "xml": xml, "size": size,
                         "tree": ET.parse(xml).getroot()}
    require(sorted(indexed, key=lambda slug: indexed[slug]["row"]["n"]) == list(wanted),
            "Action evidence not captured in chronological order")
    return indexed


def verify_light(indexed, out, pins):
    frames = (
        ("grey-preview-not-applied", "Grey"),
        ("original-same-frame", "Original"),
        ("grey-restored-same-frame", "Grey"),
    )
    viewports, samples = [], []
    for slug, mode in frames:
        frame = indexed[slug]
        viewport = modern.sheet_frame(frame["tree"], mode)
        viewports.append(viewport)
        samples.append(modern.samples(frame["png"], viewport))
    initial, original, restored = samples
    require(viewports[0] == viewports[1] == viewports[2] and
            initial == restored and all(max(p)-min(p) <= 3 for p in initial) and
            modern.coloured(original) >= 18 and any(20 < max(pixel) < 230 for pixel in initial),
            "Paired frame pixels or viewport not independently reproduced")
    cancelled = modern.review_identity(indexed["cancel-returned-unsaved"]["tree"], "Not saved yet")
    undone = modern.review_identity(indexed["undo-restored-unsaved"]["tree"], "Not saved yet")
    require(cancelled is not None and cancelled == undone, "Different unsaved result after Cancel and Undo")
    path = out / "filter-native-observation.json"
    observation = read_json(path)
    require(observation["apk_sha256"] == pins["apk_sha256"] and observation["merge_evidence"] is False and
            all(observation.get(key) is True for key in ("same_frame", "cancel_same_review", "apply_then_undo")) and
            observation["compare_pixels_sampled"] == len(original) == 25 and
            observation["original_coloured_samples"] == modern.coloured(original) and
            observation["grey_coloured_samples"] == modern.coloured(initial) and
            "Edited" in observation["edited_status_before_undo"],
            "Real Apply/Edited/Undo and independent pixel measurements do not agree")
    return path


def verify_small24(indexed, report, out):
    first = indexed["copy-name-before-any-edit"]
    measured = compact.check_tree(first["tree"])
    path = out / "copy-name-observation.json"
    observation = read_json(path)
    require(all(observation.get(key) is False for key in ("ime_shown_before", "ime_shown_after",
                "field_tapped", "typing_exercised", "merge_evidence")) and
            all(observation[k] == v for k, v in measured.items()) and first["row"]["screen_size"] == compact.DIMENSIONS,
            "Name entry, 320dp bounds or first-observation IME check not authenticated")
    receipt = indexed["j34-receipt"]
    text = compact.node(receipt["tree"], "swSheetMessage").get("text", "")
    title = compact.node(receipt["tree"], "swSheetTitle").get("text", "")
    keep = compact.node(receipt["tree"], "swSheetPrimary")
    require(title == "Redacted copy saved" and
            text == f"{compact.COPY_NAME} saved. Original still has private details." and
            keep.get("text") == "Keep original" and modern.actionable(keep),
            "Existing real fictional receipt did not identify the original-kept action")
    result = indexed["j34-hide-result"]
    n = compact.node(result["tree"], "toolResultName")
    route = [x.get("text", "") for x in result["tree"].iter("node") if x.get("package") == compact.APP]
    require(compact.COPY_NAME in n.get("text", "") and "original kept" in n.get("text", "") and
            "Hide info" in route and "PDF ready" in route and any(t.startswith("3 pages") for t in route),
            "Actual result does not identify the same fictional copy and retained original")
    mandatory = {r["name"]: r for r in report["required"]["results"]}
    for slug in ("j34-receipt", "j34-hide-result"):
        row = mandatory[slug]
        got = indexed[slug]
        require(row["status"] == "captured" and
                all(row[k] == got[k].name for k in ("png", "xml")) and
                row["sha256"] == sha(got["png"].read_bytes()) and
                row["xml_sha256"] == sha(got["xml"].read_bytes()),
                "Stock mandatory J34 evidence or exact capture hash is missing")
    return path


def main(work, out, verified):
    pins = read_pins()
    leg = os.environ["LEG"]
    journey, sdk, width = {"light": ("scan_review", "35", 411),
                           "small24": ("j34_editor", "24", 320)}[leg]
    report = read_json(out / "report.json")
    provenance = report["provenance"]
    require(report.get("sha") == provenance.get("commit") == pins["product_sha"] and
            provenance.get("event_sha") == os.environ["GITHUB_SHA"] and
            provenance.get("apk_sha256") == pins["apk_sha256"] and
            report["leg"] == leg and str(report["api"]) == sdk and abs(report["dp_width"] - width) <= 1.0 and
            report["mode"]["name"] == "targeted" and report["mode"]["journeys"] == [journey] and
            report["mode"]["merge_evidence"] is False and report["verdict"]["status"] == "PASS" and
            not report["required"]["missing"] and not report["required"]["failed"],
            "Supplement must keep stock targeted checks, provenance, dimensions and non-release status")
    files = canonical_harness(work, pins, report, leg)
    frames = captured(report, out, LIGHT if leg == "light" else SMALL24)
    observed = verify_light(frames, out, pins) if leg == "light" else verify_small24(frames, report, out)
    verified.mkdir(exist_ok=False)
    manifest = {
        "official_gate": pins["gate_run_id"], "official_full_atlas": pins["atlas_run_id"],
        "test_apk_artifact_id": pins["apk_artifact_id"],
        "product_sha": pins["product_sha"], "test_apk_sha256": pins["apk_sha256"],
        "supplemental_run": int(os.environ["GITHUB_RUN_ID"]), "supplemental_sha": os.environ["GITHUB_SHA"],
        "leg": leg, "api": sdk, "dp_width": report["dp_width"],
        "official_release_evidence": False, "real_user_documents": False,
        "harness_sha256": files, "captures": {}, "file_sha256": {},
    }
    for slug, data in frames.items():
        manifest["captures"][slug] = {"png": data["png"].name, "xml": data["xml"].name,
                                       "actual_png_size": data["size"],
                                       "logical_screen_size": data["row"]["screen_size"]}
        for kind in ("png", "xml"):
            path = data[kind]
            shutil.copyfile(path, verified / path.name)
            manifest["file_sha256"][path.name] = sha((verified / path.name).read_bytes())
    shutil.copyfile(observed, verified / observed.name)
    manifest["file_sha256"][observed.name] = sha((verified / observed.name).read_bytes())
    (verified / "synthetic-native-proof.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    print(f"Verified {len(frames)} native synthetic PNG/XML pairs on {leg}; not release evidence")


if __name__ == "__main__":
    require(os.environ.get("GITHUB_ACTIONS") == "true" and os.environ.get("GITHUB_REPOSITORY") == "cybium/ScanWhirl",
            "Explicit GitHub-hosted synthetic run only")
    require(len(sys.argv) == 4, "Require disposable worktree, capture directory, and verified output directory")
    main(*map(Path, sys.argv[1:]))
