"""Bind the supplement to reviewed source and successful exact stock CI."""
import json
import os
from pathlib import Path
import re
import subprocess
import sys
from urllib.parse import urlencode
from urllib.request import Request, urlopen

REPO = "cybium/ScanWhirl"
DIR = "tools/muse_filter_proof"
ALLOWED = {
    ".github/workflows/muse-filter-native-proof.yml",
    *(f"{DIR}/{p}" for p in (
        "README.md", "pins.json", "provenance.py", "prepare_overlay.py", "copy_name_probe.py",
        "filter_native_probe.py", "run_probe.sh", "verify_evidence.py",
    )),
}
ACTIVE = {"requested", "waiting", "pending", "queued", "in_progress"}


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def unique(rows, condition, message):
    matches = [row for row in rows if condition(row)]
    require(len(matches) == 1, message)
    return matches[0]


def git(*args):
    return subprocess.check_output(["git", *args], text=True).strip()


def api(path, **params):
    token = os.environ.get("READ_TOKEN")
    require(token, "Missing read-only job token")
    req = Request(f"https://api.github.com/repos/{REPO}/{path}?" + urlencode(params), headers={
        "Accept": "application/vnd.github+json",
        "X-GitHub-Api-Version": "2022-11-28",
    })
    req.add_unredirected_header("Authorization", "Bearer " + token)
    with urlopen(req, timeout=20) as response:
        return json.load(response)


def read_pins():
    path = Path(__file__).with_name("pins.json")
    pins = json.loads(path.read_text(encoding="utf-8"))
    require(pins.get("repository") == REPO, "Wrong repository in pins")
    for field, width in (("product_sha", 40), ("apk_sha256", 64)):
        require(re.fullmatch("[0-9a-f]{" + str(width) + "}", pins.get(field) or ""),
                f"{field} is not pinned; draft may not run")
    for field in ("gate_run_id", "atlas_run_id", "apk_artifact_id"):
        require(type(pins.get(field)) is int and pins[field] > 0, f"{field} is not pinned; draft may not run")
    require(pins.get("product_branch") == "redesign/muse-scan-filter-proof", "Wrong product branch")
    require(pins.get("review_branch") == "review/muse-filter-native-" + pins["product_sha"][:7],
            "Wrong review branch")
    require(os.environ.get("GITHUB_REF") == "refs/heads/" + pins["review_branch"],
            "This supplement is isolated to its explicit review ref")
    return pins


def active_only_self():
    current = int(os.environ["GITHUB_RUN_ID"])
    for state in sorted(ACTIVE):
        result = api("actions/runs", status=state, per_page=100)
        require(result["total_count"] <= 100, "Cannot prove CI serialization; too many active runs")
        extras = [row["id"] for row in result["workflow_runs"] if row["id"] != current]
        require(not extras, f"Another workflow is {state}; hold this supplement ({extras})")


def successful_run(pins, key, workflow, expected_jobs):
    run_id = pins[key]
    run = api(f"actions/runs/{run_id}")
    require(run.get("id") == run_id and run["repository"]["full_name"] == REPO and
            run.get("head_sha") == pins["product_sha"] and run.get("head_branch") == pins["product_branch"] and
            run.get("path", "").split("@", 1)[0] == f".github/workflows/{workflow}.yml" and
            run.get("status") == "completed" and run.get("conclusion") == "success",
            f"Pinned official {workflow} is not successful and exact")
    result = api(f"actions/runs/{run_id}/jobs", filter="latest", per_page=100)
    require(result["total_count"] <= 100, "Cannot verify all official jobs")
    jobs = result["jobs"]
    for expected in expected_jobs:
        hit = unique(jobs, lambda j: j["name"] == expected or j["name"].startswith(expected + ","),
                     f"Official {workflow} job missing or ambiguous: {expected}")
        require(hit["conclusion"] == "success", f"Official job failed: {expected}")


