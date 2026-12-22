"""Prepare/accept only the supplemental synthetic tool-order journey."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys

from tool_order_witness import PRODUCT, PREFIX, ROLE, SLUGS, require

BRANCH = "refs/heads/review/muse-tool-order-native"
STOCK = "51088418215"
JOURNEY = """from tool_order_witness import quick_step, sign_step

LEGS = ("light",)
NEEDS_FIXTURE = True
REQUIRED = []

def walk(ctx):
    ctx.step("tool-order-and-sign", "quick-order-controls",
             ["Synthetic QA", "Quick order"], lambda: quick_step(ctx))
    ctx.step("tool-order-and-sign", "sign-pager-controls",
             ["Synthetic QA", "Sign groups"], lambda: sign_step(ctx))
"""

def guarded():
    digest = os.environ.get("TOOL_ORDER_APK_SHA256", "")
    require(os.environ.get("GITHUB_ACTIONS") == "true"
            and os.environ.get("GITHUB_REPOSITORY") == "cybium/ScanWhirl"
            and os.environ.get("GITHUB_REF") == BRANCH
            and os.environ.get("LEG") == "light"
            and os.environ.get("TOOL_ORDER_PRODUCT_SHA") == PRODUCT
            and os.environ.get("TOOL_ORDER_STOCK_RUN") == STOCK
            and re.fullmatch(r"[0-9a-f]{64}", digest),
            "Not the exact synthetic artifact lane or missing APK digest")
    return digest

def prepare(checkout):
    guarded()
    temp = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    workspace = Path(os.environ["GITHUB_WORKSPACE"]).resolve(strict=True)
    require(checkout != temp and checkout.is_relative_to(temp)
            and checkout != workspace and not checkout.is_relative_to(workspace),
            "Prepare must use a distinct detached runner-temp checkout")
    def git(*args):
        return subprocess.check_output(["git", "-C", str(checkout), *args], text=True).strip()
    require(git("rev-parse", "HEAD") == PRODUCT and not git("status", "--porcelain"),
            "Wrong or changed product revision")
    here = checkout / "tools/e2e"
    helper = Path(__file__).with_name("tool_order_witness.py").read_bytes()
    compile(helper, "<exact supplemental helper>", "exec")
    compile(JOURNEY, "<exact supplemental journey>", "exec")
    with (here / "tool_order_witness.py").open("xb") as f:
        f.write(helper)
    with (here / "journeys/tool_order_native.py").open("x", encoding="utf-8") as f:
        f.write(JOURNEY)

def summary(folder, ready):
    digest = guarded()
    require(not ready.exists() and ready.parent == folder.parent, "Don't overwrite or move unrelated files")
    d = json.loads((folder / "report.json").read_bytes())
    p = d["provenance"]
    require(d["sha"] == p["commit"] == PRODUCT
            and p["event_sha"] == os.environ["GITHUB_SHA"]
            and p["apk_sha256"] == digest and d["leg"] == "light" and int(d["api"]) == 35
            and abs(d["dp_width"] - 411.43) < 1 and d["mode"]["merge_evidence"] is False
            and d["verdict"]["status"] == "PASS", "Nonpassing or mismatched exact source or APK")
    failures = d.get("navigation_errors")
    require(isinstance(failures, list) and not failures and not d.get("crashes"),
            "Synthetic action navigation or isolated app crash failed")
    claims = {PREFIX + s for s in SLUGS}
    captures, members, hashes = {}, {}, {}
    for row in d["screens"]:
        slug = row["slug"]
        if slug not in claims:
            continue
        step = "quick-order-controls" if slug.startswith(PREFIX + "quick-") else "sign-pager-controls"
        require(slug not in captures and row.get("step") == step
                and row.get("secure") is False and row.get("capture_status") == "ok",
                "Invalid, protected or repeated exact witness")
        captures[slug] = {}
        for suffix in ("png", "xml"):
            name = row[suffix]
            require(re.fullmatch(r"[A-Za-z0-9_.-]+\." + suffix, name) and name not in members,
                    "Invalid exact capture member")
            artifact = folder / name
            require(artifact.is_file() and not artifact.is_symlink(), "Exact capture is missing")
            raw = artifact.read_bytes()
            member_sha = hashlib.sha256(raw).hexdigest()
            require(len(raw) > 0 and row.get("file_sha256", {}).get(suffix, member_sha) == member_sha,
                    "Capture hash mismatch")
            members[name], hashes[name], captures[slug][suffix] = raw, member_sha, name
    require(set(captures) == claims and len(members) == 2 * len(claims),
            "Missing required direct action captures")
    stage = ready.with_name(ready.name + ".stage")
    require(not stage.exists(), "Existing incomplete staging directory")
    stage.mkdir()
    for name, raw in members.items():
        (stage/name).write_bytes(raw)
    proof = {"product": PRODUCT, "apk_sha256": digest, "event_sha": p["event_sha"],
             "official_stock_run": int(STOCK), "leg": "light", "dp_width": d["dp_width"],
             "captures": captures, "file_sha256": hashes, "merge_evidence": False,
             "review_needed": "cold actual painted labels and page pixels"}
    (stage / "tool-order-proof.json").write_text(json.dumps(proof, indent=2, sort_keys=True) + "\n",
                                                 encoding="utf-8")
    stage.rename(ready)

if __name__ == "__main__":
    op, path, *extra = sys.argv[1:]
    primary = Path(path).resolve(strict=True)
    if op == "prepare" and not extra:
        prepare(primary)
    elif op == "summary" and len(extra) == 1:
        summary(primary, Path(extra[0]).resolve())
    else:
        raise RuntimeError("Not a supported exact supplemental operation")
