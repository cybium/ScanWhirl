"""Additional real taps and paper-pixel proof for the hosted fictional photo."""
import hashlib
import json
import os
from pathlib import Path
import re
import xml.etree.ElementTree as ET

from uitool import _png_pixels

APP = "com.scanwhirl.app.test"
WORK = "muse-filter-proof"
DIMENSIONS = [1080, 2400]


def node(root, rid):
    matches = [n for n in root.iter("node")
               if n.get("package") == APP and n.get("resource-id") == f"{APP}:id/{rid}"]
    if len(matches) != 1:
        raise AssertionError("Expected one app-owned " + rid)
    return matches[0]


def bounds(n):
    p = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds", ""))
    if p is None:
        raise AssertionError("Missing actual visible bounds")
    x, y, right, bottom = map(int, p.groups())
    if not (0 <= x < right <= DIMENSIONS[0] and 0 <= y < bottom <= DIMENSIONS[1]):
        raise AssertionError("Native control outside the current screen")
    return x, y, right, bottom


def min_span(n, required):
    x, y, right, bottom = bounds(n)
    if min(right - x, bottom - y) < required:
        raise AssertionError(f"Native target is clipped or below {required}px: {n.attrib}")


def actionable(n):
    return n is not None and n.get("package") == APP and n.get("enabled") == "true" and n.get("clickable") == "true"


def hit(ctx, rid=None, text=None, desc=None):
    want = ctx.wait_for(rid=rid, text=text, desc=desc, timeout=8)
    if not actionable(want) or not ctx.tap(rid=rid, text=text, desc=desc, timeout=8):
        raise AssertionError("Actual control could not be activated: " + str(rid or desc or text))


def grey_preset(root):
    picks = [n for n in node(root, "museFilterProofChoices").iter("node")
             if n.get("package") == APP and n.get("class") == "android.widget.RadioButton" and n.get("text") == "Grey"]
    if len(picks) != 1 or not actionable(picks[0]) or picks[0].get("checkable") != "true":
        raise AssertionError("The actual staged Grey radio preset is not reachable")
    min_span(picks[0], 126)
    return picks[0]


def sheet_frame(root, shown):
    image = node(root, "museFilterProofImage")
    primary = node(root, "swSheetPrimary")
    comparison = node(root, "museFilterProofCompare")
    cancel = node(root, "swSheetSecondary")
    if (node(root, "swSheetTitle").get("text") != "Page 1 filter" or
            image.get("content-desc") != "Preview: " + shown or
            grey_preset(root).get("checked") != "true" or
            primary.get("text") != "Apply filter" or
            primary.get("enabled") != ("true" if shown == "Grey" else "false") or
            not actionable(comparison) or not actionable(cancel) or cancel.get("text") != "Cancel" or
            comparison.get("text") != ("Show original" if shown == "Grey" else "Show filter")):
        raise AssertionError("Native comparison mode, buttons or staged Grey selection do not agree")
    if shown == "Grey" and not actionable(primary):
        raise AssertionError("The selected real-page preview is not ready to apply")
    # Pixel 6/API 35 is pinned to 420 dpi = 2.625 px/dp, not a rounded 125px floor.
    min_span(comparison, 126)
    min_span(cancel, 126)
    min_span(primary, 147)
    return bounds(image)


def record_path(out, rec, key):
    name = rec[key]
    if Path(name).name != name:
        raise AssertionError("Unexpected capture path")
    return out / name


def capture(ctx, name, note):
    rec = ctx.capture(WORK, name, ["Create", "Photos", "Review", "Filter comparison"], note)
    if (rec["capture_status"] != "ok" or rec["secure"] or rec.get("screen_size") != DIMENSIONS or
            "ScanReviewActivity" not in rec.get("window", "")):
        raise AssertionError("No authenticated Scan Review capture: " + name)
    return rec


