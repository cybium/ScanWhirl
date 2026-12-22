"""Prepare an isolated exact hosted checkout; publish only authorized synthetic evidence."""
from __future__ import annotations
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys

from result_proof_controls import PRODUCT, STOCK, REF, PKG, COMPRESS_SLUGS, BATCH_SLUGS, need
from ocr_witness import SLUGS as OCR_SLUGS

NAMES = ("batch_fixture_stage.py", "ocr_witness.py", "result_proof_controls.py")
SCOPES = {**{s: ("ocr-controls", "OcrEditorActivity") for s in OCR_SLUGS},
          **{s: ("batch-controls", "BatchActivity") for s in BATCH_SLUGS},
          **{s: ("compress-controls", "ToolResultActivity") for s in COMPRESS_SLUGS}}
ENTRY = '''from pathlib import Path
import os
from batch_fixture_stage import stage_batch_fixtures
from result_proof_controls import PRODUCT, STOCK, guard, batch_steps, compress_steps
from ocr_witness import ocr_steps

LEGS = ("light",)
NEEDS_FIXTURE = True
REQUIRED = []

def walk(ctx):
    guard(ctx)
    def batch():
        fixtures = stage_batch_fixtures(ctx, product_tree=Path(__file__).resolve().parents[3], binding={
            "product": PRODUCT, "stock": int(STOCK), "proof": os.environ["GITHUB_SHA"],
            "apk_sha256": os.environ["RESULT_PROOF_APK_SHA256"], "apk_bytes": int(os.environ["RESULT_PROOF_APK_BYTES"]),
        })
        return batch_steps(ctx, fixtures)
    ctx.step("result-controls-proof", "ocr-controls", ["Synthetic", "OCR"], lambda: ocr_steps(ctx))
    ctx.step("result-controls-proof", "batch-controls", ["Synthetic", "Batch"], batch)
    ctx.step("result-controls-proof", "compress-controls", ["Synthetic", "Compress"], lambda: compress_steps(ctx))
'''


def bind():
    env = os.environ
    need(env.get("GITHUB_ACTIONS") == "true" and env.get("RUNNER_ENVIRONMENT") == "github-hosted"
         and env.get("GITHUB_REPOSITORY") == "cybium/ScanWhirl" and env.get("GITHUB_REF") == REF
         and env.get("LEG") == "light" and env.get("RESULT_PROOF_PRODUCT_SHA") == PRODUCT
         and env.get("RESULT_PROOF_STOCK_RUN") == STOCK
         and re.fullmatch(r"[0-9a-f]{40}", env.get("GITHUB_SHA", "")), "Wrong hosted witness context")
    digest = env.get("RESULT_PROOF_APK_SHA256", "")
    need(re.fullmatch(r"[a-f0-9]{64}", digest) and digest != "0"*64, "Missing real official APK pin")
    return digest


def prepare(checkout):
    bind()
    runner = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    workspace = Path(os.environ["GITHUB_WORKSPACE"]).resolve(strict=True)
    need(checkout == runner/"result-controls-exact" and not checkout.is_relative_to(workspace),
         "Exact disposable detached checkout required")
    def git(*args):
        return subprocess.check_output(["git", "-C", str(checkout), *args], text=True).strip()
    need(git("rev-parse","HEAD") == PRODUCT and not git("status", "--porcelain"),
         "Incorrect or edited exact stock source")
    e2e = checkout/"tools/e2e"
    source = Path(__file__).resolve().parent
    for n in NAMES:
        payload = (source/n).read_bytes()
        compile(payload, n, "exec")
        with (e2e/n).open("xb") as output:
            output.write(payload)
    compile(ENTRY, "supplemental entry", "exec")
    with (e2e/"journeys/result_proof_native.py").open("x", encoding="utf-8") as output:
        output.write(ENTRY)


def verify(folder, ready):
    digest=bind()
    runner = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    need(folder == runner/"result-controls-raw" and ready == runner/"result-controls-verified"
         and not ready.exists(), "Invalid exact evidence placement")
    report=json.loads((folder/"report.json").read_bytes())
    prov=report["provenance"]
    need(report["sha"] == prov["commit"] == PRODUCT and prov["event_sha"] == os.environ["GITHUB_SHA"]
         and prov["apk_sha256"] == digest and report["leg"] == "light" and int(report["api"]) == 35
         and abs(report["dp_width"]-411.43) < 1 and report["mode"]["merge_evidence"] is False
         and report["verdict"]["status"] == "PASS", "Failed or mismatched exact Android run")
    need(report.get("navigation_errors") == [] and not report.get("crashes"),
         "No ordinary proof if a required route/interaction failed")
    matches, files, hashes = {}, {}, {}
    for row in report["screens"]:
        slug = row["slug"]
        if slug not in SCOPES:
            continue
        step, activity = SCOPES[slug]
        need(slug not in matches and row.get("step") == step and PKG+"/" in row.get("window", "")
             and activity in row.get("window", "") and row.get("secure") is False
             and row.get("capture_status") == "ok", "Duplicate, wrong owner or protected raw capture")
        matches[slug] = {}
        for ext in ("png","xml"):
            n=row[ext]
            need(re.fullmatch(r"[A-Za-z0-9_.-]+\."+ext,n) and n not in files, "Unsafe raw proof filename")
            item=folder/n
            need(item.is_file() and not item.is_symlink(), "Lost exact proof pair")
            data=item.read_bytes()
            sha=hashlib.sha256(data).hexdigest()
            need(len(data) > 256 and row.get("file_sha256",{}).get(ext,sha) == sha, "Invalid raw proof bytes")
            matches[slug][ext], hashes[n], files[n] = n, sha, data
    need(set(matches)==set(SCOPES) and len(hashes)==2*len(SCOPES), "Incomplete mandatory native evidence")
    stage=ready.with_name(ready.name+".stage")
    stage.mkdir()
    for n,data in files.items():
        (stage/n).write_bytes(data)
    proof={"product":PRODUCT,"event_sha":prov["event_sha"],"official_stock_run":int(STOCK),
           "apk_sha256":digest,"leg":"light","dp_width":report["dp_width"],"merge_evidence":False,
           "captures":matches,"file_sha256":hashes,"review_needed":"actual printed page/controls cold review"}
    (stage/"result-controls-proof.json").write_text(json.dumps(proof,indent=2,sort_keys=True)+"\n",encoding="utf-8")
    stage.rename(ready)


if __name__=="__main__":
    task, path, *out=sys.argv[1:]
    provided=Path(path).resolve(strict=True)
    if task=="prepare" and not out:
        prepare(provided)
    elif task=="verify" and len(out)==1:
        verify(provided,Path(out[0]).resolve())
    else:
        raise RuntimeError("Unsupported evidence runtime action")
