"""Fail-closed synthetic Quick tools + Sign witness, for an exact hosted APK only."""
from __future__ import annotations
import hashlib
import os
from pathlib import Path
import re

PRODUCT = "a55cd3dc0ce9290144b3d0170d0e577e62dbd7bc"
PKG = "com.scanwhirl.app.test"
FIXTURE = "atlas-qa-fixture"
PREFIX = "tool-order-"
ROLE = "tool-order-and-sign"
ROUTE = ["Synthetic QA", "Independent tool order"]
TAP = 126
SIGN_IDS = ("toolSignature", "toolText", "toolDraw", "toolHighlight", "toolStamp",
            "toolWatermark", "toolPageNumbers", "toolRedact", "toolDate", "toolSuggest", "toolMore")
SLUGS = frozenset((
    "quick-original", "quick-up", "quick-down", "quick-discard", "quick-save", "quick-relaunch",
    "sign-group-1", "sign-group-2", "sign-group-3", "sign-watermark-open",
    "sign-watermark-closed", "sign-more-open", "sign-first-restored",
))
def require(ok, reason):
    if not ok:
        raise AssertionError(reason)


def all_owned(root, rid):
    return [] if root is None else [
        n for n in root.iter("node") if n.get("package") == PKG
        and n.get("resource-id") == f"{PKG}:id/{rid}" and box(n)
    ]


def owned(root, rid, missing=False):
    found = all_owned(root, rid)
    require(len(found) <= 1 and (missing or len(found) == 1), f"{rid}: {len(found)} owned visible matches")
    return found[0] if found else None


