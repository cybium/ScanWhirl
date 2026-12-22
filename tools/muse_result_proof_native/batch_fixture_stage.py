"""Stage eight fictional one-page PDFs through normal SAF; never call as a CLI.

Host contract: a fresh modern GitHub emulator with the exact installed .test APK,
one already-kept Atlas Library fixture, detached exact source, and accepted stock
pins. This does not open Batch or change selections. The caller must separately
verify all nine exact Batch rows, including rows reached by scrolling.
"""
import hashlib
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time

PRODUCT = "a94d0e4cb0a29371879b84a300470ddba33be4ef"
STOCK = 51138071945
REF = "refs/heads/review/muse-result-proof-controls-native"
REPO = "cybium/ScanWhirl"
PKG = "com.scanwhirl.app.test"
SHELL = "com.scanwhirl.app.ui.shell.ShellActivityCyan"
VIEWER = "com.scanwhirl.app.ui.DocumentViewerActivity"
DOCS = ("com.google.android.documentsui", "com.android.documentsui")
DOWNLOADS = "/sdcard/Download"
PROVIDER = f"/sdcard/Android/data/{PKG}/files/m07_fixtures"
BASELINE = "atlas-qa-fixture"
PAIR = ("atlas-qa-Pair-Cedar", "atlas-qa-Pair-Reed")
OUTSIDE = "atlas-qa-Outside"
DECOYS = tuple(f"atlas-qa-Decoy-{i}" for i in range(1, 6))
IMPORT_ORDER = (*DECOYS, *PAIR, OUTSIDE)  # Outside is the newest distinct row.
EXPECTED = (BASELINE, *IMPORT_ORDER)
PRODUCER_SHA = "8a3ce0b67fcd604e88ed47057297ec1971cde528f0cfe724d46ee4f058c393d2"
ATLAS_SHA = "3c7dd36641ee2a6ae4d70759f32936e5b4ba94253e26a529234707713c8153e9"


def need(ok, code):
    if not ok:
        raise AssertionError(code)
    return ok


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def adb(ctx, *args, timeout=14):
    return ctx.adb(*args, check=True, timeout=timeout)


def _guard(ctx, product_tree, binding):
    env = os.environ
    for k, v in {"GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted",
                 "RUNNER_OS": "Linux", "GITHUB_REPOSITORY": REPO,
                 "GITHUB_EVENT_NAME": "push", "GITHUB_REF": REF, "LEG": "light"}.items():
        need(env.get(k) == v, "batch-fixture-host-" + k.lower())
    need(sys.platform.startswith("linux") and binding.get("product") == PRODUCT
         and binding.get("stock") == STOCK
         and env.get("GITHUB_SHA") == binding.get("proof")
         and re.fullmatch(r"[a-f0-9]{40}", binding.get("proof", ""))
         and re.fullmatch(r"[a-f0-9]{64}", binding.get("apk_sha256", ""))
         and type(binding.get("apk_bytes")) is int and binding["apk_bytes"] > 0,
         "batch-fixture-binding")
    serial = env.get("ANDROID_SERIAL", "")
    need(re.fullmatch(r"emulator-\d+", serial), "batch-fixture-serial")
    scratch = Path(env["RUNNER_TEMP"]).resolve(strict=True)
    tree = Path(product_tree).resolve(strict=True)
    apk = Path(ctx.apk_path).resolve(strict=True)
    need(tree.is_relative_to(scratch) and apk.is_relative_to(scratch)
         and apk.is_file() and apk.stat().st_size == binding["apk_bytes"]
         and digest(apk) == binding["apk_sha256"], "batch-fixture-local-apk")
    head = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=tree,
                                   timeout=10, text=True).strip()
    atlas = sys.modules.get("atlas")
    atlas_py = tree / "tools/e2e/atlas.py"
    make_pdf = tree / "tools/e2e/make_pdf.py"
    need(head == PRODUCT and atlas is not None
         and type(ctx) is atlas.JourneyContext and Path(atlas.__file__).resolve() == atlas_py
         and digest(atlas_py) == ATLAS_SHA and digest(make_pdf) == PRODUCER_SHA
         and atlas.SERIAL == serial, "batch-fixture-exact-product-source")
    devices = [ln.split() for ln in adb(ctx, "devices").splitlines()
               if ln.strip() and not ln.startswith("List of devices")]
    need(devices == [[serial, "device"]], "batch-fixture-only-emulator")
    need(adb(ctx, "shell", "getprop", "ro.kernel.qemu") == "1"
         and adb(ctx, "shell", "getprop", "ro.build.version.sdk") == "35"
         and (atlas.WIDTH, atlas.HEIGHT, atlas.DENSITY) == (1080, 2400, 2.625)
         and adb(ctx, "shell", "pm", "list", "packages", "com.scanwhirl.app") == "package:" + PKG,
         "batch-fixture-profile")
    mounted = adb(ctx, "shell", "pm", "path", PKG).splitlines()
    path = one(mounted, "batch-fixture-one-installed-apk").removeprefix("package:")
    need(re.fullmatch(r"/data/app/[A-Za-z0-9_./~=+-]+/base\.apk", path)
         and f"/{PKG}-" in path, "batch-fixture-installed-path")
    need(adb(ctx, "shell", "sha256sum", path, timeout=35).split() == [binding["apk_sha256"], path],
         "batch-fixture-installed-apk")
    # Only the previously pinned, pure source builder above is loaded. It has no
    # runtime action here besides returning a PDF for the fixed text below.
    namespace = {"__name__": "muse_canonical_make_pdf"}
    exec(compile(make_pdf.read_bytes(), str(make_pdf), "exec"), namespace)
    return scratch, namespace["build"]


