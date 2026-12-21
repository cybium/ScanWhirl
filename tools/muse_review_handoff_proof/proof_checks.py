"""Verify an exact stock product and retain a narrow native synthetic receipt."""
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
import sys
import xml.etree.ElementTree as ET
from datetime import datetime

REPO = "cybium/ScanWhirl"
PRODUCT = "c1cd92373b7e4a5a7382d7ca38aa68998e206314"
PRODUCT_BRANCH = "redesign/muse-scan-review-handoff"
REVIEW_BRANCH = "review/muse-review-handoff-actions-c1cd923-trace"
GATE = 50772085544
ATLAS = 50773596083
ATLAS_ATTEMPT = 1
STOCK_IDS = {"light": 17428119008, "dark": 17428544338, "hindi": 17427978121,
             "font200": 17428079070, "small24": 17428302760}
GATE_ARTIFACT_ID = 17425753204
APK_ID = 17424609197
APK_BYTES = 58886507
APK_SHA = "4d506b0da21d1ea061e37a1bc08aa9c81bb657ac156ea2b1ea380550ad797379"
PLUGIN = "muse_review_handoff"
APP = "com.scanwhirl.app.test"
SUB = "tools/muse_review_handoff_proof"
ADAPTER = f"tools/e2e/journeys/{PLUGIN}.py"
ALLOWED = {
    ".github/workflows/muse-review-handoff-native-proof.yml",
    *(f"{SUB}/{name}" for name in ("README.md", PLUGIN + ".py", "proof_checks.py", "run_probe.sh")),
}
STOCK = {"light": (35, 411.4, 85), "dark": (35, 411.4, 75), "hindi": (35, 411.4, 76),
         "font200": (35, 411.4, 77), "small24": (24, 320.0, 77)}
CAPTURES = {"light": {
    "edit-review-source-one": "ScanReviewActivity",
    "edit-review-source-two": "ScanReviewActivity",
    "review-more-two-choices": "ScanReviewActivity",
    "review-page-two-retake-confirmation": "ScanReviewActivity",
    "review-retake-cancelled": "ScanReviewActivity",
    "review-optional-category-kept-page-two": "ScanReviewActivity",
    "edit-page-two-before-filter": "PageViewerActivity",
    "edit-preview-page-two-grey": "PageViewerActivity",
    "edit-original-page-two-same-frame": "PageViewerActivity",
    "edit-grey-page-two-restored": "PageViewerActivity",
    "edit-applied-page-two-unsaved": "ScanReviewActivity",
    "saved-workspace-one-real-save": "DocumentViewerActivity",
    "saved-pdf-page-one": "PdfViewerActivity",
    "saved-pdf-pages-open": "PdfViewerActivity",
    "saved-pdf-page-two-grey": "PdfViewerActivity",
    "saved-pdf-page-one-restored": "PdfViewerActivity",
    "library-one-two-page-scan": "ShellActivityCyan"
}}


def require(value, reason):
    if not value:
        raise AssertionError(reason)


def git(where, *args):
    return subprocess.check_output(["git", "-C", str(where), *args], timeout=35)


def text(where, *args):
    return git(where, *args).decode().strip()


def sha(path):
    with path.open("rb") as file:
        return hashlib.file_digest(file, "sha256").hexdigest()


def load(path):
    return json.loads(path.read_text(encoding="utf-8"))


def unique(rows, label):
    rows = list(rows)
    require(len(rows) == 1, f"Missing or ambiguous {label}")
    return rows[0]


def artifact_path(folder, name, extension):
    require(Path(name).name == name and re.fullmatch(r"[A-Za-z0-9_.-]+" + re.escape(extension), name),
            "Malformed native artifact path")
    f = folder / name
    require(f.is_file() and not f.is_symlink(), "Missing real evidence " + name)
    return f


def api(path):
    require(os.environ.get("GH_TOKEN"), "GitHub read-only token absent")
    return json.loads(subprocess.check_output(["gh", "api", "repos/" + REPO + "/" + path], timeout=30))


def host():
    expectations = {"GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted",
                    "GITHUB_REPOSITORY": REPO, "GITHUB_REF": "refs/heads/" + REVIEW_BRANCH,
                    "GITHUB_EVENT_NAME": "push"}
    require(all(os.environ.get(k) == v for k, v in expectations.items()),
            "GitHub-hosted synthetic review job only")
    return Path(os.environ["RUNNER_TEMP"]).resolve()


