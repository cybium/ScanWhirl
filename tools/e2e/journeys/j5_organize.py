"""Journey plugin: J5 Organize pages (lane J5).

Moves a visible page to the front with a real drag from its handle,
captures the lift, the provenance, the
selection rail, the group count stack, the save sheet, the shared result and the
new first library copy. Required states are the merge contract.
"""
from concurrent.futures import ThreadPoolExecutor
import re

FIXTURE = "atlas-qa-fixture"

LEGS = ()  # every leg, including small24 and Hindi
NEEDS_FIXTURE = True

REQUIRED = [
    {"name": "j5-grid", "activity": "DocumentViewerActivity", "root": "pageList"},
    # 1.4 lifts from the page handle, and the app's own J5 test asserts the selection
    # bar must not cover that drag ("the handle lifts its page without changing
    # selection"). The lift anchor is therefore the organizer grid; the mid-hold
    # pixels still have to differ from the grid and the drop (MUST_DIFFER).
    {"name": "j5-lift", "activity": "DocumentViewerActivity", "root": "pageList"},
    {"name": "j5-after-drop", "activity": "DocumentViewerActivity", "root": "pageList",
     "text": r"was p\.[23]|पन्ना [23] था"},
    {"name": "j5-selection", "activity": "DocumentViewerActivity",
     "root": "selectionActionBar"},
    {"name": "j5-group-stack", "activity": "DocumentViewerActivity"},
    {"name": "j5-save-sheet", "activity": "DocumentViewerActivity", "root": "swSheetInput"},
    {"name": "j5-result", "activity": "ToolResultActivity", "root": "toolResultShare"},
    {"name": "j5-library-first", "activity": "ShellActivityCyan",
     "text": r"\(organized\)|\(क्रम बदला\)"},
]
OPTIONAL = []
MUST_DIFFER = [
    ("j5-grid", "j5-lift"),
    ("j5-lift", "j5-after-drop"),
    ("j5-grid", "j5-after-drop"),
]

def _drag(ctx, sx, sy, tx, ty, capture_lift, hold=0.9, steps=10):
    """Capture a frame while the same touch gesture that moves the page is active."""
    def screenshot():
        return ctx.adb("exec-out", "screencap", "-p", binary=True, check=True, timeout=20)

    sdk = int(ctx.adb("shell", "getprop", "ro.build.version.sdk", check=True))
    if sdk < 30:
        # API 24 input supports swipe, but not standalone motion events. The
        # handle starts dragging on DOWN, so a slow continuous swipe lets us
        # capture the lift in logical screen coordinates before crossing slots.
        with ThreadPoolExecutor(max_workers=1) as worker:
            gesture = worker.submit(ctx.adb, "shell", "input", "touchscreen", "swipe",
                                    sx, sy, tx, ty, 4500, check=True, timeout=15)
            ctx.sleep(hold)
            if gesture.done():
                gesture.result()
                raise AssertionError("J5 swipe ended before the lift capture")
            frame = screenshot()
            if gesture.done():
                gesture.result()
                raise AssertionError("J5 swipe ended during the lift capture")
            capture_lift(frame)
            gesture.result()
        return

    ctx.adb("shell", "input", "motionevent", "DOWN", sx, sy, check=True)
    try:
        ctx.sleep(hold)
        capture_lift(screenshot())
        for step in range(1, steps + 1):
            x = int(sx + (tx - sx) * step / steps)
            y = int(sy + (ty - sy) * step / steps)
            ctx.adb("shell", "input", "motionevent", "MOVE", x, y, check=True)
            ctx.sleep(0.06)
        ctx.sleep(0.35)
    finally:
        ctx.adb("shell", "input", "motionevent", "UP", tx, ty, check=True)


def _bounds(node):
    match = re.findall(r"-?\d+", node.get("bounds") or "")
    if len(match) != 4:
        return None
    return tuple(int(v) for v in match)


def _page_node(ctx, root, number):
    """The page-number node whose current position is [number]."""
    node = ctx.find(root, rid="pageNum", text=str(number))
    if node is None:
        node = ctx.find(root, regex=r"Page %d of |पेज %d|पन्ना %d" % (number, number, number))
    return node


def _card_node(ctx, root, number):
    """The clickable page card whose current position is [number]."""
    node = _page_node(ctx, root, number)
    if node is None:
        return None
    # The CardView is the clickable ancestor.
    parents = {}
    for parent in root.iter("node"):
        for child in parent:
            parents[child] = parent
    current = node
    for _ in range(30):
        if current.get("clickable") == "true":
            return current
        current = parents.get(current)
        if current is None:
            return None
    return None