def box(node):
    if node is None:
        return None
    b = re.fullmatch(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", node.get("bounds", ""))
    if not b:
        return None
    rect = tuple(map(int, b.groups()))
    return rect if rect[0] < rect[2] and rect[1] < rect[3] else None


def words(node):
    return node.get("text") or node.get("content-desc") or ""


def contains(outer, inner):
    return bool(outer and inner and outer[0] <= inner[0] < inner[2] <= outer[2]
                and outer[1] <= inner[1] < inner[3] <= outer[3])


def target(root, rid, size, within=None, focus=False):
    view = owned(root, rid)
    x, y, r, b = box(view)
    require(min(r - x, b - y) >= size and view.get("enabled") == "true"
            and view.get("clickable") == "true" and (not focus or view.get("focusable") == "true")
            and (within is None or contains(within, (x, y, r, b))), f"Incomplete or inactive target: {rid}")
    return view


def tap(ctx, root, node):
    require(ctx.tap_node(root, node), "Owned, enabled control was not activated")
    ctx.sleep(0.4)


def guard(ctx, leg, api, density, dim):
    require(os.environ.get("GITHUB_ACTIONS") == "true" and os.environ.get("GITHUB_REPOSITORY") == "cybium/ScanWhirl"
            and os.environ.get("GITHUB_REF") == "refs/heads/review/muse-tool-order-native"
            and os.environ.get("LEG") == leg and os.environ.get("TOOL_ORDER_PRODUCT_SHA") == PRODUCT,
            "Wrong hosted proof lane")
    with Path(ctx.apk_path).open("rb") as apk:
        require(hashlib.file_digest(apk, "sha256").hexdigest() == os.environ["TOOL_ORDER_APK_SHA256"], "Wrong exact APK")
    for args, suffix in [
        (("getprop", "ro.build.version.sdk"), str(api)),
        (("wm", "density"), str(density)),
        (("wm", "size"), dim),
    ]:
        value = ctx.adb("shell", *args, check=True).strip().splitlines()[-1]
        require(value.endswith(suffix), f"Wrong native configuration: {args}")


def record(ctx, key, detail):
    info = ctx.capture(ROLE, PREFIX + key, ROUTE, note=detail)
    require(info and info.get("secure") is False and info.get("capture_status") == "ok"
            and info.get("png") and info.get("xml"), f"No ordinary native capture for {key}")


def sheet(ctx, name):
    require(ctx.wait_for(rid="swSheetTitle", text=name, timeout=8) is not None, f"Not the {name} sheet")
    root = ctx.hierarchy(force=True)
    wrapper = owned(root, "swSheetRoot")
    title = owned(wrapper, "swSheetTitle")
    require(words(title) == name, "Wrong owned dialog title")
    return root, wrapper


def library_data(ctx):
    require(ctx.wait_for(rid="swDocName", text=FIXTURE, timeout=12) is not None, "The named fictional record is absent")
    root = ctx.hierarchy(force=True)
    require(owned(root, "swSheetRoot", missing=True) is None, "Library still occluded by a modal")
    require(owned(root, "swNavLibrary").get("selected") == "true", "Library not selected")
    doc = owned(root, "swDocName")
    meta = owned(root, "swDocMeta")
    row = owned(root, "swQuickRow")
    labels = tuple(words(n) for n in all_owned(row, "swToolLabel"))
    require(words(doc) == FIXTURE and "3" in words(meta) and len(labels) == 4, "Unexpected synthetic library context")
    return root, (words(doc), words(meta), labels)


def draft(ctx):
    root, dialog = sheet(ctx, "Quick tools")
    editor = owned(dialog, "cbQuickEditorList")
    view = owned(dialog, "swSheetContent")
    rows = tuple(n for n in all_owned(editor, "cbQuickCheck") if n.get("checked") == "true")
    names = tuple(words(n) for n in rows)
    require(len(names) == 4 and len(set(names)) == 4 and all(names), "Cannot bind all four actual selected rows")
    require(all(contains(box(view), box(n)) and box(n)[3] - box(n)[1] >= TAP for n in rows),
            "A checked row is clipped or not actionable")
    target(dialog, "swSheetClose", TAP)
    require(words(target(dialog, "swSheetPrimary", TAP)) == "Save quick tools", "Wrong save action")
    return root, dialog, editor, view, rows, names


def open_quick(ctx, expect_shelf):
    root, snapshot = library_data(ctx)
    require(snapshot == expect_shelf, "Unexpected shelf or fictional source")
    tap(ctx, root, target(root, "swQuickEdit", TAP))
    opened = draft(ctx)
    require(opened[-1] == expect_shelf[-1], "Fresh draft and persisted shelf disagree")
    return opened


def move(ctx, current, name, direction, desired_order):
    root, _, editor, viewport, rows, _ = current
    checked = [n for n in rows if words(n) == name]
    require(len(checked) == 1, "Cannot bind exact named tool")
    parents = {child: parent for parent in editor.iter() for child in parent}
    row = parents[checked[0]]
    require(row is not editor, "Missing same-tool parent")
    rid = "cbQuickUp" if direction == "up" else "cbQuickDown"
    button = target(row, rid, TAP, box(viewport), focus=True)
    require(words(button) == f"Move {name} {direction}", "Wrong named move command or unknown translated text")
    tap(ctx, root, button)
    now = draft(ctx)
    require(now[-1] == desired_order, "Actual checked rows did not change to exact expected order")
    return now


def quick(ctx):
    require(ctx.launch() and ctx.tap(rid="swNavLibrary", timeout=8), "Native Library launch did not settle")
    root, home = library_data(ctx)
    start = home[-1]
    a, b, c, d = start
    moved = (b, a, c, d)
    original = open_quick(ctx, home)
    record(ctx, "quick-original", f"Original checked order {start}")
    up = move(ctx, original, b, "up", moved)
    record(ctx, "quick-up", f"Actual named Up moved {b} to first")
    down = move(ctx, up, b, "down", start)
    record(ctx, "quick-down", f"Actual named Down restored {b} to second")
    discard = move(ctx, down, b, "up", moved)
    tap(ctx, discard[0], target(discard[1], "swSheetClose", TAP))
    reopened = open_quick(ctx, home)
    record(ctx, "quick-discard", "Opening again after discarding changed draft restores exact order")
    save = move(ctx, reopened, b, "up", moved)
    tap(ctx, save[0], target(save[1], "swSheetPrimary", TAP))
    _, saved = library_data(ctx)
    require(saved == (*home[:2], moved), "Actual Save failed to update order or altered fixture")
    record(ctx, "quick-save", f"Same fictional source and new persisted shelf {moved}")
    ctx.adb("shell", "am", "force-stop", PKG, check=True)
    require(ctx.launch() and ctx.tap(rid="swNavLibrary", timeout=8), "Real relaunch did not return to Library")
    opened = open_quick(ctx, saved)
    require(opened[-1] == moved, "Reopened order did not survive process restart")
    tap(ctx, opened[0], target(opened[1], "swSheetClose", TAP))
    require(library_data(ctx)[1] == saved, "Post-relaunch Library changed unexpectedly")
    record(ctx, "quick-relaunch", "Same test package, no reseed, exact saved shelf also reopened")
    return "named Up/Down, changed draft discard, Save and process restart verified"


def sign_frame(ctx):
    require(ctx.wait_activity("StampEditorActivity", timeout=10), "Wrong owned editor")
    root = ctx.hierarchy(force=True)
    require(owned(root, "swSheetRoot", missing=True) is None, "Editor not in native workspace state")
    title = owned(root, "swHeader")
    require(any(n.get("package") == PKG and words(n) == FIXTURE for n in title.iter("node")),
            "Named fictional document not bound in header")
    canvas = owned(root, "canvas")
    page = owned(root, "pageIndicator")
    require(words(page).replace(" ", "") == "1/3" and page.get("clickable") == "false"
            and canvas.get("content-desc") == "Page 1 of 3. No mark selected.",
            "Original passive page or clean paper selection changed")
    baseline = tuple((rid, box(owned(root, rid)), owned(root, rid).get("enabled")) for rid in
                     ("canvas", "undo", "redo", "saveCopy"))
    require(all(enabled == "false" for rid, _, enabled in baseline if rid != "canvas"), "Unexpected existing edit")
    scroller = owned(root, "swStripScroll")
    rail = box(scroller)
    pager = target(root, "stampToolRailPager", TAP, focus=True)
    require(box(pager)[0] >= rail[2], "Pager overlaps the tool viewport")
    p = re.fullmatch(r"(\d+)\s*/\s*(\d+)", words(owned(pager, "stampToolRailPosition")))
    require(p and int(p[2]) == 3, "Expected exactly three modern groups")
    index = int(p[1])
    require(1 <= index <= 3, "Invalid visible tool group")
    caption = "First marking tools" if index == 3 else "Next marking tools"
    require(words(pager) == caption, "Missing truthful pager direction, or conflated with More")
    cells = {}
    for rid in SIGN_IDS:
        node = owned(scroller, rid, missing=True)
        if node is not None:
            bounds = box(node)
            require(contains(rail, bounds) and 187 <= bounds[2] - bounds[0] <= 191
                    and bounds[3] - bounds[1] >= TAP and node.get("enabled") == "true"
                    and node.get("clickable") == "true" and words(node), f"Partial or inactive {rid}")
            label = owned(node, "swStripLabel")
            require(contains(bounds, box(label)) and bool(words(label)), f"Missing paired label for {rid}")
            cells[rid] = node
    require(tuple(cells) == SIGN_IDS[(index-1)*4:index*4], "Groups lost a tool or changed the documented order")
    return root, pager, index, cells, baseline


def sign(ctx):
    from journeys.j34_editor import open_editor
    open_editor(ctx, False)
    original = sign_frame(ctx)
    require(original[2] == 1, "Did not begin at the first group")
    record(ctx, "sign-group-1", "Exact fictional document, page 1 of 3, all first group cells")
    current = original
    baseline = original[-1]
    for group in (2, 3):
        tap(ctx, current[0], current[1])
        current = sign_frame(ctx)
        require(current[2] == group and current[-1] == baseline, "Page, edit state or group changed unexpectedly")
        record(ctx, f"sign-group-{group}", "Actual independent pager with whole distinct cells")
        action, name = ("toolWatermark", "Watermark") if group == 2 else ("toolMore", "More")
        tap(ctx, current[0], current[3][action])
        root, modal = sheet(ctx, name)
        if group == 2:
            require(owned(modal, "stampTextInput").get("enabled") == "true", "Not the text-owned Watermark prompt")
        close = target(modal, "swSheetClose", TAP)
        record(ctx, "sign-watermark-open" if group == 2 else "sign-more-open", f"Actual owned {name} sheet, no edits")
        tap(ctx, root, close)
        current = sign_frame(ctx)
        require(current[2] == group and current[-1] == baseline, "Header Close lost page or group state")
        if group == 2:
            record(ctx, "sign-watermark-closed", "Real header Close left the same unedited editor and group")
    tap(ctx, current[0], current[1])
    restored = sign_frame(ctx)
    require(restored[2] == original[2] and restored[-1] == baseline and tuple(restored[3]) == tuple(original[3]),
            "Pager did not wrap to the original unedited workspace")
    record(ctx, "sign-first-restored", "Returned to group one on exact original document state")
    return "all Sign groups, Watermark and More opened and closed; no edit invoked"


def quick_step(ctx):
    guard(ctx, "light", 35, 420, "1080x2400")
    return quick(ctx)


def sign_step(ctx):
    guard(ctx, "light", 35, 420, "1080x2400")
    return sign(ctx)