def product_review():
    root = Path(os.environ["GITHUB_WORKSPACE"])
    require(text(root, "rev-parse", "HEAD") == os.environ["GITHUB_SHA"] and
            text(root, "show", "-s", "--format=%P", "HEAD") == PRODUCT,
            "Proof ref is not a single direct child of the exact product")
    diff = text(root, "diff", "--name-status", "--no-renames", PRODUCT, "HEAD").splitlines()
    require(set(diff) == {"A\t" + p for p in ALLOWED} and len(diff) == len(ALLOWED),
            "Only the five reviewed supplemental files may be added")
    for path in ALLOWED:
        require(text(root, "ls-tree", "HEAD", "--", path).split()[:2] == ["100644", "blob"],
                "Expected regular source only: " + path)
    return root


def idle():
    current = int(os.environ["GITHUB_RUN_ID"])
    for state in ("requested", "waiting", "pending", "queued", "in_progress"):
        response = api(f"actions/runs?status={state}&per_page=100")
        require(response["total_count"] <= 100, "No reliable observation of the repository queue")
        require(all(v["id"] == current for v in response["workflow_runs"]),
                "Another repository workflow is active; leave it untouched: " + state)


def successful_run(run_id, workflow, names):
    r = api(f"actions/runs/{run_id}")
    require(r["id"] == run_id and r["repository"]["full_name"] == REPO and
            r["head_sha"] == PRODUCT and r["head_branch"] == PRODUCT_BRANCH and
            r["path"].split("@", 1)[0] == ".github/workflows/" + workflow + ".yml" and
            r["status"] == "completed" and r["conclusion"] == "success",
            "Official exact " + workflow + " is not green")
    result = api(f"actions/runs/{run_id}/jobs?filter=latest&per_page=100")
    require(result["total_count"] <= 100, "Cannot authenticate official job set")
    for name in names:
        row = unique((j for j in result["jobs"] if j["name"] == name or j["name"].startswith(name + ",")), name)
        require(row["conclusion"] == "success", "Official exact job not green: " + name)
    return r


def utc(value):
    require(isinstance(value, str) and re.fullmatch(
        r"\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?(?:Z|\+00:00)", value),
        "Missing exact GitHub UTC timestamp")
    return datetime.fromisoformat(value.replace("Z", "+00:00"))


def attempt_jobs(attempt):
    obj = api(f"actions/runs/{ATLAS}/attempts/{attempt}/jobs?per_page=100")
    require(obj["total_count"] == len(obj["jobs"]) <= 100, "Incomplete official attempt jobs")
    return obj["jobs"]


def job_window(jobs, attempt, leg, conclusion):
    job = unique((j for j in jobs if j["name"].startswith(f"atlas ({leg},")),
                 f"Atlas {leg} job in attempt {attempt}")
    require(job.get("run_id") == ATLAS and job.get("run_attempt") == attempt and
            job.get("head_sha") == PRODUCT and job.get("status") == "completed" and
            job.get("conclusion") == conclusion and type(job.get("id")) is int and job["id"] > 0,
            f"Wrong or unfinished Atlas {leg} attempt {attempt} job")
    start, end = utc(job.get("started_at")), utc(job.get("completed_at"))
    require(start < end, f"Invalid {leg} attempt {attempt} execution window")
    return start, end


def artifact_identity(asset, name, artifact_id):
    run = asset.get("workflow_run") or {}
    require(type(artifact_id) is int and artifact_id > 0 and asset.get("id") == artifact_id and
            asset.get("name") == name and asset.get("expired") is False and
            run.get("id") == ATLAS and run.get("head_sha") == PRODUCT and
            run.get("head_branch") == PRODUCT_BRANCH,
            "Unauthenticated or expired stock artifact: " + name)


def select_atlas_artifacts(latest_attempt, jobs, assets):
    require(latest_attempt == ATLAS_ATTEMPT == 1, "Need the reviewed first-attempt stock success")
    chosen = {}
    for leg, pinned_id in STOCK_IDS.items():
        start, end = job_window(jobs, latest_attempt, leg, "success")
        name = "atlas-" + leg
        item = unique((a for a in assets if a.get("name") == name), name)
        artifact_identity(item, name, pinned_id)
        require(start <= utc(item.get("created_at")) <= end, "Stock artifact outside its exact job window")
        chosen[leg] = pinned_id
    require(set(chosen) == set(STOCK) and len(set(chosen.values())) == len(STOCK), "Not all five stock profiles")
    return chosen


