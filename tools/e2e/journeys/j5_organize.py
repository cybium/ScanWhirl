"""Journey plugin: J5 Organize pages (lane J5).

Moves page 3 to the front with a real touch hold (raw evdev on API 24, where
`input draganddrop` cannot hold), captures the lift, the provenance, the
selection rail, the group count stack, the save sheet, the shared result and the
new first library copy. Required states are the merge contract.
"""
import os
import re
import subprocess
import time

SERIAL = os.environ.get("ANDROID_SERIAL", "")
PKG = "com.scanwhirl.app.test"
FIXTURE = "atlas-qa-fixture"

LEGS = ()  # every leg, including small24 and Hindi
NEEDS_FIXTURE = True

REQUIRED = [
    {"name": "j5-grid", "activity": "DocumentViewerActivity", "root": "pageList"},
    {"name": "j5-lift", "activity": "DocumentViewerActivity",
     "root": "selectionActionBar"},
    {"name": "j5-after-drop", "activity": "DocumentViewerActivity", "root": "pageList",
     "text": r"was p\.[23]|पन्ना [23] था"},
    {"name": "j5-selection", "activity": "DocumentViewerActivity",
     "root": "selectionActionBar"},
    {"name": "j5-group-stack", "activity": "DocumentViewerActivity"},
    {"name": "j5-save-sheet", "activity": "DocumentViewerActivity", "root": "swSheetInput"},
    {"name": "j5-reopen-grid", "activity": "DocumentViewerActivity", "root": "pageNum"},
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

_ABS = {}


def _sh(*args, timeout=30, binary=False):
    command = ["adb"] + (["-s", SERIAL] if SERIAL else []) + [str(a) for a in args]
    out = subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                         timeout=timeout)
    return out.stdout if binary else out.stdout.decode("utf-8", "replace").strip()


def _display():
    """(width, height, density) in px/dp from the emulator."""
    size = _sh("shell", "wm", "size")
    density = _sh("shell", "wm", "density")
    match = re.search(r"(\d+)x(\d+)", size)
    dens = re.search(r"(\d+)", density)
    width, height = (int(match.group(1)), int(match.group(2))) if match else (1080, 2400)
    return width, height, (int(dens.group(1)) / 160.0 if dens else 3.0)


def _touch_device():
    """(path, xmin, xmax, ymin, ymax, has_slot, has_tracking) for the touchscreen."""
    if _ABS:
        return _ABS
    text = _sh("shell", "getevent", "-pl")
    blocks = re.split(r"\n(?=add device )", text)
    for block in blocks:
        path = re.search(r"(/dev/input/event\d+)", block)
        if not path or "ABS_MT_POSITION_X" not in block:
            continue
        def axis(name):
            m = re.search(r"ABS_MT_POSITION_%s.*?min\s+(-?\d+),\s*max\s+(-?\d+)" % name, block)
            return (int(m.group(1)), int(m.group(2))) if m else (0, 32767)
        xmin, xmax = axis("X")
        ymin, ymax = axis("Y")
        _ABS.update(path=path.group(1), xmin=xmin, xmax=xmax, ymin=ymin, ymax=ymax,
                    slot="ABS_MT_SLOT" in block, tracking="ABS_MT_TRACKING_ID" in block)
        return _ABS
    return None


def _abs_x(px, width):
    dev = _touch_device()
    if not dev:
        return int(px)
    return int(dev["xmin"] + px * (dev["xmax"] - dev["xmin"]) / max(1, width - 1))


def _abs_y(py, height):
    dev = _touch_device()
    if not dev:
        return int(py)
    return int(dev["ymin"] + py * (dev["ymax"] - dev["ymin"]) / max(1, height - 1))


def _send(*events):
    _sh("shell", "sendevent", *[str(e) for e in events])


def _down(x, y, width, height):
    dev = _touch_device()
    if not dev:
        return False
    if dev["slot"]:
        _send(dev["path"], 3, 47, 0)
    if dev["tracking"]:
        _send(dev["path"], 3, 57, 1)
    _send(dev["path"], 3, 53, _abs_x(x, width))
    _send(dev["path"], 3, 54, _abs_y(y, height))
    _send(dev["path"], 1, 330, 1)
    _send(dev["path"], 0, 0, 0)
    return True


