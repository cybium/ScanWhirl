
"""Opt-in, synthetic Android evidence only; active only in a copied targeted Atlas."""
import hashlib
import os
from pathlib import Path
import re

APP = "com.scanwhirl.app.test"
SHA = "9ed615c117ef632a4a0a837e9965be879e019273"


def ok(ctx):
    if (os.environ.get("GITHUB_ACTIONS") != "true" or os.environ.get("LEG") != "light" or
            os.environ.get("ATLAS_JOURNEYS") != "scan_review" or
            os.environ.get("MUSE_EDIT_EXPECTED_SHA") != SHA or
            ctx.adb("shell", "getprop", "ro.build.version.sdk", check=True).strip() != "35"):
        raise AssertionError("Not the approved exact Android edit probe")
    with Path(ctx.apk_path).open("rb") as apk:
        actual = hashlib.file_digest(apk, "sha256").hexdigest()
    if actual != os.environ.get("MUSE_EDIT_APK_SHA256"):
        raise AssertionError("Probe APK SHA-256 mismatch")


def item(ctx, root, name):
    n = ctx.find(root, rid=name)
    if n is None or n.get("package") != APP:
        raise AssertionError("Native app target not found: " + name)
    return n


def hit(ctx, root, label, container_id, labelled_row_id=None):
    container = item(ctx, root, container_id)
    parents = {child: parent for parent in container.iter("node") for child in parent}
    matches = []
    for n in container.iter("node"):
        if n.get("package") != APP or (n.get("content-desc") != label and n.get("text") != label):
            continue
        row = n
        while row is not None and row.get("clickable") != "true":
            row = parents.get(row)
        if (row is not None and row.get("enabled") == "true" and
                (labelled_row_id is None or row.get("resource-id", "").endswith("/" + labelled_row_id)) and
                row not in matches):
            matches.append(row)
    if len(matches) != 1 or not ctx.tap_node(root, matches[0]):
        raise AssertionError("No unique live native action labeled " + label)


def box(n):
    return tuple(int(v) for v in re.findall(r"\d+", n.get("bounds", "")))


def shot(ctx, slug, note):
    row = ctx.capture("edit-review-native-sidecar", slug,
                      ["Create", "Photos", "Scan Review", "Edit"], note)
    if row.get("capture_status") != "ok" or row.get("secure"):
        raise AssertionError("No reviewable actual Android capture for " + slug)


def recap(ctx, root):
    return (item(ctx, root, "titleInput").get("text", ""),
            box(item(ctx, root, "saveDock")), box(item(ctx, root, "focusImage")),
            item(ctx, root, "focusImage").get("content-desc"),
            item(ctx, root, "reviewStatus").get("text"))

def settled(ctx, required, dismissed):
    for _ in range(14):
        root = ctx.hierarchy(force=True)
        if ctx.find(root, rid=required) is not None and ctx.find(root, rid=dismissed) is None:
            return root
        ctx.sleep(0.3)
    raise AssertionError("Native cancellation never restored " + required)

def probe_retake(ctx):
    ok(ctx)
    initial = recap(ctx, ctx.hierarchy(force=True))
    if (not initial[0] or not (initial[3] or "").startswith("Page 1 of 1.") or "Not saved yet" not in (initial[4] or "") or
            not ctx.tap(rid="museReviewMore", timeout=8)):
        raise AssertionError("Native Review More is absent")
    if ctx.wait_for(rid="swSheetTitle", text="More tools", timeout=8) is None:
        raise AssertionError("Wrong action sheet")
    root = ctx.hierarchy(force=True)
    hit(ctx, root, "Retake", "swSheetRoot", "swSheetCommandRow")
    if ctx.wait_for(rid="swSheetTitle", text="Retake this page?", timeout=8) is None:
        raise AssertionError("Native Retake confirmation did not open")
    root = ctx.hierarchy(force=True)
    if "replaces page 1" not in item(ctx, root, "swSheetMessage").get("text", ""):
        raise AssertionError("Wrong retake identity or missing native confirmation")
    shot(ctx, "retake-dialog-page-1", "Native confirmation for seeded page 1; no camera opened")
    if not ctx.tap(rid="swSheetSecondary", timeout=7):
        raise AssertionError("No actual Retake Cancel")
    returned = settled(ctx, "saveDock", "swSheetRoot")
    if (not ctx.wait_activity("ScanReviewActivity", timeout=7) or
            recap(ctx, returned) != initial):
        raise AssertionError("Review identity or controls changed after cancellation")
    shot(ctx, "retake-cancelled-same-review", "Same title, focused page bounds, pinned save")