def preflight():
    product_review()
    idle()
    successful_run(GATE, "gate", ["verdict", "lint", "manifest", "release"])
    gate_asset = api(f"actions/artifacts/{GATE_ARTIFACT_ID}")
    gate_source = gate_asset.get("workflow_run") or {}
    require(gate_asset.get("id") == GATE_ARTIFACT_ID and gate_asset.get("name") == "gate-result"
            and gate_asset.get("expired") is False and gate_source.get("id") == GATE
            and gate_source.get("head_sha") == PRODUCT and gate_source.get("head_branch") == PRODUCT_BRANCH,
            "Untrusted official Gate evidence")
    atlas = successful_run(ATLAS, "atlas", ["build"] + [f"atlas ({leg}" for leg in STOCK])
    apk = api(f"actions/artifacts/{APK_ID}")
    artifact_identity(apk, "test-apk", APK_ID)
    listed = api(f"actions/runs/{ATLAS}/artifacts?per_page=100")
    require(listed["total_count"] == len(listed["artifacts"]) <= 100, "Incomplete Atlas artifact history")
    chosen = select_atlas_artifacts(atlas["run_attempt"], attempt_jobs(1), listed["artifacts"])
    with Path(os.environ["GITHUB_OUTPUT"]).open("a", encoding="utf-8") as out:
        out.write("stock_artifact_ids=" + ",".join(map(str, chosen.values())) + "\n")
    print("Exact stock artifact IDs: " + ", ".join(f"{leg}={aid}" for leg, aid in chosen.items()))


def harness(root, include_adapter=False):
    names = {p for p in text(root, "ls-tree", "-r", "--name-only", PRODUCT, "tools/e2e/journeys").splitlines()
             if p.endswith(".py")}
    names |= {"tools/e2e/atlas.py", "tools/e2e/atlas.sh", "tools/e2e/uitool.py", "tools/e2e/make_pdf.py",
              "tools/e2e/test_atlas.py", ".github/workflows/atlas.yml", ".circleci/config.yml"}
    digests = {p: hashlib.sha256(git(root, "show", PRODUCT + ":" + p)).hexdigest() for p in sorted(names)}
    if include_adapter:
        source = Path(__file__).with_name(PLUGIN + ".py")
        digests[ADAPTER] = sha(source)
        for p, expected in digests.items():
            require(sha(root / p) == expected, "Unexpected disposable harness bytes at " + p)
    return digests


def numerical_gate(folder):
    verdict = (folder / "gate-result.txt").read_text(encoding="utf-8").strip()
    shards = (folder / "shard-result.txt").read_text(encoding="utf-8").strip()
    lines = verdict.splitlines()
    hit = re.fullmatch(r"GATE PASS tests=(\d+) failures=0 skipped=0 lint=\[0 errors[^\n]*\]",
                       lines[-1] if lines else "")
    matches = [l for l in lines if re.match(r"^(?:GATE|TARGETED) (?:PASS|FAIL) ", l)]
    require(verdict == shards and len(matches) == 1 and hit and int(hit[1]) >= 3800,
            "Missing numerical full Gate with unchanged floor and zero failures, skips, lint errors")
    return int(hit[1])


def report_identity(r, leg, event, targeted, files):
    api_level, width, expected_count = STOCK[leg]
    mode, prov, required = r["mode"], r["provenance"], r["required"]
    expected_mode = "targeted" if targeted else "full"
    require(r.get("sha") == prov.get("commit") == PRODUCT and prov.get("event_sha") == event and
            prov.get("apk_sha256") == APK_SHA and prov.get("files") == files and
            r["leg"] == leg and str(r["api"]) == str(api_level) and
            abs(r["dp_width"] - width) <= 0.1 and
            r["density"] == (2.0 if leg == "small24" else 2.625) and
            mode["name"] == expected_mode and mode["merge_evidence"] is (not targeted) and
            mode["journeys"] == ([PLUGIN] if targeted else []) and r["verdict"]["status"] == "PASS"
            and not required["missing"] and not required["failed"],
            "Not an exact green " + expected_mode + " report: " + leg)
    if not targeted:
        require(len(required["declared"]) == len(required["results"]) == expected_count and
                len({row["name"] for row in required["results"]}) == expected_count,
                "Official required inventory changed: " + leg)
    return required


