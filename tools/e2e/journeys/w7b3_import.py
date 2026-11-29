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


def _scroll_to(ctx, rid, tries=14):
    """Scroll a long list until [rid] is visible; the Me/Settings rows sit low."""
    for _ in range(tries):
        if ctx.wait_for(rid=rid, timeout=1) is not None:
            return True
        ctx.scroll_page(up=False)
    return ctx.wait_for(rid=rid, timeout=2) is not None


def _enable_digital(ctx):
    """Switch the test-build-only capability row on; no app-data injection."""
    ctx.launch()
    if not ctx.tap(rid="swNavMe", timeout=8):
        raise RuntimeError("Me tab missing")
    # The Settings row is below the fold on a 320 dp phone.
    if not _scroll_to(ctx, "swMeSettings"):
        raise RuntimeError("Settings row missing after scrolling Me")
    if not ctx.tap(rid="swMeSettings", timeout=8):
        raise RuntimeError("Settings row would not open")
    ctx.wait_for(rid="rowTrash", timeout=12)
    if not _scroll_to(ctx, "rowDigitalImport"):
        raise RuntimeError("test-build digital row missing (is this a -PtestBuild APK?)")
    if not ctx.tap(rid="switchDigitalImport", timeout=5):
        raise RuntimeError("digital switch could not be toggled")
    ctx.sleep(0.6)
    ctx.back()
    ctx.back()
    return "digital import enabled"


def _import_digital(ctx):
    ctx.launch()
    if not ctx.open_create_sheet():
        raise RuntimeError("Create disc missing")
    if not ctx.tap(rid="swCreateImport", timeout=6):
        raise RuntimeError("Create import row missing")
    ctx.wait_for_picker(timeout=15)
    if not ctx.tap(text=FIXTURE, timeout=8):
        # API 24 lists the fixture provider root instead of Downloads; focus the exact
        # row and tap its coordinates (the ctx API has no raw key event).
        if not ctx.tab_to_fixture(name=FIXTURE):
            raise RuntimeError("fixture not listed by DocumentsUI")
        picker = ctx.hierarchy()
        row = ctx.find(picker, text=FIXTURE) if picker is not None else None
        if row is None or not ctx.tap_node(picker, row):
            raise RuntimeError("fixture row could not be activated")
    # On API 24 the first tap can land while DocumentsUI is still settling; verify the
    # picker closed and activate the focused row again if it did not.
    ctx.sleep(1.2)
    if "documentsui" in ctx.current_window().lower():
        if not ctx.tab_to_fixture(name=FIXTURE):
            raise RuntimeError("fixture focus lost in DocumentsUI")
        picker = ctx.hierarchy()
        row = ctx.find(picker, text=FIXTURE) if picker is not None else None
        if row is None or not ctx.tap_node(picker, row):
            raise RuntimeError("fixture row could not be activated after focus")
        ctx.sleep(1.2)
    if "documentsui" in ctx.current_window().lower():
        raise RuntimeError("fixture did not open from DocumentsUI")

    # The plan sheet is the digital import consent; it must appear for the eligible
    # source instead of the D1 raster warning.
    if ctx.wait_for(rid="swSheetPrimary", timeout=45) is None:
        raise RuntimeError("digital import plan did not appear")
    ctx.capture("w7b3", "import-consent", ["Library", "Create", "Import PDF", "Plan"],
                "Eligible PDF kept byte-exact; original text stays selectable",
                state="w7b3-import-consent")
    if not ctx.tap(rid="swSheetPrimary", timeout=6):
        raise RuntimeError("Import all missing")

    if ctx.wait_for(rid="readerDockRoot", timeout=60) is None:
        raise RuntimeError("digital reader did not open")
    ctx.capture("w7b3", "digital-reader", ["Library", "Reader"],
                "Digital pages rendered through the contained adapter",
                state="w7b3-digital-reader")

    # Give the text index a moment so the sheet shows the verified text, not the
    # transient "Reading the text" state.
    ctx.sleep(1.5)
    if not ctx.tap(rid="readerDockText", timeout=6):
        raise RuntimeError("Text action missing")
    if ctx.wait_for(rid="swSheetTitle", timeout=12) is None:
        raise RuntimeError("page text sheet did not open")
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
