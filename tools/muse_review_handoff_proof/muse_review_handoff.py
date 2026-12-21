"""Disposable native evidence, not a stock Atlas journey or grading input."""
import hashlib
import json
import math
import os
from pathlib import Path
import re
import statistics
import tempfile
import time
import xml.etree.ElementTree as ET

from uitool import _png_pixels

LEGS = ("light",)
NEEDS_FIXTURE = False  # Atlas seeds its stock synthetic JPEG/PNG set; no PDF import.
REQUIRED = []  # Required supplemental steps below; do not claim official Atlas states.
PRODUCT = "c1cd92373b7e4a5a7382d7ca38aa68998e206314"
APK_SHA = "4d506b0da21d1ea061e37a1bc08aa9c81bb657ac156ea2b1ea380550ad797379"
APP = "com.scanwhirl.app.test"
SLUG = "muse_review_handoff"
PROFILES = {"light": (35, 1080, 2400, 420)}
DPI = 420
PX_PER_DP = DPI / 160
DIRECT = ("Crop", "Rotate", "Filter", "Add page")
STUDY_STATUS_INFIX = " \u00b7 Study \u00b7 "
BASE_PAPER = (42, 850, 1038, 1597)
BASE_SAVE = (42, 2169, 1038, 2316)
BASE_DELETE_CLIPPED_WIDTH = 95
ACTIVITIES = {
    "ScanReviewActivity": "com.scanwhirl.app.ui.ScanReviewActivity",
    "PageViewerActivity": "com.scanwhirl.app.ui.PageViewerActivity",
    "DocumentViewerActivity": "com.scanwhirl.app.ui.DocumentViewerActivity",
    "PdfViewerActivity": "com.scanwhirl.app.ui.PdfViewerActivity",
    "ShellActivityCyan": "com.scanwhirl.app.ui.shell.ShellActivityCyan",
}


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
    need(own(n) and available(n) and min(x2 - x, y2 - y) >= math.ceil(dp * dpi / 160),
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
    need(re.fullmatch("[0-9a-f]{40}", PRODUCT) and re.fullmatch("[0-9a-f]{64}", APK_SHA),
         "Draft only: require reviewed exact product and stock APK pins")
    need(os.environ.get("GITHUB_ACTIONS") == "true" and
         os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted" and
         os.environ.get("GITHUB_REPOSITORY") == "cybium/ScanWhirl" and
         os.environ.get("ATLAS_JOURNEYS") == SLUG and leg in PROFILES and
         os.environ.get("MUSE_FEATURE_PRODUCT_SHA") == PRODUCT and
         re.fullmatch(r"emulator-\d+", os.environ.get("ANDROID_SERIAL", "")),
         "Only a pinned synthetic GitHub test emulator and exact supplemental journey")
    exact_hash = os.environ.get("MUSE_FEATURE_APK_SHA256", "")
    need(exact_hash == APK_SHA, "Exact official APK pin required")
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


def owning_activity(window, activity):
    return re.search(r"(?:^|\s)" + re.escape(APP + "/" + ACTIVITIES[activity]) + r"(?:\s|$)",
                     window) is not None


def capture(ctx, out, leg, activity, slug, evidence, image_bytes=None):
    rec = ctx.capture(SLUG, slug, ["Synthetic native evidence", slug], image_bytes=image_bytes)
    _, width, height, _ = PROFILES[leg]
    need(rec.get("capture_status") == "ok" and rec.get("secure") is False and
         owning_activity(rec.get("window", ""), activity) and rec.get("screen_size") == [width, height],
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
    need(tree.get("rotation") == "0" and any(own(n) for n in tree.iter("node")),
         "Not a settled portrait app frame")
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
    need((w, h) == logical, "Do not normalize a different device's raster to this profile")
    mapping = (1., 0., 0.)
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
    known_control(save, DPI, 56)  # The caller owns the single final Save tap.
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



def markers():
    """Interior centers of actual 40px cells in the 640x480 stock fixture."""
    return [(x, y) for y in range(3, 9) for x in range(5, 11)]


def marker_pixels(raster, region):
    x, y, xx, yy = map_box(region, raster)
    return [rgb(raster, x+(xx-x)*(u+.5)/16, y+(yy-y)*(v+.5)/12)
            for u, v in markers()]


def marker_contrast(colors):
    groups = [[c[0] for (u, v), c in zip(markers(), colors) if (u+v)%2 == p]
              for p in (0, 1)]
    return statistics.median(groups[0]) - statistics.median(groups[1])


def marker_bands(colors, minimum):
    return marker_contrast(colors) >= minimum


def grey_marker_bands(colors, reference=None):
    # The two colored papers both have a positive red-band difference. Grey
    # conversion can give either polarity; pixels and parity must still survive.
    contrast = marker_contrast(colors)
    return abs(contrast) >= 5 and (reference is None or contrast * marker_contrast(reference) > 0)


def marker_agreement(before, after):
    return sum(max(abs(a-b) for a,b in zip(s,t)) <= 20 for s,t in zip(before, after))


def contained_control(host, n, dp=48):
    known_control(n, DPI, dp)
    need(inside(box(host), box(n)), "Named action is outside the intended active viewport")
    return n


def empty_library(root):
    item(root, "swNavLibrary")
    known_control(item(root, "swEmptyScan"), DPI)
    need(not list(nodes(root, rid="swDocName")), "The synthetic test Library must start empty")


def review_layout(root):
    panel, stage, image, rail, navigation, dock, save = (
        item(root, rid) for rid in ("focusPanel", "focusStage", "focusImage", "focusTools",
                                   "museReviewPageNavigation", "saveDock", "btnSavePdf"))
    fitted = fit(box(image), 4/3)
    need(inside(box(panel), box(stage)) and inside(box(stage), box(image)) and
         box(stage)[1] == box(panel)[1] and box(stage)[3] <= box(navigation)[1] and
         fitted[2]-fitted[0] >= BASE_PAPER[2]-BASE_PAPER[0]-1 and
         BASE_PAPER[1]-fitted[1] >= 48*PX_PER_DP and box(panel)[3] <= box(dock)[1],
         "First modern Review does not bring the full-size paper forward by at least 48dp")
    content = item(rail, "swStripContent")
    actions = list(nodes(content, rid="swStripCell"))
    need([n.get("content-desc") for n in actions] == list(DIRECT),
         "Need exactly four visible direct actions, with no clipped duplicated Retake/Delete")
    for n, label in zip(actions, DIRECT):
        contained_control(panel, n, 64)
        x, _, xx, _ = box(n)
        need(xx-x >= round(72*PX_PER_DP), "Not a whole 72dp stock control cell")
        label_view = item(n, "swStripLabel")
        need(label_view.get("text") == label and inside(box(n), box(label_view)),
             "Direct text is not contained within its action")
    contained_control(panel, item(root, "museReviewMore"))
    category = item(panel, "categoryBlock", optional=True)
    if category is not None:
        need(box(category)[1] >= box(rail)[3], "Optional sorting still precedes paper or tools")
    contained_control(dock, save, 56)
    need(box(save) == BASE_SAVE, "The pinned Save target moved on the matched native profile")
    return {
        "paper_painted_bounds_fit": list(fitted),
        "paper_top_advance_dp": round((BASE_PAPER[1]-fitted[1])/PX_PER_DP, 2),
        "paper_width_delta_dp": round((fitted[2]-fitted[0]-BASE_PAPER[2]+BASE_PAPER[0])/PX_PER_DP, 2),
        "direct_labels": list(DIRECT),
        "old_visible_delete_width_dp": round(BASE_DELETE_CLIPPED_WIDTH/PX_PER_DP, 2),
        "pinned_save_unchanged": True,
    }


def review_more(root):
    sheet = item(root, "swSheetRoot")
    need(item(sheet, "swSheetTitle").get("text") == "More tools", "Wrong Review tool sheet")
    commands = item(sheet, "swSheetCommands")
    rows = list(nodes(commands, rid="swSheetCommandRow"))
    labels = [item(n, "swSheetCommandLabel").get("text") for n in rows]
    need(labels == ["Retake", "Delete"], "More must contain exactly Retake then Delete, not duplicated direct tools")
    for row in rows:
        contained_control(commands, row)
    cancel = contained_control(sheet, item(sheet, "swSheetSecondary"))
    need(cancel.get("text") == "Cancel", "The More sheet has no real Cancel")
    return rows[0]


def retake_confirmation(root):
    sheet = item(root, "swSheetRoot")
    need(item(sheet, "swSheetTitle").get("text") == "Retake this page?" and
         item(sheet, "swSheetMessage").get("text") ==
         "A new photo replaces page 2. The current page is kept if you cancel.",
         "Retake confirmation is not bound to selected page 2")
    primary = contained_control(sheet, item(sheet, "swSheetPrimary"), 56)
    cancel = contained_control(sheet, item(sheet, "swSheetSecondary"))
    need(primary.get("text") == "Retake page" and cancel.get("text") == "Cancel",
         "Retake confirmation is missing its real choices")
    return cancel


def open_and_cancel_retake(ctx, out, root, identity, before, evidence):
    control = item(root, "museReviewMore")
    need(control.get("content-desc") == "More tools", "Expected the exact Review More entry")
    tap(ctx, root, control, DPI)
    wait(ctx, review_more)
    r, _ = capture(ctx, out, "light", "ScanReviewActivity", "review-more-two-choices", evidence)
    tap(ctx, r, review_more(r), DPI)
    wait(ctx, retake_confirmation)
    r, _ = capture(ctx, out, "light", "ScanReviewActivity", "review-page-two-retake-confirmation", evidence)
    tap(ctx, r, retake_confirmation(r), DPI)
    wait(ctx, lambda r: review_frame(r, 2, "Not saved yet"))
    returned, png = capture(ctx, out, "light", "ScanReviewActivity", "review-retake-cancelled", evidence)
    got = review_frame(returned, 2, "Not saved yet")
    colors = marker_pixels(load_png(png, "light"), fit(got[1], 4/3))
    need(got == identity and colors == before,
         "Cancel did not return to the same real unedited second page")
    return returned


def choose_optional_study(ctx, root, identity):
    top = box(item(root, "focusStage"))[1]
    scrolled = False
    for _ in range(3):
        panel = item(root, "focusPanel")
        cat = item(panel, "categoryRail", optional=True)
        study = select(nodes(cat, text="Study"), "Study chip", True) if cat is not None else None
        if study is not None:
            x, y, xx, yy = box(study)
            if available(study) and inside(box(panel), (x,y,xx,yy)) and xx-x >= math.ceil(48*PX_PER_DP) and yy-y >= math.ceil(48*PX_PER_DP):
                break
        need(ctx.scroll_node(panel), "Optional Study not reachable via the Review panel")
        scrolled = True
        root = ctx.hierarchy(force=True)
        need(root is not None, "No Review hierarchy after scrolling")
    else:
        raise AssertionError("Study never became a full app-owned touch target")
    tap(ctx, root, study, DPI)

    def chosen(r):
        name, _, save = review_frame(r, 2, "Not saved yet")
        need(name == identity[0] and save == identity[2] and
             STUDY_STATUS_INFIX in item(r, "reviewStatus").get("text", ""),
             "Manual optional sorting did not preserve the page/title/pinned Save")
        return box(item(r, "focusStage"))[1]

    root, new_top = wait(ctx, chosen)
    # Choosing a category removes the optional help line. The paper can grow while
    # the original page, first edge and pinned Save remain the same.
    for i in range(4):
        if new_top == top and (not scrolled or i > 0):
            review_layout(root)
            return root
        if i == 3:
            break
        if not ctx.scroll_node(item(root, "focusPanel"), up=True):
            if new_top == top:
                review_layout(root)
                return root
            raise AssertionError("Could not restore the Review paper viewport")
        root, new_top = wait(ctx, chosen)
    raise AssertionError("The selected page did not return to its original first edge")


def saved_workspace(root, title):
    need(item(root, "swSheetRoot", optional=True) is None, "An extra save or confirm sheet is open")
    need(item(root, "docName").get("text") == title and
         re.fullmatch(r"2 pages \u00b7 (?:[1-9][0-9]*|[0-9]+\.[0-9]+) (?:B|KB|MB)",
                      item(root, "pageCount").get("text", "")),
         "The saved workspace must name exactly the fresh two-page document and positive size")
    item(root, "pageList")
    known_control(item(root, "ux130_l4_select_pages"), DPI)
    dock = item(root, "bottomDock")
    known_control(select(nodes(dock, desc="Share"), "saved Share"), DPI)
    view = known_control(item(root, "museViewSavedPdf"), DPI)
    need(view.get("text") == "View PDF" and view.get("class") == "android.widget.Button" and
         box(view)[3] <= box(dock)[1], "Missing complete View PDF on the freshly committed workspace")
    return view


def reader_frame(root, title, page, deck=False):
    need(item(root, "swSheetRoot", optional=True) is None and
         item(root, "swHeaderTitle").get("text") == title, "Read the saved scan, not a fallback or stale document")
    indicator = known_control(item(root, "pdfPageIndicator"), DPI)
    need(indicator.get("text") == f"{page} / 2" and indicator.get("content-desc") == "Go to page",
         "Wrong established two-page Reader position")
    pager = item(root, "pdfPager")
    image = select(nodes(pager, rid="pageImage", desc=f"Page {page} of 2. Zoom page."),
                   "actual selected PDF page image")
    need(inside(box(pager), box(image)), "Paper escapes the Reader pager")
    x, y, xx, yy = box(image)
    need(abs((xx-x)/(yy-y)-4/3) < .025 and xx-x>750,
         "Need the actual full landscape fixture painted, not a cropped or placeholder sized page")
    if deck:
        strip, row = item(root, "readerStrip"), item(root, "readerStripPages")
        choices = [contained_control(strip, select(nodes(row, desc=f"{i} / 2"), f"Reader thumbnail {i}"))
                   for i in (1,2)]
        need([c.get("selected") for c in choices] == ["true" if i==page else "false" for i in (1,2)]
             and box(pager)[3] <= box(strip)[1],
             "Reader selection or thumbnail separation from paper is wrong")
    else:
        choices = []
    known_control(item(root, "readerDockPages"), DPI)
    known_control(item(root, "readerDockShare"), DPI)
    return (x, y, xx, yy), choices


def reader_match(colors, before, page):
    if page == 1:
        chroma = {"stock-blue": cool, "stock-rust": warm}[family(before)]
        fidelity = sum(map(chroma, colors)) >= 30 and marker_bands(colors, 25)
    else:
        fidelity = grey(colors) and grey_marker_bands(colors, before)
    return fidelity and marker_agreement(before, colors) >= 32


def rendered_reader(ctx, out, title, page, source, deck, slug, evidence):
    """Wait for genuine matching PDF pixels, not merely an auto-laid-out placeholder."""
    for _ in range(8):
        root, (b, _) = wait(ctx, lambda r: reader_frame(r, title, page, deck))
        need(owning_activity(ctx.current_window(), "PdfViewerActivity"), "Reader not foreground")
        raw = ctx.adb("exec-out", "screencap", "-p", binary=True, check=True)
        with tempfile.TemporaryDirectory(prefix="discard-native-sample-", dir=out) as tmp:
            sample_file = Path(tmp) / "one-native-frame.png"
            sample_file.write_bytes(raw)
            colors = marker_pixels(load_png(sample_file, "light"), b)
        if reader_match(colors, source, page):
            # Pass only the direct previous screencap bytes. Recheck fresh evidence geometry.
            final, png = capture(ctx, out, "light", "PdfViewerActivity", slug, evidence, image_bytes=raw)
            fb, choices = reader_frame(final, title, page, deck)
            need(fb == b and marker_pixels(load_png(png, "light"), fb) == colors,
                 "Reader layout changed between the real frame and its fresh evidence hierarchy")
            return final, choices, marker_agreement(source, colors)
        ctx.sleep(.25)
    raise AssertionError(f"Native Reader did not render the matching fixture pixels for page {page}")


def one_library_record(root, name):
    item(root, "swNavLibrary")
    need(item(root, "swDocCount").get("text") == "1 document", "Expected exactly one Library document, not just a matching row")
    card = select(nodes(item(root, "swDocList"), rid="swDocName"), "only visible Library name")
    need(card.get("text") == name and item(root, "swEmptyScan", True) is None, "The single saved document changed")
    meta = " ".join(item(root, "swDocMeta").get("text", "").split())
    need(meta.startswith("2 pages,"), "The matching Library card does not contain the two saved pages")
    return card


TRACE_NAME = "view-pdf-transition-diagnostic.json"
TRACE_OWNERS = ("DocumentViewerActivity", "PdfViewerActivity")
TRACE_TOASTS = ("PDF updated. Try opening it again.", "Could not open this PDF")
TRACE_SYSTEM_ACTIONS = ("START", "Displayed", "Finishing", "Force finishing")
TRACE_EVENT_TAGS = tuple(
    f"{prefix}_{action}"
    for prefix in ("am", "wm")
    for action in ("create_activity", "resume_activity", "on_resume_called",
                   "pause_activity", "on_paused_called", "finish_activity", "destroy_activity")
)


def trace_owner(line):
    names = [name for name in TRACE_OWNERS if re.search(
        r"(?<![\w.])" + re.escape(APP + "/")
        + re.escape(ACTIVITIES[name]) + r"(?![\w.$/])", line)]
    return names[0] if len(names) == 1 else None


def trace_log(raw, since):
    """Only return finite public categories, never any raw log message, extras or other app."""
    result = []
    for line in raw.splitlines():
        m = re.match(r"^\s*(\d+(?:\.\d+)?)\s+\d+\s+\d+\s+[A-Z]\s+(\w+)\s*:\s*(.*)$", line)
        if not m or float(m[1]) < since:
            continue
        tag, payload = m[2], m[3]
        if tag in TRACE_EVENT_TAGS:
            # The Android on_*_called event uses the fully qualified class without a
            # package prefix on some versions; do not infer package for that form.
            owner = trace_owner(payload)
            if owner is not None:
                result.append({"event": tag, "activity": owner})
        elif tag in ("ActivityTaskManager", "ActivityManager"):
            owner = trace_owner(payload)
            action = next((action for action in TRACE_SYSTEM_ACTIONS
                           if re.match(re.escape(action) + r"\b", payload)), None)
            if action is not None and owner is not None:
                result.append({"event": action, "activity": owner})
        elif tag in ("Toast", "NotificationService") and re.search(
                r"(?<![\w.])" + re.escape(APP) + r"(?![\w.])", payload):
            for message in TRACE_TOASTS:
                if re.search(r"(?<!\w)" + re.escape(message) + r"(?!\w)", payload):
                    result.append({"event": "same-app toast log", "text": message})
    return result[:32]


def trace_query(ctx, *args):
    try:
        return ctx.adb(*args, timeout=5, check=True)
    except Exception:
        return None


def focused_trace_owner(ctx):
    value = trace_query(ctx, "shell", "dumpsys", "window")
    found = (line for line in (value or "").splitlines() if re.match(r"\s*mCurrentFocus=", line))
    return trace_owner(next(found, ""))


def shown_trace_toasts(ctx):
    # Android need not expose brief system-rendered toasts in UIAutomator. Absence here
    # is never used as evidence against the app's stale-revision refusal.
    try:
        root = ctx.hierarchy(force=True)
        if root is not None:
            return [message for message in TRACE_TOASTS if any(nodes(root, text=message))]
    except Exception:
        pass
    return []


def traced_view_pdf_once(ctx, out, name):
    trace = {"status": "diagnostic-only", "verified": False, "merge_evidence": False,
             "product_sha": PRODUCT, "proof_sha": os.environ["GITHUB_SHA"], "apk_sha256": APK_SHA,
             "proof_run": int(os.environ["GITHUB_RUN_ID"]), "leg": os.environ["LEG"],
             "phase": "before dispatch", "dispatch": "not attempted", "button_px": None,
             "before_owner": None, "before_focused": None, "foreground": [],
             "last_owned_activity": None, "first_focused_activity": None, "visible_toasts": [],
             "logcat_available": False, "allowlisted_events": [], "reader_observed": False}
    since = None
    started = None
    try:
        device_clock = trace_query(ctx, "shell", "date", "+%s")
        if device_clock and re.fullmatch(r"[1-9]\d{9}", device_clock):
            since = int(device_clock)
        # Recheck the native hierarchy and both ownership signals before injecting input.
        # The saved proof frame can no longer be assumed current after asynchronous work.
        for attempt in range(4):
            fresh = ctx.hierarchy(force=True)
            need(fresh is not None, "No fresh saved hierarchy immediately before one View PDF tap")
            # A genuine lack of the live saved action is the outcome: never open a
            # substitute or wait for the state to change into another eligible action.
            target = saved_workspace(fresh, name)
            x, y, xx, yy = box(target)
            trace["button_px"] = [x, y, xx, yy]
            trace["before_owner"] = trace_owner(ctx.current_window())
            trace["before_focused"] = focused_trace_owner(ctx)
            if trace["before_owner"] is not None:
                trace["last_owned_activity"] = trace["before_owner"]
            if trace["before_owner"] == trace["before_focused"] == "DocumentViewerActivity":
                break
            if attempt < 3:
                ctx.sleep(.25)
        else:
            raise AssertionError("Owned saved workspace not resumed and focused immediately before View PDF")
        width, height = PROFILES[trace["leg"]][1:3]
        need(inside((0, 0, width, height), (x, y, xx, yy)), "View PDF does not have an onscreen centre")
        started = time.monotonic()
        trace["phase"] = "dispatched"
        trace["dispatch"] = "attempted without confirmed exit"
        output = ctx.adb("shell", "input", "tap", (x+xx)//2, (y+yy)//2, timeout=10, check=True)
        need(output == "", "Unexpected stdout from the one checked input tap")
        trace["dispatch"] = "exit zero"
        # This is the single deterministic input injection. Only the unchanged Reader
        # hierarchy/real-pixel checks downstream can grant a verification pass.
        last = object()
        first_sample = True
        early_toast_sampled = False
        deadline = started + 20
        while True:
            owner = trace_owner(ctx.current_window())
            elapsed = min(120000, max(0, round((time.monotonic() - started)*1000)))
            if owner is not None:
                trace["last_owned_activity"] = owner
            if owner != last and len(trace["foreground"]) < 24:
                trace["foreground"].append({"after_ms": elapsed, "activity": owner})
                last = owner
            if first_sample:
                trace["first_focused_activity"] = focused_trace_owner(ctx)
                first_sample = False
            if owner == "PdfViewerActivity":
                trace["reader_observed"] = True
                trace["phase"] = "reader observed"
                return
            if time.monotonic() >= deadline:
                break
            if not early_toast_sampled and 350 <= elapsed <= 1500 and owner == "DocumentViewerActivity":
                trace["visible_toasts"] = shown_trace_toasts(ctx)
                early_toast_sampled = True
            ctx.sleep(.25)
        trace["phase"] = "reader not observed"
        raise AssertionError("One checked View PDF input tap did not settle in the owned app Reader")
    finally:
        # Do not clear the emulator log buffers or publish raw logcat, focus dumps,
        # task/window tokens, document data, intent extras, or unrelated packages.
        if started is not None:
            buffers = [trace_query(ctx, "logcat", "-d", "-t", "300", "-v", "epoch", "-b", "events",
                                   "-s", *(tag + ":I" for tag in TRACE_EVENT_TAGS)),
                       trace_query(ctx, "logcat", "-d", "-t", "300", "-v", "epoch", "-b", "system", "-b", "main",
                                   "-s", "ActivityTaskManager:I", "ActivityManager:I",
                                   "Toast:I", "NotificationService:I")]
            trace["logcat_available"] = since is not None and any(value is not None for value in buffers)
            if trace["logcat_available"]:
                trace["allowlisted_events"] = trace_log("\n".join(value or "" for value in buffers), since)
            if not trace["reader_observed"]:
                trace["visible_toasts"] = list(dict.fromkeys(trace["visible_toasts"] + shown_trace_toasts(ctx)))
        (out / TRACE_NAME).write_text(json.dumps(trace, indent=2) + "\n", encoding="utf-8")


def save_and_view_once(ctx, out, root, name, first_source, filtered, evidence):
    # Exactly one action dispatch. Never retry Save even when the device is slow.
    tap(ctx, root, item(root, "btnSavePdf"), DPI, 56)
    need(ctx.wait_activity("DocumentViewerActivity", timeout=45), "One Save tap did not open the saved workspace")
    try:
        wait(ctx, lambda r: saved_workspace(r, name))
    except AssertionError:
        # This never becomes a success artifact. Preserve the actual settled
        # workspace if the Save worked but View PDF is absent or unusable.
        capture(ctx, out, "light", "DocumentViewerActivity", "saved-workspace-action-unproven", evidence)
        raise
    r, _ = capture(ctx, out, "light", "DocumentViewerActivity", "saved-workspace-one-real-save", evidence)
    saved_workspace(r, name)
    traced_view_pdf_once(ctx, out, name)
    r, _, match1 = rendered_reader(ctx, out, name, 1, first_source, False, "saved-pdf-page-one", evidence)
    tap(ctx, r, item(r, "readerDockPages"), DPI)
    r, tiles, _ = rendered_reader(ctx, out, name, 1, first_source, True, "saved-pdf-pages-open", evidence)
    tap(ctx, r, tiles[1], DPI)
    r, tiles, match2 = rendered_reader(ctx, out, name, 2, filtered, True, "saved-pdf-page-two-grey", evidence)
    tap(ctx, r, tiles[0], DPI)
    r, _, restore1 = rendered_reader(ctx, out, name, 1, first_source, True, "saved-pdf-page-one-restored", evidence)

    back = item(r, "swHeaderBack")
    need(back.get("content-desc") == "Back", "Reader Back changed")
    tap(ctx, r, back, DPI)
    need(ctx.wait_activity("DocumentViewerActivity", timeout=15), "Back did not return to the same saved workspace")
    r, _ = wait(ctx, lambda r: saved_workspace(r, name))
    back = item(r, "swHeaderBack")
    need(back.get("content-desc") == "Back", "Saved-workspace Back changed")
    tap(ctx, r, back, DPI)
    need(ctx.wait_activity("ShellActivityCyan", timeout=20), "Back did not return to the Library")
    wait(ctx, lambda r: one_library_record(r, name))
    r, _ = capture(ctx, out, "light", "ShellActivityCyan", "library-one-two-page-scan", evidence)
    one_library_record(r, name)
    return {"reader_page_one_original_matches_of_36": match1, "reader_page_two_grey_matches_of_36": match2,
            "reader_page_one_restored_matches_of_36": restore1,
            "reader_title_matches_saved_workspace_and_library": True,
            "reader_page_index_sequence": [1,2,1], "verified_shared_bytes": False}


def walk(ctx):
    def verify():
        leg, apk = guard(ctx)
        out = Path(os.environ["OUT"])
        evidence = {}
        actions = staged_filter(ctx, out, evidence)
        first_xml = select((name for name in evidence if re.fullmatch(r"\d+-edit-review-source-one\.xml", name)),
                           "native first Review viewport")
        review_metrics = review_layout(ET.parse(out / first_xml).getroot())
        result = {"product_sha": PRODUCT, "apk_sha256": apk, "leg": leg,
                  "synthetic_only": True, "merge_evidence": False,
                  "capture_sha256": evidence, "observations": {**review_metrics, **actions}}
        (out / f"{SLUG}-{leg}.json").write_text(json.dumps(result, indent=2)+"\n", encoding="utf-8")
        return "Synthetic Android Review, single Save, committed PDF rendering and Library return; no Share"
    ctx.step(SLUG, "review-handoff-critical-product-actions", ["Synthetic native evidence"], verify, required=True)


def staged_filter(ctx, out, evidence):
    need(ctx.launch(), "Could not reach the stock app Library")
    wait(ctx, empty_library)
    need(ctx.open_create_sheet(), "Could not open stock Create on the proven-empty Library")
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
    need(re.fullmatch(r"Document [1-9][0-9]{0,2}", name), "Expected fresh English stock Review name")
    review_layout(root)
    first_raster = load_png(png, "light")
    first = family(pixels(first_raster, fit(frame, 4/3)))
    first_source = marker_pixels(first_raster, fit(frame, 4/3))
    need(family(first_source) == first and marker_bands(first_source, 25),
         "The first picker source is not the actual stock checkerboard")
    tap(ctx, root, item(root, "btnNextPage"), 420, 48)
    wait(ctx, lambda r: review_frame(r, 2, "Not saved yet"))
    root, png = capture(ctx, out, "light", "ScanReviewActivity", "edit-review-source-two", evidence)
    identity = review_frame(root, 2, "Not saved yet")
    source_raster = load_png(png, "light")
    stage = family(pixels(source_raster, fit(identity[1], 4/3)))
    second_source = marker_pixels(source_raster, fit(identity[1], 4/3))
    need({first, stage} == {"stock-blue", "stock-rust"} and identity[0] == name and identity[2] == save
         and family(second_source) == stage and marker_bands(second_source, 25),
         "The originally presented two distinct sources were not positively distinguished")
    root = open_and_cancel_retake(ctx, out, root, identity, second_source, evidence)
    root = choose_optional_study(ctx, root, identity)
    root, png = capture(ctx, out, "light", "ScanReviewActivity", "review-optional-category-kept-page-two", evidence)
    chosen = review_frame(root, 2, "Not saved yet")
    shown = marker_pixels(load_png(png, "light"), fit(chosen[1], 4/3))
    need(chosen[0] == identity[0] and chosen[2] == identity[2] and
         STUDY_STATUS_INFIX in item(root, "reviewStatus").get("text", "") and
         family(shown) == stage and marker_agreement(second_source, shown) >= 32,
         "The optional category changed the real page, filename or pinned Save")
    identity = chosen
    tap(ctx, root, item(root, "focusImage"), DPI)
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
    need(after == identity and grey(applied) and
         STUDY_STATUS_INFIX in item(root, "reviewStatus").get("text", ""),
         "Apply must return to the same staged page, manual category and unsaved status")
    filtered = marker_pixels(load_png(image, "light"), fit(after[1], 4/3))
    need(grey_marker_bands(filtered), "Grey result didn't preserve real checkerboard texture")
    view_result = save_and_view_once(ctx, out, root, name, first_source, filtered, evidence)
    return {"page_count": 2, "source_families_in_original_order": [first, stage],
            "retake_confirmation_cancelled_for_page": 2, "category": "Study",
            "same_page_edited_not_saved_before_save": True, "grey_preview_restored": True,
            "save_taps": 1, "library_record_delta": 1, "share_taps": 0, **view_result}
