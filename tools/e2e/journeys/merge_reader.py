"""Journey plugin: Merge device PDFs -> reader preview -> merged reader (light).

Real controls: Tools > Merge > ToolSetup > "Merge PDFs from this phone" -> SAF
picker (one file per pick) -> MergePdfActivity -> Preview -> PdfViewerActivity ->
Merge -> PdfViewerActivity. The merge adds one Library copy. Both source PDFs
are preserved.
"""

import re
import tempfile
from pathlib import Path
from make_pdf import build

LEGS, NEEDS_FIXTURE = ("light",), False
FIRST_PDF, SECOND_PDF = "atlas-qa-fixture.pdf", "atlas-merge-second.pdf"
FIRST_PAGES, SECOND_PAGES = 3, 2
MERGED_PAGES = FIRST_PAGES + SECOND_PAGES
DOWNLOADS, MERGE_DEVICE = "/sdcard/Download/", "Merge PDFs from this phone"
RASTERIZE_NOTE = "Pages become images, so text is no longer selectable. Editing works the same."

REQUIRED = [
    {"name": "mr-builder-two", "activity": "MergePdfActivity", "root": "btnMerge"},
    {"name": "mr-preview-reader", "activity": "PdfViewerActivity", "root": "pdfPager", "text": "1 / %d" % FIRST_PAGES},
    {"name": "mr-preview-next", "activity": "PdfViewerActivity", "root": "pdfPageIndicator", "text": "2 / %d" % FIRST_PAGES},
    {"name": "mr-merged-reader", "activity": "PdfViewerActivity", "root": "pdfPageIndicator", "text": "1 / %d" % MERGED_PAGES},
    {"name": "mr-merged-next", "activity": "PdfViewerActivity", "root": "pdfPageIndicator", "text": "2 / %d" % MERGED_PAGES},
    {"name": "mr-merged-last", "activity": "PdfViewerActivity", "root": "pdfPageIndicator", "text": "%d / %d" % (MERGED_PAGES, MERGED_PAGES)},
]
MUST_DIFFER = [("mr-preview-reader", "mr-merged-reader"), ("mr-preview-next", "mr-merged-next"),
               ("mr-merged-next", "mr-merged-last")]

def _jump_to_page(ctx, page, total):
    label = "%d / %d" % (page, total)
    root = ctx.hierarchy()
    strip = ctx.find(root, rid="readerStrip")
    thumb = ctx.find(strip, desc=label)
    return (thumb is not None and ctx.tap_node(root, thumb)
            and ctx.wait_for(rid="pdfPageIndicator", text=label, timeout=10) is not None)


def _reader_pair(ctx, area, slug, path, total, first_state, next_state, note):
    if ctx.wait_for(rid="pdfPageIndicator", text="1 / %d" % total, timeout=20) is None:
        return False
    ctx.capture(area, slug, path, note, state=first_state)
    if not ctx.tap(rid="readerDockPages", timeout=6):
        return False
    if ctx.wait_for(rid="readerStrip", timeout=6) is None or not _jump_to_page(ctx, 2, total):
        return False
    ctx.capture(area, slug + "-next", path + ["Page 2"], "Page strip jumped to page 2", state=next_state)
    return True

def _seed_second_pdf(ctx):
    data = build([["Atlas merge fixture B / page 1", "Self-authored fictional second PDF"],
                  ["Atlas merge fixture B / page 2", "Second fictional page, no real content"]])
    with tempfile.TemporaryDirectory() as tmp:
        local = Path(tmp) / SECOND_PDF
        local.write_bytes(data)
        ctx.adb("shell", "mkdir", "-p", DOWNLOADS, timeout=20)
        ctx.adb("push", str(local), DOWNLOADS + SECOND_PDF, timeout=40)
    ctx.adb("shell", "am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE",
            "-d", "file://" + DOWNLOADS + SECOND_PDF, timeout=20)
    listing = ctx.adb("shell", "ls", DOWNLOADS, timeout=20)
    if FIRST_PDF not in listing or SECOND_PDF not in listing:
        raise AssertionError("merge fixtures missing from %s: %r" % (DOWNLOADS, listing))

def _open_merge_builder(ctx):
    opened, detail = ctx.open_tool_tile("merge", "Merge")
    if not opened: raise AssertionError("Merge tile unavailable: %s" % detail)
    if ctx.wait_for(rid="toolSetupScroll", timeout=15) is None:
        raise AssertionError("Merge setup screen missing")
    for _ in range(6):
        if ctx.tap(text=MERGE_DEVICE, timeout=1):
            break
        if not ctx.scroll_page():
            raise AssertionError("Merge device-PDF link not reachable")
    else:
        raise AssertionError("Merge device-PDF link not found")
    seen = ctx.wait_for_any([{"rid": "mergeList"}, {"desc": "Show roots"},
                             {"text": "Recent"}, {"text": "Open from"}], timeout=25)
    if seen is None: raise AssertionError("Merge builder/picker did not open")

def _open_downloads(ctx):
    if not ctx.tap(desc="Show roots", timeout=4):
        return False
    ctx.sleep(1.2)
    for label in ("Downloads", "Download"):
        if ctx.tap(text=label, timeout=2):
            ctx.sleep(1.0)
            return True
    for label in ("This device", "Internal storage"):
        if ctx.tap(text=label, timeout=2):
            ctx.sleep(1.0)
            for sub in ("Download", "Downloads"):
                if ctx.tap(text=sub, timeout=2):
                    ctx.sleep(0.8)
                    return True
    return False