def probe_crop(ctx):
    ok(ctx)
    root = ctx.hierarchy(force=True)
    controls = [box(item(ctx, root, v)) for v in
                ("btnClose", "musePageEditorHeading", "pageIndicator")]
    paper = box(item(ctx, root, "pageImage"))
    dock = box(item(ctx, root, "pageDock"))
    start_page = item(ctx, root, "pageIndicator").get("text")
    if (any(len(b) != 4 for b in [*controls, paper, dock]) or not
            max(b[3] for b in controls) <= paper[1] < paper[3] <= dock[1]):
        raise AssertionError("The actual page overlaps its header or dock")
    hit(ctx, root, "Crop", "pageDock")
    for _ in range(8):
        crop = ctx.hierarchy(force=True)
        apply = ctx.find(crop, rid="btnApplyCrop")
        if apply is not None and apply.get("enabled") == "true":
            break
        ctx.sleep(0.35)
    else:
        raise AssertionError("Crop never opened with a decoded/valid native Apply state")
    item(ctx, crop, "museCropHeading")
    item(ctx, crop, "cropView")
    cancel = item(ctx, crop, "btnCancelCrop")
    if cancel.get("clickable") != "true" or cancel.get("enabled") != "true":
        raise AssertionError("Crop cannot be cancelled through the actual control")
    shot(ctx, "decoded-crop-ready-not-applied", "Crop decoded; Apply visible and enabled, never pressed")
    if not ctx.tap_node(crop, cancel):
        raise AssertionError("Real crop cancellation did not tap")
    root = settled(ctx, "pageDock", "museCropHeading")
    if item(ctx, root, "pageIndicator").get("text") != start_page:
        raise AssertionError("Cancellation did not return to the same selected page")
    item(ctx, root, "pageDock")
    shot(ctx, "crop-cancelled-same-editor-page", "Original page identity and dock restored")


def probe_page_jump(ctx):
    """Actually use the three-page seeded PDF chooser; no page editing or export."""
    ok(ctx)
    ctx.launch()
    if not ctx.tap(rid="swDocName", text="atlas-qa-fixture", timeout=12):
        raise AssertionError("Known synthetic multi-page document was not reachable")
    if not ctx.wait_activity("DocumentViewerActivity", timeout=12):
        raise AssertionError("The synthetic PDF viewer did not open")
    title = ctx.wait_for(rid="docName", text="atlas-qa-fixture", timeout=9)
    if title is None or not ctx.tap(desc="Edit & crop", timeout=10):
        raise AssertionError("Editor did not open for the exact synthetic PDF")
    if not ctx.wait_activity("PageViewerActivity", timeout=12):
        raise AssertionError("The exact document never entered native Edit")

    def select_page(current, requested):
        start = ctx.wait_for(rid="pageIndicator", text=f"{current} / 3", timeout=8)
        if start is None or start.get("clickable") != "true" or start.get("package") != APP:
            raise AssertionError("The pre-jump native ordinal was missing")
        if not ctx.tap(rid="pageIndicator", text=f"{current} / 3", timeout=6):
            raise AssertionError("Real page chooser could not be pressed")
        if ctx.wait_for(rid="swSheetTitle", text="Go to page", timeout=8) is None:
            raise AssertionError("Page chooser did not show its exact title")
        if not ctx.tap(rid="swSheetInput", timeout=6):
            raise AssertionError("Native page number field was not tappable")
        ctx.type_text(str(requested))
        if ctx.wait_for(rid="swSheetInput", text=str(requested), timeout=7) is None:
            raise AssertionError("Exact page number was not typed")
        ctx.close_ime()
        if not ctx.tap(rid="swSheetPrimary", text="Go", timeout=8):
            raise AssertionError("Native Go confirmation did not activate")
        returned = settled(ctx, "pageDock", "swSheetRoot")
        indicator = item(ctx, returned, "pageIndicator")
        if indicator.get("text") != f"{requested} / 3":
            raise AssertionError("Native chooser returned to the wrong ordinal")
        wanted = f"Page {requested} of 3"
        if ctx.wait_for(rid="pageImage", desc=wanted, timeout=12) is None:
            raise AssertionError("Native paper never advanced to " + wanted)

    if ctx.wait_for(rid="pageImage", desc="Page 1 of 3", timeout=12) is None:
        raise AssertionError("First synthetic paper not present")
    shot(ctx, "jump-synthetic-page-1-before", "Native page 1 before choosing page 3")
    select_page(1, 3)
    shot(ctx, "jump-synthetic-page-3-after", "Native page 3 after Go; cold-check printed page identity")
    select_page(3, 1)
    shot(ctx, "jump-synthetic-page-1-after", "Native page 1 after choosing it again, no document edit")
    if not ctx.tap(rid="btnClose", timeout=7) or not ctx.wait_activity("DocumentViewerActivity", timeout=10):
        raise AssertionError("Native editor failed to return to its document")
    if ctx.wait_for(rid="docName", text="atlas-qa-fixture", timeout=8) is None:
        raise AssertionError("Returning to viewer lost exact synthetic source identity")
    return "real chooser selected 3 and returned to 1; no writes requested"