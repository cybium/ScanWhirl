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
PINNED_PRODUCT = "98d9dad8d38e5ccd84a3d64c13d704a32e784037"
REPO = "cybium/ScanWhirl"
BRANCH = "refs/heads/review/muse-review-handoff-reader-verify"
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
    KOTLIN + "ui/PdfViewerActivity.kt": "M",
    KOTLIN + "ui/ScanReviewActivity.kt": "M",
    TESTS + "store/OcrIndexerBackgroundSettlementTest.kt": "A",
    TESTS + "ui/DocumentViewerIndexedReviewHandoffTest.kt": "A",
}
HOST_TESTS = (
    "com.scanwhirl.app.store.OcrIndexerBackgroundSettlementTest",
    "com.scanwhirl.app.ui.DocumentViewerIndexedReviewHandoffTest",
    "com.scanwhirl.app.ui.DocumentViewerSavedReviewHandoffTest",
    "com.scanwhirl.app.ui.ReaderDockTest",
)
READER_FRAMES = {
    "saved-pdf-page-one": "reader_first",
    "saved-pdf-pages-open": "reader_deck",
    "saved-pdf-page-two-grey": "reader_page_two",
    "saved-pdf-page-one-restored": "reader_page_one_return",
}
READER_STAGES = frozenset(
    FIELD + "_" + PART for FIELD in READER_FRAMES.values()
    for PART in ("layout", "pixels", "capture")
) | frozenset(("reader_open_deck", "reader_select_page_two", "reader_select_page_one",
                "reader_back_to_saved_workspace", "reader_saved_workspace_layout",
                "reader_back_to_library", "reader_single_library_record", "reader_checks_completed"))
READER_ASSERTION_CODES = frozenset((
    "native_hierarchy_absent", "reader_title_or_modal_mismatch", "reader_position_mismatch",
    "paper_escapes_pager", "paper_bounds_not_full_landscape", "deck_selection_or_separation",
    "reader_foreground_lost", "layout_changed_during_capture", "unexpected_raster_size",
    "named_reader_node_missing_or_duplicated", "expected_fixture_pixels_not_matched",
    "other_assertion", "non_assertion",
))
FAILURES = frozenset((
    "source_or_serial_guard_failed", "focused_host_or_debug_build_failed",
    "repository_became_busy", "native_boot_or_profile_unverified", "native_fixture_or_save_unverified",
    "enabled_view_pdf_precondition_unverified", "checked_view_pdf_input_unconfirmed",
    "checked_view_pdf_reader_not_observed", "reader_pixels_or_library_return_unverified",
    "reader_checkpoint_unverified", "independent_native_artifact_verification_failed", "workflow_did_not_verify",
))
SHA = re.compile(r"[a-f0-9]{64}")
REF = re.compile(r"[a-f0-9]{40}")

