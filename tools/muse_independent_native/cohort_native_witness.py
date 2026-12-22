"""Physical taps in an exact, disposable synthetic Atlas lane only."""
from __future__ import annotations

import hashlib
import os
from pathlib import Path
import re

PRODUCT = "3b80d691c07e24f45ee89b1506f19d88b3ba2853"
PKG = "com.scanwhirl.app.test"
FIXTURE = "atlas-qa-fixture"
RESULT_IDS = {
    "toolResultOpen", "toolResultAlsoSave", "toolResultSave", "toolResultLibrary",
    "v2t_protect_copy", "rsAdjust", "toolResultUndo",
}
PREFIX = "cohort-"
ROUTE = ["Synthetic QA", "Independent actions"]
ROLE = "independent-actions"
DRAFT = "qa-inline-discard"
SLUGS = {
    "light": {"library-first", "customize-open", "customize-closed", "all-tools-open", "library-return"},
    "small24": {"pdf-first", "pdf-terminal", "pdf-wrap", "photo-first", "details-open",
                "rename-draft", "rename-cancelled", "rename-reopened"},
}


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
            and os.environ.get("GITHUB_REF") == "refs/heads/review/muse-independent-actions-native"
            and os.environ.get("LEG") == leg and os.environ.get("COHORT_PRODUCT_SHA") == PRODUCT,
            "Wrong hosted proof lane")
    with Path(ctx.apk_path).open("rb") as apk:
        require(hashlib.file_digest(apk, "sha256").hexdigest() == os.environ["COHORT_APK_SHA256"], "Wrong exact APK")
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


def library(ctx):
    guard(ctx, "light", 35, 420, "1080x2400")
    require(ctx.launch(), "Native app launch did not settle")
    require(ctx.tap(rid="swNavLibrary", timeout=8), "The actual Library tab did not open")
    root, start = library_data(ctx)
    all_tools = target(root, "swQuickAll", 126, focus=True)
    customize = target(root, "swQuickEdit", 126, focus=True)
    a, b = box(all_tools), box(customize)
    require(words(customize) == "Customize" and customize.get("content-desc") == "Customize quick tools"
            and words(all_tools).startswith("All tools") and a[1] == b[1] and a[3] == b[3]
            and b[0] - a[2] >= 21, "Named header actions lack the shared-row 8dp separation")
    record(ctx, "library-first", f"Independent full header targets, gap {b[0]-a[2]} px")
    tap(ctx, root, customize)
    root, dialog = sheet(ctx, "Quick tools")
    require(words(target(dialog, "swSheetPrimary", 126)) == "Save quick tools", "Not the customization editor")
    close = target(dialog, "swSheetClose", 126)
    record(ctx, "customize-open", "Real quick-tool editor after Customize")
    tap(ctx, root, close)
    root, end = library_data(ctx)
    require(start == end, "Closing without Save changed the shelf or fixture")
    record(ctx, "customize-closed", "Same shelf and record after editor Close")
    tap(ctx, root, target(root, "swQuickAll", 126))
    require(ctx.wait_for(rid="swToolsSearch", timeout=12) is not None, "No owned Tools search")
    root = ctx.hierarchy(force=True)
    require(owned(root, "swNavTools").get("selected") == "true", "All tools did not select Tools")
    record(ctx, "all-tools-open", "Actual All tools tap selected the Tools catalogue")
    tap(ctx, root, target(root, "swNavLibrary", 126))
    _, end = library_data(ctx)
    require(start == end, "Returning from Tools changed the shelf or fixture")
    record(ctx, "library-return", "Actual Library tab restores the same order and record")
    return "verified independent Library actions, no tool activation or settings write"


def result(ctx, expected):
    require(ctx.wait_activity("ToolResultActivity", timeout=8), "Not the app-owned result activity")
    root = ctx.hierarchy(force=True)
    require(owned(root, "swSheetRoot", missing=True) is None, "Result is obscured by a sheet")
    require(owned(root, "rsMoreLocation", missing=True) is None, "Unexpected new destination receipt")
    receipt = words(owned(root, "toolResultName"))
    require([" ".join(line.split()) for line in receipt.splitlines()] == list(expected),
            "Wrong fictional result or changed receipt")
    share = target(root, "toolResultShare", 112, box(owned(root, "rsBottomBar")))
    return root, box(share)


