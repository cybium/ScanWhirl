"""Journey plugin: the half-drawn "Hide in Vault" row is really reachable.

Route: Library > the imported fixture's card > Document actions sheet > its
content ScrollView, scrolled just until Hide in Vault is wholly in view. No row
is tapped (the document is unchanged) and the Vault (FLAG_SECURE) never opens.

Evidence: font200/008-document-actions-sheet.xml has swSheetContent
[42,401][1038,2286] around one scrollable ScrollView [42,401][1038,2286] with
rowMoreVault clipped at [42,2214][1038,2286]; small24/006 has the same shape
[32,256][608,1008] with its last row clipped. Rows sit in a CappedScrollView
(app/src/main/java/com/scanwhirl/app/ui/DocumentActionsSheet.kt): only that
ScrollView is the viewport, never a wrapper.
"""

import re

LEGS = ("small24", "font200")
NEEDS_FIXTURE = True

FIXTURE = "atlas-qa-fixture"
ROW_ID = "rowMoreVault"
LABEL_ID = "labelVault"
LABEL = "Hide in Vault"
MIN_TARGET_DP = 48.0
MAX_SCROLLS = 8

REQUIRED = [
    {"name": "reach-actions-sheet", "activity": "ShellActivityCyan",
     "root": "swSheetRoot", "text": r"Document actions"},
    {"name": "reach-vault-row", "activity": "ShellActivityCyan",
     "root": ROW_ID, "text": LABEL},
]

def _bounds(node):
    match = re.fullmatch(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]",
                         (node.get("bounds") or "").strip() if node is not None else "")
    return tuple(int(v) for v in match.groups()) if match else None

def _inside(inner, outer, strict_vertical=False):
    """Inclusive horizontally; vertically strict to exclude a clipped slice."""
    if inner is None or outer is None:
        return False
    vertical = (inner[1] > outer[1] and inner[3] < outer[3]) if strict_vertical \
        else (inner[1] >= outer[1] and inner[3] <= outer[3])
    return inner[0] >= outer[0] and inner[2] <= outer[2] and vertical

def _density(ctx):
    text = ctx.adb("shell", "wm", "density") or ""
    match = (re.search(r"Override density:\s*(\d+)", text)
             or re.search(r"Physical density:\s*(\d+)", text))
    if not match:
        raise AssertionError("cannot read display density from wm density: %r" % text)
    return int(match.group(1)) / 160.0

def _content_scroll(ctx, root):
    """Exactly one scrollable ScrollView inside swSheetContent (evidence: one)."""
    content = ctx.find(root, rid="swSheetContent")
    if content is None:
        raise AssertionError("Document actions sheet has no swSheetContent")
    nodes = [n for n in content.iter("node")
             if n is not content and n.get("scrollable") == "true"
             and (n.get("class") or "").endswith("ScrollView")]
    if len(nodes) != 1:
        raise AssertionError("expected one scrollable content ScrollView in swSheetContent, found %d" % len(nodes))
    return nodes[0]

def _fixture_more(ctx, root):
    node = ctx.find(root, rid="swDocName", text=FIXTURE)
    if node is None:
        return None
    parents = {child: parent for parent in root.iter() for child in parent}
    while node is not None:
        node = parents.get(node)
        if node is not None and node.get("clickable") == "true":
            return ctx.find(node, rid="swDocMore")
    return None

def walk(ctx):
    def journey():
        ctx.launch()
        if not ctx.tap(rid="swHomeSearch", timeout=8):
            raise AssertionError("Library search field is missing")
        ctx.type_text("atlas")
        ctx.close_ime()
        root = ctx.hierarchy()
        if ctx.find(root, rid="swHomeSearch", text="atlas") is None:
            raise AssertionError("the Library search query was not entered")
        for attempt in range(5):
            more = _fixture_more(ctx, root)
            if more is not None and ctx.tap_node(root, more):
                break
            if attempt < 4 and ctx.scroll_page():
                root = ctx.hierarchy()
            else:
                raise AssertionError("the exact fixture's document actions button was not reachable")

        if ctx.wait_for(rid="swSheetRoot", timeout=8) is None:
            raise AssertionError("Document actions sheet did not open")
        root = ctx.hierarchy()
        if ctx.find(root, rid="swSheetTitle", text="Document actions") is None:
            raise AssertionError("the open sheet is not titled Document actions")
        if ctx.find(root, text=FIXTURE) is None:
            raise AssertionError("the sheet is not bound to %r" % FIXTURE)
        ctx.capture("action-reachability", "sheet-open", ["Library", "Document actions"],
                    "Document actions sheet for the fixture; no row tapped",
                    state="reach-actions-sheet")

        density = _density(ctx)
        for attempt in range(MAX_SCROLLS + 1):
            root = ctx.hierarchy()
            viewport_node = _content_scroll(ctx, root)
            viewport = _bounds(viewport_node)
            row = ctx.find(root, rid=ROW_ID)
            row_bounds = _bounds(row)
            label = ctx.find(row, rid=LABEL_ID) if row is not None else None
            label_bounds = _bounds(label)
            width_dp = height_dp = 0.0
            if row_bounds:
                width_dp = (row_bounds[2] - row_bounds[0]) / density
                height_dp = (row_bounds[3] - row_bounds[1]) / density
            if (row is not None and label is not None
                    and row.get("clickable") == "true" and row.get("enabled") == "true"
                    and (label.get("text") or "") == LABEL
                    and _inside(row_bounds, viewport, strict_vertical=True)
                    and _inside(label_bounds, row_bounds)
                    and _inside(label_bounds, viewport)
                    and min(width_dp, height_dp) >= MIN_TARGET_DP):
                break
            if attempt == MAX_SCROLLS or not ctx.scroll_node(viewport_node):
                raise AssertionError(
                    "%r not wholly reachable after %d scroll(s): row=%s "
                    "viewport=%s label=%s target=%.1fx%.1f dp"
                    % (LABEL, attempt, row_bounds, viewport, label_bounds,
                       width_dp, height_dp))

        note = ("viewport=%s row=%s label=%s target=%.1fx%.1f dp (>= %.0f); "
                "no row tapped, document unchanged"
                % (viewport, row_bounds, label_bounds, width_dp, height_dp,
                   MIN_TARGET_DP))
        ctx.capture("action-reachability", "vault-row-fully-visible",
                    ["Library", "Document actions", LABEL], note,
                    state="reach-vault-row")
        ctx.dismiss_sheet()
        if ctx.wait_for(rid="swHomeSearch", timeout=8) is not None:
            ctx.tap(rid="swHomeClear", timeout=3)
        return note

    ctx.step("action-reachability", "action-reachability-vault-row",
             ["Library", "Document actions", LABEL], journey)
    ctx.recover("after action reachability")
    return True
