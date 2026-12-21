"""Targeted exact synthetic UI evidence for staged Edit filters and Form photo."""
import hashlib
import json
import math
import os
from pathlib import Path
import re
import xml.etree.ElementTree as ET

from uitool import _png_pixels
from journeys import w5b_results as standard_photo

LEGS = ("light", "small24")
NEEDS_FIXTURE = False  # Atlas seeds its stock synthetic JPEG/PNG set; no PDF import.
REQUIRED = []  # Required supplemental steps below; do not claim official Atlas states.
PRODUCT = "08f912d62dd636372b34dd8bbb74676542ff4599"
APP = "com.scanwhirl.app.test"
SLUG = "muse_feature_actions"
PHOTO_NAME = "atlas-photo-1 photo.jpg"
PROFILES = {"light": (35, 1080, 2400, 420), "small24": (24, 640, 1136, 320)}


def need(condition, message):
    if not condition:
        raise AssertionError(message)


def select(items, label, optional=False):
    found = list(items)
    if optional and not found:
        return None
    need(len(found) == 1, f"Expected one {label}, found {len(found)}")
    return found[0]


def own(n):
    return n.get("package") == APP


def nodes(scope, rid=None, text=None, desc=None):
    return (n for n in scope.iter("node") if own(n) and
            (rid is None or n.get("resource-id") == f"{APP}:id/{rid}") and
            (text is None or n.get("text") == text) and
            (desc is None or n.get("content-desc") == desc))


def item(scope, rid, optional=False):
    return select(nodes(scope, rid=rid), rid, optional)


def box(n):
    vals = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds", ""))
    need(vals is not None, "Missing native logical bounds")
    x, y, x2, y2 = map(int, vals.groups())
    need(x < x2 and y < y2, "Empty or clipped native bounds")
    return x, y, x2, y2


def inside(outer, inner):
    return (outer[0] <= inner[0] < inner[2] <= outer[2] and
            outer[1] <= inner[1] < inner[3] <= outer[3])


def available(n):
    return n.get("enabled") == n.get("clickable") == "true"


def known_control(n, dpi, dp=48):
    x, y, x2, y2 = box(n)
    need(available(n) and min(x2 - x, y2 - y) >= math.ceil(dp * dpi / 160),
         f"Clipped/disabled control expected at least {dp}dp")
    return n


def tap(ctx, root, n, dpi, dp=48):
    need(ctx.tap_node(root, known_control(n, dpi, dp)), "Actual named app button did not get the tap")


def wait(ctx, check, tries=12):
    error = None
    for _ in range(tries):
        try:
            root = ctx.hierarchy(force=True)
            need(root is not None, "No fresh native hierarchy")
            return root, check(root)
        except AssertionError as exc:
            error = exc
            ctx.sleep(0.25)
    raise AssertionError("Expected native state did not settle") from error


def wm(raw, field, pattern):
    matches = re.findall(rf"(?m)^(Physical|Override) {field}:[ \t]*({pattern})[ \t]*\r?$", raw)
    mentioned = re.findall(rf"(?m)^(?:Physical|Override) {field}:", raw)
    physical = [v for kind, v in matches if kind == "Physical"]
    override = [v for kind, v in matches if kind == "Override"]
    need(len(physical) == 1 and len(override) <= 1 and len(matches) == len(mentioned),
         "Unknown effective WM " + field)
    return override[0] if override else physical[0]


def guard(ctx):
    leg = os.environ.get("LEG")
    need(os.environ.get("GITHUB_ACTIONS") == "true" and
         os.environ.get("GITHUB_REPOSITORY") == "cybium/ScanWhirl" and
         os.environ.get("ATLAS_JOURNEYS") == SLUG and leg in PROFILES and
         os.environ.get("MUSE_FEATURE_PRODUCT_SHA") == PRODUCT and
         re.fullmatch(r"emulator-\d+", os.environ.get("ANDROID_SERIAL", "")),
         "Only a pinned synthetic GitHub test emulator and exact supplemental journey")
    exact_hash = os.environ.get("MUSE_FEATURE_APK_SHA256", "")
    need(re.fullmatch("[0-9a-f]{64}", exact_hash), "Exact official APK pin required")
    with Path(ctx.apk_path).open("rb") as f:
        need(hashlib.file_digest(f, "sha256").hexdigest() == exact_hash, "Unexpected Android APK bytes")
    sdk, width, height, density = PROFILES[leg]
    actual_sdk = ctx.adb("shell", "getprop", "ro.build.version.sdk", check=True).strip()
    actual_wm = wm(ctx.adb("shell", "wm", "size", check=True), "size", r"\d+x\d+")
    actual_dpi = wm(ctx.adb("shell", "wm", "density", check=True), "density", r"\d+")
    need(ctx.adb("shell", "getprop", "ro.kernel.qemu", check=True).strip() == "1" and
         actual_sdk == str(sdk) and actual_wm == f"{width}x{height}" and actual_dpi == str(density),
         f"Wrong exact synthetic emulator: api={actual_sdk} {actual_wm} {actual_dpi}dpi")
    return leg, exact_hash


