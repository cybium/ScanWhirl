#!/usr/bin/env python3
"""Publish only allowlisted original synthetic captures after independent raw verification."""
import json
import os
from pathlib import Path
import re
import shutil
import xml.etree.ElementTree as ET

from cohort_a_result import ACTIONS, settled_group, state
from cohort_inputs import APP, HERE, host_guard, json_in, json_out, need, pins_from, sha

TAGS = (
    "00-library-en-first", "01-library-hi", "02-library-en-restored", "03-gallery-first",
    "04-gallery-light", "05-gallery-dark", "06-gallery-forest", "07-gallery-persisted",
)


def valid_raw(out, name, digest):
    path = out / name
    need(Path(name).name == name and path.is_file() and not path.is_symlink()
         and 0 < path.stat().st_size <= 8_000_000 and re.fullmatch(r"[a-f0-9]{64}", digest or "")
         and sha(path) == digest, "Missing or changed raw synthetic capture")
    if name.endswith(".png"):
        with path.open("rb") as f:
            need(f.read(8) == b"\x89PNG\r\n\x1a\n", "Invalid original native PNG")
    return path


def appearance(root, job, pins, wrapper):
    result = json_in(root / "appearance-library-native.json")
    need(result["status"] == "verified-synthetic-native" and result["product_sha"] == pins["product_sha"]
         and result["apk_sha256"] == pins["apk_sha256"] and result["wrapper_sha"] == wrapper
         and result["run_id"] == os.environ["GITHUB_RUN_ID"] and result["stock_run"] == pins["stock_run"]
         and result["profile"] == "api35-1080x2400-420dpi" and result["synthetic_only"] is True
         and result["merge_evidence"] is False
         and result["stock_reports"] == {k: v["sha256"] for k, v in pins["stock_reports"].items()}
         and result["system"] == "not run: optional real emulator System transition disabled",
         "Unexpected real Appearance proof identity or scope")
    captures = result["captures"]
    need(set(captures) == set(TAGS), "Missing/extra Appearance proof capture")
    actions = [(row["checked_before"], row["visible_after"]) for row in result["language_actions"]]
    need(actions == [("en", "hi"), ("hi", "en")], "No verified native language round trip")
    file_hashes = {}
    for tag in TAGS:
        data = captures[tag]
        for kind in ("png", "xml"):
            name = f"{tag}.{kind}"
            digest = data[kind + "_sha256"]
            valid_raw(root, name, digest)
            file_hashes[name] = digest
        tree = ET.parse(root / f"{tag}.xml").getroot()
        owned = [node for node in tree.iter("node") if node.get("package") == APP]
        need(owned, "No owned app nodes in original native frame")
        if "library" in tag:
            need([node.get("text") for node in owned if node.get("resource-id", "").endswith(":id/swDocName")]
                 == ["e2e-three-pages"], "Raw Library fixture wrong")
        else:
            need(any(n.get("resource-id", "").endswith(":id/themeGalleryRoot") for n in owned),
                 "Raw frame lacks native Theme Gallery")
    light = captures["04-gallery-light"]
    dark = captures["05-gallery-dark"]
    forest = captures["06-gallery-forest"]
    persisted = captures["07-gallery-persisted"]
    need(light["state"]["mode"] == "light" and dark["state"]["mode"] == "dark"
         and light["state"]["palette"] == dark["state"]["palette"]
         and persisted["state"]["mode"] == forest["state"]["mode"] == "dark"
         and forest["state"]["palette"] == persisted["state"]["palette"] != dark["state"]["palette"]
         and light["painted"]["gutter_rgb_mean_median"] - dark["painted"]["gutter_rgb_mean_median"] >= 60
         and all(row["painted"]["accent_samples"] >= 10 for row in (dark, forest, persisted)),
         "Missing switched and persisted painted appearance")
    fixture = json_in(job / "fixture-source.json")
    need(fixture["fixture"] == "e2e-three-pages" and fixture["owned_record_count"] == 1
         and fixture["synthetic_only"] is True and
         fixture["fixture_sha256"] == sha(job / "appearance-seed" / "e2e-three-pages.pdf"),
         "Missing authoritative fictional bootstrap")
    return file_hashes, {"rendered_appearance": result, "fictional_seed": fixture}