def samples(path, box):
    width, height, rows, channels = _png_pixels(path)
    if [width, height] != DIMENSIONS or channels not in (3, 4):
        raise AssertionError("Native PNG and Pixel 6 coordinates are not aligned")
    x, y, right, bottom = box
    if not (0 <= x < right <= width and 0 <= y < bottom <= height):
        raise AssertionError("Invalid paper sample window")
    return [tuple(rows[y + (bottom-y)*i//10][((x + (right-x)*j//10)*channels):((x + (right-x)*j//10)*channels)+3])
            for i in range(3, 8) for j in range(3, 8)]


def coloured(pixels):
    return sum(max(p)-min(p) >= 20 for p in pixels)


def review_identity(root, expected):
    # The modal must be gone; all anchors are the actual app controls.
    if any(n.get("resource-id") == APP + ":id/swSheetRoot" for n in root.iter("node")):
        return None
    try:
        label = node(root, "reviewStatus")
        title = node(root, "titleInput")
        save = node(root, "btnSavePdf")
        image = node(root, "focusImage")
    except AssertionError:
        return None
    if (expected not in label.get("text", "") or save.get("text") != "Save 1 page" or
            not (image.get("content-desc") or "").startswith("Page 1 of 1.") or
            not title.get("text", "").strip()):
        return None
    return title.get("text"), bounds(image)


def status(ctx, expected, undo=False):
    for _ in range(13):
        tree = ctx.hierarchy(force=True)
        identity = review_identity(tree, expected) if tree is not None else None
        if identity is not None:
            if not undo:
                return identity
            # Avoid another wait_for + hierarchy plus screenshot before the native snackbar expires.
            target = ctx.find(tree, rid="snackbar_action", text="Undo")
            if actionable(target):
                transient = node(tree, "reviewStatus").get("text")
                if not ctx.tap_node(tree, target):
                    raise AssertionError("The actual filter Undo could not be activated")
                return identity, transient
        ctx.sleep(0.25)
    raise AssertionError("Did not recover the same one-page synthetic Review state: " + expected)


def effective_dpi(message):
    override = re.search(r"Override density:\s*(\d+)", message)
    exact = override or re.search(r"Physical density:\s*(\d+)", message)
    return int(exact.group(1)) if exact else None


def run(ctx):
    if (os.environ.get("GITHUB_ACTIONS") != "true" or os.environ.get("LEG") != "light" or
            os.environ.get("ATLAS_JOURNEYS") != "scan_review" or
            ctx.adb("shell", "getprop", "ro.kernel.qemu", check=True).strip() != "1" or
            ctx.adb("shell", "getprop", "ro.build.version.sdk", check=True).strip() != "35" or
            effective_dpi(ctx.adb("shell", "wm", "density", check=True)) != 420):
        raise AssertionError("Synthetic hosted API35 Pixel 6 only")
    expect = os.environ["MUSE_FILTER_APK_SHA256"]
    with Path(ctx.apk_path).open("rb") as input_apk:
        if hashlib.file_digest(input_apk, "sha256").hexdigest() != expect:
            raise AssertionError("Unpinned APK")
    out = Path(os.environ["OUT"])
    initial = status(ctx, "Not saved yet")

    def start():
        hit(ctx, desc="Filter")
        if ctx.wait_for(rid="swSheetTitle", text="Page 1 filter", timeout=8) is None:
            raise AssertionError("The real Filter control did not open its editor")
        root = ctx.hierarchy(force=True)
        if not ctx.tap_node(root, grey_preset(root)):
            raise AssertionError("The visible Grey preset did not receive its tap")
        if ctx.wait_for(rid="museFilterProofImage", desc="Preview: Grey", timeout=15) is None:
            raise AssertionError("The actual Grey view did not load")

    def modal(name, note, shown):
        if ctx.wait_for(rid="museFilterProofImage", desc=f"Preview: {shown}", timeout=15) is None:
            raise AssertionError(f"The actual {shown} preview did not load")
        rec = capture(ctx, name, note)
        crop = sheet_frame(ET.parse(record_path(out, rec, "xml")).getroot(), shown)
        return crop, samples(record_path(out, rec, "png"), crop)

    start()
    grey_box, gp = modal("grey-preview-not-applied", "Real Grey preview before a commit", "Grey")
    if any(max(p)-min(p) > 3 for p in gp) or not any(20 < max(pixel) < 230 for pixel in gp):
        raise AssertionError("Grey preview has wrong pixels or empty content")
    hit(ctx, rid="museFilterProofCompare", text="Show original")
    source_box, op = modal("original-same-frame", "Original fictional color photo; Apply disabled", "Original")
    if source_box != grey_box or coloured(op) < 18:
        raise AssertionError("Original lost the same paper framing or its real colored pixels")
    hit(ctx, rid="museFilterProofCompare", text="Show filter")
    returned_box, rp = modal("grey-restored-same-frame", "Same sampled Grey preview after comparison", "Grey")
    if returned_box != grey_box or rp != gp:
        raise AssertionError("Comparison changed selected paper framing or Grey sample pixels")

    hit(ctx, rid="swSheetSecondary", text="Cancel")
    if status(ctx, "Not saved yet") != initial:
        raise AssertionError("Cancel changed displayed document identity or layout")
    capture(ctx, "cancel-returned-unsaved", "Cancel returned to the same unsaved fictional photo")
    start()
    before_apply = sheet_frame(ctx.hierarchy(force=True), "Grey")
    if before_apply != grey_box:
        raise AssertionError("Reopening the filter changed paper framing")
    hit(ctx, rid="swSheetPrimary", text="Apply filter")
    identity, edited_status = status(ctx, "Edited", undo=True)
    if identity != initial or status(ctx, "Not saved yet") != initial:
        raise AssertionError("Apply or Undo changed the corresponding review identity")
    capture(ctx, "undo-restored-unsaved", "Undo restored the original unsaved review")
    (out / "filter-native-observation.json").write_text(json.dumps({
        "apk_sha256": expect, "compare_pixels_sampled": len(op),
        "original_coloured_samples": coloured(op), "grey_coloured_samples": coloured(gp),
        "same_frame": True, "cancel_same_review": True, "apply_then_undo": True,
        "edited_status_before_undo": edited_status, "merge_evidence": False,
    }, indent=2) + "\n", encoding="utf-8")
    return "native original/grey/same grey pixels, real Cancel, Apply and Undo"