def one(items, code):
    need(len(items) == 1, code)
    return items[0]


def owner(line, package, activity=None):
    if not line or "ResumedActivity" not in line:
        return False
    tail = r"[^\s}]+" if activity is None else re.escape(activity)
    return bool(re.search(r"\b" + re.escape(package) + "/" + tail + r"(?=[\s}]|$)", line))


def on_docs(line):
    return any(owner(line, pkg) for pkg in DOCS)


def box(n):
    m = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds", ""))
    if m is None:
        return None
    l, t, r, b = map(int, m.groups())
    return (l, t, r, b) if 0 <= l < r <= 1080 and 0 <= t < b <= 2400 else None


def find(root, packages, *, rid=None, text=None, desc=None):
    if root is None:
        return []
    return [n for n in root.iter("node") if n.get("package") in packages
            and box(n) is not None
            and (rid is None or n.get("resource-id", "").split("/")[-1] == rid)
            and (text is None or n.get("text") == text)
            and (desc is None or n.get("content-desc") == desc)]


def poll(ctx, check, code, seconds=12):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        tree = ctx.hierarchy(force=True)
        if tree is not None and tree.get("rotation") == "0" and check(tree, ctx.current_window()):
            return tree
        ctx.sleep(.35)
    raise AssertionError(code)


def tap(ctx, root, leaf):
    parent = {child: p for p in root.iter("node") for child in p}
    target = leaf
    while target is not None and target.get("package") == leaf.get("package"):
        if target.get("enabled") == "true" and target.get("clickable") == "true":
            b = box(target)
            need(b is not None and ctx.tap_node(root, target),
                 "batch-fixture-tap-did-not-land")
            return
        target = parent.get(target)
    raise AssertionError("batch-fixture-no-enabled-exact-tap")


def file_rows(root, name):
    if find(root, DOCS, rid="roots_list"):
        return []
    panes = find(root, DOCS, rid="dir_list")
    return find(panes[0], DOCS, rid="title", text=name) if len(panes) == 1 else []


def named_root(ctx, labels):
    root = poll(ctx, lambda r, w: on_docs(w) and
                (find(r, DOCS, rid="roots_list") or find(r, DOCS, desc="Show roots")),
                "batch-fixture-picker-roots")
    if not find(root, DOCS, rid="roots_list"):
        tap(ctx, root, one(find(root, DOCS, desc="Show roots"), "batch-fixture-roots-ambiguous"))

    def candidates(r):
        drawers = find(r, DOCS, rid="roots_list")
        if len(drawers) != 1:
            return []
        return [n for name in labels for n in find(drawers[0], DOCS, rid="title", text=name)]

    root = poll(ctx, lambda r, w: on_docs(w) and len(candidates(r)) == 1,
                "batch-fixture-canonical-root")
    tap(ctx, root, one(candidates(root), "batch-fixture-root-ambiguous"))
    return poll(ctx, lambda r, w: on_docs(w) and not find(r, DOCS, rid="roots_list")
                and len(find(r, DOCS, rid="dir_list")) == 1, "batch-fixture-picker-folder")


def stage(ctx, path, checksum):
    for directory in (DOWNLOADS, PROVIDER):
        location = directory + "/" + path.name
        adb(ctx, "shell", "mkdir", "-p", directory)
        # Never replace an even accidentally matching existing file.
        adb(ctx, "shell", "test", "!", "-e", location)
        adb(ctx, "push", str(path), location, timeout=30)
        need(adb(ctx, "shell", "sha256sum", location).split() == [checksum, location],
             "batch-fixture-staged-pdf-hash")
        if directory == DOWNLOADS:
            adb(ctx, "shell", "am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE",
                "-d", "file://" + location)