def capture(ctx, out, leg, activity, slug, evidence):
    rec = ctx.capture(SLUG, slug, ["Synthetic native evidence", slug])
    _, width, height, _ = PROFILES[leg]
    need(rec.get("capture_status") == "ok" and rec.get("secure") is False and
         activity in rec.get("window", "") and rec.get("screen_size") == [width, height],
         f"No positive unmodified native capture of {activity}: {slug}")
    files = {}
    for ext in ("png", "xml"):
        name = rec[ext]
        need(Path(name).name == name and name.endswith("." + ext), "Unexpected capture path")
        path = out / name
        need(path.is_file() and not path.is_symlink(), "Missing exact capture file")
        files[ext] = path
        evidence[name] = hashlib.sha256(path.read_bytes()).hexdigest()
    tree = ET.parse(files["xml"]).getroot()
    need(tree.get("rotation") == "0", "Not a settled portrait frame")
    return tree, files["png"]


def fit(region, aspect):
    x, y, x2, y2 = region
    w, h = x2 - x, y2 - y
    if w / h > aspect:
        mid = (x + x2) / 2
        return mid - h*aspect/2, y, mid + h*aspect/2, y2
    mid = (y + y2) / 2
    return x, mid - w/aspect/2, x2, mid + w/aspect/2


def load_png(path, leg):
    w, h, rows, channels = _png_pixels(path)
    logical = PROFILES[leg][1:3]
    if (w, h) == logical:
        mapping = (1., 0., 0.)
    else:
        # Stock Nexus 4 screenshot is the physical surface; the overridden
        # 640x1136 Android hierarchy is centered at one aspect-preserving scale.
        need(leg == "small24" and (w, h) == (768, 1280), "Unknown raw-to-logical geometry")
        scale = min(w/logical[0], h/logical[1])
        mapping = (scale, (w - logical[0]*scale)/2, (h - logical[1]*scale)/2)
    need(channels in (3, 4), "Unexpected PNG channel count")
    return w, h, rows, channels, mapping


def map_box(region, raster):
    s, dx, dy = raster[4]
    x, y, x2, y2 = region
    return x*s+dx, y*s+dy, x2*s+dx, y2*s+dy


def rgb(raster, x, y):
    width, height, rows, channels, _ = raster
    px, py = int(x), int(y)
    need(0 <= px < width and 0 <= py < height, "Color sampling escaped original raster")
    return tuple(rows[py][px*channels:px*channels+3])


def pixels(raster, region):
    x, y, x2, y2 = map_box(region, raster)
    return [rgb(raster, x + (x2-x)*i/10, y + (y2-y)*j/10)
            for j in range(3, 8) for i in range(3, 8)]


def cool(c):
    r, g, b = c
    return r + 20 < g and g + 20 < b


def warm(c):
    r, g, b = c
    return r > g + 45 and g > b + 12


def family(colours):
    for label, test in (("stock-blue", cool), ("stock-rust", warm)):
        if sum(map(test, colours)) >= 18:
            return label
    raise AssertionError("Not a positively resolved stock Atlas photo")


def grey(colours):
    return all(max(c) - min(c) <= 3 for c in colours) and any(20 < max(c) < 230 for c in colours)


def review_frame(root, page, status):
    need(item(root, "swSheetRoot", optional=True) is None, "Expected Review without a modal")
    item(root, "saveDock")
    score = item(root, "reviewStatus").get("text", "")
    title = item(root, "titleInput").get("text", "")
    save, focus = item(root, "btnSavePdf"), item(root, "focusImage")
    need(score.startswith(f"Page {page} of 2 · ") and score.endswith(status) and
         focus.get("content-desc", "").startswith(f"Page {page} of 2.") and
         bool(title.strip()) and save.get("text") == "Save 2 pages",
         "Expected an exact owned unsaved two-page Review and selected page")
    known_control(save, 420, 56)  # Reachable, never pressed.
    return title, box(focus), box(save)