def pager_snapshot(root, share):
    bar = owned(root, "rsBottomBar")
    outer = owned(root, "toolResultMore")
    scroller = owned(outer, "swStripScroll")
    pager = target(outer, "museResultRailPager", 96, box(bar), focus=True)
    rail = box(outer)
    require(rail[0] == share[0] and rail[2] == share[2] and rail[1] >= share[3],
            "Secondary rail is no longer aligned to or independent from Share")
    match = re.fullmatch(r"(\d+)\s*/\s*(\d+)", words(owned(pager, "museResultRailPosition")))
    require(match is not None, "The pager must describe an exact group")
    index, total = map(int, match.groups())
    viewport = box(scroller)
    items = {}
    for rid in sorted(RESULT_IDS):
        node = owned(scroller, rid, missing=True)
        if node is None:
            continue
        view = box(node)
        label = owned(node, "swStripLabel", missing=True)
        # A clipped neighboring chip is not completion. Whole logical pages each
        # reserve 8 dp at end, including the physical last page.
        if (not contains(viewport, view) or view[2] > viewport[2] - 16
                or view[2] - view[0] < 96 or view[3] - view[1] < 96):
            continue
        require(label is not None and view[0] < box(label)[0] < box(label)[2] < view[2]
                and words(label) == node.get("content-desc"),
                f"Not a whole, named chip: {rid}")
        enabled = node.get("enabled")
        require(enabled in ("true", "false") and node.get("clickable") == enabled
                and (enabled == "true" or rid == "v2t_protect_copy"),
                f"Unexpected action state (only protection may be disabled): {rid}")
        items[rid] = (words(label), node.get("enabled"), view)
    require(items and 1 <= index <= total <= len(RESULT_IDS), "Invalid logical page or empty complete-action group")
    return pager, index, total, items


def pdf(ctx):
    guard(ctx, "small24", 24, 320, "640x1136")
    expected = ("In your Library \u00b7 original kept", FIXTURE + " - compressed")
    root, share = result(ctx, expected)
    pager, index, total, first = pager_snapshot(root, share)
    require(index == 1 and total >= 2 and "toolResultUndo" not in first, "Invalid first rail group")
    record(ctx, "pdf-first", f"Group 1/{total}, unmutated receipt")
    seen = set(first)
    for group in range(2, total + 1):
        tap(ctx, root, pager)
        root, share_after = result(ctx, expected)
        require(share_after == share, "Moving in the rail shifted Share")
        pager, index, pages, present = pager_snapshot(root, share)
        require((index, pages) == (group, total) and not seen.intersection(present),
                "Pager did not advance to a distinct exact group")
        seen.update(present)
    require(seen == RESULT_IDS and present.get("toolResultUndo", ())[:2] == ("Remove copy", "true"),
            f"Expected all seven action IDs plus full terminal Remove, reached: {sorted(seen)}")
    record(ctx, "pdf-terminal", "All seven named actions reached; Remove never activated")
    tap(ctx, root, pager)
    root, share_after = result(ctx, expected)
    _, index, pages, restored = pager_snapshot(root, share_after)
    require((index, pages, restored, share_after) == (1, total, first, share), "Pager did not wrap without changing state")
    record(ctx, "pdf-wrap", "Actual pager wraps to exactly original first group and receipt")
    return "all seven appear on the pinned rail; only the pager was activated"


