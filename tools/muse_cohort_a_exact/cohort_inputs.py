#!/usr/bin/env python3
"""Authenticate official stock inputs and materialize only named, bounded ZIP members."""
import datetime
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import zipfile

from appearance_library_probe import check_report

REPO = "cybium/ScanWhirl"
REF = "refs/heads/review/muse-cohort-a-exact-native-v2"
HERE = Path(__file__).resolve().parent
FILES = {
    ".github/workflows/muse-cohort-a-exact-native.yml",
    *{"tools/muse_cohort_a_exact/" + item for item in (
        "appearance_library_probe.py", "cohort_a_result.py", "prepare_result_overlay.py",
        "cohort_a_pins.json", "pins.json", "cohort_inputs.py", "verify_native.py",
        "run_hosted.sh", "seed_appearance.py",
    )},
}
LEGS = {"light": 85, "dark": 75, "hindi": 76, "font200": 77, "small24": 77}
STOCK_JOB_NAMES = {
    "light": "atlas (light, 35, pixel_6, x86_64, true)",
    "dark": "atlas (dark, 35, pixel_6, x86_64, adb shell cmd uimode night yes)",
    "hindi": "atlas (hindi, 35, pixel_6, x86_64, adb shell cmd locale set-app-locales com.scanwhirl.app.test --...",
    "font200": "atlas (font200, 35, pixel_6, x86_64, adb shell settings put system font_scale 2.0)",
    "small24": ("atlas (small24, 24, Nexus 4, x86, adb shell wm size 640x1136; "
                "adb shell wm density 320, adb shell..."),
}
APP = "com.scanwhirl.app.test"


def need(condition, message):
    if not condition:
        raise AssertionError(message)


def json_in(path):
    return json.loads(path.read_text(encoding="utf-8"))


