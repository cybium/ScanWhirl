"""Bound diagnostic source, fixture adapter, host, APK and public output."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys

from muse_reasons_monitor import CATEGORIES, DISPATCH, EVENTS, LOG_STATUS, STAGES, TRACE_NAME, classify

BASE = "c1cd92373b7e4a5a7382d7ca38aa68998e206314"
HISTORICAL = "6ba924155dcedc5fb51a5fc94ba9895bcc19e573"
REPO = "cybium/ScanWhirl"
BRANCH = "refs/heads/review/muse-review-handoff-reasons-c1cd923"
OLD_ADAPTER = "tools/muse_review_handoff_proof/muse_review_handoff.py"
OLD_BLOB = "3bc7fd06249442116c8c9ae543003f50009042bb"
TOOLS = "tools/muse_review_handoff_reasons"
SLUG = "muse_review_handoff_reasons"
TARGET = f"tools/e2e/journeys/{SLUG}.py"
MONITOR = "tools/e2e/muse_reasons_monitor.py"
APPS = {
    "app/src/main/java/com/scanwhirl/app/ui/DocumentViewerActivity.kt": "M",
    "app/src/main/java/com/scanwhirl/app/ui/PdfViewerActivity.kt": "M",
    "app/src/main/java/com/scanwhirl/app/ui/SavedReviewPdfTrace.kt": "A",
}
ALLOWED = {**APPS, ".github/workflows/muse-review-handoff-reasons.yml": "A",
           **{f"{TOOLS}/{p}": "A" for p in ("README.md", "reasons_checks.py", "muse_reasons_monitor.py", "run_probe.sh")}}
REQUIRED_STOCK_TEST_APK_SHA = "4d506b0da21d1ea061e37a1bc08aa9c81bb657ac156ea2b1ea380550ad797379"
SUM = "handoff-reasons.json"
RUN_FORMAT = re.compile(r"[1-9][0-9]{1,19}")
SOURCE_FORMAT = re.compile("[a-f0-9]{40}")
SHA_FORMAT = re.compile("[a-f0-9]{64}")


def require(value, reason):
    if not value:
        raise AssertionError(reason)


def host():
    expect = {"GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted",
              "GITHUB_REPOSITORY": REPO, "GITHUB_EVENT_NAME": "push", "GITHUB_REF": BRANCH}
    require(all(os.environ.get(k) == v for k, v in expect.items()), "Hosted diagnostic ref only")
    require(SOURCE_FORMAT.fullmatch(os.environ.get("GITHUB_SHA", "")) is not None and
            RUN_FORMAT.fullmatch(os.environ.get("GITHUB_RUN_ID", "")) is not None,
            "No verified Actions identity")
    return Path(os.environ["GITHUB_WORKSPACE"]).resolve()


def git(root, *args):
    return subprocess.check_output(["git", "-C", str(root), *args], timeout=45)


def gittext(root, *args):
    return git(root, *args).decode("utf-8").strip()


def sha(path):
    with path.open("rb") as fh:
        return hashlib.file_digest(fh, "sha256").hexdigest()


def allowed_ref(root):
    head = os.environ["GITHUB_SHA"]
    require(gittext(root, "rev-parse", "HEAD") == head, "Wrong checked-out diagnostic source SHA")
    require(not gittext(root, "status", "--porcelain"), "Diagnostic checkout changed")
    picks = gittext(root, "rev-list", "--reverse", BASE + ".." + head).splitlines()
    require(1 <= len(picks) <= 8, "Unexpected diagnostic lineage length")
    parent = BASE
    for pick in picks:
        require(gittext(root, "show", "-s", "--format=%P", pick) == parent,
                "Diagnostic must be a linear descendant of the exact baseline")
        for row in gittext(root, "diff-tree", "--no-commit-id", "--name-status",
                           "--no-renames", "-r", pick).splitlines():
            fields = row.split("\t")
            require(len(fields) == 2 and fields[1] in ALLOWED and fields[0] in ("A", "M"),
                    "An unrelated file appears in diagnostic history")
        parent = pick
    require(parent == head, "Incomplete diagnostic ancestry")
    final = gittext(root, "diff", "--no-renames", "--name-status", BASE, head).splitlines()
    require(set(final) == {f"{kind}\t{p}" for p, kind in ALLOWED.items()} and len(final) == len(ALLOWED),
            "Expected only the three trace sources and five diagnostic wrapper files")
    for p in ALLOWED:
        require(gittext(root, "ls-tree", head, "--", p).split()[:2] == ["100644", "blob"],
                "Diagnostic source must be a regular file")

    source = (root / next(p for p in APPS if p.endswith("/SavedReviewPdfTrace.kt"))).read_text(encoding="utf-8")
    hit = re.search(r"\benum class Event\s*\{([A-Z_,\s]+)\}", source)
    require(hit is not None, "Missing finite Kotlin trace protocol")
    tokens = [name.lower() for name in re.findall(r"\b[A-Z][A-Z_]*\b", hit[1])]
    require(len(tokens) == len(set(tokens)) and set(tokens) == EVENTS, "Trace marker contract differs")
    for mark in ("BuildConfig.DEBUG", "BuildConfig.TEST_BUILD", "com.scanwhirl.app.test",
                 'TAG = "SwSavedReviewPdf"', "Log.i(TAG, event.name.lowercase(Locale.ROOT))"):
        require(mark in source, "Missing test-only marker guard")
    return root


def idle():
    require(os.environ.get("GH_TOKEN"), "Missing read-only queue token")
    current = int(os.environ["GITHUB_RUN_ID"])
    for state in ("requested", "waiting", "pending", "queued", "in_progress"):
        data = json.loads(subprocess.check_output(
            ["gh", "api", f"repos/{REPO}/actions/runs?status={state}&per_page=100"], timeout=25))
        runs = data["workflow_runs"]
        require(data["total_count"] == len(runs) <= 100, "No reliable serial queue observation")
        require(all(r["id"] == current for r in runs), "Another repository workflow is active")


def apk_check():
    require(Path(os.environ["MUSE_REASONS_APK"]).is_file(), "Missing exact diagnostic APK")
    apk = Path(os.environ["MUSE_REASONS_APK"])
    digest = os.environ.get("MUSE_FEATURE_APK_SHA256", "")
    require(SHA_FORMAT.fullmatch(digest) is not None and not apk.is_symlink() and
            os.environ.get("MUSE_FEATURE_PRODUCT_SHA") == os.environ["GITHUB_SHA"] and sha(apk) == digest,
            "Diagnostic APK source or bytes changed")
    return digest


def edit_once(text, old, new):
    require(text.count(old) == 1, "Frozen historical journey anchor changed")
    return text.replace(old, new, 1)


def prepare(repo, work):
    require(work.parent == Path(os.environ["RUNNER_TEMP"]).resolve() and
            gittext(work, "rev-parse", "HEAD") == os.environ["GITHUB_SHA"] and
            not gittext(work, "status", "--porcelain"), "Need a clean disposable exact checkout")
    require(gittext(repo, "rev-parse", f"{HISTORICAL}:{OLD_ADAPTER}") == OLD_BLOB,
            "Pinned earlier proof source absent or changed")
    blob = git(repo, "show", f"{HISTORICAL}:{OLD_ADAPTER}").decode("utf-8")
    blob = edit_once(blob, "from uitool import _png_pixels\n",
                     "from uitool import _png_pixels\nfrom muse_reasons_monitor import diagnostic_tap\n")
    blob = edit_once(blob, f'PRODUCT = "{BASE}"', 'PRODUCT = os.environ["MUSE_FEATURE_PRODUCT_SHA"]')
    blob = edit_once(blob, f'APK_SHA = "{REQUIRED_STOCK_TEST_APK_SHA}"',
                     'APK_SHA = os.environ["MUSE_FEATURE_APK_SHA256"]')
    blob = edit_once(blob, 'SLUG = "muse_review_handoff"', f'SLUG = "{SLUG}"')
    require(blob.count('TRACE_NAME = "view-pdf-transition-diagnostic.json"') == 1 and
            blob.count("\ndef save_and_view_once(") == 1, "Historical transition boundary changed")
    start = blob.index('TRACE_NAME = "view-pdf-transition-diagnostic.json"')
    end = blob.index("\ndef save_and_view_once(")
    require(start < end, "Historical transition bounds changed")
    blob = (blob[:start] + "def traced_view_pdf_once(ctx, out, name):\n"
            "    diagnostic_tap(ctx, out, name, saved_workspace, box, need)\n\n" + blob[end:])
    # These functions and their acceptance thresholds remain the frozen earlier proof.
    for marker in ("grey_marker_bands(filtered)", "marker_agreement(second_source, shown) >= 32",
                   'tap(ctx, root, item(root, "btnSavePdf"), DPI, 56)',
                   "reader_page_two_grey_matches_of_36", "library_record_delta"):
        require(marker in blob, "Original photo/save/Reader check missing")
    for rel, data in (
        (TARGET, blob.encode("utf-8")),
        (MONITOR, (repo / TOOLS / "muse_reasons_monitor.py").read_bytes()),
    ):
        with (work / rel).open("xb") as target:
            target.write(data)
    require(set(gittext(work, "status", "--porcelain", "--untracked-files=all").splitlines())
            == {"?? " + TARGET, "?? " + MONITOR}, "Unexpected stock harness modification")


def read_json(path):
    require(path.is_file() and not path.is_symlink() and path.stat().st_size <= 1_000_000,
            "Missing or oversized private diagnostic data")
    return json.loads(path.read_text(encoding="utf-8"))


def valid_trace(trace):
    require(type(trace) is dict and set(trace) == {"stage", "dispatch", "events", "log_status"} and
            trace["stage"] in STAGES and trace["dispatch"] in DISPATCH and
            trace["log_status"] in LOG_STATUS and type(trace["events"]) is list and
            all(type(s) is str and s in EVENTS for s in trace["events"]) and len(trace["events"]) <= 96,
            "Trace contains fields or values outside the finite privacy contract")
    require(trace["log_status"] == "read" or not trace["events"], "Unexpected log events")
    require(trace["stage"] not in {"reader_resumed", "reader_not_observed"} or
            trace["dispatch"] == "exit_zero", "Unconfirmed input cannot certify Reader observation")
    return trace


def collect(raw, public, process_passed):
    apk = apk_check()
    trace_file = raw / TRACE_NAME
    has_attempt = trace_file.is_file()
    trace = valid_trace(read_json(trace_file)) if has_attempt else {
        "stage": "before_input", "dispatch": "not_attempted", "events": [], "log_status": "not_read"}
    result = "trace_missing"
    if has_attempt:
        result = "diagnostic_observed" if trace["log_status"] == "read" else "trace_unavailable"

    report_file = raw / "report.json"
    stock_ok = False
    if report_file.is_file():
        report = read_json(report_file)
        provenance, mode = report.get("provenance", {}), report.get("mode", {})
        require(provenance.get("commit") == report.get("sha") == os.environ["GITHUB_SHA"] and
                provenance.get("apk_sha256") == apk and report.get("leg") == "light" and
                str(report.get("api")) == "35" and abs(report.get("dp_width", 0) - 411.4) <= .1 and
                mode.get("name") == "targeted" and mode.get("merge_evidence") is False and
                mode.get("journeys") == [SLUG], "Wrong staged diagnostic run identity")
        stock_ok = report.get("verdict", {}).get("status") == "PASS"

    matched = False
    if process_passed:
        require(stock_ok and trace["stage"] == "reader_resumed", "No positive original route and Reader proof")
        receipt = read_json(raw / f"{SLUG}-light.json")
        obs = receipt["observations"]
        require(receipt.get("product_sha") == os.environ["GITHUB_SHA"] and receipt.get("apk_sha256") == apk and
                receipt.get("synthetic_only") is True and receipt.get("merge_evidence") is False and
                obs.get("page_count") == 2 and obs.get("save_taps") == 1 and
                obs.get("share_taps") == 0 and obs.get("library_record_delta") == 1
                and obs.get("reader_page_index_sequence") == [1, 2, 1]
                and obs.get("reader_title_matches_saved_workspace_and_library") is True
                and all(type(obs.get(k)) is int and 32 <= obs[k] <= 36 for k in (
                    "reader_page_one_original_matches_of_36", "reader_page_two_grey_matches_of_36",
                    "reader_page_one_restored_matches_of_36")), "Original strict native outcomes did not match")
        matched = True
    classification = classify(trace)
    require(classification in CATEGORIES, "Unknown diagnostic classification")
    require(not public.exists(), "Diagnostic upload directory should not preexist")
    public.mkdir()
    data = {"status": "diagnostic-only", "verified": False, "merge_evidence": False,
            "baseline_sha": BASE, "diagnostic_sha": os.environ["GITHUB_SHA"], "apk_sha256": apk,
            "run": int(os.environ["GITHUB_RUN_ID"]), "profile": "stock-light-api35",
            "synthetic_only": True, "diagnostic_result": result, "classification": classification,
            "historical_route_pixel_checks_passed": matched, **trace}
    (public / SUM).write_text(json.dumps(data, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    return 0 if result == "diagnostic_observed" else 42


def main(command, *args):
    repo = host()
    if command == "preflight" and not args:
        allowed_ref(repo)
        idle()
    elif command == "idle" and not args:
        idle()
    elif command == "prepare" and len(args) == 1:
        apk_check()
        prepare(repo, Path(args[0]).resolve())
    elif command == "collect" and len(args) == 3 and args[2] in ("passed", "failed"):
        return collect(Path(args[0]), Path(args[1]), args[2] == "passed")
    else:
        raise AssertionError("Unsupported diagnostic command")
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main(*sys.argv[1:]))
    except Exception:
        # Never put private working paths or partially parsed output in a hosted log.
        print("Diagnostic guard, build identity, or proof validation failed", file=sys.stderr)
        sys.exit(43)