def _move(x, y, width, height):
    dev = _touch_device()
    if not dev:
        return
    _send(dev["path"], 3, 53, _abs_x(x, width))
    _send(dev["path"], 3, 54, _abs_y(y, height))
    _send(dev["path"], 0, 0, 0)


def _up():
    dev = _touch_device()
    if not dev:
        return
    if dev["tracking"]:
        _send(dev["path"], 3, 57, -1)
    _send(dev["path"], 1, 330, 0)
    _send(dev["path"], 0, 0, 0)


def _sdk():
    try:
        return int(_sh("shell", "getprop", "ro.build.version.sdk") or 0)
    except ValueError:
        return 0


def _drag(ctx, sx, sy, tx, ty, hold=0.9, steps=10, on_hold=None, cancel_after=False):
    """Down, hold, move, up. Uses `input motionevent` on API 30+; raw evdev below.

    The API-24 image cannot hold with `input draganddrop`, so it gets the kernel
    event sequence; every other leg uses the input command for determinism.
    """
    sdk = _sdk()
    legacy = sdk < 30
    if not legacy:
        _sh("shell", "input", "motionevent", "DOWN", int(sx), int(sy))
    else:
        width, height, _ = _display()
        if not _down(sx, sy, width, height):
            raise AssertionError("no touchscreen device for the J5 drag")
    try:
        time.sleep(hold)
        if on_hold is not None:
            frame = _sh("exec-out", "screencap", "-p", binary=True, timeout=20)
            on_hold(frame)
        for step in range(1, steps + 1):
            x = int(sx + (tx - sx) * step / steps)
            y = int(sy + (ty - sy) * step / steps)
            if legacy:
                width, height, _ = _display()
                _move(x, y, width, height)
            else:
                _sh("shell", "input", "motionevent", "MOVE", x, y)
            time.sleep(0.06)
        time.sleep(0.35)
    finally:
        if cancel_after:
            ctx.back()
        if legacy:
            _up()
        else:
            _sh("shell", "input", "motionevent", "UP", int(tx), int(ty))


def _bounds(node):
    match = re.findall(r"-?\d+", node.get("bounds") or "")
    if len(match) != 4:
        return None
    return tuple(int(v) for v in match)


def _intersect(a, b):
    if a is None or b is None:
        return None
    left, top = max(a[0], b[0]), max(a[1], b[1])
    right, bottom = min(a[2], b[2]), min(a[3], b[3])
    return (left, top, right, bottom) if right > left and bottom > top else None


def _viewport(root):
    boxes = [_bounds(n) for n in root.iter("node") if n.get("scrollable") == "true"]
    boxes = [b for b in boxes if b is not None]
    if not boxes:
        return None
    return max(boxes, key=lambda b: (b[2] - b[0]) * (b[3] - b[1]))


def _card(ctx, root, number):
    """Visible page-ART bounds (pageThumb ∩ grid viewport), not the card/viewport centre."""
    ctx_module = ctx
    node = ctx_module.find(root, rid="pageNum", text=str(number))
    if node is None:
        node = ctx_module.find(root, regex=r"Page %d of |पेज %d|पन्ना %d" % (number, number, number))
    if node is None:
        return None
    parents = {}
    for parent in root.iter("node"):
        for child in parent:
            parents[child] = parent
    current = node
    card = None
    for _ in range(30):
        if current.get("clickable") == "true":
            card = _bounds(current)
            break
        current = parents.get(current)
        if current is None:
            break
    if current is None:
        return None
    art = None
    for child in current.iter("node"):
        if (child.get("resource-id") or "").endswith("pageThumb"):
            art = _bounds(child)
            if art:
                break
    return _intersect(art or card, _viewport(root))