def import_exact(ctx, title):
    need(title in IMPORT_ORDER and ctx.launch(), "batch-fixture-launch-library")
    home = poll(ctx, lambda r, w: owner(w, PKG, SHELL) and find(r, (PKG,), rid="swHomeSearch"),
                "batch-fixture-known-library")
    need(not find(home, (PKG,), rid="swDocName", text=title), "batch-fixture-already-in-library")
    need(ctx.open_create_sheet(), "batch-fixture-real-create")
    create = poll(ctx, lambda r, w: owner(w, PKG, SHELL)
                  and len(find(r, (PKG,), rid="swCreateImport")) == 1,
                  "batch-fixture-import-pdf-action")
    tap(ctx, create, one(find(create, (PKG,), rid="swCreateImport"), "batch-fixture-owned-import-target"))
    ready = poll(ctx, lambda r, w: on_docs(w) or (owner(w, PKG, SHELL)
                 and len(find(r, (PKG,), rid="swSheetTitle", text="Before you import")) == 1),
                 "batch-fixture-expected-pdf-picker", 15)
    if find(ready, (PKG,), rid="swSheetTitle", text="Before you import"):
        tap(ctx, ready, one(find(ready, (PKG,), rid="swSheetPrimary", text="Import"),
                            "batch-fixture-import-notice-action"))
    wanted = title + ".pdf"
    root = poll(ctx, lambda r, w: on_docs(w), "batch-fixture-documentsui", 20)
    if not file_rows(root, wanted):
        root = named_root(ctx, ("Downloads", "Download"))
        try:
            root = poll(ctx, lambda r, w: on_docs(w) and bool(file_rows(r, wanted)),
                        "batch-fixture-download-not-listed", 6)
        except AssertionError:
            root = named_root(ctx, ("ScanWhirl test fixtures",))
            root = poll(ctx, lambda r, w: on_docs(w)
                        and (file_rows(r, wanted) or file_rows(r, "fixtures")),
                        "batch-fixture-provider-directory", 8)
            if not file_rows(root, wanted):
                tap(ctx, root, one(file_rows(root, "fixtures"), "batch-fixture-provider-folder"))
                root = poll(ctx, lambda r, w: on_docs(w) and bool(file_rows(r, wanted)),
                            "batch-fixture-provider-pdf", 8)
    tap(ctx, root, one(file_rows(root, wanted), "batch-fixture-exact-filename-required"))

    def viewer(r, w):
        pages = find(r, (PKG,), rid="pageCount")
        return (owner(w, PKG, VIEWER) and len(find(r, (PKG,), rid="docName", text=title)) == 1
                and len(find(r, (PKG,), rid="ux130_l4_select_pages")) == 1 and len(pages) == 1
                and bool(re.match(r"^1 page(?:\b|$)", pages[0].get("text", ""))))

    poll(ctx, viewer, "batch-fixture-one-page-ordinary-viewer", 46)
    ctx.back()
    root = poll(ctx, lambda r, w: owner(w, PKG) and (find(r, (PKG,), rid="swHomeSearch")
                or find(r, (PKG,), rid="swSheetTitle", text="Keep imported document?")),
                "batch-fixture-keep-or-library", 15)
    if find(root, (PKG,), rid="swSheetTitle", text="Keep imported document?"):
        tap(ctx, root, one(find(root, (PKG,), rid="swSheetPrimary", text="Keep"), "batch-fixture-real-keep"))
    poll(ctx, lambda r, w: owner(w, PKG, SHELL)
         and len(find(r, (PKG,), rid="swDocName", text=title)) == 1,
         "batch-fixture-kept-exact-library-item", 16)


def stage_batch_fixtures(ctx, *, product_tree, binding):
    """Return only fixed synthetic names and authoritative staged input digests."""
    scratch, build = _guard(ctx, product_tree, binding)
    need(len(set(EXPECTED)) == 9 and [s for s in EXPECTED if "pair" in s.lower()] == list(PAIR)
         and all(re.fullmatch(r"atlas-qa-[A-Za-z0-9-]+", s) for s in EXPECTED), "batch-fixture-allowlist")
    need(ctx.launch(), "batch-fixture-initial-library-launch")
    before = poll(ctx, lambda r, w: owner(w, PKG, SHELL) and
                  bool(find(r, (PKG,), rid="swDocName", text=BASELINE)),
                  "batch-fixture-missing-active-atlas-baseline")
    need([n.get("text") for n in find(before, (PKG,), rid="swDocName")] == [BASELINE],
         "batch-fixture-library-not-single-known-atlas-source")
    inputs = {}
    with tempfile.TemporaryDirectory(prefix="muse-batch-input-", dir=scratch) as tmp:
        for title in IMPORT_ORDER:
            data = build([[title + " / fictional page 1", "Self-authored Batch test fixture. No real content."]])
            need(isinstance(data, bytes) and data.startswith(b"%PDF-") and 128 < len(data) <= 4096,
                 "batch-fixture-unexpected-pdf-shape")
            path = Path(tmp) / (title + ".pdf")
            path.write_bytes(data)
            checksum = hashlib.sha256(data).hexdigest()
            need(checksum not in (item["sha256"] for item in inputs.values()),
                 "batch-fixture-non-distinct-pdf")
            stage(ctx, path, checksum)
            import_exact(ctx, title)
            inputs[title] = {"sha256": checksum, "bytes": len(data), "pages": 1, "kept_through_saf": True}
    return {"baseline": BASELINE, "expected_titles": list(EXPECTED), "expected_count": 9,
            "pair": list(PAIR), "pair_query": "pair", "newest_outside": OUTSIDE, "inputs": inputs}