def editor_frame(root):
    need(item(root, "swSheetRoot", optional=True) is None, "Edit should be the active window")
    dock = item(root, "pageDock")
    image = item(root, "pageImage")
    need(image.get("content-desc") == "Page 2 of 2", "Edit opened the wrong staged page")
    action = select((n for n in nodes(dock, desc="Filter") if available(n)), "visible Edit Filter")
    close = known_control(item(root, "btnClose"), 420)
    return image, action, close


def selection(root):
    choices = item(root, "museFilterProofChoices")
    return select((n for n in nodes(choices, text="Grey")
                   if n.get("class") == "android.widget.RadioButton" and n.get("checkable") == "true"),
                  "Grey preset radio")


def comparison_frame(root, shown):
    need(item(root, "swSheetTitle").get("text") == "Page 2 filter",
         "This is not the filter for the second staged page")
    image = item(root, "museFilterProofImage")
    primary, secondary = item(root, "swSheetPrimary"), item(root, "swSheetSecondary")
    compare = item(root, "museFilterProofCompare")
    need(image.get("content-desc") == "Preview: "+shown and
         selection(root).get("checked") == "true" and primary.get("text") == "Apply filter" and
         compare.get("text") == ("Show original" if shown == "Grey" else "Show filter") and
         secondary.get("text") == "Cancel" and
         primary.get("enabled") == ("true" if shown == "Grey" else "false"),
         "Unexpected real staged filter or Apply state")
    known_control(compare, 420)
    known_control(secondary, 420)
    known_control(selection(root), 420)
    b = box(primary)
    need(min(b[2]-b[0], b[3]-b[1]) >= 147, "Apply has less than 56dp")
    if shown == "Grey":
        known_control(primary, 420, 56)
    return box(image), compare, primary


def staged_filter(ctx, out, evidence):
    need(ctx.launch() and ctx.open_create_sheet(), "Could not reach stock Create")
    need(ctx.tap(rid="swCreatePhotos", timeout=8) and ctx.wait_for_picker() is not None,
         "Actual Create Photos picker unavailable")
    need(ctx.select_picker_photos(2) == 2, "Neither single-page fallback nor a stale tap is evidence")
    if not ctx.wait_activity("ScanReviewActivity", timeout=3):
        need(ctx.wait_for_picker(timeout=3) is not None, "Picker left without staged Review")
        ctx.confirm_picker()
    need(ctx.wait_activity("ScanReviewActivity", timeout=30), "Scan Review not reached")
    wait(ctx, lambda r: review_frame(r, 1, "Not saved yet"))
    root, png = capture(ctx, out, "light", "ScanReviewActivity", "edit-review-source-one", evidence)
    name, frame, save = review_frame(root, 1, "Not saved yet")
    first = family(pixels(load_png(png, "light"), fit(frame, 4/3)))
    tap(ctx, root, item(root, "btnNextPage"), 420, 48)
    wait(ctx, lambda r: review_frame(r, 2, "Not saved yet"))
    root, png = capture(ctx, out, "light", "ScanReviewActivity", "edit-review-source-two", evidence)
    identity = review_frame(root, 2, "Not saved yet")
    stage = family(pixels(load_png(png, "light"), fit(identity[1], 4/3)))
    need(first != stage and identity[0] == name and identity[2] == save,
         "Two distinct stock photographed fixtures were not positively distinguished")
    tap(ctx, root, item(root, "focusImage"), 420)
    need(ctx.wait_activity("PageViewerActivity", timeout=20), "Staged Edit did not open")
    wait(ctx, editor_frame)
    root, png = capture(ctx, out, "light", "PageViewerActivity", "edit-page-two-before-filter", evidence)
    image, action, _ = editor_frame(root)
    need(family(pixels(load_png(png, "light"), fit(box(image), 4/3))) == stage, "Edit showed another source")
    tap(ctx, root, action, 420)

    def open_title(r):
        need(item(r, "swSheetTitle").get("text") == "Page 2 filter", "Wrong staged modal")
        return selection(r)
    root, preset = wait(ctx, open_title)
    tap(ctx, root, preset, 420)

    def mode(shown, slug):
        wait(ctx, lambda r: comparison_frame(r, shown))
        modal, picture = capture(ctx, out, "light", "PageViewerActivity", slug, evidence)
        frame, compare, apply = comparison_frame(modal, shown)
        return modal, frame, pixels(load_png(picture, "light"), fit(frame, 4/3)), compare, apply

    root, grey_frame, g, compare, _ = mode("Grey", "edit-preview-page-two-grey")
    need(grey(g), "Grey preview pixels were not actual midtone greys")
    tap(ctx, root, compare, 420)
    root, raw_frame, src, compare, _ = mode("Original", "edit-original-page-two-same-frame")
    need(grey_frame == raw_frame and family(src) == stage, "Comparison did not show the same real source")
    tap(ctx, root, compare, 420)
    root, frame, back_grey, _, apply = mode("Grey", "edit-grey-page-two-restored")
    need(frame == grey_frame and back_grey == g, "Same sampled Grey pixels did not return")
    tap(ctx, root, apply, 420, 56)
    root, (_, _, close) = wait(ctx, editor_frame)
    tap(ctx, root, close, 420)
    need(ctx.wait_activity("ScanReviewActivity", timeout=15), "Same staged Review did not return")
    wait(ctx, lambda r: review_frame(r, 2, "Edited · not saved"))
    root, image = capture(ctx, out, "light", "ScanReviewActivity", "edit-applied-page-two-unsaved", evidence)
    after = review_frame(root, 2, "Edited · not saved")
    applied = pixels(load_png(image, "light"), fit(after[1], 4/3))
    need(after == identity and grey(applied), "Apply did not show the same staged paper filtered and unsaved")
    return {"page_number": 2, "page_count": 2, "same_dominant_fixture": stage,
            "other_staged_fixture": first, "each_comparison_sample_count": 25,
            "grey_sample_equality_after_original": True, "same_page_edited_not_saved": True,
            "save_never_clicked": True}