def result_proof(root, job, pins, wrapper):
    r = json_in(root / "cohort-a-result-native.json")
    report = json_in(root / "report.json")
    scope = report["mode"]
    need(scope["name"] == "targeted" and scope["scope"] == "full"
         and scope["merge_evidence"] is False and scope["journeys"] == ["w5b_results"]
         and report["verdict"]["merge_evidence"] is False and report["verdict"]["status"] == "PASS"
         and report["sha"] == report["provenance"]["commit"] == pins["product_sha"]
         and report["provenance"]["apk_sha256"] == pins["apk_sha256"]
         and report["leg"] == "small24" and str(report["api"]) == "24" and report["dp_width"] == 320.0
         and report["screen_size"] == [640, 1136] and report["density"] == 2.0,
         "Missing exact successful targeted Compact report")
    need(r["synthetic_only"] is True and r["merge_evidence"] is False
         and r["product_sha"] == pins["product_sha"] and r["apk_sha256"] == pins["apk_sha256"]
         and r["public_documents_listing_unchanged"] is True
         and r["result_action_taps"] == r["share_taps"] == 0, "Wrong native test identity or changed receipt")
    g = r["groups"]
    need(2 <= len(g) <= 7 and r["pager_taps"] == len(g) and
         [rid for members in g for rid in members] == [rid for rid, _ in ACTIONS],
         "Incomplete exact intentional action loop")
    tags = [f"cohort-a-action-group-{n}" for n in range(1, len(g)+1)] + ["cohort-a-first-group-restored"]
    bound, file_hashes, raw_frames = None, {}, []
    for i, tag in enumerate(tags):
        required = [x for x in report["screens"] if x.get("slug") == tag]
        need(len(required) == 1, "Missing one exact actual result frame")
        row = required[0]
        need(row["secure"] is False and row["capture_status"] == "ok"
             and APP + "/com.scanwhirl.app.ui.tools.ToolResultActivity" in row["window"],
             "Result evidence not ordinary owned foreground")
        raw_frames.append({key: row[key] for key in ("slug", "png", "xml")})
        for kind in ("png", "xml"):
            name = row[kind]
            need(re.fullmatch(r"\d+-" + re.escape(tag) + r"\." + kind, name), "Wrong raw proof basename")
            digest = r["capture_sha256"].get(name)
            valid_raw(root, name, digest)
            file_hashes[name] = digest
        tree = ET.parse(root / row["xml"]).getroot()
        evidence = state(tree)
        if bound is None:
            bound = evidence
        _, page, total, observed = settled_group(tree)
        n = i if i < len(g) else 0
        need(evidence == bound and page == n+1 and total == len(g) and observed == g[n],
             "Captured group or output receipt does not match actual XML")
    need(file_hashes == r["capture_sha256"], "Unexpected curated Result capture inventory")
    return file_hashes, {
        "intentional_result_actions": r, "targeted_report_sha256": sha(root / "report.json"),
        "targeted_mode": scope, "curated_frames": raw_frames,
    }


def main():
    pins = pins_from(HERE / "pins.json")
    tmp, wrapper = host_guard(pins)
    job = tmp / "cohort-a-exact"
    kind = os.environ["LEG"]
    need(kind in ("light", "small24"), "Invalid native scope")
    root = job / "native-raw"
    verify = appearance if kind == "light" else result_proof
    hashes, evidence = verify(root, job, pins, wrapper)
    # No raw stock report, console, bootstrap, picker, failed dump or unexpected files.
    export = job / "verified"
    export.mkdir()
    for name, digest in hashes.items():
        src = valid_raw(root, name, digest)
        shutil.copyfile(src, export / name)
        need(sha(export / name) == digest, "Export altered the original capture")
    json_out(export / "muse-cohort-a-exact-native.json", {
        "status": "verified-synthetic-native", "cold_visual_review_required_before_use": True,
        "product_sha": pins["product_sha"], "apk_sha256": pins["apk_sha256"], "wrapper_sha": wrapper,
        "official_apk_artifact_id": pins["apk_artifact_id"], "gate_run": pins["gate_run"],
        "stock_atlas_run": pins["stock_run"],
        "stock_atlas_reports": pins["stock_reports"], "proof_run": os.environ["GITHUB_RUN_ID"],
        "proof_attempt": os.environ["GITHUB_RUN_ATTEMPT"], "leg": kind,
        "synthetic_only": True, "merge_evidence": False, "file_sha256": hashes, "scope": evidence,
    })


if __name__ == "__main__":
    main()