def stock_pairs(folder, leg, required):
    # The exact official inventory has a measured leg-width result in lieu of a
    # screenshot. Only that one named state may omit PNG/XML and their hashes.
    width = unique((row for row in required["results"] if row["name"] == "leg-width"),
                   "official computed leg-width state")
    require(width["status"] == "captured" and width["detail"] == f"{STOCK[leg][1]:.1f} dp" and
            all(width[key] == "" for key in ("png", "sha256", "xml", "xml_sha256")),
            "The one stock computed width state was not positively validated")
    pairs = 0
    for row in required["results"]:
        if row["name"] == "leg-width":
            continue
        require(row["status"] == "captured", "Official state not captured: " + row["name"])
        for ext, hash_field in (("png", "sha256"), ("xml", "xml_sha256")):
            p = artifact_path(folder, row[ext], "." + ext)
            require(sha(p) == row[hash_field], "Official raw pair hash changed: " + leg + "/" + row["name"])
        pairs += 1
    return pairs


def authenticated_stock_output():
    raw = os.environ.get("MUSE_STOCK_ARTIFACT_IDS", "")
    require(re.fullmatch(r"[1-9][0-9]*(?:,[1-9][0-9]*){4}", raw),
            "Missing five authenticated stock artifact IDs")
    ids = dict(zip(STOCK, map(int, raw.split(","))))
    require(ids == STOCK_IDS, "Stock artifact pins differ from the reviewed official pass")
    return ids


def stock(tmp):
    authenticated_stock_output()
    count = numerical_gate(tmp / "muse-official-gate")
    files = harness(Path(os.environ["GITHUB_WORKSPACE"]))
    observed = 0
    for leg in STOCK:
        folder = tmp / "muse-official-atlas" / ("atlas-" + leg) / leg
        required = report_identity(load(folder / "report.json"), leg, PRODUCT, False, files)
        pair_count = stock_pairs(folder, leg, required)
        require(pair_count + 1 == len(required["results"]), "Wrong stock width and capture mix")
        observed += len(required["results"])
    require(observed == 390, "Exact full Atlas must prove all 390 required states")
    print(f"Official exact Gate: {count} tests, 0 failures/skips/lint errors. Official Atlas: {observed}/390.")


def check_apk(folder):
    apk = folder / "app-debug.apk"
    require(apk.is_file() and not apk.is_symlink() and apk.stat().st_size == APK_BYTES and sha(apk) == APK_SHA,
            "Raw stock APK exact length and SHA-256 do not match")
    require((folder / "apk-sha256.txt").read_text(encoding="utf-8").strip() ==
            APK_SHA + "  app/build/outputs/apk/debug/app-debug.apk", "Official APK raw receipt differs")
    print("Rehashed official exact APK independently")


def prepare(work, tmp):
    require(tmp in work.resolve().parents and text(work, "rev-parse", "HEAD") == PRODUCT and
            not text(work, "status", "--porcelain"), "Not a clean disposable exact checkout")
    target = work / ADAPTER
    require(not target.exists(), "Official harness already contains this proof adapter")
    source = Path(__file__).with_name(PLUGIN + ".py")
    with target.open("xb") as f:
        f.write(source.read_bytes())
    require(text(work, "status", "--porcelain") == "?? " + ADAPTER, "Unexpected overlay mutation")


