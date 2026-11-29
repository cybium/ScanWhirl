"""Journey plugin: J2 - Make my PDF small enough (compress).

Ported from the lane's old atlas.py walk when journeys became plugins. The core
harness imports the generated fixture first (`NEEDS_FIXTURE`); this walker only
drives the real UI and declares the states the acceptance needs.
"""

LEGS = ()
NEEDS_FIXTURE = True

REQUIRED = [
    {"name": "j2-setup-quality", "activity": "ToolSetupActivity", "root": "toolSetupLevels"},
    {"name": "j2-setup-size", "activity": "ToolSetupActivity", "root": "toolSetupTarget"},
    {"name": "j2-custom-error", "activity": "ToolSetupActivity", "root": "toolSetupRun",
     "text": "Enter a size in KB or MB."},
    {"name": "j2-progress", "activity": "ToolSetupActivity",
     "text": r"Page \d+ of \d+|Compressing \d+ page"},
    {"name": "j2-result-met", "activity": "ToolResultActivity", "root": "toolResultName"},
    {"name": "j2-result-missed", "activity": "ToolResultActivity", "root": "toolResultName",
     "text": "Size limit not reached"},
    {"name": "j2-result-missed-kept", "activity": "ToolResultActivity", "root": "toolResultName",
     "text": "Compress"},
    {"name": "j2-result-no-gain", "activity": "ToolResultActivity", "root": "toolResultName",
     "text": "Already compact"},
]

OPTIONAL = [
    # The engine failure branch needs a fault seam the UI does not expose; it is
    # proven by the gate render matrix (j2/failure), not by a device capture.
    {"name": "j2-failure", "activity": "ToolSetupActivity", "text": "Couldn't compress"},
]

MUST_DIFFER = [
    ("j2-setup-quality", "j2-setup-size"),
    ("j2-result-met", "j2-result-missed"),
    ("j2-result-missed", "j2-result-missed-kept"),
    ("j2-result-met", "j2-result-no-gain"),
]


def _open(ctx):
    if not ctx.open_tool_tile("compress", "Compress"):
        return False
    return ctx.wait_for(rid="toolSetupDocName", timeout=15) is not None


def _tap(ctx, **want):
    """Tap a control that may be below the fold; scroll down a bounded number of times."""
    for _ in range(6):
        if ctx.tap(**want):
            return True
        if not ctx.scroll_page():
            break
    return False


def walk(ctx):
    def quality():
        if not _open(ctx):
            return "Compress tile or document unavailable"
        if ctx.wait_for(rid="toolSetupLevels", timeout=15) is None:
            return "four levels missing"
        # Wait for the real settled estimate, not a fixed product delay.
        ctx.wait_for(regex=r"about \d", timeout=25)
        ctx.capture_tool("compress", "Compress", note="Four levels with in-place estimates",
                         state="j2-setup-quality")
        return "quality setup"

    ctx.step("j2", "quality", ["Tools", "Compress"], quality)

    def size():
        if not _open(ctx):
            return "Compress tile or document unavailable"
        if not _tap(ctx, text="Aim for a size"):
            return "size aim unavailable"
        ctx.wait_for(rid="toolSetupTarget", timeout=10)
        ctx.capture_tool("compress", "Compress", note="200 KB / 500 KB / 1 MB / 2 MB + custom",
                         state="j2-setup-size")

        # One clear custom error, attached to the field.
        if not _tap(ctx, rid="toolSetupTarget"):
            return "custom field unavailable"
        ctx.tap(rid="toolSetupTarget")
        ctx.type_text("not a size")
        ctx.tap(rid="toolSetupRun")
        if ctx.wait_for(text="Enter a size in KB or MB.", timeout=6) is None:
            return "custom error not shown"
        ctx.capture_tool("compress", "Compress", note="Invalid custom size: one inline error",
                         state="j2-custom-error")
        return "size setup"

    ctx.step("j2", "size", ["Tools", "Compress"], size)

    def progress():
        if not _open(ctx):
            return "Compress tile or document unavailable"
        if not _tap(ctx, text="Aim for a size"):
            return "size aim unavailable"
        if not _tap(ctx, text="1 MB"):
            return "1 MB chip unavailable"
        if not ctx.tap(rid="toolSetupRun", timeout=6):
            return "Compress action unavailable"
        if ctx.wait_for(regex=r"Page \d+ of \d+|Compressing \d+ page", timeout=25) is None:
            return "real page count missing"
        ctx.capture_tool("compress", "Compress", note="Real page count while staging",
                         state="j2-progress")
        return "progress"

    ctx.step("j2", "progress", ["Tools", "Compress"], progress)

    def met():
        if not _open(ctx):
            return "Compress tile or document unavailable"
        if not _tap(ctx, text="Aim for a size"):
            return "size aim unavailable"
        if not _tap(ctx, text="1 MB"):
            return "1 MB chip unavailable"
        ctx.tap(rid="toolSetupRun", timeout=6)
        if ctx.wait_for(rid="toolResultName", timeout=70) is None:
            return "met result not reached"
        ctx.capture("j2", "result-met", ["Tools", "Compress", "Result"],
                    "Measured before/after, target fact, Share primary", state="j2-result-met")
        ctx.launch()
        return "met result"

    ctx.step("j2", "met", ["Tools", "Compress"], met)

    def missed():
        if not _open(ctx):
            return "Compress tile or document unavailable"
        if not _tap(ctx, text="Aim for a size"):
            return "size aim unavailable"
        if not _tap(ctx, rid="toolSetupTarget"):
            return "custom field unavailable"
        ctx.tap(rid="toolSetupTarget")
        ctx.type_text("1")
        ctx.tap(rid="toolSetupRun", timeout=6)
        if ctx.wait_for(rid="toolResultName", timeout=70) is None:
            return "missed result not reached"
        if ctx.wait_for(text="Size limit not reached", timeout=6) is None:
            return "miss title missing"
        ctx.capture("j2", "result-missed", ["Tools", "Compress", "Result"],
                    "Measured miss; Choose another size leads; Keep is separate",
                    state="j2-result-missed")
        if not ctx.tap(text="Keep this copy", timeout=6):
            return "Keep this copy unavailable"
        if ctx.wait_for(text="Compress", timeout=6) is None:
            return "kept result missing"
        ctx.capture("j2", "result-missed-kept", ["Tools", "Compress", "Result", "Kept"],
                    "Kept copy with the honest Above chip", state="j2-result-missed-kept")
        ctx.launch()
        return "missed and kept"

    ctx.step("j2", "missed", ["Tools", "Compress"], missed)

    def no_gain():
        if not _open(ctx):
            return "Compress tile or document unavailable"
        # The newest library item is the compressed copy from the previous steps.
        ctx.tap(rid="toolSetupRun", timeout=6)
        if ctx.wait_for(rid="toolResultName", timeout=70) is None:
            return "no-gain result not reached"
        if ctx.wait_for(text="Already compact", timeout=6) is None:
            return "ordinary document produced a met result, not no-gain"
        ctx.capture("j2", "result-no-gain", ["Tools", "Compress", "Result"],
                    "Already compact; no duplicate", state="j2-result-no-gain")
        ctx.launch()
        return "no-gain"

    ctx.step("j2", "no-gain", ["Tools", "Compress"], no_gain)
