"""Journey plugin: J3 Sign a form / J4 Hide private info (lane J34).

The editor cannot be driven with raw gestures through the plugin API, so the walk uses the
app's own accessible paths: Add hide box + page-point nudge for J4 boxes, and the photo
signature import for J3. The J4 evidence is the merge contract.
"""

import re

LEGS = ()
NEEDS_FIXTURE = True

FIXTURE_RE = r"atlas-qa-fixture"

MORE = r"^More$|^और विकल्प$"
ADD_BOX = r"^Add hide box$|^छिपाने का खांचा जोड़ें$"
APPLY = r"^Apply$|^लागू करें$"
MOVE_UP = r"^Move up$|^ऊपर ले जाएँ$"
MOVE_DOWN = r"^Move down$|^नीचे ले जाएँ$"
NEXT_PAGE = r"^Next page$|^अगला पन्ना$|^अगला पृष्ठ$"
PREV_PAGE = r"^Previous page$|^पिछला पन्ना$|^पिछला पृष्ठ$"
HIDDEN = r"^Hidden$|^छिपाया हुआ$"
ORIGINAL = r"^Original$|^मूल$"
CHECKED = r"^I checked every page$|^मैंने हर पन्ना जाँच लिया है$"
ZOOM_IN = r"^Zoom in$|^बड़ा करके देखें$"
ZOOM_OUT = r"^Zoom out$|^छोटा करके देखें$"
FIND = r"^Find$|^खोजें$"
# 1.3.0's grouped catalogue removed the B3 student-job rows ("Sign or fill a form",
# "Hide private info"); the same tools are the "Sign" and "Hide info" tiles, reached
# through the same launch path. The titles are only a fallback alias for the search.
SIGN_TITLE = "Sign"
HIDE_TITLE = "Hide info"

REQUIRED = [
    {"name": "j34-sign-workspace", "activity": "StampEditorActivity", "root": "canvas"},
    {"name": "j34-sign-pad", "activity": "StampEditorActivity", "root": "stampSignaturePad"},
    {"name": "j34-hide-armed", "activity": "StampEditorActivity", "root": "canvas"},
    {"name": "j34-many-boxes", "activity": "StampEditorActivity", "root": "canvas"},
    {"name": "j34-more-sheet", "activity": "StampEditorActivity", "root": "swSheetRoot"},
    {"name": "j34-hide-page-3", "activity": "StampEditorActivity", "root": "canvas"},
    {"name": "j34-find", "activity": "StampEditorActivity", "root": "swSheetRoot"},
    {"name": "j34-find-outcome", "activity": "StampEditorActivity", "root": "swSheetRoot"},
    {"name": "j34-review-hidden", "activity": "StampEditorActivity", "root": "swSheetRoot"},
    {"name": "j34-review-zoomed", "activity": "StampEditorActivity", "root": "swSheetRoot"},
    {"name": "j34-review-original", "activity": "StampEditorActivity", "root": "swSheetRoot"},
    {"name": "j34-review-ack", "activity": "StampEditorActivity", "root": "swSheetRoot"},
    {"name": "j34-receipt", "activity": "StampEditorActivity", "root": "swSheetRoot"},
    {"name": "j34-hide-result", "activity": "ToolResultActivity", "root": "toolResultName"},
]

OPTIONAL = [
    {"name": "j34-sign-armed", "activity": "StampEditorActivity", "root": "canvas"},
    {"name": "j34-sign-handles", "activity": "StampEditorActivity", "root": "canvas"},
    {"name": "j34-sign-result", "activity": "ToolResultActivity", "root": "toolResultName"},
]

# Hidden must look different from Original; an armed page from one with committed boxes.
MUST_DIFFER = [
    ("j34-review-hidden", "j34-review-original"),
    ("j34-hide-armed", "j34-many-boxes"),
]