def native_frames(report, out, leg, allow_partial=False):
    result = {}
    requested = CAPTURES[leg]
    if allow_partial:
        requested = requested | {"saved-workspace-action-unproven": "DocumentViewerActivity"}
    for slug, activity in requested.items():
        hits = [r for r in report["screens"] if r.get("slug") == slug and
                r.get("capture_status") == "ok" and r.get("secure") is False and
                APP + "/" in r.get("window", "") and activity in r["window"]]
        if not hits and allow_partial:
            continue
        row = unique(hits, slug)
        png, xml = [artifact_path(out, row[ext], "." + ext) for ext in ("png", "xml")]
        with png.open("rb") as f:
            head = f.read(24)
        require(head[:8] == b"\x89PNG\r\n\x1a\n" and head[12:16] == b"IHDR" and png.stat().st_size > 1024,
                "PNG was not captured: " + slug)
        tree = ET.parse(xml).getroot()
        require(tree.get("rotation") == "0", "Nonportrait proof XML")
        result[slug] = {"row": row, "png": png, "xml": xml, "tree": tree,
                        "raw_size": list(struct.unpack(">II", head[16:24]))}
    if not allow_partial:
        require([r["row"]["n"] for r in result.values()] ==
                sorted({r["row"]["n"] for r in result.values()}), "Native frames out of action order")
    return result


def exact_observation(p, frames, leg):
    require(p["product_sha"] == PRODUCT and p["apk_sha256"] == APK_SHA and p["leg"] == leg and
            p["synthetic_only"] is True and p["merge_evidence"] is False, "Untrusted native proof receipt")
    original = {r[k].name: sha(r[k]) for r in frames.values() for k in ("png", "xml")}
    require(original == p["capture_sha256"], "Native XML/PNG hash set differs")
    return original


def recompute(frames, leg):
    # Re-read native raw pixels and hierarchy, not just the action-step JSON.
    import muse_review_handoff as probe
    _, w, h, _ = probe.PROFILES[leg]
    require(all(f["row"]["screen_size"] == [w, h] and f["raw_size"] == [w, h] for f in frames.values()),
            "Wrong logical or raw modern Android dimensions")
    def tree(slug):
        return frames[slug]["tree"]
    def raster(slug):
        return probe.load_png(frames[slug]["png"], leg)
    def marker(slug, region):
        return probe.marker_pixels(raster(slug), region)
    one = "edit-review-source-one"
    two = "edit-review-source-two"
    returned = "review-retake-cancelled"
    applied = "edit-applied-page-two-unsaved"
    first = probe.review_frame(tree(one), 1, "Not saved yet")
    second = probe.review_frame(tree(two), 2, "Not saved yet")
    category = "review-optional-category-kept-page-two"
    selected = probe.review_frame(tree(category), 2, "Not saved yet")
    final = probe.review_frame(tree(applied), 2, "Edited \u00b7 not saved")
    name = first[0]
    require(second[0] == selected[0] == name and second[2] == selected[2] and final == selected,
            "Not the same named staged page before and after Apply")
    first_source = marker(one, probe.fit(first[1], 4/3))
    raw = marker(two, probe.fit(second[1], 4/3))
    grey = marker(applied, probe.fit(final[1], 4/3))
    families = [probe.family(first_source), probe.family(raw)]
    require(set(families) == {"stock-rust", "stock-blue"} and probe.grey(grey)
            and probe.marker_bands(first_source, 25) and probe.marker_bands(raw, 25)
            and probe.grey_marker_bands(grey),
            "Review does not show two distinct genuine sources in their actual initial order and the staged filter")
    probe.review_more(tree("review-more-two-choices"))
    probe.retake_confirmation(tree("review-page-two-retake-confirmation"))
    unchanged = probe.review_frame(tree(returned), 2, "Not saved yet")
    require(unchanged == second and marker(returned, probe.fit(unchanged[1], 4/3)) == raw,
            "Cancel didn't return to the same source")
    selected_pixels = marker(category, probe.fit(selected[1], 4/3))
    require(probe.family(selected_pixels) == families[1] and probe.marker_agreement(raw, selected_pixels) >= 32
            and all(probe.STUDY_STATUS_INFIX in probe.item(tree(s), "reviewStatus").get("text", "")
                    for s in (category, applied)),
            "The optional selection or same real page disappeared before the one Save")
    probe.review_layout(tree(category))
    probe.saved_workspace(tree("saved-workspace-one-real-save"), name)
    matches = {}
    for slug, page, deck, source, key in (
        ("saved-pdf-page-one", 1, False, first_source, "reader_page_one_original_matches_of_36"),
        ("saved-pdf-pages-open", 1, True, first_source, None),
        ("saved-pdf-page-two-grey", 2, True, grey, "reader_page_two_grey_matches_of_36"),
        ("saved-pdf-page-one-restored", 1, True, first_source, "reader_page_one_restored_matches_of_36"),
    ):
        region, _ = probe.reader_frame(tree(slug), name, page, deck)
        colors = marker(slug, region)
        require(probe.reader_match(colors, source, page), "Saved Reader page does not match the staged fixture")
        if key:
            matches[key] = probe.marker_agreement(source, colors)
    probe.one_library_record(tree("library-one-two-page-scan"), name)
    return {**probe.review_layout(tree(one)), **matches, "reader_page_index_sequence": [1, 2, 1],
            "reader_title_matches_saved_workspace_and_library": True,
            "page_count": 2, "library_record_delta": 1, "source_families_in_original_order": families}


