"""Non-merge evidence adapter; only a disposable exact GitHub checkout is writable."""
from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys

from cohort_native_witness import PRODUCT, PREFIX, SLUGS


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def replace_once(src, marker, replacement):
    require(src.count(marker) == 1, "Changed or duplicate native proof anchor")
    return src.replace(marker, replacement, 1)


def w5b_rewrite(src):
    src = replace_once(src, "\nLEGS = ", "\nfrom cohort_native_witness import pdf as prove_pdf, photo as prove_photo\n\nLEGS = ")
    for slug, body in (("pdf", "pdf"), ("image", "photo")):
        marker = f'state="w5b-result-{slug}")'
        # The stock general scroll is not a nonmutating gesture on every old proof.
        # Return from each targeted step after exercising the exact independent buttons.
        src = replace_once(src, marker, marker + f"\n        return prove_{body}(ctx)")
    compile(src, "<disposable-w5b>", "exec")
    return src


LIBRARY = '''from cohort_native_witness import library, passport

LEGS = ("light",)
NEEDS_FIXTURE = True
REQUIRED = []

def walk(ctx):
    ctx.step("independent-actions", "library-controls",
             ["Synthetic QA", "Library controls"], lambda: library(ctx))
    ctx.step("independent-actions", "passport-direct-control",
             ["Synthetic QA", "Create", "Passport"], lambda: passport(ctx), required=False)
'''


def prepare(root, leg):
    require(os.environ.get("GITHUB_ACTIONS") == "true"
            and os.environ.get("GITHUB_REPOSITORY") == "cybium/ScanWhirl"
            and os.environ.get("GITHUB_REF") == "refs/heads/review/muse-independent-actions-native",
            "Must be exact hosted synthetic review branch")
    temp = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    workspace = Path(os.environ["GITHUB_WORKSPACE"]).resolve(strict=True)
    require(root.is_relative_to(temp) and root != temp and root != workspace
            and not root.is_relative_to(workspace), "Never change main checkout")
    def git(*args):
        return subprocess.check_output(["git", "-C", str(root), *args], text=True).strip()
    require(git("rev-parse", "HEAD") == PRODUCT and not git("status", "--porcelain"), "Bad product revision")
    here = root / "tools/e2e"
    helper = here / "cohort_native_witness.py"
    with helper.open("xb") as out:
        out.write(Path(__file__).with_name(helper.name).read_bytes())
    if leg == "light":
        compile(LIBRARY, "<disposable-library-journey>", "exec")
        with (here / "journeys/cohort_library.py").open("x", encoding="utf-8") as f:
            f.write(LIBRARY)
    else:
        path = here / "journeys/w5b_results.py"
        path.write_text(w5b_rewrite(path.read_text(encoding="utf-8")), encoding="utf-8")


def summary(folder, leg):
    report = json.loads((folder / "report.json").read_bytes())
    provenance = report["provenance"]
    require(report["sha"] == provenance["commit"] == PRODUCT
            and provenance["event_sha"] == os.environ["GITHUB_SHA"]
            and provenance["apk_sha256"] == os.environ["COHORT_APK_SHA256"]
            and report["leg"] == leg
            and int(report["api"]) == (35 if leg == "light" else 24)
            and abs(report["dp_width"] - (411.43 if leg == "light" else 320)) <= 1
            and report["mode"]["merge_evidence"] is False and report["verdict"]["status"] == "PASS",
            "Unauthenticated or nonpassing synthetic supplemental report")
    claims = {PREFIX + slug for slug in SLUGS[leg]}
    optional = {"cohort-passport-create-before", "cohort-passport-preset-selected", "cohort-passport-return"}
    screen_slugs = {item["slug"] for item in report["screens"]}
    require(isinstance(report.get("navigation_errors"), list), "Unrecognized Atlas navigation evidence")
    action_errors = {entry.get("slug"): entry.get("error") for entry in report["navigation_errors"]}
    passport = (leg == "light" and optional <= screen_slugs and "passport-direct-control" not in action_errors)
    if passport:
        claims.update(optional)
    captures = {}
    hashes = {}
    for frame in report["screens"]:
        key = frame["slug"]
        if key not in claims:
            continue
        require(key not in captures and frame.get("capture_status") == "ok"
                and frame.get("secure") is False, f"Missing, protected or duplicate witness {key}")
        related = {}
        for kind in ("png", "xml"):
            filename = frame[kind]
            require(re.fullmatch(r"[A-Za-z0-9_.-]+", filename)
                    and filename.endswith("." + kind), "Unexpected artifact member")
            raw = (folder / filename).read_bytes()
            actual = hashlib.sha256(raw).hexdigest()
            require(frame.get("file_sha256", {}).get(kind, actual) == actual, "Reported capture digest mismatch")
            related[kind] = filename
            hashes[filename] = actual
        if key in optional:
            require(frame.get("step") == "passport-direct-control", "Wrong owner step for Passport witness")
        captures[key] = related
    require(set(captures) == claims and len(hashes) == 2 * len(claims), "Incomplete exact actions")
    proof = {"product": PRODUCT, "apk_sha256": provenance["apk_sha256"], "event_sha": provenance["event_sha"],
             "official_stock_run": int(os.environ["COHORT_STOCK_RUN"]), "leg": leg, "dp_width": report["dp_width"],
             "captures": captures, "file_sha256": hashes, "merge_evidence": False,
             "passport_direct": "initial preset and return proved" if passport else
                 ("not established" if leg == "light" else "not in scope"),
             "passport_navigation_error": action_errors.get("passport-direct-control") if leg == "light" else None}
    (folder / "independent-actions-proof.json").write_text(json.dumps(proof, indent=2, sort_keys=True) + "\n", encoding="utf-8")


if __name__ == "__main__":
    operation, source, scope = sys.argv[1:]
    require(operation in ("prepare", "summary") and scope in SLUGS, "Unexpected review lane")
    {"prepare": prepare, "summary": summary}[operation](Path(source).resolve(strict=True), scope)
