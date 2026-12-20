"""Isolated synthetic W5b evidence. Import only into a disposable targeted Atlas copy."""
from __future__ import annotations

import functools
import hashlib
import os
from pathlib import Path
import re

PKG = "com.scanwhirl.app.test"
BASELINE = "827651c44f30106486a33e97d4703b67ed3ea79a"
SCOPE = {BASELINE, "a1bfdbbec524cfa958fe6989d971508a2a200e23",
         "9ed615c117ef632a4a0a837e9965be879e019273"}
ROUTE = ["Tools", "Result", "Supplemental native reach proof"]


def node(ctx, root, rid):
    found = ctx.find(root, rid=rid)
    return found if found is not None and found.get("package") == PKG else None


def bounds(n):
    if n is None:
        return None
    match = re.fullmatch(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", n.get("bounds", ""))
    return tuple(map(int, match.groups())) if match else None


def full(ctx, row, viewport):
    row_box, view_box = bounds(row), bounds(viewport)
    if not row_box or not view_box:
        return False
    l, t, r, b = row_box
    x1, y1, x2, y2 = view_box
    return (x1 <= l < r <= x2 and y1 <= t < b <= y2 and min(r - l, b - t) >= 96 and
            row.get("enabled") == "true" and row.get("clickable") == "true")


@functools.lru_cache(maxsize=1)
def apk_digest(path):
    with Path(path).open("rb") as file:
        return hashlib.file_digest(file, "sha256").hexdigest()


def guard(ctx):
    sha = os.environ.get("MUSE_RESULT_EXPECTED_SHA", "")
    if (os.environ.get("GITHUB_ACTIONS") != "true" or
            os.environ.get("ATLAS_JOURNEYS") != "w5b_results" or
            os.environ.get("LEG") != "small24" or sha not in SCOPE or
            apk_digest(str(ctx.apk_path)) != os.environ.get("MUSE_RESULT_APK_SHA256")):
        raise AssertionError("Not the authorized exact synthetic result-proof lane")
    required = (("getprop", "ro.build.version.sdk", "24"),
                ("wm", "density", "320"), ("wm", "size", "640x1136"))
    for first, second, expected in required:
        evidence = ctx.adb("shell", first, second, check=True).strip().splitlines()[-1]
        if not evidence.endswith(expected):
            raise AssertionError(f"Unexpected actual API/viewport: {evidence!r}")
    return sha


def result(ctx, expected):
    if not ctx.wait_activity("ToolResultActivity", timeout=4):
        raise AssertionError("Left the verified native Result activity")
    root = ctx.hierarchy(force=True)
    info = node(ctx, root, "toolResultName")
    share = node(ctx, root, "toolResultShare")
    if info is None or share is None or share.get("enabled") != "true":
        raise AssertionError("File identity or live pinned Share is absent")
    label = info.get("text", "")
    if expected not in label or node(ctx, root, "rsMoreLocation") is not None:
        raise AssertionError("Wrong synthetic result or an unexpected save receipt")
    if not bounds(share):
        raise AssertionError("Share must remain visible")
    return root, label, bounds(share)


def freeze(ctx, state, expected):
    root, label, share_box = result(ctx, expected)
    if state != (label, share_box):
        raise AssertionError("Receipt or pinned Share changed during a navigation-only check")
    return root


def record(ctx, slug, note):
    cap = ctx.capture("synthetic-result-sidecar", slug, ROUTE, note)
    if (not cap or not cap.get("png") or not cap.get("xml") or
            cap.get("secure") is not False or cap.get("capture_status") != "ok"):
        raise AssertionError(f"Missing or non-reviewable native capture for {slug!r}")


def gestures(ctx, viewport, direction):
    x1, y1, x2, y2 = bounds(viewport)
    w, h = x2 - x1, y2 - y1
    if direction == "left":
        raw = (x1 + w * 4 // 5, y1 + h // 2, x1 + w // 5, y1 + h // 2)
    elif direction == "up":
        raw = (x1 + w // 2, y1 + h * 3 // 4, x1 + w // 2, y1 + h // 4)
    else:
        raise AssertionError("Only the verified forward direction may be sent")
    ctx.adb("shell", "input", "swipe", *(str(v) for v in raw), "360", check=True)
    ctx.sleep(0.45)


def rail_labels(ctx, root):
    rail = node(ctx, root, "swStripScroll")
    if rail is None or bounds(rail) is None:
        raise AssertionError("Named horizontal result viewport unavailable")
    labels = tuple(n.get("text", "") for n in rail.iter("node")
                   if n.get("resource-id", "").endswith(":id/swStripLabel"))
    return rail, labels


def visible_remove(ctx, root, rail):
    remove = node(ctx, root, "toolResultUndo")
    if not full(ctx, remove, rail):
        return False
    # UIAutomator can clip a reported rectangle to the rail. Genuine full
    # reveal ends short of the rail edge because the real chip strip has end padding.
    chip = bounds(remove)
    viewport = bounds(rail)
    if chip[0] < viewport[0] or chip[2] > viewport[2] - 8:
        return False
    label = next((n for n in remove.iter("node") if n.get("text") == "Remove copy"), None)
    words = bounds(label)
    return bool(remove.get("content-desc", "") in ("", "Remove copy") and
                words and chip[0] < words[0] < words[2] < chip[2])


def probe_pdf(ctx):
    sha = guard(ctx)
    expected = "atlas-qa-fixture - compressed"
    root, label, share_box = result(ctx, expected)
    if "original kept" not in label:
        raise AssertionError("Expected compressed Library copy with original kept")
    state = label, share_box
    rail, initial = rail_labels(ctx, root)
    if not initial or visible_remove(ctx, root, rail):
        raise AssertionError("Starting frame must precede terminal action reach")
    record(ctx, "pdf-before-horizontal", "Same exact compressed copy, no Documents save")
    for _ in range(8):
        gestures(ctx, rail, "left")
        root = freeze(ctx, state, expected)
        rail, moved = rail_labels(ctx, root)
        if visible_remove(ctx, root, rail):
            if moved == initial:
                raise AssertionError("No actual visible horizontal movement")
            record(ctx, "pdf-native-terminal-remove-not-tapped",
                   "Native horizontal swipe reached full Remove target; it was never tapped")
            break
    else:
        raise AssertionError("Direct scoped native horizontal swipes did not reach the terminal action")
    if sha != BASELINE:
        # Start from the physical end, then require wrap back to the same original rail controls.
        pager = node(ctx, root, "museResultRailPager")
        dock = node(ctx, root, "rsBottomBar")
        if not full(ctx, pager, dock) or not ctx.tap_node(root, pager):
            raise AssertionError("Full pager wrap target unavailable")
        ctx.sleep(0.4)
        root = freeze(ctx, state, expected)
        rail, after_wrap = rail_labels(ctx, root)
        if after_wrap != initial or visible_remove(ctx, root, rail):
            raise AssertionError("Pager did not return to the original visible controls")
        record(ctx, "pdf-pager-wrapped-without-action", "Same receipt and same initial rail")
    return "synthetic native horizontal reach; destructive action not activated"


def vertical_body(root, share_box):
    return next((item for item in root.iter("node") if item.get("package") == PKG and
                 item.get("class") == "android.widget.ScrollView" and bounds(item) and
                 bounds(item)[3] <= share_box[1]), None)


def photo_height(ctx, root):
    photo = bounds(node(ctx, root, "toolResultPreview"))
    return (photo[3] - photo[1]) if photo is not None else 0


def probe_photo(ctx):
    sha = guard(ctx)
    expected = "atlas-photo-1 photo.jpg"
    root, label, share_box = result(ctx, expected)
    if "Not saved yet" not in label:
        raise AssertionError("Form Photo must remain unsaved")
    state = label, share_box
    detail = node(ctx, root, "rsMoreNote")
    body = vertical_body(root, share_box)
    if body is None:
        raise AssertionError("Named vertical body not found; never swipe another container")
    record(ctx, "form-photo-first-paint",
           f"At entry, Details {bounds(detail)}; visible photo {photo_height(ctx, root)} px")
    if sha == BASELINE:
        if full(ctx, detail, body):
            raise AssertionError("Matched original synthetic fixture should begin clipped")
        if body.get("scrollable") != "true":
            raise AssertionError("The original Details body does not expose vertical scrolling")
        gestures(ctx, body, "up")
        root = freeze(ctx, state, expected)
        detail = node(ctx, root, "rsMoreNote")
        body = vertical_body(root, share_box)
    if not full(ctx, detail, body):
        raise AssertionError("Details is not wholly reachable at a 48 dp native hit size")
    record(ctx, "form-photo-details-full-target",
           f"Matched Form Photo, visible photo {photo_height(ctx, root)} px")
    if not ctx.tap_node(root, detail):
        raise AssertionError("Could not actually activate the live Details button")
    if ctx.wait_for(rid="swSheetRoot", timeout=8) is None:
        raise AssertionError("Actual Details sheet did not open")
    sheet = ctx.hierarchy(force=True)
    title = node(ctx, sheet, "swSheetTitle")
    message = node(ctx, sheet, "swSheetMessage")
    facts = " ".join(message.get("text", "").split()) if message is not None else ""
    if (title is None or title.get("text") != "Details" or
            re.search(r"200\s*[\u00D7x]\s*230\s*px", facts) is None or
            re.search(r"\b\d+(?:\.\d+)?\s*KB\b", facts, re.I) is None):
        raise AssertionError("Wrong modal or missing the synthetic photo dimensions and actual bytes")
    record(ctx, "form-photo-details-actually-open", "Actual sheet: " + facts)
    if not ctx.tap(rid="swSheetPrimary", timeout=6):
        raise AssertionError("Could not close the actual Details sheet")
    root = freeze(ctx, state, expected)
    record(ctx, "form-photo-details-closed-no-action", "Same unsaved file receipt and pinned Share")
    for _ in range(2):
        if photo_height(ctx, root) >= 320:
            break
        body = vertical_body(root, share_box)
        if body is None or body.get("scrollable") != "true":
            raise AssertionError("Cannot inspect the actual image in the verified vertical body")
        gestures(ctx, body, "up")
        root = freeze(ctx, state, expected)
    if photo_height(ctx, root) < 320:
        raise AssertionError("Fewer than 160 dp of actual preview can be inspected after scoped scroll")
    record(ctx, "form-photo-preview-reachable-no-action",
           f"Actual preview {photo_height(ctx, root)} px after explicit body positioning")
    return "synthetic Form Photo opened and closed Details and inspected actual preview; no save/share"
