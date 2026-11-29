"""Journey plugin: J2 - Make my PDF small enough (compress).

The harness imports the generated fixture first (`NEEDS_FIXTURE`). This walker
drives the real UI only; the progress frame is captured on a genuinely larger
input (a real Merge of the fixture and its compressed copies) because the
3-page fixture finishes before uiautomator can dump the transient overlay.
"""

LEGS = ("light", "dark", "font200", "small24")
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


def _id(node):
    return node.get("resource-id") or ""


def _rows(ctx, rid):
    root = ctx.hierarchy()
    if root is None:
        return None, []
    return root, [n for n in root.iter("node") if _id(n).endswith(":id/" + rid)]


def _open(ctx):
    # open_tool_tile returns (ok, detail); a cold start can drop the first search
    # keystroke, so retry once before declaring the tile unavailable.
    for _ in range(2):
        ok, _detail = ctx.open_tool_tile("compress", "Compress")
        if ok and ctx.wait_for(rid="toolSetupDocName", timeout=15) is not None:
            return True
    return False


def _scroll_bottom(ctx, times=4):
    for _ in range(times):
        if not ctx.scroll_page():
            break


def _tap_anywhere(ctx, **want):
    """Tap a control that may be below the fold; bounded scrolls between tries."""
    for _ in range(6):
        if ctx.tap(**want):
            return True
        if not ctx.scroll_page():
            break
    return False


def _size_mode(ctx):
    if not _tap_anywhere(ctx, text="Aim for a size"):
        return False
    _scroll_bottom(ctx)
    return ctx.wait_for(rid="toolSetupTarget", timeout=10) is not None


def _set_custom(ctx, value):
    """Focus the custom number, type a value, and close the IME before the dock."""
    if not _tap_anywhere(ctx, rid="toolSetupTarget"):
        return False
    ctx.tap(rid="toolSetupTarget")
    ctx.type_text(value)
    ctx.back()  # the pinned action is under the IME at 2.0/320
    return True


def _run(ctx, timeout=70):
    ctx.tap(rid="toolSetupRun", timeout=6)
    return ctx.wait_for(rid="toolResultName", timeout=timeout) is not None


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
        if not _size_mode(ctx):
            return "size aim or custom field unavailable"
        ctx.capture_tool("compress", "Compress", note="200 KB / 500 KB / 1 MB / 2 MB + custom",
                         state="j2-setup-size")

        # One clear custom error, attached to the field. A numeric field drops
        # letters, so "0" is the honest invalid value that reaches the field's own
        # error (not the empty-field required error).
        if not _set_custom(ctx, "0"):
            return "custom field unavailable"
        ctx.tap(rid="toolSetupRun")
        if ctx.wait_for(text="Enter a size in KB or MB.", timeout=8) is None:
            return "custom error not shown"
        ctx.capture_tool("compress", "Compress", note="Invalid custom size: one inline error",
                         state="j2-custom-error")
        return "size setup"

    ctx.step("j2", "size", ["Tools", "Compress"], size)

    def met():
        if not _open(ctx):
            return "Compress tile or document unavailable"
        if not _size_mode(ctx):
            return "size aim unavailable"
        if not _tap_anywhere(ctx, rid="v2t_quick_100"):
            return "1 MB chip unavailable"
        if not _run(ctx):
            return "met result not reached"
        ctx.capture("j2", "result-met", ["Tools", "Compress", "Result"],
                    "Measured before/after, target fact, Compress primary", state="j2-result-met")
        ctx.launch()
        return "met result"

    ctx.step("j2", "met", ["Tools", "Compress"], met)

    def missed():
        if not _open(ctx):
            return "Compress tile or document unavailable"
        if not _size_mode(ctx):
            return "size aim unavailable"
        if not _set_custom(ctx, "1"):
            return "custom field unavailable"
        if not _run(ctx):
            return "missed result not reached"
        if ctx.wait_for(text="Size limit not reached", timeout=6) is None:
            return "miss title missing"
        ctx.capture("j2", "result-missed", ["Tools", "Compress", "Result"],
                    "Measured miss; Choose another size leads; Keep is separate",
                    state="j2-result-missed")
        if not _tap_anywhere(ctx, text="Keep this copy"):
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
        if not _run(ctx):
            return "no-gain result not reached"
        if ctx.wait_for(text="Already compact", timeout=6) is None:
            return "ordinary document produced a met result, not no-gain"
        ctx.capture("j2", "result-no-gain", ["Tools", "Compress", "Result"],
                    "Already compact; no duplicate", state="j2-result-no-gain")
        ctx.launch()
        return "no-gain"

    ctx.step("j2", "no-gain", ["Tools", "Compress"], no_gain)

    def progress():
        # A real larger input: merge the fixture and its compressed copies (three
        # 3-page documents -> nine pages) so the transient page-count overlay is
        # observable on a real emulator. This is the same Merge tool a person uses.
        ok, detail = ctx.open_tool_tile("merge", "Merge")
        if not ok:
            return "Merge tile unavailable: %s" % detail
        if ctx.wait_for(rid="toolSetupDocRow", timeout=15) is None:
            return "no documents to merge"
        # Two 3-page documents are enough to double the real page count, and they
        # both stay above the fold at 320 dp / 2.0 (the list is not scrolled).
        for index in range(2):
            root, rows = _rows(ctx, "toolSetupDocRow")
            if index >= len(rows):
                break
            ctx.tap_node(root, rows[index])
        ctx.tap(rid="toolSetupRun", timeout=8)
        if ctx.wait_for(rid="toolResultName", timeout=90) is None:
            return "merged result not reached"
        ctx.launch()

        if not _open(ctx):
            return "Compress tile unavailable after merge"
        if not _size_mode(ctx):
            return "size aim unavailable after merge"
        if not _tap_anywhere(ctx, rid="v2t_quick_100"):
            return "1 MB chip unavailable after merge"
        ctx.tap(rid="toolSetupRun", timeout=8)
        if ctx.wait_for(regex=r"Page \d+ of \d+|Compressing \d+ page", timeout=25) is None:
            return "real page count missing on the merged document"
        ctx.capture_tool("compress", "Compress", note="Real page count while staging a 6-page merge",
                         state="j2-progress")
        ctx.launch()
        return "progress"

    ctx.step("j2", "progress", ["Tools", "Compress"], progress)
