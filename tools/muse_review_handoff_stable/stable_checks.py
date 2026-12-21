"""Focused exact ScanWhirl host and native proof. No application or stock changes."""
import hashlib
import importlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import types
from xml.etree import ElementTree as ET

BASE = "c1cd92373b7e4a5a7382d7ca38aa68998e206314"
REPO = "cybium/ScanWhirl"
BRANCH = "refs/heads/review/muse-review-handoff-stable"
HISTORICAL = "6ba924155dcedc5fb51a5fc94ba9895bcc19e573"
PREFIX = "tools/muse_review_handoff_proof/"
ADAPTER_SOURCE = PREFIX + "muse_review_handoff.py"
VERIFY_SOURCE = PREFIX + "proof_checks.py"
ASSETS = {ADAPTER_SOURCE: "3bc7fd06249442116c8c9ae543003f50009042bb",
          VERIFY_SOURCE: "ecdfef017028d5bb21bd366b7bcc0a23f82174c9"}
APPLICATION = "com.scanwhirl.app.test"
OLD_APK = "4d506b0da21d1ea061e37a1bc08aa9c81bb657ac156ea2b1ea380550ad797379"
PLUGIN = "muse_review_handoff"
TARGET = f"tools/e2e/journeys/{PLUGIN}.py"
TOOLS = "tools/muse_review_handoff_stable"
WRAPPER = {".github/workflows/muse-review-handoff-stable.yml",
           f"{TOOLS}/README.md", f"{TOOLS}/stable_checks.py", f"{TOOLS}/run_probe.sh"}
KOTLIN = "app/src/main/java/com/scanwhirl/app/"
TESTS = "app/src/test/java/com/scanwhirl/app/"
PRODUCT_PATHS = {
    KOTLIN + "store/OcrIndexer.kt": "M",
    KOTLIN + "ui/DocumentViewerActivity.kt": "M",
    KOTLIN + "ui/ScanReviewActivity.kt": "M",
    TESTS + "store/OcrIndexerBackgroundSettlementTest.kt": "A",
    TESTS + "ui/DocumentViewerIndexedReviewHandoffTest.kt": "A",
}
HOST_TESTS = (
    "com.scanwhirl.app.store.OcrIndexerBackgroundSettlementTest",
    "com.scanwhirl.app.ui.DocumentViewerIndexedReviewHandoffTest",
    "com.scanwhirl.app.ui.DocumentViewerSavedReviewHandoffTest",
)
PHASES = frozenset(("view_pdf_precondition", "checked_view_pdf_input", "reader_not_observed", "reader_observed"))
FAILURES = frozenset((
    "source_or_serial_guard_failed", "focused_host_or_debug_build_failed",
    "repository_became_busy", "native_boot_or_profile_unverified", "native_fixture_or_save_unverified",
    "enabled_view_pdf_precondition_unverified", "checked_view_pdf_input_unconfirmed",
    "checked_view_pdf_reader_not_observed", "reader_pixels_or_library_return_unverified",
    "independent_native_artifact_verification_failed", "workflow_did_not_verify",
))
SHA = re.compile(r"[a-f0-9]{64}")
REF = re.compile(r"[a-f0-9]{40}")

# Replace the historical raw-log observer without changing anything downstream of Reader display.
NATIVE_TAP = r'''
def traced_view_pdf_once(ctx, out, name):
    phase_file = Path(out) / "stable-view-phase.txt"

    def mark(phase):
        phase_file.write_text(phase + "\n", encoding="utf-8")

    def is_component(line, activity):
        token = re.escape(APP + "/" + ACTIVITIES[activity])
        return re.search(r"(?<![\w.])" + token + r"(?![\w.$/])", line) is not None

    mark("view_pdf_precondition")
    for attempt in range(4):
        fresh = ctx.hierarchy(force=True)
        need(fresh is not None, "Fresh saved workspace hierarchy missing")
        target = saved_workspace(fresh, name)
        window = ctx.adb("shell", "dumpsys", "window", timeout=8, check=True)
        focus = [line for line in window.splitlines() if re.match(r"\s*mCurrentFocus=", line)]
        if (len(focus) == 1 and is_component(focus[0], "DocumentViewerActivity") and
                is_component(ctx.current_window(), "DocumentViewerActivity")):
            break
        if attempt < 3:
            ctx.sleep(.25)
    else:
        raise AssertionError("Saved workspace not focused, resumed and tappable")

    x, y, right, bottom = box(target)
    need(inside((0, 0, 1080, 2400), (x, y, right, bottom)), "Out-of-bounds View PDF")
    mark("checked_view_pdf_input")
    # No second tap, alternate action, outside PDF picker or fallback launch.
    need(ctx.adb("shell", "input", "tap", (x + right) // 2, (y + bottom) // 2,
                 timeout=10, check=True) == "", "View PDF input did not complete cleanly")
    deadline = time.monotonic() + 20
    while time.monotonic() < deadline:
        if is_component(ctx.current_window(), "PdfViewerActivity"):
            mark("reader_observed")
            return
        ctx.sleep(.25)
    mark("reader_not_observed")
    raise AssertionError("Reader not observed after the one genuine View PDF input")
'''


