"""Deferred hosted-only supplemental controls. No runner or dispatch in this file."""
from __future__ import annotations

import hashlib
import os
from pathlib import Path
import re

PRODUCT = "a94d0e4cb0a29371879b84a300470ddba33be4ef"
STOCK = "51138071945"
REF = "refs/heads/review/muse-result-proof-controls-followup"
PKG = "com.scanwhirl.app.test"
FIXTURE = "atlas-qa-fixture"
TAP = 126
AREA = "result-controls-proof"
COMPRESS_SLUGS = ("compress-after", "compress-before", "compress-restored")


def need(ok, reason):
    if not ok:
        raise AssertionError(reason)


def guard(ctx):
    need(os.environ.get("GITHUB_ACTIONS") == "true" and os.environ.get("GITHUB_REPOSITORY") == "cybium/ScanWhirl"
         and os.environ.get("GITHUB_REF") == REF and os.environ.get("LEG") == "light"
         and os.environ.get("RESULT_PROOF_PRODUCT_SHA") == PRODUCT
         and os.environ.get("RESULT_PROOF_STOCK_RUN") == STOCK,
         "Wrong synthetic QA lane; no action")
    expected = os.environ.get("RESULT_PROOF_APK_SHA256", "")
    need(re.fullmatch(r"[0-9a-f]{64}", expected) and expected != "0" * 64, "Missing exact authenticated stock APK")
    with Path(ctx.apk_path).open("rb") as stream:
        need(hashlib.file_digest(stream, "sha256").hexdigest() == expected, "Wrong exact stock binary")
    for cmd, suffix in [(("getprop", "ro.build.version.sdk"), "35"), (("wm", "size"), "1080x2400"),
                        (("wm", "density"), "420")]:
        need(ctx.adb("shell", *cmd, check=True).strip().splitlines()[-1].endswith(suffix), "Wrong hosted Android profile")


def words(node):
    return (node.get("text") or node.get("content-desc") or "").strip()


def normalized(text):
    return " ".join(text.split())


