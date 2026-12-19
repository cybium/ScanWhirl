"""Journey plugin: photo import -> Scan review -> Page viewer -> verified save.

Scope: the light leg only. The walk uses the documented Create > Photos route
with the fictional photos that `seed()` pushes, so it needs neither the camera
nor ML Kit. It proves the missing Review -> PageViewer -> Save outcome that the
`tool-scan` state does not require (that state may be satisfied by the fallback
sheet or the Play-services scanner UI).

Every selector is a resource id; the only text read is the review's own title,
taken at run time and matched against the saved document's name. The crop
overlay is captured only when it really opens, and it is cancelled (never
applied), so the staged fixture is left byte-identical.
"""

# Scope the first run to the light leg; the other layouts still need evidence.
LEGS = ("light",)

REQUIRED = [
    # Scan review: title field + the one commit dock.
    {"name": "sr-review", "activity": "ScanReviewActivity", "root": "saveDock"},
    # The existing full-screen viewer, over the same staged page.
    {"name": "sr-page-viewer", "activity": "PageViewerActivity", "root": "pageDock"},
    # The verified save's outcome: the new document opened by identity.
    {"name": "sr-saved-document", "activity": "DocumentViewerActivity", "root": "docName"},
]

OPTIONAL = [
    # Crop chrome, only when it really appeared; cancelled without applying.
    {"name": "sr-crop", "activity": "PageViewerActivity", "root": "btnApplyCrop"},
]

MUST_DIFFER = [
    ("sr-review", "sr-page-viewer"),
    ("sr-review", "sr-saved-document"),
]


def _open_review(ctx):
    """Create > Photos > one fictional photo -> ScanReviewActivity."""
    ctx.launch()
    if not ctx.open_create_sheet():
        raise AssertionError("Create sheet missing")
    if not ctx.tap(rid="swCreatePhotos", timeout=7):
        raise AssertionError("Create > Photos row missing")
    if ctx.wait_for_picker() is None:
        raise AssertionError("system photo picker did not open")
    # One photo only: some pickers return to the app on the first tap, and a
    # second tap at the old picker bounds could hit the review underneath.
    tapped = ctx.select_picker_photos(1)
    if tapped != 1:
        raise AssertionError("no fictional photo was selectable")
    # A multi-select picker needs Add/Done; a single-select one has already
    # returned. Only press the picker's own control while the picker is up.
    if (not ctx.wait_activity("ScanReviewActivity", timeout=3)
            and ctx.wait_for_picker(timeout=3) is not None):
        ctx.confirm_picker()
    if not ctx.wait_activity("ScanReviewActivity", timeout=30):
        raise AssertionError("Scan review did not open after the photo import")
    if ctx.wait_for(rid="saveDock", timeout=15) is None:
        raise AssertionError("Scan review save dock missing")


def walk(ctx):
    def review():
        _open_review(ctx)
        ctx.capture("scan-review", "review", ["Library", "Create", "Photos", "Review"],
                    "One fictional photo imported; review with its save dock",
                    state="sr-review")
        return "review reached"

    ctx.step("scan-review", "review", ["Library", "Create", "Photos"], review)

    def page_viewer():
        # Focus image tap is the app's own route into PageViewerActivity
        # (ScanReviewActivity: binding.focusImage opens the current page).
        if not ctx.tap(rid="focusImage", timeout=8):
            raise AssertionError("Focus page is not tappable")
        if not ctx.wait_activity("PageViewerActivity", timeout=12):
            raise AssertionError("Page viewer did not open")
        if ctx.wait_for(rid="pageDock", timeout=12) is None:
            raise AssertionError("Page viewer dock missing")
        ctx.capture("scan-review", "page-viewer", ["Review", "Page viewer"],
                    "Page viewer over the same staged page", state="sr-page-viewer")
        # Crop is evidence only when it really appears. Cancel restores the
        # dock and leaves the page file untouched; Apply is never pressed.
        if (ctx.tap(rid="btnCrop", timeout=5)
                and ctx.wait_for(rid="btnApplyCrop", timeout=6) is not None):
            ctx.capture("scan-review", "crop", ["Page viewer", "Crop"],
                        "Crop overlay opened; cancelled without applying",
                        state="sr-crop")
            if not ctx.tap(rid="btnCancelCrop", timeout=5):
                raise AssertionError("Crop cancel missing")
            if ctx.wait_for(rid="pageDock", timeout=8) is None:
                raise AssertionError("Page viewer dock did not return after crop cancel")
        if not ctx.tap(rid="btnClose", timeout=6):
            raise AssertionError("Page viewer close missing")
        if ctx.wait_for(rid="saveDock", timeout=12) is None:
            raise AssertionError("Review did not come back after the viewer")
        return "viewer reached; crop checked only if it opened"

    ctx.step("scan-review", "page-viewer", ["Review", "Page viewer"], page_viewer)

    def save():
        title = ctx.wait_for(rid="titleInput", timeout=8)
        if title is None:
            raise AssertionError("review title field missing")
        name = (title.get("text") or "").strip()
        if not name:
            raise AssertionError("review title is empty")
        if not ctx.tap(rid="btnSavePdf", timeout=8):
            raise AssertionError("Save pages button missing")
        # The viewer is started only after the transaction verified the saved
        # document (ScanReviewActivity.commitSave -> DocumentViewerActivity).
        if not ctx.wait_activity("DocumentViewerActivity", timeout=90):
            raise AssertionError("saved document viewer did not open")
        shown = ctx.wait_for(rid="docName", timeout=20)
        if shown is None:
            raise AssertionError("viewer document name missing")
        shown_name = (shown.get("text") or "").strip()
        # Positive save-specific anchor: the name read on the review before the
        # commit is the name of the document the viewer now shows.
        if shown_name != name:
            raise AssertionError(
                "viewer shows %r, not the reviewed %r" % (shown_name, name))
        ctx.capture("scan-review", "saved-document", ["Review", "Save", "Document"],
                    "Saved document %r opened by identity" % name,
                    state="sr-saved-document")
        return "saved as %s" % name

    ctx.step("scan-review", "save", ["Review", "Save"], save)