def photo(ctx):
    guard(ctx, "small24", 24, 320, "640x1136")
    expected = ("Not saved yet", "atlas-photo-1 photo.jpg")
    root, share = result(ctx, expected)
    detail = target(root, "rsMoreNote", 96, focus=True)
    rename = target(root, "toolResultRename", 96, focus=True)
    a, b = box(detail), box(rename)
    require(words(detail) == "Details" and words(rename) == "Rename"
            and a[1] == b[1] and a[3] == b[3] and b[0] - a[2] >= 16
            and a[3] <= share[1], "Photo actions do not have independent hit shapes")
    record(ctx, "photo-first", f"Separate Details and Rename, {b[0]-a[2]} px gutter")
    tap(ctx, root, detail)
    root, dialog = sheet(ctx, "Details")
    facts = " ".join(words(owned(dialog, "swSheetMessage")).split())
    require(re.search(r"200\s*[\u00d7x]\s*230\s*px", facts) and re.search(r"\d+(?:\.\d+)?\s*KB", facts)
            and owned(dialog, "swNameInput", missing=True) is None, "Details does not describe the exact fixture")
    record(ctx, "details-open", "Actual fixture size and dimensions, no filename input")
    tap(ctx, root, target(dialog, "swSheetPrimary", 96))
    root, same_share = result(ctx, expected)
    require(same_share == share, "Details changed the result or moved Share")
    tap(ctx, root, target(root, "toolResultRename", 96))
    root, dialog = sheet(ctx, "Rename")
    field = owned(dialog, "swNameInput")
    stem = words(field)
    require(stem == expected[1].removesuffix(".jpg")
            and words(owned(dialog, "swNameSuffix")) == ".jpg", "Invalid initial filename/suffix")
    require(field.get("enabled") == "true" and field.get("focusable") == "true", "Name input is disabled")
    tap(ctx, root, field)
    focused, dialog = sheet(ctx, "Rename")
    require(owned(dialog, "swNameInput").get("focused") == "true", "Filename input did not gain focus")
    ctx.adb("shell", "input", "keyevent", "KEYCODE_MOVE_END", *("KEYCODE_DEL",) * len(stem), check=True)
    ctx.type_text(DRAFT)
    require(ctx.wait_for(rid="swNameInput", text=DRAFT, timeout=8) is not None, "No actual requested draft input")
    ctx.close_ime()
    root, dialog = sheet(ctx, "Rename")
    require(words(owned(dialog, "swNameInput")) == DRAFT and words(owned(dialog, "swNameSuffix")) == ".jpg",
            "Dismissal lost draft text or changed suffix before Cancel")
    record(ctx, "rename-draft", "Draft name was actually entered, not saved")
    tap(ctx, root, target(dialog, "swSheetSecondary", 96))
    root, same_share = result(ctx, expected)
    require(same_share == share, "Cancel did not restore the result")
    record(ctx, "rename-cancelled", "Same exact unsaved UI receipt after cancellation")
    tap(ctx, root, target(root, "toolResultRename", 96))
    root, dialog = sheet(ctx, "Rename")
    require(words(owned(dialog, "swNameInput")) == stem and words(owned(dialog, "swNameSuffix")) == ".jpg",
            "Reopened rename retained a cancelled draft rather than the actual name")
    record(ctx, "rename-reopened", "Original name and suffix confirmed on the actual second opening")
    tap(ctx, root, target(dialog, "swSheetSecondary", 96))
    require(result(ctx, expected)[1] == share, "Second Cancel changed result or Share")
    return "exact focused Details and Rename/Cancel UI confirmation; no mutation or external share"



def passport(ctx):
    """Separate audit witness: direct Create action, never an ordinary search tile."""
    guard(ctx, "light", 35, 420, "1080x2400")
    require(ctx.launch() and ctx.tap(rid="swNavLibrary", timeout=8), "Library did not open")
    root, original = library_data(ctx)
    tap(ctx, root, target(root, "swNavScan", 126))
    require(ctx.wait_for(rid="swCreatePassport", timeout=8) is not None, "App-owned Create choices absent")
    root = ctx.hierarchy(force=True)
    pick = target(root, "swCreatePassport", 126)
    require(words(pick) == "Passport", "Wrong direct Create action")
    record(ctx, "passport-create-before", "Native Create chooser before tapping its actual Passport action")
    tap(ctx, root, pick)
    require(ctx.wait_activity("FormReadyActivity", timeout=12), "Direct Passport did not open Form Photo")
    require(ctx.wait_for(rid="formReadyWidth", text="413", timeout=8) is not None,
            "Direct Passport did not initialize its width")
    def settings():
        current = ctx.hierarchy(force=True)
        require(words(owned(current, "formReadyWidth")) == "413"
                and words(owned(current, "formReadyHeight")) == "531"
                and owned(current, "formReadyDpi300").get("checked") == "true",
                "Not the 413x531px, 300dpi app preset")
        return current
    root = settings()
    for _ in range(6):
        preset = owned(root, "formReadyPresetPassport", missing=True)
        if preset is not None and (preset.get("checked") == "true" or preset.get("selected") == "true"):
            target(root, "formReadyPresetPassport", 126, box(owned(root, "swStripScroll")))
            require(words(preset) == "Passport photo", "Selected preset identity is not visible and named")
            record(ctx, "passport-preset-selected", "Direct action set exact Passport values; only preset pager navigated")
            tap(ctx, root, target(root, "swHeaderBack", 126))
            _, after = library_data(ctx)
            require(original == after, "Closing preset setup changed the fixture list")
            record(ctx, "passport-return", "Returned to the original Library without photo selection or output")
            return "direct Passport landed with exact initial preset; no photo picked and no output"
        tap(ctx, root, target(root, "museResultRailPager", 126))
        root = settings()
    raise AssertionError("Preset could not be positively identified after the direct Create action")
