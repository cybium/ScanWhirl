"""Journey plugin: J1 Form photo (lane J1).

Ported from the lane-local walk_j1(). Every state the acceptance pre-review names is a
REQUIRED state, so a leg FAILS instead of writing a "*-missing" file when the photo, the
Range view, the Exact view, the crop step, the KB sheet or the result is not reached.

The photo comes from the seeded fictional gallery through the system picker
(ctx.select_picker_photos), never from app data or an injected source.
"""

LEGS = ()

REQUIRED = [
    {"name": "j1-rules", "activity": "FormReadyActivity", "root": "formReadyPick"},
    {"name": "j1-kb-sheet", "activity": "FormReadyActivity", "text": "What KB means here"},
    {"name": "j1-fit-preview", "activity": "FormReadyActivity", "root": "formReadyFitPreview"},
    {"name": "j1-range-whole", "activity": "FormReadyActivity", "root": "formReadyMinWidth"},
    {"name": "j1-exact-bars", "activity": "FormReadyActivity", "root": "formReadyWidth"},
    {"name": "j1-crop", "activity": "FormReadyActivity", "root": "formReadyCropApply"},
    {"name": "j1-crop-cancelled", "activity": "FormReadyActivity", "root": "formReadyCropButton"},
    {"name": "j1-result", "activity": "ToolResultActivity", "root": "toolResultName"},
]

OPTIONAL = [
    # The saved state needs the platform document picker; a variant picker must not fail a leg.
    {"name": "j1-saved", "activity": "ToolResultActivity", "root": "toolResultName"},
]

MUST_DIFFER = [
    ("j1-rules", "j1-fit-preview"),
    ("j1-range-whole", "j1-exact-bars"),
    ("j1-crop", "j1-crop-cancelled"),
    ("j1-fit-preview", "j1-result"),
]


def _bounds(node):
    import re
    return [int(v) for v in re.findall(r"-?\d+", node.get("bounds", ""))]


def _screen_height(ctx):
    root = ctx.hierarchy()
    if root is None:
        return 0
    b = _bounds(root)
    return b[3] if len(b) == 4 else 0


def scroll_top(ctx, swipes=8):
    """Go back to the top of the form (the mode chips sit above the preview)."""
    for _ in range(swipes):
        ctx.scroll_page(up=True)


def tap_control(ctx, rid, tries=12):
    """Tap [rid], scrolling DOWN to it after the caller has positioned at the top.

    The earlier up-then-down search oscillated when the target was more than two swipes
    above the preview; callers now scroll to the top first and this walks down only.
    """
    for _ in range(tries):
        root = ctx.hierarchy()
        node = ctx.find(root, rid=rid) if root is not None else None
        if node is not None:
            b = _bounds(node)
            screen = _screen_height(ctx)
            if len(b) == 4 and screen:
                cy = (b[1] + b[3]) // 2
                if 40 <= cy <= screen - 40:
                    return ctx.tap_node(root, node)
                ctx.scroll_page(up=cy < 0)
            else:
                return ctx.tap_node(root, node)
        else:
            ctx.scroll_page()
    return False


def pick_photo(ctx):
    """Select one seeded fictional photo, including the API 24 DocumentsUI fallback."""
    if ctx.select_picker_photos(1) >= 1:
        return True
    # API 24 DocumentsUI rows are not marked clickable; TAB focuses a row and ENTER opens it
    # (confirm_picker falls back to ENTER when the picker has no Add/Done control).
    if ctx.tab_to_fixture("atlas-photo-1.png", tries=12):
        ctx.confirm_picker()
        return True
    return False