def _pick_one(ctx, name):
    if ctx.wait_for(text=name, timeout=1) is None:
        if not _open_downloads(ctx) or ctx.wait_for(text=name, timeout=8) is None:
            return False
    root = ctx.hierarchy()
    node = ctx.find(root, text=name) if root is not None else None
    if node is None or not ctx.tap_node(root, node):
        return False
    ctx.sleep(0.8)
    if ctx.wait_for_picker(timeout=2) is not None:
        ctx.confirm_picker()
    return ctx.wait_activity("MergePdfActivity", timeout=15)

def _builder(ctx, expected):
    if ctx.wait_for(rid="mergeList", timeout=20) is None:
        raise AssertionError("Merge builder list missing")
    root = ctx.hierarchy()
    for _ in range(10):
        names, positions = [], []
        if root is not None:
            for node in root.iter("node"):
                rid = (node.get("resource-id") or "").rsplit("/", 1)[-1]
                text = (node.get("text") or "").strip()
                if rid == "pdfName":
                    names.append(text)
                elif rid == "ux130_l3_merge_position":
                    positions.append(text)
        if len(names) >= len(expected):
            break
        ctx.sleep(0.5)
        root = ctx.hierarchy()
    wanted = ["File %d of %d" % (i + 1, len(expected)) for i in range(len(expected))]
    if names != expected:
        raise AssertionError("Merge rows are %r, expected %r" % (names, expected))
    if positions != wanted:
        raise AssertionError("Merge positions are %r, expected %r" % (positions, wanted))
    merge = ctx.find(root, rid="btnMerge") if root is not None else None
    if merge is None or (merge.get("enabled") == "true") != (len(expected) >= 2):
        raise AssertionError("Merge primary enabled state is wrong for %d rows" % len(expected))

def _preview_and_next(ctx):
    root = ctx.hierarchy()
    preview = ctx.find(root, rid="btnPreview") if root is not None else None
    if preview is None or not ctx.tap_node(root, preview):
        raise AssertionError("Preview control missing on the first row")
    if not ctx.wait_activity("PdfViewerActivity", timeout=20):
        raise AssertionError("Preview reader did not open")
    if not _reader_pair(ctx, "journeys", "merge-reader-preview",
                        ["Tools", "Merge", "Preview", "Reader"], FIRST_PAGES,
                        "mr-preview-reader", "mr-preview-next", "External PDF preview; 3 pages"):
        raise AssertionError("Preview reader navigation failed")
    ctx.back()
    if not ctx.wait_activity("MergePdfActivity", timeout=15):
        raise AssertionError("Back did not return to the merge builder")

def _merge_and_next(ctx):
    if not ctx.tap(rid="btnMerge", timeout=6): raise AssertionError("Merge primary is not tappable")
    name = ctx.wait_for(rid="swNameInput", timeout=10)
    if name is None or not name.get("text"):
        raise AssertionError("Merge name sheet missing")
    expected_title = name.get("text")
    if not ctx.tap(rid="swSheetPrimary", timeout=5):
        raise AssertionError("Merge name confirmation missing")
    if ctx.wait_for(rid="swSheetMessage", text=RASTERIZE_NOTE, timeout=10) is None:
        raise AssertionError("Rasterize note missing or changed")
    if not ctx.tap(rid="swSheetPrimary", timeout=5):
        raise AssertionError("Rasterize Continue missing")
    if not ctx.wait_activity("PdfViewerActivity", timeout=90):
        raise AssertionError("Merged reader did not open")
    if ctx.wait_for(rid="swHeaderTitle", regex=r"^" + re.escape(expected_title), timeout=20) is None:
        raise AssertionError("Merged reader did not open the name accepted in the sheet")
    if not _reader_pair(ctx, "journeys", "merge-reader-merged",
                        ["Tools", "Merge", "Merged reader"], MERGED_PAGES,
                        "mr-merged-reader", "mr-merged-next", "Saved merged copy; 5 pages"):
        raise AssertionError("Merged-reader navigation failed")
    if not _jump_to_page(ctx, MERGED_PAGES, MERGED_PAGES):
        raise AssertionError("Could not reach the last page of the merged copy")
    ctx.capture("journeys", "merge-reader-merged-last",
                ["Tools", "Merge", "Merged reader", "Last page"],
                "Last page of the merged copy; verify the second fixture's page 2 in the frame.",
                state="mr-merged-last")

def walk(ctx):
    def journey():
        _seed_second_pdf(ctx)
        _open_merge_builder(ctx)
        if not _pick_one(ctx, FIRST_PDF):
            raise AssertionError("First exact SAF PDF could not be picked")
        _builder(ctx, [FIRST_PDF])
        _preview_and_next(ctx)
        if not ctx.tap(rid="btnAddPdf", timeout=6):
            raise AssertionError("Add PDF missing")
        if ctx.wait_for_picker(timeout=20) is None or not _pick_one(ctx, SECOND_PDF):
            raise AssertionError("Second exact SAF PDF could not be added; merge unverified")
        _builder(ctx, [FIRST_PDF, SECOND_PDF])
        ctx.capture("journeys", "merge-reader-builder-two",
                    ["Tools", "Merge", "Device PDFs", FIRST_PDF, SECOND_PDF],
                    "Both exact SAF names in order; Merge enabled", state="mr-builder-two")
        _merge_and_next(ctx)
        return "builder, preview navigation and merged-reader navigation captured"

    ctx.step("journeys", "merge-reader", ["Tools", "Merge", "Device PDFs"], journey)