def _card(ctx, root, number):
    node = _card_node(ctx, root, number)
    return _bounds(node) if node is not None else None


def _handle(ctx, root, number):
    """Bounds of the drag handle on the page card at [number]."""
    card = _card_node(ctx, root, number)
    node = ctx.find(card, rid="pageDragHandle") if card is not None else None
    return _bounds(node) if node is not None else None


def _open_reorder_tile(ctx):
    # The Hindi tool walk restores the normal IME before J5. An injected string
    # can then be transliterated when the keyboard closes. Verify the actual
    # visible query before looking at any result, and retry at most once.
    alias = "reorder"
    label = r"^(?:Reorder|क्रम बदलें)$"

    def query(root):
        field = ctx.find(root, rid="swToolsSearch")
        return (field.get("text") or "").strip().casefold() if field is not None else ""

    observed = ""
    for attempt in range(2):
        if attempt and observed and not ctx.tap(rid="swToolsClear", timeout=4):
            raise AssertionError("J5 could not clear incorrect Tools query %r" % observed)
        if not ctx.tap(rid="swToolsSearch", timeout=8):
            raise AssertionError("J5 Tools search missing")
        ctx.close_ime()
        ctx.type_keys(alias)
        root = ctx.hierarchy(force=True)
        observed = query(root)
        if observed == alias:
            break
    else:
        raise AssertionError("J5 Tools query differs from %r: %r" % (alias, observed))

    tile = ctx.find(root, rid="swToolLabel", regex=label)
    if tile is None:
        ctx.wait_for(rid="swToolLabel", regex=label, timeout=4)
        root = ctx.hierarchy(force=True)
        if query(root) != alias:
            raise AssertionError("J5 Tools query changed before choosing Reorder")
        tile = ctx.find(root, rid="swToolLabel", regex=label)
    if tile is None or not ctx.tap_node(root, tile):
        raise AssertionError("J5 Reorder tile missing or not tappable")


def _open_organizer(ctx):
    ctx.launch()
    if not ctx.tap(rid="swNavTools", timeout=12):
        raise AssertionError("J5 Tools tab missing")
    _open_reorder_tile(ctx)
    if ctx.wait_for(rid="docPickerList", timeout=15) is None:
        raise AssertionError("J5 document picker missing")
    # The API 24 picker can focus Search on entry, leaving only enough space
    # for the first (derived) copy. Reveal the exact original in its own list.
    root = ctx.hierarchy()
    search = ctx.find(root, rid="docPickerSearch")
    if search is not None and search.get("focused") == "true":
        ctx.close_ime()
    for attempt in range(5):
        root = ctx.hierarchy()
        original = ctx.find(root, rid="docPickerName", text=FIXTURE)
        if original is not None and ctx.tap_node(root, original):
            break
        viewport = ctx.find(root, rid="docPickerScroll")
        if attempt == 4 or viewport is None or not ctx.scroll_node(viewport):
            raise AssertionError("J5 fictional fixture missing from the document picker")
    if ctx.wait_for(rid="btnDraftSave", timeout=20) is None:
        raise AssertionError("J5 organizer missing")
    ctx.sleep(0.6)