def form_frame(root, hide_modal=True):
    if hide_modal:
        need(item(root, "swSheetRoot", optional=True) is None, "Preview should be closed")
    name, share, view = [item(root, rid) for rid in ("toolResultName", "toolResultShare", "rsVisualHost")]
    exact = ["Not saved yet", PHOTO_NAME]
    need((name.get("text") or "").strip().splitlines() == exact and
         item(root, "rsTitle").get("text") == "Form photo" and share.get("text") == "Share" and
         view.get("content-desc") == "View photo",
         "Wrong Form photo fixture, unsaved receipt, or opening control")
    known_control(share, 320, 56)
    known_control(view, 320)
    vb, sb, nb = box(view), box(share), box(name)
    need(vb[3] <= sb[1] and nb[3] <= sb[1], "Preview, receipt or Share is not above the pinned dock")
    stage = item(view, "toolResultPreviewHost", optional=True)
    if stage is not None:
        stage_box = box(stage)
        stage_basis = "real visible image-host bounds"
    else:
        # The image is decorative in accessibility, as designed. Corroborate
        # its fixed bottom-aligned 66dp stage from actual raw raster edges below.
        stage_box = (vb[0], vb[3] - 132, vb[2], vb[3])
        stage_basis = "real action bounds and exact 66dp compiled bottom-stage geometry"
    need(inside(vb, stage_box) and stage_box[3]-stage_box[1] >= 132, "First viewport clips the 66dp image stage")
    return tuple(exact), nb, sb, vb, stage_box, stage_basis


def photo_measure(raster, stage, min_dp):
    # The result is the known 200x230 portrait JPEG with stock blue content.
    predicted = fit(stage, 200/230)
    raw = map_box(predicted, raster)
    x, y, x2, y2 = raw
    xs = [x + (x2-x) * i / 10 for i in range(3, 8)]
    signature = pixels(raster, predicted)
    need(sum(map(cool, signature)) >= 13, "JPEG's distinctive fictional blue pixels are absent")

    def paper(c):
        return cool(c) or (min(c) >= 168 and max(c) - min(c) <= 16)
    # The majority across central columns must be recognizable image/paper,
    # not an isolated bright glyph, action bounds or the dark preview surface.
    # A JPEG edge between white paper and the blue photo can briefly satisfy
    # neither predicate. Bridge only tiny interior transition gaps, never fall
    # through outside the measured extent, and require at least 96% painted rows.
    painted = [row for row in range(math.ceil(y), math.floor(y2))
               if sum(paper(rgb(raster, col, row)) for col in xs) >= 4]
    need(painted, "No solid colored photo/paper band")
    max_gap = min(5, max(2, round((y2-y) * 0.025)))
    runs = [[painted[0]]]
    for row in painted[1:]:
        if row-runs[-1][-1]-1 <= max_gap:
            runs[-1].append(row)
        else:
            runs.append([row])
    longest = max((a[-1]-a[0]+1 for a in runs if len(a) / (a[-1]-a[0]+1) >= 0.96), default=0)
    rendered_dp = longest / (2 * raster[4][0])
    need(rendered_dp >= min_dp, f"Actual contiguous painted photo is {rendered_dp:.1f}dp, below {min_dp}dp")
    return round(rendered_dp, 2), signature


