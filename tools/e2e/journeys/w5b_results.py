"""Journey plugin: W5b shared result screens (moved out of atlas.py).

W5b reaches the one shared result screen through two real producers: Compress (a PDF
copy in the library) and Form photo (an unsaved image export). Both are REQUIRED so a
leg fails when the shared result is not reached; the scrolled receipt and Adjust
screens are optional evidence.
"""

LEGS = ()          # every leg
NEEDS_FIXTURE = True

REQUIRED = [
    {"name": "w5b-result-pdf", "activity": "ToolResultActivity"},
    {"name": "w5b-result-image", "activity": "ToolResultActivity"},
]

OPTIONAL = [
    {"name": "w5b-result-pdf-where", "activity": "ToolResultActivity"},
    {"name": "w5b-form-photo-adjust", "activity": "FormReadyActivity"},
]


def _scroll(ctx):
    ctx.adb("shell", "input", "swipe", "540", "1500", "540", "900", "300")


def walk(ctx):
    def pdf():
        ctx.launch()
        if not ctx.open_tool_tile("compress", "Compress"):
            return "Compress tile unavailable"
        if ctx.wait_for(rid="toolSetupDocName", timeout=12) is None:
            return "no imported document"
        if not ctx.tap(rid="toolSetupRun", timeout=6):
            return "Compress action unavailable"
        if ctx.wait_activity("ToolResultActivity", timeout=90) is None:
            return "the shared result did not open"
        ctx.sleep(1)
        ctx.capture("journeys", "w5b-result-pdf", ["Tools", "Compress", "Result"],
                    state="w5b-result-pdf")
        _scroll(ctx)
        ctx.capture("journeys", "w5b-result-pdf-where",
                    ["Tools", "Compress", "Result", "Facts and location"],
                    state="w5b-result-pdf-where")
        if ctx.tap(text="Done", timeout=4):
            ctx.wait_for(rid="swHomeSearch", timeout=12)
            ctx.capture("journeys", "w5b-result-new-copy",
                        ["Compress", "Result", "Done", "Library"])
        return "pdf result captured"

    def image():
        ctx.launch()
        if not ctx.open_tool_tile("form_ready", "Form photo"):
            return "Form photo tile unavailable"
        if ctx.wait_for(rid="formReadyPick", timeout=12) is None:
            return "Choose photo unavailable"
        if not ctx.tap(rid="formReadyPick", timeout=6):
            return "Choose photo unavailable"
        # The Android Photo Picker labels tiles "Photo taken on ..."; older SAF lists names.
        photo = {"regex": r"Photo taken on|atlas-photo-1(?:\.png)?"}
        if ctx.wait_for(**photo, timeout=10) is None:
            if ctx.tap(desc="Show roots", timeout=5):
                ctx.tap(text="Pictures", timeout=3) or ctx.tap(text="Images", timeout=3)
            if not ctx.tap(**photo, timeout=10):
                return "seeded fictional photo not listed"
        if not ctx.tap(rid="formReadyApply", timeout=8):
            return "Make photo unavailable"
        if ctx.wait_activity("ToolResultActivity", timeout=90) is None:
            return "the shared result did not open"
        ctx.sleep(1)
        ctx.capture("journeys", "w5b-result-image", ["Tools", "Form photo", "Result"],
                    state="w5b-result-image")
        _scroll(ctx)
        if ctx.tap(text="Adjust", timeout=4):
            ctx.sleep(1)
            ctx.capture("journeys", "w5b-form-photo-adjust",
                        ["Form photo", "Result", "Adjust"],
                        state="w5b-form-photo-adjust")
        return "image result captured"

    ctx.step("journeys", "w5b-result-pdf", ["Tools", "Compress"], pdf)
    ctx.step("journeys", "w5b-result-image", ["Tools", "Form photo"], image)