def tracked_diff_is_supplement(pins):
    product = pins["product_sha"]
    require(git("rev-parse", "HEAD") == os.environ["GITHUB_SHA"], "Checkout differs from review event")
    subprocess.run(["git", "merge-base", "--is-ancestor", product, "HEAD"], check=True)
    changes = git("diff", "--name-status", "--no-renames", product, "HEAD").splitlines()
    require(set(changes) == {"A\t" + path for path in ALLOWED}, "Unexpected product/check/harness changes")
    for path in sorted(ALLOWED):
        meta = git("ls-tree", "HEAD", "--", path).split()
        require(meta[0:2] == ["100644", "blob"], "Supplement must publish normal text files only")


def validate():
    pins = read_pins()
    active_only_self()
    tracked_diff_is_supplement(pins)
    successful_run(pins, "gate_run_id", "gate", ("verdict",))
    successful_run(pins, "atlas_run_id", "atlas", (
        "build", "atlas (light", "atlas (hindi", "atlas (dark", "atlas (font200", "atlas (small24",
    ))
    artifacts = api(f"actions/runs/{pins['atlas_run_id']}/artifacts", per_page=100)
    require(artifacts["total_count"] <= 100, "Cannot prove unique stock test APK")
    apk = unique(artifacts["artifacts"], lambda a: a["name"] == "test-apk" and not a["expired"],
                 "Stock Atlas test APK is missing or ambiguous")
    require(apk["id"] == pins["apk_artifact_id"], "Existing stock APK artifact ID changed")
    with Path(os.environ["GITHUB_OUTPUT"]).open("a", encoding="utf-8") as out:
        for key, field in (("product", "product_sha"), ("gate_run", "gate_run_id"),
                           ("atlas_run", "atlas_run_id"), ("apk_sha", "apk_sha256")):
            out.write(f"{key}={pins[field]}\n")


def stock_reports():
    pins = read_pins()
    tmp = Path(os.environ["RUNNER_TEMP"])
    folder = tmp / "official-gate"
    verdict = (folder / "gate-result.txt").read_text(encoding="utf-8").strip()
    shard = (folder / "shard-result.txt").read_text(encoding="utf-8").strip()
    # The stock Gate artifact contains shard evidence followed by its one authoritative verdict.
    lines = verdict.splitlines()
    m = re.fullmatch(r"GATE PASS tests=(\d+) failures=0 skipped=0 lint=\[0 errors[^\n]*\]",
                     lines[-1] if lines else "")
    verdict_lines = [row for row in lines if re.match(r"^(?:GATE|TARGETED) (?:PASS|FAIL) ", row)]
    require(verdict == shard and m and len(verdict_lines) == 1 and int(m.group(1)) >= 3800,
            "Full numerical Gate did not pass")
    report_path = tmp / "official-atlas/small24/report.json"
    report = json.loads(report_path.read_text(encoding="utf-8"))
    prov = report["provenance"]
    require(report.get("sha") == prov.get("commit") == prov.get("event_sha") == pins["product_sha"] and
            prov.get("apk_sha256") == pins["apk_sha256"], "Official report differs from candidate APK/source")
    required = report["required"]
    require(report["leg"] == "small24" and str(report["api"]) == "24" and report["dp_width"] == 320.0 and
            report["mode"]["name"] == "full" and report["mode"]["merge_evidence"] is True and
            report["verdict"]["status"] == "PASS" and not required["missing"] and not required["failed"] and
            len(required["declared"]) >= 77, "Successful exact full stock Small24 result not demonstrated")
    print(f"Independent official Gate: {m.group(1)} tests, zero failures/skips/lint errors")
    print("Independent official stock Atlas: five jobs passed; Small24 report is full and exact")


if __name__ == "__main__":
    require(os.environ.get("GITHUB_ACTIONS") == "true" and os.environ.get("GITHUB_REPOSITORY") == REPO,
            "Explicit GitHub-hosted synthetic run only")
    require(len(sys.argv) == 2 and sys.argv[1] in {"validate", "official", "idle"}, "Need an exact stage")
    {"validate": validate, "official": stock_reports, "idle": active_only_self}[sys.argv[1]]()