def verify(work, out, verified, tmp):
    leg = os.environ["LEG"]
    require(all(tmp in p.resolve().parents for p in (work, out, verified)), "Evidence outside runner temp")
    report = load(out / "report.json")
    files = harness(work, include_adapter=True)
    report_identity(report, leg, os.environ["GITHUB_SHA"], True, files)
    frames = native_frames(report, out, leg)
    receipt_path = artifact_path(out, f"{PLUGIN}-{leg}.json", ".json")
    receipt = load(receipt_path)
    file_hashes = exact_observation(receipt, frames, leg)
    measured = recompute(frames, leg)
    require(all(receipt["observations"].get(k) == v for k, v in measured.items()) and
            receipt["observations"]["save_taps"] == 1 and receipt["observations"]["share_taps"] == 0 and
            receipt["observations"]["retake_confirmation_cancelled_for_page"] == 2 and
            receipt["observations"]["same_page_edited_not_saved_before_save"] is True and
            receipt["observations"]["verified_shared_bytes"] is False,
            "Action-time receipt and independent raw frame analysis differ")
    verified.mkdir(exist_ok=False)
    captured = {}
    for slug, e in frames.items():
        captured[slug] = {"png": e["png"].name, "xml": e["xml"].name, "png_size": e["raw_size"],
                          "logical_screen_size": e["row"]["screen_size"]}
        for k in ("png", "xml"):
            f = e[k]
            dest = verified / f.name
            shutil.copyfile(f, dest)
            require(sha(dest) == file_hashes[f.name], "Copied original artifact digest changed")
    for p in (receipt_path, out / "report.json"):
        shutil.copyfile(p, verified / p.name)
        file_hashes[p.name] = sha(verified / p.name)
    manifest = {"status": "verified-synthetic-native", "merge_evidence": False,
                "official_gate_run": GATE, "official_full_atlas_run": ATLAS, "stock_apk_artifact_id": APK_ID,
                "official_stock_atlas_artifact_ids": authenticated_stock_output(),
                "apk_sha256": APK_SHA, "apk_bytes": APK_BYTES, "product_sha": PRODUCT,
                "proof_run": int(os.environ["GITHUB_RUN_ID"]), "proof_sha": os.environ["GITHUB_SHA"],
                "leg": leg, "captures": captured, "sha256": file_hashes,
                "recomputed_native_observations": measured, "harness_sha256": files}
    (verified / "verified-synthetic-native.json").write_text(json.dumps(manifest, indent=2) + "\n",
                                                             encoding="utf-8")