NATIVE_CHECKPOINTS = r'''
def mark_reader_checkpoint(out, checkpoint):
    (Path(out) / "stable-view-phase.txt").write_text(checkpoint + "\n", encoding="utf-8")


def reader_failure_reason(error):
    known = {
        "No fresh native hierarchy": "native_hierarchy_absent",
        "Read the saved scan, not a fallback or stale document": "reader_title_or_modal_mismatch",
        "Wrong established two-page Reader position": "reader_position_mismatch",
        "Paper escapes the Reader pager": "paper_escapes_pager",
        "Need the actual full landscape fixture painted, not a cropped or placeholder sized page": "paper_bounds_not_full_landscape",
        "Reader selection or thumbnail separation from paper is wrong": "deck_selection_or_separation",
        "Reader not foreground": "reader_foreground_lost",
        "Reader layout changed between the real frame and its fresh evidence hierarchy": "layout_changed_during_capture",
        "Do not normalize a different device's raster to this profile": "unexpected_raster_size",
    }
    for _ in range(4):
        if type(error) is not AssertionError:
            return "non_assertion"
        msg = str(error)
        if msg in known:
            return known[msg]
        if re.fullmatch(r"Expected one (?:swHeaderTitle|pdfPageIndicator|pdfPager|readerStrip|readerStripPages|actual selected PDF page image|Reader thumbnail [12]|readerDockPages|readerDockShare), found \d+", msg):
            return "named_reader_node_missing_or_duplicated"
        if re.fullmatch(r"Native Reader did not render the matching fixture pixels for page [12]", msg):
            return "expected_fixture_pixels_not_matched"
        if error.__cause__ is None:
            return "other_assertion"
        error = error.__cause__
    return "other_assertion"


def reader_failure_detail(ctx, out, title, page, source, deck, error):
    """Emit bounded evidence only. Never retain/surface error text, screenshots, XML or logcat."""
    detail = {"reason": reader_failure_reason(error), "expected_page": page,
              "expected_deck": deck, "snapshot": "unavailable", "indicator": "absent",
              "pages": [], "deck": {"present": False, "pager_to_strip_px": None,
                                     "thumbnail_selected": [None, None]}}
    try:
        current = ctx.current_window()
        if not owning_activity(current, "PdfViewerActivity"):
            detail["snapshot"] = "reader_not_foreground"
            return
        root = ctx.hierarchy(force=True)
        if root is None:
            return
        if (not re.fullmatch(r"Document [1-9][0-9]{0,2}", title) or
                item(root, "swHeaderTitle").get("text") != title or
                item(root, "swSheetRoot", optional=True) is not None):
            detail["snapshot"] = "exact_fixture_reader_unconfirmed"
            return
        pager = item(root, "pdfPager")
        indicator = item(root, "pdfPageIndicator", optional=True)
        if indicator is not None:
            value = indicator.get("text")
            detail["indicator"] = {"1 / 2": "page_one", "2 / 2": "page_two"}.get(value, "other")
        detail["snapshot"] = "exact_owned_fixture_reader"
        strip = item(root, "readerStrip", optional=True)
        if strip is not None:
            diagnostic_deck = detail["deck"]
            diagnostic_deck["present"] = True
            diagnostic_deck["pager_to_strip_px"] = box(strip)[1] - box(pager)[3]
            strip_row = item(strip, "readerStripPages", optional=True)
            if strip_row is not None:
                for index in (0, 1):
                    named = [n for n in nodes(strip_row, desc=f"{index+1} / 2")
                             if n.get("class") == "android.widget.Button"]
                    if len(named) == 1:
                        diagnostic_deck["thumbnail_selected"][index] = {
                            "true": True, "false": False
                        }.get(named[0].get("selected"))
        candidates = {}
        for number in (1, 2):
            image = list(nodes(pager, rid="pageImage", desc=f"Page {number} of 2. Zoom page."))
            if len(image) != 1:
                continue
            bounds = box(image[0])
            if inside((0, 0, 1080, 2400), bounds):
                candidates[number] = bounds
                detail["pages"].append({"page": number, "visible_bounds_px": list(bounds),
                                        "observed_color": "unsampled", "texture_contrast": None,
                                        "expected_source_matches_of_36": None})
        if not candidates:
            return
        raw = ctx.adb("exec-out", "screencap", "-p", binary=True, timeout=8, check=True)
        if not owning_activity(ctx.current_window(), "PdfViewerActivity"):
            return
        # Do not label pixels against a geometry that changed as rendering settled.
        after = ctx.hierarchy(force=True)
        if after is None or item(after, "swHeaderTitle").get("text") != title:
            return
        for number, bounds in candidates.items():
            again = list(nodes(item(after, "pdfPager"), rid="pageImage",
                               desc=f"Page {number} of 2. Zoom page."))
            if len(again) != 1 or box(again[0]) != bounds:
                return
        with tempfile.TemporaryDirectory(prefix="discard-failed-reader-sample-", dir=out) as tmp:
            p = Path(tmp) / "transient.png"
            p.write_bytes(raw)
            raster = load_png(p, "light")
            for row in detail["pages"]:
                x, y, xx, yy = row["visible_bounds_px"]
                if abs((xx-x)/(yy-y)-4/3) >= .025 or xx-x <= 750:
                    continue
                sample = marker_pixels(raster, (x, y, xx, yy))
                try:
                    color = family(sample)
                except AssertionError:
                    color = "grey" if grey(sample) else "other"
                row["observed_color"] = color
                row["texture_contrast"] = round(marker_contrast(sample))
                if row["page"] == page:
                    row["expected_source_matches_of_36"] = marker_agreement(source, sample)
    except Exception:
        pass  # Diagnostics must never replace the original failing assertion or grant a pass.
    finally:
        try:
            (Path(out) / "stable-reader-diagnostic.json").write_text(
                json.dumps(detail) + "\n", encoding="utf-8")
        except OSError:
            pass


_strict_rendered_reader = rendered_reader


def rendered_reader(ctx, out, title, page, source, deck, slug, evidence):
    try:
        return _strict_rendered_reader(ctx, out, title, page, source, deck, slug, evidence)
    except Exception as error:
        reader_failure_detail(ctx, out, title, page, source, deck, error)
        raise
'''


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
    require(product == PINNED_PRODUCT and exact_delta(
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
            "Expected only four narrow production changes and two named host tests")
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

    text = text[:a] + NATIVE_CHECKPOINTS + "\n" + NATIVE_TAP + "\n" + text[b:]
    text = edit_once(text, '    for _ in range(8):\n        root, (b, _) = wait',
                     '    checkpoint = ' + repr(READER_FRAMES) + '[slug]\n'
                     '    for _ in range(8):\n'
                     '        mark_reader_checkpoint(out, checkpoint + "_layout")\n'
                     '        root, (b, _) = wait')
    text = edit_once(text, '        need(owning_activity(ctx.current_window(), "PdfViewerActivity"), "Reader not foreground")',
                     '        mark_reader_checkpoint(out, checkpoint + "_pixels")\n'
                     '        need(owning_activity(ctx.current_window(), "PdfViewerActivity"), "Reader not foreground")')
    text = edit_once(text, '        if reader_match(colors, source, page):\n',
                     '        if reader_match(colors, source, page):\n'
                     '            mark_reader_checkpoint(out, checkpoint + "_capture")\n')
    for original, phase in (
        ('    tap(ctx, r, item(r, "readerDockPages"), DPI)', "reader_open_deck"),
        ('    tap(ctx, r, tiles[1], DPI)', "reader_select_page_two"),
        ('    tap(ctx, r, tiles[0], DPI)', "reader_select_page_one"),
        ('    need(back.get("content-desc") == "Back", "Reader Back changed")', "reader_back_to_saved_workspace"),
        ('    r, _ = wait(ctx, lambda r: saved_workspace(r, name))', "reader_saved_workspace_layout"),
        ('    need(back.get("content-desc") == "Back", "Saved-workspace Back changed")', "reader_back_to_library"),
        ('    wait(ctx, lambda r: one_library_record(r, name))', "reader_single_library_record"),
        ('    return {"reader_page_one_original_matches_of_36": match1,', "reader_checks_completed"),
    ):
        text = edit_once(text, original, f"    mark_reader_checkpoint(out, {phase!r})\n" + original)
    return text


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
    require(phase.is_file() and not phase.is_symlink() and phase.read_text(encoding="utf-8").strip() == "reader_checks_completed",
            "Post-input Reader and Library checks did not finish")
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


def reader_diagnostic(out):
    path = out / "stable-reader-diagnostic.json"
    require(path.stat().st_size <= 10_000, "Oversized diagnostic")
    report = load_small(path)
    require(type(report) is dict and set(report) == {
        "reason", "expected_page", "expected_deck", "snapshot", "indicator", "pages", "deck"
    } and report["reason"] in READER_ASSERTION_CODES and
        type(report["expected_page"]) is int and report["expected_page"] in (1, 2) and
        type(report["expected_deck"]) is bool and report["snapshot"] in (
            "unavailable", "reader_not_foreground", "exact_fixture_reader_unconfirmed",
            "exact_owned_fixture_reader"
        ) and report["indicator"] in ("absent", "page_one", "page_two", "other") and
        type(report["pages"]) is list and len(report["pages"]) <= 2,
        "Malformed bounded reader diagnostic")
    deck = report["deck"]
    require(type(deck) is dict and set(deck) == {"present", "pager_to_strip_px", "thumbnail_selected"} and
            type(deck["present"]) is bool and type(deck["thumbnail_selected"]) is list and
            len(deck["thumbnail_selected"]) == 2 and
            all(v is None or type(v) is bool for v in deck["thumbnail_selected"]),
            "Unexpected diagnostic deck controls")
    edge = deck["pager_to_strip_px"]
    require((edge is None or type(edge) is int and -2400 <= edge <= 2400) and
            (deck["present"] or (edge is None and deck["thumbnail_selected"] == [None, None])),
            "Unexpected diagnostic pager and strip bounds")
    seen = set()
    for row in report["pages"]:
        require(type(row) is dict and set(row) == {"page", "visible_bounds_px", "observed_color",
                "texture_contrast", "expected_source_matches_of_36"} and
                type(row["page"]) is int and row["page"] in (1, 2) and row["page"] not in seen and
                row["observed_color"] in ("unsampled", "stock-blue", "stock-rust", "grey", "other"),
                "Unexpected reader page diagnostic")
        b = row["visible_bounds_px"]
        require(type(b) is list and len(b) == 4 and all(type(value) is int for value in b)
                and 0 <= b[0] < b[2] <= 1080 and 0 <= b[1] < b[3] <= 2400,
                "Diagnostic bounds outside synthetic viewport")
        contrast = row["texture_contrast"]
        count = row["expected_source_matches_of_36"]
        sampled = row["observed_color"] != "unsampled"
        require((sampled and type(contrast) is int and -255 <= contrast <= 255 or
                 not sampled and contrast is None) and
                (sampled and row["page"] == report["expected_page"] and type(count) is int and 0 <= count <= 36 or
                 (not sampled or row["page"] != report["expected_page"]) and count is None),
                "Untrusted normalized diagnostic values")
        seen.add(row["page"])
    require(report["snapshot"] == "exact_owned_fixture_reader" or
            (report["indicator"] == "absent" and not seen and not deck["present"]),
            "Unowned diagnostic geometry")
    return report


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
    payload = {"status": "verification_failed", "category": category, "verified": False}
    raw = temp / "muse-handoff-stable-raw"
    phase_file = raw / "stable-view-phase.txt"
    if category in ("reader_checkpoint_unverified", "independent_native_artifact_verification_failed"):
        if phase_file.is_file() and not phase_file.is_symlink() and phase_file.stat().st_size <= 60:
            stage = phase_file.read_text(encoding="utf-8").strip()
            product = os.environ.get("MUSE_FEATURE_PRODUCT_SHA", "")
            digest = os.environ.get("MUSE_FEATURE_APK_SHA256", "")
            if stage in READER_STAGES and REF.fullmatch(product) and SHA.fullmatch(digest):
                payload.update({"stage": stage, "synthetic_only": True, "merge_evidence": False,
                                "product_sha": product, "apk_sha256": digest,
                                "wrapper_sha": os.environ["GITHUB_SHA"],
                                "actions_run": int(os.environ["GITHUB_RUN_ID"])})
                try:
                    snapshot = reader_diagnostic(raw)
                    for prefix, expected in (
                        ("reader_first", (1, False)), ("reader_deck", (1, True)),
                        ("reader_page_two", (2, True)), ("reader_page_one_return", (1, True)),
                    ):
                        if stage in {f"{prefix}_{part}" for part in ("layout", "pixels", "capture")} and (
                            snapshot["expected_page"], snapshot["expected_deck"]
                        ) == expected:
                            payload["post_failure_reader_snapshot"] = snapshot
                except (OSError, ValueError, TypeError, AssertionError):
                    pass  # Omit an unavailable/malformed optional sample without replacing the category.
    (target / "failure-category.json").write_text(
        json.dumps(payload, indent=2, sort_keys=True) + "\n", encoding="utf-8")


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