def scroll_to(ctx, rid, tries=12):
    """Scroll [rid] into view WITHOUT tapping it (tapping an EditText opens the IME)."""
    for _ in range(tries):
        root = ctx.hierarchy()
        node = ctx.find(root, rid=rid) if root is not None else None
        if node is not None:
            b = _bounds(node)
            screen = _screen_height(ctx)
            if len(b) == 4 and screen:
                if 40 <= (b[1] + b[3]) // 2 <= screen - 40:
                    return True
                ctx.scroll_page(up=(b[1] + b[3]) // 2 < 0)
            else:
                return True
        else:
            ctx.scroll_page()
    return False


def walk(ctx):
    def rules():
        if not ctx.open_tool_tile("form_ready", "Form photo"):
            return "Form photo tile unavailable"
        if ctx.wait_for(rid="formReadyPick", timeout=12) is None:
            return "Choose photo primary missing"
        ctx.capture("j1", "rules", ["Tools", "Form photo"],
                    "Editable fictional presets, KB/pixel rules; one docked Choose photo",
                    state="j1-rules")
        return "rules captured"

    ctx.step("j1", "rules", ["Tools", "Form photo"], rules)

    def kb_sheet():
        scroll_top(ctx)
        if not tap_control(ctx, "formReadyKbInfo"):
            return "KB info control unavailable"
        ctx.sleep(0.5)
        ctx.capture("j1", "kb-info-sheet", ["Tools", "Form photo", "About KB"],
                    "1 KB = 1024 bytes explained in an info sheet", state="j1-kb-sheet")
        ctx.dismiss_sheet()
        return "KB info captured"

    ctx.step("j1", "kb-info-sheet", ["Tools", "Form photo"], kb_sheet)

    def pick():
        if not ctx.tap(rid="formReadyPick", timeout=8):
            return "Choose photo unavailable"
        if ctx.wait_for_picker(timeout=12) is None:
            return "photo picker did not open"
        if not pick_photo(ctx):
            return "no fictional photo selected"
        # A single-photo picker returns on tap; a multi-photo picker needs Add/Done.
        arrived = ctx.wait_for_any(
            ({"rid": "formReadyFitPreview"}, {"rid": "formReadyApplyBar"},
             {"rid": "formReadyReadout"}), timeout=8)
        if arrived is None:
            ctx.confirm_picker()
            arrived = ctx.wait_for_any(
                ({"rid": "formReadyFitPreview"}, {"rid": "formReadyApplyBar"},
                 {"rid": "formReadyReadout"}), timeout=15)
        if arrived is None:
            return "the picked photo never reached the form"
        if ctx.wait_for(rid="formReadyFitPreview", timeout=10) is None:
            return "no whole-photo fit preview after picking"
        ctx.capture("j1", "fit-preview-bars", ["Tools", "Form photo", "Fit preview"],
                    "Whole portrait kept; the exact target adds visible bars, no silent crop",
                    state="j1-fit-preview")
        return "fit preview captured"

    ctx.step("j1", "fit-preview-bars", ["Tools", "Form photo"], pick)

    def range_whole():
        scroll_top(ctx)
        if not tap_control(ctx, "formReadyModeRange"):
            return "Range mode unavailable"
        # The bounds sit below the fold at 320 dp; scroll them into the captured tree.
        if not scroll_to(ctx, "formReadyMinWidth"):
            return "Range bounds missing after choosing Range"
        ctx.sleep(0.4)
        ctx.capture("j1", "range-whole", ["Tools", "Form photo", "Range"],
                    "Range keeps the whole portrait; the readout is the real output",
                    state="j1-range-whole")
        scroll_top(ctx)
        if not tap_control(ctx, "formReadyModeExact"):
            return "Exact mode unavailable"
        if not scroll_to(ctx, "formReadyWidth"):
            return "Exact dimensions missing after choosing Exact"
        ctx.sleep(0.4)
        ctx.capture("j1", "exact-bars", ["Tools", "Form photo", "Exact"],
                    "Exact restores the requested pixels and the honest bars",
                    state="j1-exact-bars")
        return "range and exact captured"

    ctx.step("j1", "range-whole", ["Tools", "Form photo"], range_whole)

    def crop():
        scroll_top(ctx)
        if not tap_control(ctx, "formReadyCropButton"):
            return "Crop to fit unavailable"
        if ctx.wait_for(rid="formReadyCropApply", timeout=8) is None:
            return "the explicit crop step did not expose Apply crop"
        if ctx.wait_for(rid="formReadyCropCancel", timeout=6) is None:
            return "the crop step did not expose its dismissal"
        ctx.capture("j1", "crop-handles", ["Tools", "Form photo", "Crop"],
                    "Explicit crop: handles, a confirmed step and one dismissal",
                    state="j1-crop")
        if not tap_control(ctx, "formReadyCropCancel"):
            return "Cancel crop unavailable"
        ctx.sleep(0.4)
        ctx.capture("j1", "crop-cancelled", ["Tools", "Form photo", "Crop cancelled"],
                    "Cancel restored the previous whole-photo framing",
                    state="j1-crop-cancelled")
        return "crop captured and cancelled"

    ctx.step("j1", "crop-handles", ["Tools", "Form photo"], crop)

    def unsaved_result():
        # The dock is pinned; a tap during the crop-cancel transition can be swallowed. Retry.
        reached = None
        for _ in range(3):
            if not tap_control(ctx, "formReadyApply"):
                ctx.sleep(0.8)
                continue
            reached = ctx.wait_for(rid="toolResultName", timeout=40)
            if reached is not None:
                break
            ctx.sleep(0.8)
        if reached is None:
            return "the result screen was not reached"
        ctx.sleep(1.0)
        ctx.capture("j1", "result-not-saved", ["Tools", "Form photo", "Result"],
                    "Not saved yet; measured JPG facts, the asked band/DPI and one Save primary",
                    state="j1-result")
        ctx.scroll_page()
        ctx.capture("j1", "result-where", ["Tools", "Form photo", "Result", "Facts"],
                    "Facts and the unsaved where-line before any write")
        return "unsaved result captured"

    ctx.step("j1", "result-not-saved", ["Tools", "Form photo"], unsaved_result)

    def saved():
        if not ctx.tap(regex=r"(?i)save to phone", timeout=8):
            return "Save to phone unavailable"
        if ctx.wait_for(text="Save", timeout=12) is None:
            return "system save picker did not expose Save"
        for label in ("Documents", "Downloads", "This device", "Internal storage"):
            if ctx.tap(text=label, timeout=1):
                break
        ctx.tap(text="Save", timeout=4)
        ctx.sleep(1.2)
        ctx.capture("j1", "saved", ["Form photo", "Result", "Save to phone"],
                    "After a real write: the actual location and a disabled duplicate Save",
                    state="j1-saved")
        return "saved state captured"

    ctx.step("j1", "saved", ["Tools", "Form photo", "Result"], saved, required=False)
    ctx.recover("after the J1 walk")