def box(node):
    if node is None:
        return None
    match = re.fullmatch(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", node.get("bounds", ""))
    if not match:
        return None
    x1, y1, x2, y2 = map(int, match.groups())
    return (x1, y1, x2, y2) if x1 < x2 and y1 < y2 else None


def contains(outer, inner):
    return bool(outer and inner and outer[0] <= inner[0] < inner[2] <= outer[2]
                and outer[1] <= inner[1] < inner[3] <= outer[3])


def all_owned(root, name):
    return [] if root is None else [n for n in root.iter("node")
        if n.get("package") == PKG and n.get("resource-id") == f"{PKG}:id/{name}" and box(n)]


def own(root, name, optional=False):
    matches = all_owned(root, name)
    need(len(matches) <= 1 and (optional or matches), f"{name!r}: ambiguous or missing owned visible node")
    return matches[0] if matches else None


def target(root, rid, mint=TAP, within=None):
    view = own(root, rid)
    r = box(view)
    need(view.get("enabled") == "true" and view.get("clickable") == "true"
         and min(r[2] - r[0], r[3] - r[1]) >= mint and (not within or contains(within, r)),
         f"{rid}: not whole/active")
    return view


def activate(ctx, root, view):
    need(ctx.tap_node(root, view), "The exact visible control did not take the action")
    ctx.sleep(.35)


def record(ctx, slug, note):
    rec = ctx.capture(AREA, slug, ["Synthetic QA", "Controls"], note=note)
    need(rec and rec.get("capture_status") == "ok" and rec.get("secure") is False
         and rec.get("png") and rec.get("xml"), f"No ordinary proof pair for {slug}")


def settled(ctx, state, why):
    for _ in range(12):
        root = ctx.hierarchy(force=True)
        try:
            return state(root)
        except AssertionError as fail:
            last = fail
            ctx.sleep(.33)
    raise AssertionError(f"{why}: {last}")


def open_compressed_fixture(ctx):
    # Proven official W5b route, without its generic result scroll that may hit an action strip.
    opened, detail = ctx.open_tool_tile("compress", "Compress")
    need(opened, f"Ordinary Compress launcher not reached: {detail}")
    need(ctx.wait_for(rid="toolSetupRun", timeout=15) is not None, "No actual Compress setup")
    for _ in range(5):
        root = ctx.hierarchy(force=True)
        candidates = [n for n in root.iter("node") if n.get("package") == PKG and
                      n.get("text") == FIXTURE and box(n)] if root is not None else []
        need(len(candidates) <= 1, "Ambiguous fictional source fixture")
        if candidates:
            activate(ctx, root, candidates[0])
            break
        need(ctx.scroll_node(own(root, "toolSetupScroll")), "The known fictional source row is absent")
    else:
        raise AssertionError("Could not reach exact named fixture")
    root = ctx.hierarchy(force=True)
    activate(ctx, root, target(root, "toolSetupRun"))
    next_view = ctx.wait_for_any([{"rid":"toolResultShare"}, {"text":"Use saved version"}], timeout=25)
    if next_view is not None and next_view.get("text") == "Use saved version":
        root = ctx.hierarchy(force=True)
        modal = own(root, "swSheetRoot")
        need(FIXTURE in words(own(modal, "swSheetMessage")), "Wrong original for saved-version choice")
        buttons = [n for n in modal.iter("node") if n.get("package") == PKG
                   and words(n) == "Use saved version" and box(n)]
        need(len(buttons) == 1, "Saved-version choice not uniquely owned")
        activate(ctx, root, buttons[0])
    need(ctx.wait_activity("ToolResultActivity", timeout=90), "Actual Compress result missing")


def compare_frame(root, shown):
    compare = own(root, "ccCompare")
    change = target(compare, "ccCompressSwitch", within=box(compare))
    need(words(change) == ("Show original" if shown == "After" else "Show compressed"), "Wrong available side")
    frame = own(compare, "ccPageFrame")
    image = own(frame, "ccAfterImage")
    need(words(own(compare, "ccAfterTab")) == words(image) == shown, "Different or unavailable current side")
    need(contains(box(compare), box(frame)) and contains(box(frame), box(image))
         and box(frame)[3] - box(frame)[1] >= 544
         and (box(change)[0], box(change)[2]) == (box(frame)[0], box(frame)[2]),
         "Incomplete single 208dp proof frame or clipped full-width switch")
    need(words(own(compare, "ccPageChip")) == "Page 1", "First-page identity label has changed")
    need(own(compare, "ccBeforeFrame", optional=True) is None and
         own(compare, "ccBeforeImage", optional=True) is None, "A second pane is still visible")
    share = target(root, "toolResultShare", mint=147)
    need(words(share) == "Share" and box(change)[3] <= box(share)[1]
         and box(frame)[3] <= box(share)[1], "Fixed Share or proof is covered")
    receipt = normalized(words(own(root, "toolResultName")))
    need("In your Library" in receipt and "original kept" in receipt
         and receipt.endswith(FIXTURE + " - compressed"), "Wrong exact fictional output receipt")
    size_node = own(root, "toolResultSummary")
    size = normalized(size_node.get("content-desc") or "")
    need(re.match(r"^Compressed from \S.+ to \S", size), "The actual measured size statement is absent")
    return root, change, (box(change), box(frame), box(image), box(share), receipt, size)


def compress_steps(ctx):
    guard(ctx)
    open_compressed_fixture(ctx)
    first = settled(ctx, lambda r: compare_frame(r, "After"), "Default compressed proof")
    record(ctx, COMPRESS_SLUGS[0], "Actual first-page sampled output preview; measured receipt and Share retained")
    activate(ctx, first[0], first[1])
    before = settled(ctx, lambda r: compare_frame(r, "Before"), "Authorized Original preview")
    need(before[2] == first[2], "Frame, receipt, action or proof size changed on switch")
    record(ctx, COMPRESS_SLUGS[1], "Real Show original action; unchanged first-page frame, measured output receipt")
    activate(ctx, before[0], before[1])
    back = settled(ctx, lambda r: compare_frame(r, "After"), "Restored compressed proof")
    need(back[2] == first[2], "Frame, receipt, action or proof size changed on return")
    record(ctx, COMPRESS_SLUGS[2], "Real Show compressed action; no Open, Share, Rename, or remove invoked")
    return "actual same-frame After/Before/After via the single named control; raster awaits cold check"
