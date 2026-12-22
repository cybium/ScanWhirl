"""Supplemental read-only unread-page actions on the exact synthetic stock fixture."""
from result_proof_controls import PKG, FIXTURE, TAP, activate, box, contains, guard, need, own, record, settled, target, words

SLUGS = ("ocr-unread-start", "ocr-third-text", "ocr-third-page", "ocr-third-return")
UNREAD = (
    "Some pages could not be read, even after several tries. You can type the text yourself, or tap Try again.",
    "Text could not be read from these pages. Try again, or type the text yourself.",
    "Text recognition is not ready. Its model has to download first. Type the text instead.",
)


def frame(root, page, mode):
    need(words(own(root, "swHeaderTitle")) == "Read text", "Wrong OCR header")
    need(own(root, "swSheetRoot", optional=True) is None, "OCR is covered by a modal")
    status = own(root, "ocrStatus")
    need(words(own(status, "ocrStatusText")) in UNREAD
         and words(target(status, "btnOcrRetry")) == "Try again", "Wrong settled unread fixture state")
    save = own(root, "btnSave")
    need(words(save) == "Save .txt" and save.get("enabled") == "false", "Unread fixture gained a Save action")
    rail = own(root, "pageTabsScroll")
    group = own(rail, "pageTabs")
    checked = []
    options = []
    for i in range(1, 4):
        full = f"Page {i} · not read"
        nodes = [n for n in group.iter("node") if n.get("package") == PKG
                 and n.get("content-desc") == full and box(n)]
        need(len(nodes) == 1, "Missing or ambiguous full unread page choice")
        n = nodes[0]
        x, y, r, b = box(n)
        need(n.get("class") == "android.widget.RadioButton" and n.get("checkable") == "true"
             and n.get("enabled") == "true" and n.get("clickable") == "true"
             and min(r-x, b-y) >= TAP and contains(box(rail), (x,y,r,b))
             and n.get("text") in (full, f"{i} !"), "An unread page target is clipped or inactive")
        checked.append(n.get("checked") == "true")
        options.append(n)
    need(checked == [i == page for i in range(1, 4)], "Wrong exclusive selected unread page")
    need(words(own(root, "ocrPageIndicator")) == f"Page {page} of 3", "Wrong selected printed page label")
    seg = own(root, "ocrModeSegment")
    page_button, text_button = (target(seg, "ocrModePage"), target(seg, "ocrModeText"))
    need(words(page_button) == "Page" and words(text_button) == "Text", "Wrong Page/Text switch")
    if mode == "Page":
        pane = own(root, "ocrPagePane")
        rendered = own(pane, "ocrPageImage")
        need(words(rendered) == "Page" and contains(box(pane), box(rendered))
             and own(pane, "ocrPagePaneNote", optional=True) is None
             and own(root, "editText", optional=True) is None, "No actual paper pane, or unreadable source")
    else:
        need(own(root, "ocrPagePane", optional=True) is None and own(root, "editText") is not None,
             "Text (not Page) pane is not visible")
    return root, options, page_button, text_button


def read_dock(root):
    dock = own(root, "bottomDock")
    matches = [n for n in dock.iter("node") if n.get("package") == PKG
               and n.get("class") == "android.widget.Button"
               and n.get("content-desc") == "Read text" and box(n)]
    need(len(matches) == 1, "No unique visible Read text button in the app's file dock")
    n = matches[0]
    x, y, r, b = box(n)
    need(n.get("enabled") == "true" and n.get("clickable") == "true"
         and min(r-x, b-y) >= TAP and contains(box(dock), (x,y,r,b))
         and words(own(n, "swDockLabel")) == "Read text", "Actual dock target incomplete or inactive")
    return root, n

def ocr_steps(ctx):
    guard(ctx)
    need(ctx.launch() and ctx.tap(rid="swNavLibrary", timeout=8), "Native Library unavailable")
    need(ctx.wait_for(rid="swDocName", text=FIXTURE, timeout=12) is not None, "Fictional document is not listed")
    root = ctx.hierarchy(force=True)
    rows = [n for n in root.iter("node") if n.get("package") == PKG and n.get("text") == FIXTURE
            and (n.get("resource-id") or "").endswith(":id/swDocName") and box(n)]
    need(len(rows) == 1, "Fictional document not uniquely visible")
    activate(ctx, root, rows[0])
    need(ctx.wait_activity("DocumentViewerActivity", timeout=16), "No actual document viewer")
    root = ctx.hierarchy(force=True)
    need(words(own(root, "docName")) == FIXTURE, "Wrong opened document name")
    root, read = settled(ctx, read_dock, "Visible owned Read text dock button")
    activate(ctx, root, read)
    need(ctx.wait_activity("OcrEditorActivity", timeout=70), "Unread fixture's OCR editor did not open")
    need(ctx.wait_for_any([{"rid": "ocrStatusText", "text": text} for text in UNREAD], timeout=25) is not None,
         "No settled and truthful unread status")
    initial = settled(ctx, lambda r: frame(r, 1, "Text"), "Unread first page")
    record(ctx, SLUGS[0], "All three complete named unread targets and disabled Save on the quiet fixture")
    activate(ctx, initial[0], initial[1][2])
    third = settled(ctx, lambda r: frame(r, 3, "Text"), "Unread page 3 selected")
    record(ctx, SLUGS[1], "Actual page-3 target selected; no Retry or edit invoked")
    activate(ctx, third[0], third[2])
    ctx.sleep(1.0)
    page = settled(ctx, lambda r: frame(r, 3, "Page"), "Page pane on exact selected page")
    record(ctx, SLUGS[2], "Page pane retains third page; verify printed page pixels independently")
    activate(ctx, page[0], page[3])
    settled(ctx, lambda r: frame(r, 3, "Text"), "Text mode returns to same third page")
    record(ctx, SLUGS[3], "Text restored and Save disabled with no OCR output claimed")
    return "Unread page chip and Page/Text actions stayed on exact third page; raster awaits cold review"