def require(ok, description):
    if not ok:
        raise AssertionError(description)


def host():
    required = {"GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted", "GITHUB_REPOSITORY": REPO,
                "GITHUB_EVENT_NAME": "push", "GITHUB_REF": BRANCH}
    require(all(os.environ.get(k) == v for k, v in required.items()), "Dedicated hosted proof only")
    require(REF.fullmatch(os.environ.get("GITHUB_SHA", "")) is not None and
            re.fullmatch(r"[1-9][0-9]{1,20}", os.environ.get("GITHUB_RUN_ID", "")), "No Actions identity")
    return Path(os.environ["GITHUB_WORKSPACE"]).resolve(), Path(os.environ["RUNNER_TEMP"]).resolve()


def git(root, *args):
    return subprocess.check_output(["git", "-C", str(root), *args], timeout=40)


def gittext(root, *args):
    return git(root, *args).decode("utf-8").strip()


def diff_lines(root, first, second):
    return gittext(root, "diff", "--no-renames", "--name-status", first, second).splitlines()


def exact_delta(rows, allowed):
    return len(rows) == len(allowed) and set(rows) == {f"{kind}\t{path}" for path, kind in allowed.items()}


def source_ref(root, proof):
    require(proof == gittext(root, "rev-parse", "HEAD") and not gittext(root, "status", "--porcelain"),
            "Wrong or changed wrapper checkout")
    product = gittext(root, "show", "-s", "--format=%P", proof)
    require(REF.fullmatch(product) is not None and exact_delta(
        diff_lines(root, product, proof), {p: "A" for p in WRAPPER}), "Wrapper must be a single child with no app edits")
    chain = gittext(root, "rev-list", "--reverse", BASE + ".." + product).splitlines()
    require(1 <= len(chain) <= 10, "Not a narrow diagnostic-fix product lineage")
    last = BASE
    for current in chain:
        require(gittext(root, "show", "-s", "--format=%P", current) == last, "Unexpected product base or merge")
        for row in diff_lines(root, last, current):
            pair = row.split("\t")
            require(len(pair) == 2 and pair[0] in ("M", "A") and pair[1] in PRODUCT_PATHS,
                    "Unrelated product file in history")
        last = current
    require(last == product and exact_delta(diff_lines(root, BASE, product), PRODUCT_PATHS),
            "Expected only three narrow production changes and two named host tests")
    for p, sha in [(p, proof) for p in WRAPPER] + [(p, product) for p in PRODUCT_PATHS]:
        require(gittext(root, "ls-tree", sha, "--", p).split()[:2] == ["100644", "blob"],
                "Source path not a regular blob")
    return product


def idle():
    require(os.environ.get("GH_TOKEN"), "Missing queue read authorization")
    run = int(os.environ["GITHUB_RUN_ID"])
    for state in ("requested", "waiting", "pending", "queued", "in_progress"):
        answer = json.loads(subprocess.check_output(
            ["gh", "api", f"repos/{REPO}/actions/runs?status={state}&per_page=100"], timeout=25))
        jobs = answer["workflow_runs"]
        require(answer["total_count"] == len(jobs) <= 100, "Cannot observe complete active queue")
        require(all(j["id"] == run for j in jobs), "Another repository job is active")


def runner_path(temp, raw, label):
    p = Path(raw).resolve()
    require(p.parent == temp and p.name == label, "Unexpected runner scratch path")
    return p


def worktree(temp, modified=False):
    work = runner_path(temp, os.environ["MUSE_STABLE_PRODUCT_WORK"], "muse-handoff-stable-product")
    product = os.environ["MUSE_FEATURE_PRODUCT_SHA"]
    allowed = "?? " + TARGET if modified else ""
    require(REF.fullmatch(product) and gittext(work, "rev-parse", "HEAD") == product
            and gittext(work, "status", "--porcelain", "--untracked-files=all") == allowed,
            "Product worktree provenance changed")
    return work