def copy_safe_transition_trace(out, dst, leg):
    import muse_review_handoff as probe
    trace_path = out / probe.TRACE_NAME
    if not trace_path.is_file() or trace_path.is_symlink():
        return None
    trace = load(artifact_path(out, probe.TRACE_NAME, ".json"))
    roots = {"status": "diagnostic-only", "verified": False, "merge_evidence": False,
             "product_sha": PRODUCT, "proof_sha": os.environ["GITHUB_SHA"], "apk_sha256": APK_SHA,
             "proof_run": int(os.environ["GITHUB_RUN_ID"]), "leg": leg}
    metadata = roots | {
        "phase": None, "dispatch": None, "button_px": None, "before_owner": None,
        "before_focused": None, "foreground": None, "last_owned_activity": None,
        "first_focused_activity": None, "visible_toasts": None, "logcat_available": None,
        "allowlisted_events": None, "reader_observed": None,
    }
    require(type(trace) is dict and set(trace) == set(metadata)
            and all(trace[k] == v and type(trace[k]) is type(v) for k, v in roots.items()),
            "Bad transition trace provenance or schema")
    phases = ("before dispatch", "dispatched", "reader observed", "reader not observed")
    require(trace["phase"] in phases and trace["dispatch"] in
            ("not attempted", "attempted without confirmed exit", "exit zero"),
            "Unknown transition outcome")
    require(type(trace["reader_observed"]) is bool and type(trace["logcat_available"]) is bool
            and trace["reader_observed"] == (trace["phase"] == "reader observed"),
            "Invalid transition observation flags")
    owners = (None, *probe.TRACE_OWNERS)
    for key in ("before_owner", "before_focused", "last_owned_activity", "first_focused_activity"):
        require(trace[key] in owners, "Nonallowlisted activity value")
    size = probe.PROFILES[leg][1:3]
    bounds = trace["button_px"]
    if bounds is not None:
        require(type(bounds) is list and len(bounds) == 4 and all(type(i) is int for i in bounds)
                and probe.inside((0, 0, *size), tuple(bounds)), "Unsafe View PDF source bounds")
    fore = trace["foreground"]
    require(type(fore) is list and len(fore) <= 24, "Unexpected activity trace size")
    for row in fore:
        require(type(row) is dict and set(row) == {"after_ms", "activity"}
                and type(row["after_ms"]) is int and 0 <= row["after_ms"] <= 120000
                and row["activity"] in owners, "Unexpected activity trace data")
    toasts = trace["visible_toasts"]
    require(type(toasts) is list and len(toasts) <= len(probe.TRACE_TOASTS)
            and all(s in probe.TRACE_TOASTS for s in toasts), "Nonallowlisted toast text")
    events = trace["allowlisted_events"]
    require(type(events) is list and len(events) <= 32, "Unexpected event trace size")
    for row in events:
        require(type(row) is dict and (
            (set(row) == {"event", "text"} and row["event"] == "same-app toast log"
             and row["text"] in probe.TRACE_TOASTS) or
            (set(row) == {"event", "activity"} and row["activity"] in probe.TRACE_OWNERS
             and row["event"] in (*probe.TRACE_SYSTEM_ACTIONS, *probe.TRACE_EVENT_TAGS))),
            "Nonallowlisted event trace data")
    target = dst / trace_path.name
    shutil.copyfile(trace_path, target)
    require(sha(target) == sha(trace_path), "Transition trace bytes changed")
    return {"name": target.name, "sha256": sha(target)}


def diagnostic(out, dst, tmp):
    leg = os.environ["LEG"]
    require(all(tmp in p.resolve().parents for p in (out, dst)), "Diagnostic outside runner temp")
    dst.mkdir(exist_ok=False)
    names = []
    report_path = out / "report.json"
    if report_path.is_file() and not report_path.is_symlink():
        report = load(report_path)
        prov = report["provenance"]
        require(prov["commit"] == PRODUCT and prov["apk_sha256"] == APK_SHA and report["leg"] == leg,
                "Will not export diagnostics from other app builds or profiles")
        for data in native_frames(report, out, leg, allow_partial=True).values():
            for k in ("png", "xml"):
                src = data[k]
                shutil.copyfile(src, dst / src.name)
                names.append(src.name)
    transition = copy_safe_transition_trace(out, dst, leg)
    info = {"status": "diagnostic-only", "verified": False, "merge_evidence": False,
            "product_sha": PRODUCT, "apk_sha256": APK_SHA, "leg": leg, "partial_synthetic_files": names,
            "view_pdf_transition": transition,
            "reason": "Native proof or its independent verification failed; no success artifact."}
    (dst / "diagnostic-only.json").write_text(json.dumps(info, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    tmp = host()
    commands = {"preflight": (0, lambda: preflight()), "stock": (0, lambda: stock(tmp)),
                "idle": (0, lambda: idle()), "apk": (1, check_apk),
                "prepare": (1, lambda work: prepare(work, tmp)),
                "verify": (3, lambda work, out, dst: verify(work, out, dst, tmp)),
                "diagnostic": (2, lambda out, dst: diagnostic(out, dst, tmp))}
    need = commands.get(sys.argv[1]) if len(sys.argv) >= 2 else None
    require(need is not None and len(sys.argv[2:]) == need[0], "Unknown proof check or wrong arguments")
    need[1](*map(Path, sys.argv[2:]))