def walk(ctx):
    def journey():
        path = ["Tools", "Reorder", FIXTURE, "Organize pages"]
        _open_organizer(ctx)
        ctx.capture("j5", "j5-grid", path, state="j5-grid")

        root = ctx.hierarchy()
        first = _card(ctx, root, 1)
        # A short screen (small24) shows only the first grid row, so page 3 is not laid
        # out. Move the highest visible page instead; the provenance check accepts both.
        source = 3 if _card(ctx, root, 3) is not None else 2
        # 1.4 reorders from the handle on the card, never from the card body.
        handle = _handle(ctx, root, source)
        if handle is None or first is None:
            raise AssertionError("J5 page card or drag handle unavailable")
        sx = (handle[0] + handle[2]) // 2
        sy = (handle[1] + handle[3]) // 2
        if source == 2:
            # A leftward reorder must cross the target's left edge, not just
            # align with it. Keep the gesture horizontal on this short grid.
            second = _card(ctx, root, 2)
            overshoot = (second[2] - second[0]) // 10
            tx, ty = sx + first[0] - second[0] - overshoot, sy
        else:
            tx = first[0] + (first[2] - first[0]) // 3
            ty = first[1] + (first[3] - first[1]) // 3
        _drag(ctx, sx, sy, tx, ty,
              capture_lift=lambda frame: ctx.capture(
                  "j5", "j5-lift", path + ["Lift page %d" % source],
                  "Screen pixels during the handle drag, before its release.",
                  state="j5-lift", image_bytes=frame))
        # Provenance appears only after the commit; the drop may still be settling.
        provenance = r"was p\.%d|पन्ना %d था" % (source, source)
        if ctx.wait_for(regex=provenance, timeout=15) is None:
            raise AssertionError("J5 drop did not put page %d first with provenance" % source)
        first_card = _card_node(ctx, ctx.hierarchy(), 1)
        if first_card is None or ctx.find(first_card, regex=provenance) is None:
            raise AssertionError("J5 provenance is not on the first page card")
        ctx.capture("j5", "j5-after-drop-was-p%d" % source, path + ["Drop page %d first" % source],
                    state="j5-after-drop")
        # A handle lift does not change selection, but leave any selection a leg started
        # with the next step so each tap below means what it says (select, not toggle off).
        if ctx.wait_for(rid="btnSelClose", timeout=3) is not None:
            ctx.tap(rid="btnSelClose", timeout=4)
        # Let the Undo snackbar expire before the rail evidence.
        ctx.sleep(6.5)

        # Selection rail. The card's description is the stable handle on every screen: the
        # page-number label is hidden on short screens where the grid row is tight.
        if not ctx.tap(regex=r"Page 2 of |पेज 2|पन्ना 2", timeout=8):
            raise AssertionError("J5 page 2 is not selectable")
        if ctx.wait_for(rid="selectionActionBar", timeout=8) is None:
            raise AssertionError("J5 selection rail missing")
        ctx.capture("j5", "j5-selection-bar", path + ["Select page"], state="j5-selection")

        # Add the first page to the selection, then lift the second page by its
        # handle. Release in place so this capture does not change the order.
        root = ctx.hierarchy()
        target = _card_node(ctx, root, 1)
        if target is None or not ctx.tap_node(root, target):
            raise AssertionError("J5 could not select a second page")
        if ctx.wait_for(rid="selCount", regex=r"^2 selected|^2 चुने", timeout=8) is None:
            raise AssertionError("J5 group lift requires two selected pages")
        for attempt in range(5):
            root = ctx.hierarchy()
            group_handle = _handle(ctx, root, 2)
            if group_handle is not None and group_handle[3] - group_handle[1] >= handle[3] - handle[1]:
                break
            viewport = ctx.find(root, rid="pageList")
            if attempt == 4 or viewport is None or not ctx.scroll_node(viewport):
                raise AssertionError("J5 selected page drag handle is not reachable")
        gx = (group_handle[0] + group_handle[2]) // 2
        gy = (group_handle[1] + group_handle[3]) // 2
        _drag(ctx, gx, gy, gx, gy, hold=1.0, steps=2,
              capture_lift=lambda frame: ctx.capture(
                  "j5", "j5-group-stack", path + ["Select two pages", "Lift group"],
                  "Mid-lift capture from a selected page's drag handle.",
                  state="j5-group-stack", image_bytes=frame))
        if ctx.wait_for(rid="btnSelClose", timeout=6) is not None:
            ctx.tap(rid="btnSelClose", timeout=4)

        # Rotate one page and save a copy through the real sheet.
        ctx.tap(regex=r"Page 2 of |पेज 2|पन्ना 2", timeout=6)
        ctx.tap(rid="btnSelRotate", timeout=6)
        ctx.sleep(1.0)
        ctx.tap(rid="btnDraftSave", timeout=6)
        if ctx.wait_for(rid="swSheetInput", timeout=10) is None:
            raise AssertionError("J5 save name sheet missing")
        ctx.close_ime()
        ctx.capture("j5", "j5-save-name-sheet", path + ["Save copy", "Name"],
                    state="j5-save-sheet")
        ctx.tap(rid="swSheetPrimary", timeout=8)
        if ctx.wait_for(rid="toolResultShare", timeout=45) is None:
            raise AssertionError("J5 shared result missing")
        ctx.capture("j5", "j5-result", path + ["Save copy", "Result"], state="j5-result")

        # Done returns to the library, where the new copy is first.
        if not ctx.tap(rid="rsDone", timeout=8):
            ctx.tap(rid="rsBack", timeout=6)
        if ctx.wait_for(rid="swNavLibrary", timeout=25) is None:
            raise AssertionError("J5 library did not return")
        if ctx.wait_for(regex=r"\(organized\)|\(क्रम बदला\)", timeout=20) is None:
            raise AssertionError("J5 organized copy is not in the library")
        ctx.capture("j5", "j5-library-first", ["Library", "New organized copy"],
                    state="j5-library-first")
        return "J5 required states captured"

    ctx.step("j5", "j5-complete-organize", ["Tools", "Reorder"], journey)
    ctx.recover("after J5")
    return True