def expanded(root):
    need(item(root, "swSheetTitle").get("text") == "View photo", "Wrong actual preview sheet")
    sheet = item(root, "swSheetRoot")
    image = select((n for n in nodes(sheet, desc="Result preview") if
                    n.get("class") == "android.widget.ImageView"), "real expanded image")
    close = known_control(item(sheet, "swSheetSecondary"), 320)
    need(close.get("text") == "Cancel" and inside(box(sheet), box(image)), "Overlay is clipped or cannot close")
    return box(image), close


def form_photo(ctx, out, evidence):
    need(ctx.launch(), "Owned Tools shell did not open")
    opened, detail = ctx.open_tool_tile("form_ready", "Form photo")
    need(opened and ctx.wait_activity("FormReadyActivity", timeout=15), "Real Form photo route missing")
    need(standard_photo._open_photo_picker(ctx, True) and standard_photo._pick_photo(ctx, True),
         "Stock exact atlas-photo-1 fixture was not picked")
    need(ctx.tap(rid="formReadyApply", timeout=15) and ctx.wait_activity("ToolResultActivity", timeout=90),
         "Make photo did not produce the real result")
    wait(ctx, form_frame)
    root, first_png = capture(ctx, out, "small24", "ToolResultActivity",
                              "form-photo-first-viewport-no-scroll", evidence)
    receipt = form_frame(root)
    first_reader = load_png(first_png, "small24")
    inline, fingerprint = photo_measure(first_reader, receipt[4], 64)
    tap(ctx, root, item(root, "rsVisualHost"), 320)
    wait(ctx, expanded)
    root, png = capture(ctx, out, "small24", "ToolResultActivity", "form-photo-output-opened", evidence)
    modal_frame, close = expanded(root)
    opened_reader = load_png(png, "small24")
    need(opened_reader[:2] == first_reader[:2] and opened_reader[4] == first_reader[4], "Changed native raster projection")
    large, sheet_sig = photo_measure(opened_reader, modal_frame, 160)
    matches = sum(max(abs(a-b) for a, b in zip(x, y)) <= 24 for x, y in zip(fingerprint, sheet_sig))
    need(large > 2*inline and matches >= 18, "Bigger preview does not match the actual inline output")
    tap(ctx, root, close, 320)
    wait(ctx, form_frame)
    root, png = capture(ctx, out, "small24", "ToolResultActivity", "form-photo-same-unsaved-receipt", evidence)
    returned = form_frame(root)
    returned_dp, returned_sig = photo_measure(load_png(png, "small24"), returned[4], 64)
    need(returned == receipt and returned_sig == fingerprint and returned_dp == inline,
         "Closing preview changed name, unsaved status, pinned action or actual output pixels")
    return {"source_receipt": list(receipt[0]), "inline_painted_dp": inline,
            "expanded_painted_dp": large, "matched_output_samples": matches,
            "stage_geometry_basis": receipt[5], "no_form_result_scroll_before_first_capture": True,
            "inline_logical_bounds_px": list(receipt[4]), "expanded_logical_bounds_px": list(modal_frame),
            "png_size_px": list(first_reader[:2]), "logical_to_png_scale_dx_dy": list(first_reader[4]),
            "pinned_share_unchanged_not_tapped": True, "save_never_clicked": True}


def walk(ctx):
    def verify():
        leg, apk = guard(ctx)
        out = Path(os.environ["OUT"])
        evidence = {}
        observations = (staged_filter if leg == "light" else form_photo)(ctx, out, evidence)
        result = {"product_sha": PRODUCT, "apk_sha256": apk, "leg": leg,
                  "synthetic_only": True, "merge_evidence": False,
                  "capture_sha256": evidence, "observations": observations}
        (out / (SLUG + "-" + leg + ".json")).write_text(
            json.dumps(result, indent=2) + "\n", encoding="utf-8")
        return "Native targeted capture + genuine action evidence; no Save or Share"
    ctx.step(SLUG, "critical-product-action", ["Synthetic native evidence"], verify, required=True)