def frozen(root, file):
    require(gittext(root, "rev-parse", f"{HISTORICAL}:{file}") == ASSETS[file],
            "Reviewed proof source is unavailable or was replaced")
    return git(root, "show", f"{HISTORICAL}:{file}").decode("utf-8")


def sha(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def host_receipt(work):
    results = work / "app/build/test-results/testDebugUnitTest"
    summary = {}
    for fqcn in HOST_TESTS:
        report = results / f"TEST-{fqcn}.xml"
        require(report.is_file() and not report.is_symlink() and report.stat().st_size <= 1_000_000,
                "A focused host class did not write its report")
        suite = ET.parse(report).getroot()
        cases = list(suite.findall("testcase"))
        require(suite.tag == "testsuite" and suite.get("name") == fqcn and len(cases) > 0 and
                int(suite.get("tests", -1)) == len(cases) and
                all(suite.get(k) == "0" for k in ("failures", "errors", "skipped")) and
                all(c.get("classname") == fqcn and c.get("name") and not
                    any(c.find(k) is not None for k in ("failure", "error", "skipped")) for c in cases),
                "Focused host cases are missing, skipped, or failed")
        summary[fqcn] = {"tests": len(cases), "failures": 0, "skips": 0, "xml_sha256": sha(report)}
    return summary


def exact_apk(work):
    path = work / "app/build/outputs/apk/debug/app-debug.apk"
    expected = os.environ.get("MUSE_FEATURE_APK_SHA256", "")
    require(SHA.fullmatch(expected) and path.is_file() and not path.is_symlink() and
            path.resolve() == Path(os.environ["APK"]).resolve() and sha(path) == expected,
            "APK bytes or location changed after the real debug build")
    return path, expected


def edit_once(text, old, new):
    require(text.count(old) == 1, "Frozen setup anchor changed")
    return text.replace(old, new, 1)


def derive(old):
    text = edit_once(old, f'PRODUCT = "{BASE}"', 'PRODUCT = os.environ["MUSE_FEATURE_PRODUCT_SHA"]')
    text = edit_once(text, f'APK_SHA = "{OLD_APK}"', 'APK_SHA = os.environ["MUSE_FEATURE_APK_SHA256"]')
    start = 'TRACE_NAME = "view-pdf-transition-diagnostic.json"'
    end = "\ndef save_and_view_once("
    require(text.count(start) == 1 and text.count(end) == 1, "Unknown old transition boundary")
    a, b = text.index(start), text.index(end)
    require(a < b, "Invalid original trace bounds")
    return text[:a] + NATIVE_TAP + "\n" + text[b:]


def prepare(root, work):
    adapter = work / TARGET
    with adapter.open("xb") as output:
        output.write(derive(frozen(root, ADAPTER_SOURCE)).encode("utf-8"))


def load_small(path):
    require(path.is_file() and not path.is_symlink() and path.stat().st_size <= 1_000_000,
            "Missing or oversized verification receipt")
    return json.loads(path.read_text(encoding="utf-8"))


def verify_native(root, work, temp):
    apk, digest = exact_apk(work)
    product = os.environ["MUSE_FEATURE_PRODUCT_SHA"]
    proof = os.environ["GITHUB_SHA"]
    out = runner_path(temp, os.environ["OUT"], "muse-handoff-stable-raw")
    verified = temp / "muse-handoff-stable-verified"
    pending = temp / "muse-handoff-stable-manifest-in-progress"
    phase = out / "stable-view-phase.txt"
    require(phase.is_file() and not phase.is_symlink() and phase.read_text(encoding="utf-8").strip() == "reader_observed",
            "Never observed Reader after checked input")
    require((work / TARGET).read_bytes() == derive(frozen(root, ADAPTER_SOURCE)).encode("utf-8"),
            "Historical adapter bytes changed after the emulator run")
    sys.path.insert(0, str(work / "tools/e2e"))
    sys.path.insert(0, str(work / "tools/e2e/journeys"))
    verifier = types.ModuleType("frozen_muse_review_handoff_checks")
    verifier.__file__ = str(work / "tools/e2e/journeys" / "frozen_proof_checks.py")
    exec(compile(frozen(root, VERIFY_SOURCE), "<previously-reviewed-verifier>", "exec"), verifier.__dict__)
    verifier.PRODUCT = product
    verifier.APK_SHA = digest
    verifier.APK_BYTES = apk.stat().st_size
    probe = importlib.import_module(PLUGIN)
    require(Path(probe.__file__).resolve() == (work / TARGET).resolve(), "Adapter import path did not match")
    report = load_small(out / "report.json")
    files = verifier.harness(work, include_adapter=True)
    verifier.report_identity(report, "light", proof, True, files)
    require(not report.get("crashes") and all(row.get("app") == "Pixel Launcher" for row in report.get("anrs", [])),
            "App crash or app-not-responding in the proof")
    frames = verifier.native_frames(report, out, "light")
    receipt = load_small(out / f"{PLUGIN}-light.json")
    pairs = verifier.exact_observation(receipt, frames, "light")
    observed = verifier.recompute(frames, "light")
    stated = receipt["observations"]
    require(all(stated.get(k) == v for k, v in observed.items()) and stated["save_taps"] == 1 and
            stated["share_taps"] == 0 and stated["retake_confirmation_cancelled_for_page"] == 2 and
            stated["same_page_edited_not_saved_before_save"] is True and stated["verified_shared_bytes"] is False,
            "Action-time receipt does not agree with independent raw frame observations")
    require(observed["reader_page_index_sequence"] == [1,2,1] and observed["library_record_delta"] == 1,
            "Wrong Reader page order or saved record")
    require(not verified.exists() and not pending.exists(), "Refusing preexisting output")
    pending.mkdir()
    captured = {}
    for slug, row in frames.items():
        captured[slug] = {"png": row["png"].name, "xml": row["xml"].name, "pixels": row["raw_size"]}
        for kind in ("png", "xml"):
            src = row[kind]
            p = pending / src.name
            shutil.copyfile(src, p)
            require(sha(p) == pairs[src.name], "Native raw file changed while copying")
    payload = {"status": "verified-synthetic-native", "merge_evidence": False, "synthetic_only": True,
               "product_sha": product, "wrapper_sha": proof, "apk_sha256": digest, "apk_bytes": apk.stat().st_size,
               "actions_run": int(os.environ["GITHUB_RUN_ID"]), "profile": "stock-light-api35-411dp",
               "historical_tool_commit": HISTORICAL, "historical_blobs": ASSETS, "stock_harness_sha256": files,
               "host_tests": host_receipt(work), "observations": {**observed, "save_taps": 1, "share_taps": 0},
               "captures": captured, "sha256": pairs}
    (pending / "verified-synthetic-native.json").write_text(json.dumps(payload, indent=2, sort_keys=True) + "\n",
                                                           encoding="utf-8")
    pending.rename(verified)


def failure(temp):
    early = [
        ("MUSE_PREFLIGHT_OUTCOME", "source_or_serial_guard_failed"),
        ("MUSE_BUILD_OUTCOME", "focused_host_or_debug_build_failed"),
        ("MUSE_IDLE_OUTCOME", "repository_became_busy"),
    ]
    category = next((label for key, label in early if os.environ.get(key) == "failure"), None)
    marker = temp / "muse-handoff-stable-failure.txt"
    if category is None and marker.is_file() and not marker.is_symlink() and marker.stat().st_size <= 120:
        category = marker.read_text(encoding="utf-8").strip()
    if category not in FAILURES:
        category = "native_boot_or_profile_unverified" if os.environ.get("MUSE_NATIVE_OUTCOME") == "failure" else \
            "workflow_did_not_verify"
    target = temp / "muse-handoff-stable-failure"
    require(not target.exists(), "Unexpected prior failure folder")
    target.mkdir()
    (target / "failure-category.json").write_text(
        json.dumps({"status": "verification_failed", "category": category}) + "\n", encoding="utf-8")


def main(command):
    root, temp = host()
    if command == "preflight":
        product = source_ref(root, os.environ["GITHUB_SHA"])
        idle()
        for name in ASSETS:
            frozen(root, name)
        with Path(os.environ["GITHUB_ENV"]).open("a", encoding="utf-8") as env:
            env.write(f"MUSE_FEATURE_PRODUCT_SHA={product}\nMUSE_STABLE_PRODUCT_WORK={temp / 'muse-handoff-stable-product'}\n")
    elif command == "idle":
        idle()
    elif command == "host-results":
        host_receipt(worktree(temp))
    elif command == "prepare":
        work = worktree(temp)
        exact_apk(work)
        prepare(root, work)
        worktree(temp, modified=True)
    elif command == "verify":
        verify_native(root, worktree(temp, modified=True), temp)
    elif command == "failure":
        failure(temp)
    else:
        raise AssertionError("Unknown focused proof command")


if __name__ == "__main__":
    try:
        require(len(sys.argv) == 2, "One focused command needed")
        main(sys.argv[1])
    except Exception:
        print("Focused saved PDF proof did not verify; see the bounded category.", file=sys.stderr)
        sys.exit(43)