def json_out(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def sha(path):
    with path.open("rb") as raw:
        return hashlib.file_digest(raw, "sha256").hexdigest()


def pins_from(path):
    pins = json_in(path)
    for key in ("product_sha", "gate_result_sha256", "shard_result_sha256", "apk_sha256", "stock_w5b_sha256"):
        need(re.fullmatch(r"[a-f0-9]{%s}" % (40 if key == "product_sha" else 64), pins.get(key) or ""),
             "Missing accepted pin: " + key)
    numbers = ("gate_run", "gate_artifact_id", "stock_run", "apk_artifact_id", "apk_bytes", "gate_job_id", "apk_job_id")
    need(all(type(pins[k]) is int and pins[k] > 0 for k in numbers), "Missing exact run/artifact ID or APK size")
    need(pins["gate_run"] != pins["stock_run"], "Gate and Atlas must be independent workflows")
    need(set(pins["stock_reports"]) == set(LEGS), "Pin all five full Atlas legs")
    ids = [pins["gate_artifact_id"], pins["apk_artifact_id"]]
    for leg, report in pins["stock_reports"].items():
        need(type(report["artifact_id"]) is int and report["artifact_id"] > 0
             and type(report["job_id"]) is int and report["job_id"] > 0
             and re.fullmatch(r"[a-f0-9]{64}", report["sha256"] or ""), "Missing exact stock artifact/report: " + leg)
        ids.append(report["artifact_id"])
    need(len(ids) == len(set(ids)), "Artifact IDs must be distinct")
    return pins


def command(args, **kwargs):
    return subprocess.check_output(args, text=True, timeout=60, **kwargs).strip()


def host_guard(pins):
    for key, value in {"GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted", "RUNNER_OS": "Linux",
                       "GITHUB_REPOSITORY": REPO, "GITHUB_EVENT_NAME": "push", "GITHUB_REF": REF}.items():
        need(os.environ.get(key) == value, "Wrong hosted proof scope: " + key)
    workspace = Path(os.environ["GITHUB_WORKSPACE"]).resolve(strict=True)
    tmp = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    need(HERE == workspace / "tools/muse_cohort_a_exact", "Proof code is outside the exact runner checkout")
    git = lambda *args: command(["git", "-C", str(workspace), *args])
    wrapper = git("rev-parse", "HEAD")
    need(wrapper == os.environ.get("GITHUB_SHA") and wrapper != pins["product_sha"], "Wrong wrapper checkout")
    need(git("rev-list", "--parents", "-n1", "HEAD").split() == [wrapper, pins["product_sha"]],
         "Expected one direct child, no merge or unrelated history")
    changed = git("diff", "--name-status", "--no-renames", pins["product_sha"], wrapper).splitlines()
    need(set(changed) == {"A\t" + name for name in FILES}, "Not the exact new proof-only source allowlist")
    need(not git("status", "--porcelain", "--untracked-files=all"), "Evidence files must stay outside the checkout")
    for name in FILES:
        need((workspace / name).is_file() and not (workspace / name).is_symlink(), "Invalid proof source")
    return tmp, wrapper


def api(path):
    return json.loads(command(["gh", "api", path]))


def source_run(number, workflow, pins):
    run = api(f"repos/{REPO}/actions/runs/{number}")
    need(run["id"] == number and run["head_sha"] == pins["product_sha"]
         and run["head_repository"]["full_name"] == REPO and run["repository"]["full_name"] == REPO
         and run["path"].split("@", 1)[0] == f".github/workflows/{workflow}.yml"
         and run["status"] == "completed" and run["conclusion"] == "success",
         "Expected exact completed successful stock " + workflow)
    return run


def live_idle():
    # This supplements the lead's serial queue; it is not a cross-workflow lock.
    for workflow in ("gate", "atlas"):
        for state in ("queued", "in_progress", "waiting", "pending", "requested"):
            active = api(f"repos/{REPO}/actions/workflows/{workflow}.yml/runs?status={state}&per_page=1")
            need(active["total_count"] == 0, "Official heavy workflow still active: " + workflow)


def utc(value):
    return datetime.datetime.fromisoformat(value.replace("Z", "+00:00"))


def artifact(number, label, run, job_id, job_pattern):
    endpoint = f"repos/{REPO}/actions/artifacts/{number}"
    metadata = api(endpoint)
    job = api(f"repos/{REPO}/actions/jobs/{job_id}")
    owner = metadata["workflow_run"]
    need(metadata["id"] == number and metadata["name"] == label and metadata["expired"] is False
         and owner["id"] == run["id"] and owner["head_sha"] == run["head_sha"]
         and owner["repository_id"] == run["repository"]["id"],
         "Artifact not attached to the accepted official run: " + label)
    need(job["id"] == job_id and job["run_id"] == run["id"] and job["head_sha"] == run["head_sha"]
         and job["run_attempt"] == run["run_attempt"]
         and job["status"] == "completed" and job["conclusion"] == "success"
         and re.fullmatch(job_pattern, job["name"])
         and utc(job["started_at"]) <= utc(metadata["created_at"]) <= utc(job["completed_at"]),
         "Archive does not belong to the pinned successful stock job window: " + label)
    return endpoint


def members(endpoint, selected):
    # gh follows the Actions artifact response. Do not extract whole archives or export any logs.
    with tempfile.TemporaryFile(dir=os.environ["RUNNER_TEMP"]) as raw:
        subprocess.run(["gh", "api", endpoint + "/zip"], stdout=raw, check=True, timeout=180)
        raw.seek(0)
        with zipfile.ZipFile(raw) as arc:
            got = {}
            for name, maximum in selected.items():
                hit = [x for x in arc.infolist() if x.filename == name]
                need(len(hit) == 1 and 0 < hit[0].file_size <= maximum, "Wrong archive inventory member: " + name)
                got[name] = arc.read(hit[0])
    return got


def stock_report_path(root, leg):
    return root / ("atlas-" + leg) / leg / "report.json"


def stock_report(report, leg, pins, source):
    check_report(report, leg, pins)
    mode = report["mode"]
    provenance = report["provenance"]
    need(mode["name"] == mode["scope"] == "full" and mode["merge_evidence"] is True and mode["journeys"] == []
         and provenance["commit"] == pins["product_sha"], "Not an unchanged full Atlas leg")
    required = report["required"]
    declared = [item["name"] for item in required["declared"]]
    actual = [row["name"] for row in required["results"]]
    need(len(set(declared)) == LEGS[leg] and set(actual) == set(declared), "Wrong stock required state set")
    need(str(report["api"]) == ("24" if leg == "small24" else "35"), "Wrong official API")
    shape = ([640, 1136], 2.0, 320.0) if leg == "small24" else ([1080, 2400], 2.625, 411.4)
    need((report["screen_size"], report["density"], report["dp_width"]) == shape, "Wrong official profile")
    sources = provenance["files"]
    need(len(sources) == 15 and "tools/e2e/journeys/w5b_results.py" in sources
         and sources["tools/e2e/journeys/w5b_results.py"] == pins["stock_w5b_sha256"], "Wrong stock harness set")
    for name, wanted in sources.items():
        need(re.fullmatch(r"(?:tools/e2e/[a-zA-Z0-9_/]+\.(?:py|sh)|\.github/workflows/atlas\.yml|\.circleci/config\.yml)", name)
             and ".." not in name and re.fullmatch(r"[a-f0-9]{64}", wanted),
             "Invalid stock harness path")
        actual = subprocess.check_output(["git", "-C", str(source), "show", pins["product_sha"] + ":" + name],
                                         timeout=20)
        need(hashlib.sha256(actual).hexdigest() == wanted, "Stock harness blob digest mismatch: " + name)


def prepare_official(pins, tmp, wrapper):
    live_idle()
    workspace = Path(os.environ["GITHUB_WORKSPACE"])
    gate = source_run(pins["gate_run"], "gate", pins)
    stock = source_run(pins["stock_run"], "atlas", pins)
    need(utc(gate["updated_at"]) <= utc(stock["run_started_at"]), "Gate/Atlas order was not serial")
    result = artifact(pins["gate_artifact_id"], "gate-result", gate, pins["gate_job_id"], "verdict")
    actual = members(result, {"gate-result.txt": 131072, "shard-result.txt": 131072})
    for name, key in (("gate-result.txt", "gate_result_sha256"), ("shard-result.txt", "shard_result_sha256")):
        need(hashlib.sha256(actual[name]).hexdigest() == pins[key], "Unexpected stock Gate verdict digest")
    verdicts = [[line for line in blob.decode("utf-8").splitlines() if line.startswith(("GATE ", "TARGETED "))]
                for blob in actual.values()]
    need(len(verdicts[0]) == 1 and verdicts[0] == verdicts[1], "Missing consistent full Gate verdict")
    verdict = re.fullmatch(r"GATE PASS tests=([1-9][0-9]*) failures=0 skipped=0 lint=\[0 errors(?:, \d+ warnings)?\]",
                           verdicts[0][0])
    need(verdict and int(verdict[1]) >= 3800, "Full Gate floor/no failures/skips/lint unmet")
    apk_endpoint = artifact(pins["apk_artifact_id"], "test-apk", stock, pins["apk_job_id"], "build")
    root = tmp / ("cohort-a-stock-" + str(pins["stock_run"]))
    root.mkdir()
    for leg in LEGS:
        row = pins["stock_reports"][leg]
        endpoint = artifact(row["artifact_id"], "atlas-" + leg, stock, row["job_id"],
                            re.escape(STOCK_JOB_NAMES[leg]))
        name = leg + "/report.json"
        report = members(endpoint, {name: 8000000})[name]
        need(hashlib.sha256(report).hexdigest() == row["sha256"], "Official report digest mismatch: " + leg)
        stock_report(json.loads(report), leg, pins, workspace)
        path = stock_report_path(root, leg)
        path.parent.mkdir(parents=True)
        path.write_bytes(report)
    json_out(root / "official-inputs.json", {
        "wrapper_sha": wrapper, "product_sha": pins["product_sha"], "gate_run": pins["gate_run"],
        "gate_tests": int(verdict[1]), "stock_run": pins["stock_run"], "stock_states": sum(LEGS.values()),
        "apk_endpoint": apk_endpoint, "apk_sha256": pins["apk_sha256"], "proof_run": os.environ["GITHUB_RUN_ID"],
        "proof_attempt": os.environ["GITHUB_RUN_ATTEMPT"], "pins_sha256": sha(HERE / "pins.json"),
    })
    with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as f:
        f.write("stock_name=" + root.name + "\n")
        f.write("stock_bundle=cohort-a-official-inputs-" + os.environ["GITHUB_RUN_ATTEMPT"] + "\n")


def emulator_inputs(pins, tmp, wrapper):
    live_idle()
    root = tmp / ("cohort-a-stock-" + str(pins["stock_run"]))
    s = json_in(root / "official-inputs.json")
    expected = {
        "wrapper_sha": wrapper, "product_sha": pins["product_sha"], "gate_run": pins["gate_run"],
        "stock_run": pins["stock_run"], "stock_states": 390,
        "apk_endpoint": f"repos/{REPO}/actions/artifacts/{pins['apk_artifact_id']}",
        "apk_sha256": pins["apk_sha256"], "proof_run": os.environ["GITHUB_RUN_ID"],
        "proof_attempt": os.environ["GITHUB_RUN_ATTEMPT"], "pins_sha256": sha(HERE / "pins.json"),
    }
    need(all(s.get(k) == v for k, v in expected.items()) and s["gate_tests"] >= 3800,
         "Official inputs handoff does not match this exact run/attempt")
    for leg, expected_report in pins["stock_reports"].items():
        path = stock_report_path(root, leg)
        need(sha(path) == expected_report["sha256"], "Reviewed stock report changed during handoff")
        stock_report(json_in(path), leg, pins, Path(os.environ["GITHUB_WORKSPACE"]))
    blob = members(s["apk_endpoint"], {"app-debug.apk": pins["apk_bytes"]})["app-debug.apk"]
    need(len(blob) == pins["apk_bytes"] and hashlib.sha256(blob).hexdigest() == pins["apk_sha256"],
         "Wrong archived APK bytes")
    job = tmp / "cohort-a-exact"
    job.mkdir()
    (job / "app-debug.apk").write_bytes(blob)
    # A commit cannot contain its own SHA. Runtime-only binding comes from the validated direct
    # child proof checkout; it is not a free-form input and never changes committed adapter code.
    json_out(job / "appearance-pins.json", {
        "product_sha": pins["product_sha"], "apk_sha256": pins["apk_sha256"], "apk_bytes": pins["apk_bytes"],
        "stock_run": pins["stock_run"], "wrapper_sha": wrapper, "review_ref": REF,
        "stock_reports": {key: value["sha256"] for key, value in pins["stock_reports"].items()},
        "fixture_name": "e2e-three-pages",
    })
    result = json_in(HERE / "cohort_a_pins.json")
    value = {"product_sha": pins["product_sha"], "gate_run_id": pins["gate_run"], "atlas_run_id": pins["stock_run"],
             "official_apk_artifact_id": pins["apk_artifact_id"], "apk_bytes": pins["apk_bytes"],
             "apk_sha256": pins["apk_sha256"], "stock_w5b_sha256": pins["stock_w5b_sha256"]}
    need(set(result) == set(value) and all(v is None for v in result.values()), "Only the committed disabled template may be used")
    adapter = job / "result-adapter"
    adapter.mkdir()
    for name in ("prepare_result_overlay.py", "cohort_a_result.py"):
        (adapter / name).write_bytes((HERE / name).read_bytes())
    json_out(adapter / "cohort_a_pins.json", value)


if __name__ == "__main__":
    need(len(sys.argv) == 2 and sys.argv[1] in ("official", "runner"), "Choose only a hosted proof stage")
    p = pins_from(HERE / "pins.json")  # null refusal before gh, git checkout or any Android utility
    t, w = host_guard(p)
    (prepare_official if sys.argv[1] == "official" else emulator_inputs)(p, t, w)
