"""Journey plugin: the W5b shared result screen, reached through real tools.

Only the documented `ctx` helpers from tools/e2e/journeys/README.md are used (integration's
JourneyContext has no `ctx.adb`), so the walk cannot break on the next atlas2 merge.

* PDF result: Compress the imported fictional fixture, selected EXPLICITLY by name (the setup
  screen preselects the newest document, which may be an output copy from an earlier walk).
* Image result: Form photo -> the seeded fictional photo through
  `ctx.select_picker_photos` (the system picker helper), then Make photo.
"""

LEGS = ()          # every leg: light, dark, font200, small24 and hindi
NEEDS_FIXTURE = True

FIXTURE = "atlas-qa-fixture"

REQUIRED = [
    {"name": "w5b-result-pdf", "activity": "ToolResultActivity"},
    {"name": "w5b-result-image", "activity": "ToolResultActivity"},
]

OPTIONAL = [
    {"name": "w5b-result-pdf-where", "activity": "ToolResultActivity"},
]

# The two states must be different screens, never the same frame twice.
MUST_DIFFER = [("w5b-result-pdf", "w5b-result-image")]


def walk(ctx):
    def pick_fixture():
        """Selects the fictional PDF on the tool setup screen (tap = select)."""
        for _ in range(5):
            root = ctx.hierarchy()
            node = ctx.find(root, text_contains=FIXTURE) if root is not None else None
            if node is not None:
                ctx.tap_node(root, node)
                return True
            ctx.scroll_page()
        return False

    def pdf():
        ctx.launch()
        if not ctx.open_tool_tile("compress", "Compress"):
            return "Compress tile unavailable"
        if ctx.wait_for(rid="toolSetupRun", timeout=15) is None:
            return "Compress setup missing"
        if not pick_fixture():
            return "the fictional PDF is not listed"
        ctx.sleep(0.8)
        if not ctx.tap(rid="toolSetupRun", timeout=8):
            return "Compress action unavailable"
        if ctx.wait_activity("ToolResultActivity", timeout=90) is None:
            return "the shared result did not open"
        ctx.sleep(1.2)
        ctx.capture("journeys", "w5b-result-pdf", ["Tools", "Compress", "Result"],
                    state="w5b-result-pdf")
        ctx.scroll_page()
        ctx.capture("journeys", "w5b-result-pdf-where",
                    ["Tools", "Compress", "Result", "Facts and location"],
                    state="w5b-result-pdf-where")
        return "pdf result captured"

    def image():
        ctx.launch()
        if not ctx.open_tool_tile("form_ready", "Form photo"):
            return "Form photo tile unavailable"
        if ctx.wait_for(rid="formReadyPick", timeout=15) is None:
            return "Choose photo unavailable"
        if not ctx.tap(rid="formReadyPick", timeout=8):
            return "Choose photo unavailable"
        if not ctx.wait_for_picker(timeout=20):
            return "photo picker did not open"
        picked = ctx.select_picker_photos(count=1)
        if not picked:
            return "no fictional photo selected"
        # A single-photo picker returns on the tap; a multi-photo picker needs Add/Done.
        edit_wants = [{"rid": "formReadyCrop"}, {"rid": "formReadyApplyBar"},
                      {"rid": "formReadyReadout"}]
        arrived = ctx.wait_for_any(edit_wants, timeout=8)
        if arrived is None:
            ctx.confirm_picker()
            arrived = ctx.wait_for_any(edit_wants, timeout=20)
        if arrived is None:
            return "photo edit screen not reached"
        if not ctx.tap(rid="formReadyApply", timeout=10):
            return "Make photo unavailable"
        if ctx.wait_activity("ToolResultActivity", timeout=90) is None:
            return "the shared result did not open"
        ctx.sleep(1.5)
        ctx.capture("journeys", "w5b-result-image", ["Tools", "Form photo", "Result"],
                    state="w5b-result-image")
        return "image result captured"

    ctx.step("journeys", "w5b-result-pdf", ["Tools", "Compress"], pdf)
    ctx.step("journeys", "w5b-result-image", ["Tools", "Form photo"], image)
