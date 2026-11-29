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
        if not ctx.tap(rid="formReadyKbInfo", timeout=6):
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
        count = ctx.select_picker_photos(1)
        if count < 1:
            return "no fictional photo selected (%d)" % count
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
        if not ctx.tap(rid="formReadyModeRange", timeout=8):
            return "Range mode unavailable"
        if ctx.wait_for(rid="formReadyMinWidth", timeout=6) is None:
            return "Range bounds missing after choosing Range"
        ctx.sleep(0.4)
        ctx.capture("j1", "range-whole", ["Tools", "Form photo", "Range"],
                    "Range keeps the whole portrait; the readout is the real output",
                    state="j1-range-whole")
        if not ctx.tap(rid="formReadyModeExact", timeout=8):
            return "Exact mode unavailable"
        if ctx.wait_for(rid="formReadyWidth", timeout=6) is None:
            return "Exact dimensions missing after choosing Exact"
        ctx.sleep(0.4)
        ctx.capture("j1", "exact-bars", ["Tools", "Form photo", "Exact"],
                    "Exact restores the requested pixels and the honest bars",
                    state="j1-exact-bars")
        return "range and exact captured"

    ctx.step("j1", "range-whole", ["Tools", "Form photo"], range_whole)

    def crop():
        if not ctx.tap(rid="formReadyCropButton", timeout=8):
            return "Crop to fit unavailable"
        if ctx.wait_for(rid="formReadyCropApply", timeout=8) is None:
            return "the explicit crop step did not expose Apply crop"
        if ctx.wait_for(rid="formReadyCropCancel", timeout=6) is None:
            return "the crop step did not expose its dismissal"
        ctx.capture("j1", "crop-handles", ["Tools", "Form photo", "Crop"],
                    "Explicit crop: handles, a confirmed step and one dismissal",
                    state="j1-crop")
        if not ctx.tap(rid="formReadyCropCancel", timeout=6):
            return "Cancel crop unavailable"
        ctx.sleep(0.4)
        ctx.capture("j1", "crop-cancelled", ["Tools", "Form photo", "Crop cancelled"],
                    "Cancel restored the previous whole-photo framing",
                    state="j1-crop-cancelled")
        return "crop captured and cancelled"

    ctx.step("j1", "crop-handles", ["Tools", "Form photo"], crop)

    def unsaved_result():
        if not ctx.tap(rid="formReadyApply", timeout=8):
            return "Make file action unavailable"
        if ctx.wait_for(rid="toolResultName", timeout=75) is None:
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