def _open_organizer(ctx):
    ctx.launch()
    if not ctx.tap(rid="swNavTools", timeout=12):
        raise AssertionError("J5 Tools tab missing")
    ctx.tap(rid="swToolsSearch", timeout=8)
    ctx.type_text("Reorder")
    ctx.back()
    root = ctx.hierarchy()
    tile = ctx.find(root, rid="swToolLabel", regex=r"Reorder|क्रम|व्यवस्थित")
    if tile is None:
        raise AssertionError("J5 Reorder tile missing")
    ctx.tap_node(root, tile)
    if ctx.wait_for(rid="docPickerList", timeout=15) is None:
        raise AssertionError("J5 document picker missing")
    if not ctx.tap(regex=FIXTURE, timeout=10):
        raise AssertionError("J5 fictional fixture missing")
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
        third = _card(ctx, root, source)
        if third is None or first is None:
            raise AssertionError("J5 page cards unavailable")
        sx = (third[0] + third[2]) // 2
        sy = min((third[1] + third[3]) // 2, third[1] + (third[3] - third[1]) // 3)
        tx = first[0] + (first[2] - first[0]) // 3
        ty = first[1] + (first[3] - first[1]) // 3
        _drag(ctx, sx, sy, tx, ty,
              on_hold=lambda frame: (
                  ctx.capture(
                      "j5", "j5-lift", path + ["Hold page %d" % source],
                      "Raw evdev down/hold/move; pixels captured mid-hold.",
                      state="j5-lift", image_bytes=frame),
                  ctx.wait_for(rid="selectionActionBar", timeout=3) is not None
                  or (_ for _ in ()).throw(AssertionError(
                      "J5 lift did not enter selection before release"))))
        # Provenance appears only after the commit; the drop may still be settling.
        if ctx.wait_for(regex=r"was p\.[23]|पन्ना [23] था", timeout=15) is None:
            raise AssertionError("J5 drop did not put page %d first with provenance" % source)
        ctx.capture("j5", "j5-after-drop-was-p%d" % source, path + ["Drop page %d first" % source],
                    state="j5-after-drop")
        # The long-press that lifted the page also selected it. Leave that selection before the
        # next step so each tap below means what it says (select, not toggle off).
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

        # Group count stack: add one more selected page, hold one, cancel with Back.
        root = ctx.hierarchy()
        second = _card(ctx, root, 1)
        if second is not None:
            target = ctx.find(root, regex=r"Page 1 of |पेज 1|पन्ना 1")
            if target is not None:
                ctx.tap_node(root, target)
            ctx.sleep(0.5)
            root = ctx.hierarchy()
            holder = _card(ctx, root, 2)
            if holder is not None:
                gx = (holder[0] + holder[2]) // 2
                gy = (holder[1] + holder[3]) // 2
                _drag(ctx, gx, gy, gx, gy, hold=1.0, steps=2,
                      cancel_after=True,
                      on_hold=lambda frame: ctx.capture(
                          "j5", "j5-group-stack", path + ["Select two pages"],
                          "Raw evdev hold on a selected page; count stack.",
                          state="j5-group-stack", image_bytes=frame))
                ctx.sleep(1.0)
        if ctx.wait_for(rid="btnSelClose", timeout=6) is not None:
            ctx.tap(rid="btnSelClose", timeout=4)

        # Rotate one page and save a copy through the real sheet.
        ctx.tap(regex=r"Page 2 of |पेज 2|पन्ना 2", timeout=6)
        ctx.tap(rid="btnSelRotate", timeout=6)
        ctx.sleep(1.0)
        ctx.tap(rid="btnDraftSave", timeout=6)
        if ctx.wait_for(rid="swSheetInput", timeout=10) is None:
            raise AssertionError("J5 save name sheet missing")
        ime = _sh("shell", "dumpsys", "input_method", timeout=15)
        if "mInputShown=true" in ime or "inputShown=true" in ime:
            ctx.back()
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
        if not ctx.tap(regex=r"\(organized\)|\(क्रम बदला\)", timeout=15):
            raise AssertionError("J5 organized copy is not tappable")
        if not ctx.wait_activity("DocumentViewerActivity", timeout=25):
            raise AssertionError("J5 organized copy did not reopen")
        if not ctx.tap(rid="ux130_l4_select_pages", timeout=10):
            raise AssertionError("J5 reopened copy has no page grid")
        if ctx.wait_for(rid="pageNum", timeout=12) is None:
            raise AssertionError("J5 reopened page grid is empty")
        ctx.capture("j5", "j5-reopen-grid", ["Library", "Organized copy", "Page grid"],
                    state="j5-reopen-grid")
        return "J5 required states captured"

    ctx.step("j5", "j5-complete-organize", ["Tools", "Reorder"], journey)
    ctx.recover("after J5")
    return True