def _b(node):
    m = re.search(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", (node.get("bounds") if node is not None else "") or "")
    return tuple(int(v) for v in m.groups()) if m else None


def _screen(root):
    first = next(root.iter("node"), None) if root is not None else None
    b = _b(first)
    return (b[2], b[3]) if b else (1080, 2400)


def _smallest_scroll(root):
    nodes = [n for n in root.iter("node") if n.get("scrollable") == "true"]
    if not nodes:
        return None
    def area(n):
        b = _b(n) or (0, 0, 0, 0)
        return (b[2] - b[0]) * (b[3] - b[1])
    return min(nodes, key=area)


def scroll_body(ctx):
    root = ctx.hierarchy()
    node = _smallest_scroll(root) if root is not None else None
    return bool(node is not None and ctx.scroll_node(node))


def reach(ctx, regex, up=True, tries=10, artwork_id=None):
    """Tap a sheet control, scrolling the sheet body (the smallest scroller) until visible."""
    for _ in range(tries):
        root = ctx.hierarchy()
        if root is None:
            return False
        if artwork_id is None:
            node = ctx.find(root, regex=regex)
        else:
            # These four review glyphs have no visible words. Keep the same exact
            # localized action check against the spoken name, with a stable owner ID.
            node = ctx.find(root, rid=artwork_id)
            if node is not None and (node.get("clickable") != "true" or node.get("enabled") != "true"
                                     or re.fullmatch(regex, node.get("content-desc", ""), re.I) is None):
                node = None
        if node is not None:
            b = _b(node)
            w, h = _screen(root)
            if b and 0 <= (b[0] + b[2]) // 2 <= w and 0 <= (b[1] + b[3]) // 2 <= h:
                body = _smallest_scroll(root)
                bb = _b(body) if body is not None else None
                cx, cy = (b[0] + b[2]) // 2, (b[1] + b[3]) // 2
                if bb is None or (bb[0] <= cx <= bb[2] and bb[1] <= cy <= bb[3]):
                    return ctx.tap_node(root, node)
        scroll_body(ctx)
        ctx.sleep(.3)
    return False


def open_editor(ctx, hide):
    # Search the Tools hub (the core tool walk's proven path in every leg) instead of
    # tapping a label that no longer exists. open_tool_tile() launches the shell itself.
    tool_id, title = ("redact", HIDE_TITLE) if hide else ("sign", SIGN_TITLE)
    opened, detail = ctx.open_tool_tile(tool_id, title)
    if not opened:
        raise AssertionError("journey tile (%s: %s)" % (tool_id, detail))
    if ctx.wait_for(rid="canvas", timeout=2) is None:
        if ctx.wait_for(rid="docPickerRow", timeout=10) is None:
            raise AssertionError("document picker")
        if not ctx.tap(regex=FIXTURE_RE, timeout=8):
            raise AssertionError("fictional document row")
    if ctx.wait_for(rid="canvas", timeout=15) is None:
        raise AssertionError("editor canvas")


def add_box(ctx, up=0, down=0):
    if not reach(ctx, MORE):
        raise AssertionError("More menu missing")
    if not ctx.tap(regex=ADD_BOX, timeout=6):
        raise AssertionError("Add hide box missing")
    for _ in range(up):
        ctx.tap(regex=MOVE_UP, timeout=2)
    for _ in range(down):
        ctx.tap(regex=MOVE_DOWN, timeout=2)
    ctx.tap(regex=APPLY, timeout=4)
    return True


def sign(ctx):
    open_editor(ctx, False)
    ctx.capture("journeys", "j34-sign-workspace", ["Tools", "Sign", "Editor"],
                state="j34-sign-workspace")
    if not ctx.tap(rid="toolSignature", timeout=6):
        raise AssertionError("Sign cell missing")
    if ctx.wait_for(rid="stampSignaturePad", timeout=8) is None:
        raise AssertionError("pad missing")
    ctx.capture("journeys", "j34-sign-pad", ["Tools", "Sign", "Pad"], state="j34-sign-pad")
    return "workspace and pad"


def sign_import(ctx):
    """Photo signature import (no gesture seam in the plugin API): optional evidence."""
    open_editor(ctx, False)
    if not ctx.tap(rid="toolSignature", timeout=6):
        raise AssertionError("Sign cell missing")
    ctx.wait_for(rid="stampSignaturePad", timeout=8)
    if not ctx.tap(regex=r"^From photo$|^फ़ोटो से$", timeout=5):
        raise AssertionError("photo entry missing")
    ctx.wait_for_picker()
    ctx.select_picker_photos(1)
    ctx.confirm_picker()
    if ctx.wait_for(rid="swSheetPrimary", timeout=25) is None:
        raise AssertionError("ink preview missing")
    ctx.tap(rid="swSheetPrimary", timeout=6)
    ctx.wait_for(rid="canvas", timeout=10)
    ctx.capture("journeys", "j34-sign-armed", ["Tools", "Sign", "Armed"], state="j34-sign-armed")
    ctx.tap(rid="canvas", timeout=4)
    ctx.capture("journeys", "j34-sign-handles", ["Tools", "Sign", "Placed"],
                state="j34-sign-handles")
    ctx.tap(rid="saveCopy", timeout=4)
    if ctx.wait_for(rid="swSheetPrimary", timeout=8) is None:
        raise AssertionError("name sheet missing")
    ctx.tap(rid="swSheetPrimary", timeout=4)
    if ctx.wait_for(rid="toolResultName", timeout=20) is None:
        raise AssertionError("sign result missing")
    ctx.capture("journeys", "j34-sign-result", ["Tools", "Sign", "Result"],
                state="j34-sign-result")
    return "imported signature placed and saved"


def hide(ctx):
    open_editor(ctx, True)
    ctx.capture("journeys", "j34-hide-armed", ["Tools", "Hide", "Armed"],
                state="j34-hide-armed")
    # Two strips over the fictional phone and ID lines (default box is 10-15 % of the page).
    if not add_box(ctx, up=6):
        raise AssertionError("first box missing")
    if not add_box(ctx, down=20):
        raise AssertionError("second box missing")
    ctx.capture("journeys", "j34-many-boxes", ["Tools", "Hide", "Two boxes"],
                state="j34-many-boxes")
    if reach(ctx, MORE):
        ctx.capture("journeys", "j34-more-sheet", ["Tools", "Hide", "More"],
                    state="j34-more-sheet")
        ctx.dismiss_sheet()
    ctx.tap(rid="nextPage", timeout=4)
    ctx.tap(rid="nextPage", timeout=4)
    if not add_box(ctx, down=2):
        raise AssertionError("page 3 box missing")
    ctx.capture("journeys", "j34-hide-page-3", ["Tools", "Hide", "Page 3"],
                state="j34-hide-page-3")
    if not ctx.tap(rid="toolFind", timeout=3):
        reach(ctx, MORE)
        ctx.tap(regex=FIND, timeout=4)
    ctx.wait_for(rid="swSheetRoot", timeout=12)
    ctx.capture("journeys", "j34-find", ["Tools", "Hide", "Find"], state="j34-find")
    # A visible keyboard can cover the name sheet's footer on a short display.
    # Only send Back if the primary action is missing and the IME is showing.
    if ctx.wait_for(rid="swSheetPrimary", timeout=2) is None:
        ctx.close_ime()
        if ctx.wait_for(regex=r"^Save as a new copy$|^नई प्रति सहेजें$", timeout=4) is None:
            raise AssertionError("name sheet closed before the save could be confirmed")
    if not ctx.tap(rid="swSheetPrimary", timeout=6):
        raise AssertionError("name sheet Save action is not reachable")
    ctx.wait_for(rid="swSheetRoot", timeout=60)
    ctx.capture("journeys", "j34-find-outcome", ["Tools", "Hide", "Find outcome"],
                state="j34-find-outcome")
    ctx.dismiss_sheet()
    ctx.tap(rid="saveCopy", timeout=5)
    if ctx.wait_for(regex=r"^Check before saving$|^सहेजने से पहले जाँचें$", timeout=10) is None:
        raise AssertionError("review missing")
    ctx.capture("journeys", "j34-review-hidden", ["Hide", "Review", "Hidden"],
                state="j34-review-hidden")
    if reach(ctx, ZOOM_IN, artwork_id="hideReviewZoomIn"):
        ctx.capture("journeys", "j34-review-zoomed", ["Hide", "Review", "Zoomed"],
                    state="j34-review-zoomed")
        # Back to 1x so an empty-page drag scrolls the sheet body instead of panning.
        reach(ctx, ZOOM_OUT, artwork_id="hideReviewZoomOut")
    # Capture both modes before scrolling down: the pager only scrolls forward.
    reach(ctx, ORIGINAL, up=False)
    ctx.capture("journeys", "j34-review-original", ["Hide", "Review", "Original"],
                state="j34-review-original")
    reach(ctx, HIDDEN, up=False)
    reach(ctx, NEXT_PAGE, up=True, artwork_id="hideReviewNext")
    if not reach(ctx, CHECKED, up=True):
        raise AssertionError("acknowledgement unreachable")
    ctx.capture("journeys", "j34-review-ack", ["Hide", "Review", "Checked"],
                state="j34-review-ack")
    # reach() already tapped the checkbox: tapping again would clear the acknowledgement.
    ctx.tap(rid="swSheetPrimary", timeout=4)
    ctx.sleep(1)
    if ctx.wait_for(regex=r"^Save as a new copy$|^नई प्रति सहेजें$", timeout=10) is None:
        raise AssertionError("name sheet missing")
    ctx.tap(rid="swSheetPrimary", timeout=4)
    ctx.sleep(2)
    if ctx.wait_for(regex=r"^(Redacted copy saved|Saved a redacted copy:|छिपाई गई प्रति सहेजी गई)", timeout=60) is None:
        raise AssertionError("receipt missing")
    ctx.capture("journeys", "j34-receipt", ["Hide", "Receipt"], state="j34-receipt")
    ctx.tap(rid="swSheetPrimary", timeout=4)
    if ctx.wait_for(rid="toolResultName", timeout=20) is None:
        raise AssertionError("hide result missing")
    ctx.capture("journeys", "j34-hide-result", ["Hide", "Result"],
                state="j34-hide-result")
    return "boxes over the values, review both modes, checked, saved"


def walk(ctx):
    ctx.step("journeys", "j34-sign", ["Tools", "Sign"], lambda: sign(ctx))
    ctx.step("journeys", "j34-sign-import", ["Tools", "Sign"],
             lambda: sign_import(ctx), required=False)
    ctx.step("journeys", "j34-hide", ["Tools", "Hide private info"], lambda: hide(ctx))
