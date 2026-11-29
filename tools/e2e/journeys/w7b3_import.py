"""Journey plugin: W7b-3 digital PDF import, reader and selectable page text.

The atlas test APK starts with digital writes off (the shipping default), so the core
fixture import stays on the legacy raster path and the core required states are
unchanged. This walker switches the test-build-only "Keep PDF text" row on, then
imports the same fictional fixture through the Create sheet: the import plan (the
digital consent), the digital reader and the page-text sheet are required states.

Every fixture and every string here is fictional/self-authored. The walker uses the
supported ctx helpers only; it never imports the harness or drives adb directly.
"""

LEGS = ()

REQUIRED = [
    # The import plan for an eligible PDF: original kept, text stays selectable.
    {"name": "w7b3-import-consent", "activity": "ShellActivityCyan",
     "root": "swSheetPrimary",
     "text": r"original PDF is kept|मूल PDF रखी जाती है"},
    # The reader rendered through the contained adapter (no page JPEGs).
    {"name": "w7b3-digital-reader", "activity": "PdfViewerActivity",
     "root": "readerDockRoot"},
    # The verified page text in a selectable sheet, not OCR of a render.
    {"name": "w7b3-digital-text", "activity": "PdfViewerActivity",
     "root": "swSheetTitle",
     "text": r"Page \d+ text|पन्ने \d+ का लिखा हुआ"},
]

# The reader page and the text sheet must not be the same frame.
MUST_DIFFER = [
    ("w7b3-digital-reader", "w7b3-digital-text"),
]

FIXTURE = "atlas-qa-fixture.pdf"


def _enable_digital(ctx):
    """Switch the test-build-only capability row on; no app-data injection."""
    ctx.launch()
    if not ctx.tap(rid="swNavMe", timeout=8):
        return "Me tab missing"
    if not ctx.tap(rid="swMeSettings", timeout=8):
        return "Settings row missing"
    ctx.wait_for(rid="rowTrash", timeout=12)
    for _ in range(12):
        if ctx.wait_for(rid="rowDigitalImport", timeout=1) is not None:
            break
        ctx.scroll_page(up=False)
    if ctx.wait_for(rid="rowDigitalImport", timeout=4) is None:
        return "test digital row missing (is this a -PtestBuild APK?)"
    if not ctx.tap(rid="switchDigitalImport", timeout=5):
        return "digital switch missing"
    ctx.sleep(0.5)
    ctx.back()
    ctx.back()
    return "digital import enabled"


def _import_digital(ctx):
    ctx.launch()
    if not ctx.open_create_sheet():
        return "Create disc missing"
    if not ctx.tap(rid="swCreateImport", timeout=6):
        return "Create import row missing"
    ctx.wait_for_picker(timeout=15)
    if not ctx.tap(text=FIXTURE, timeout=8):
        # API 24 lists the fixture provider root instead of Downloads; focus the exact
        # row and tap its coordinates (the ctx API has no raw key event).
        if not ctx.tab_to_fixture(name=FIXTURE):
            return "fixture not listed by DocumentsUI"
        picker = ctx.hierarchy()
        row = ctx.find(picker, text=FIXTURE) if picker is not None else None
        if row is None or not ctx.tap_node(picker, row):
            return "fixture row could not be activated"

    # The plan sheet is the digital import consent; it must appear for the eligible
    # source instead of the D1 raster warning.
    if ctx.wait_for(rid="swSheetPrimary", timeout=45) is None:
        return "digital import plan did not appear"
    ctx.capture("w7b3", "import-consent", ["Library", "Create", "Import PDF", "Plan"],
                "Eligible PDF kept byte-exact; original text stays selectable",
                state="w7b3-import-consent")
    if not ctx.tap(rid="swSheetPrimary", timeout=6):
        return "Import all missing"

    if ctx.wait_for(rid="readerDockRoot", timeout=60) is None:
        return "digital reader did not open"
    ctx.capture("w7b3", "digital-reader", ["Library", "Reader"],
                "Digital pages rendered through the contained adapter",
                state="w7b3-digital-reader")

    if not ctx.tap(rid="readerDockText", timeout=6):
        return "Text action missing"
    if ctx.wait_for(rid="swSheetTitle", timeout=12) is None:
        return "page text sheet did not open"
    ctx.capture("w7b3", "digital-text", ["Library", "Reader", "Text"],
                "Verified page text, selectable", state="w7b3-digital-text")
    ctx.dismiss_sheet()
    return "digital import, reader and text captured"


def walk(ctx):
    def enable_digital():
        return _enable_digital(ctx)

    def import_digital():
        return _import_digital(ctx)

    ctx.step("w7b3", "enable-digital", ["Library", "Me", "Settings"], enable_digital)
    ctx.step("w7b3", "import-digital", ["Library", "Create", "Import PDF"],
             import_digital)
