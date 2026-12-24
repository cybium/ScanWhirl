#!/usr/bin/env python3
"""Cloud screen atlas: walk every reachable ScanWhirl screen on ONE CI emulator.

CI-only, emulator-only. No local/physical adb, no Gradle, no app-data injection.
Every tap is derived from a fresh uiautomator dump (stable view ids first), and
every wait is bounded: a dead screen is recorded and the walk continues.

Outputs in OUT (default artifacts/<leg>):
  <NNN>-<slug>.png    screenshot (FLAG_SECURE screens are marked, not failed)
  <NNN>-<slug>.xml    matching uiautomator hierarchy
  report.json         screens, path taken, per-screen flags, totals
  index.html          thumbnail grid grouped by area, with the flags under each
"""
import html
import hashlib
import base64
import importlib.util
import json
import os
import re
import struct
import subprocess
import sys
import time
import traceback
import urllib.request
import zlib
import xml.etree.ElementTree as ET
from pathlib import Path

from make_pdf import build
from uitool import dump_xml, _png_pixels

import uitool

# Every adb call (harness and uiautomator dumps) is counted for the leg report.
_UITOOL_ADB = uitool.adb


def _counted_uitool_adb(*args, **kwargs):
    global ADB_CALLS
    ADB_CALLS += 1
    return _UITOOL_ADB(*args, **kwargs)


uitool.adb = _counted_uitool_adb

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
PKG = "com.scanwhirl.app.test"
SHELL = PKG + "/com.scanwhirl.app.ui.shell.ShellActivityCyan"
LEG = os.environ.get("LEG", "unknown")
API = os.environ.get("API_LEVEL", "unknown")
OUT = Path(os.environ.get("OUT", ROOT / "artifacts" / LEG))
_SERIAL_MATCH = re.fullmatch(r"emulator-\d+", os.environ.get("ANDROID_SERIAL", ""))
SERIAL = _SERIAL_MATCH.group(0) if _SERIAL_MATCH else None
FIXTURE = "atlas-qa-fixture"
FIXTURE_PDF = FIXTURE + ".pdf"
# The 1.3.1 test APK under test. A journey that declares NEEDS_OLD_APK also gets
# the 1.3.0 test APK (same applicationId, same debug key) at OLD_APK so it can
# prove a real downgrade with `adb install -r -d`.
APK = os.environ.get("APK", "")
OLD_APK = os.environ.get("OLD_APK", "")

MIN_TARGET_DP = 48.0
INSTRUCTION_WORD_LIMIT = 25
# The viewer's page grid is its stable content anchor. The old bottom-dock
# "btnMore" id is gone: the dock items are now labelled by content-desc.
VIEWER_ANCHOR = "pageList"
MAX_MINUTES = float(os.environ.get("ATLAS_MAX_MINUTES", "34"))
# Targeted correction-round mode: ATLAS_JOURNEYS=j5[,j34] runs the core smoke
# (launch, library, the shell tabs) plus only those journey plugins. A targeted
# run is NOT merge evidence; the full atlas stays mandatory for merge/release.
JOURNEY_FILTER = tuple(
    name.strip() for name in os.environ.get("ATLAS_JOURNEYS", "").split(",")
    if name.strip())
MODE = "targeted" if JOURNEY_FILTER else "full"
# CircleCI's slower machine executor runs the core scope (all required states and
# journeys) and skips the exploratory Me/Settings/Photos tail; GitHub runs the
# full scope. The report states the scope and the merge evidence is the GitHub
# full atlas plus this CI gate.
SCOPE = os.environ.get("ATLAS_SCOPE", "full")
# A leg that claims a 320 dp phone must prove it: the dp width read from
# `wm size`/`wm density` has to match this (±1 dp) or the leg fails.
EXPECT_DP_WIDTH = float(os.environ.get("EXPECT_DP_WIDTH") or 0)
# Hierarchy reuse: one dump serves every read until an input or a short TTL.
XML_CACHE_SECONDS = 0.4
_XML = {"raw": None, "root": None, "at": 0.0}
ADB_CALLS = 0
SCREENCAP_ATTEMPTS = 3
SECURE_LABEL = "secure (by design)"
# These activities call SecureView.apply() unconditionally, so their windows are
# FLAG_SECURE even when `dumpsys window windows` does not spell the flag out
# (notably on the API 24 image). They are evidence, never a reason to bypass it.
SECURE_ACTIVITIES = ("VaultActivity", "BackupActivity")
DEEP_TOOLS = ("form_ready", "compress", "sign", "redact", "organize_pages")
# English search aliases live in ToolRegistry.keywords, so the same query finds
# the same tile in the English and Hindi legs (resource ids are locale-free).
# Every tile has one: a title is translated in values-hi, so falling back to the
# English title only works while the title happens to be in the English keywords
# ("Add pages" and "PDF to JPG" silently found nothing in the Hindi leg).
TOOL_ALIASES = {
    "scan": "camera",
    # "aadhaar" is also a Redact keyword, and Redact ranks in an earlier job card,
    # so the first result row was Redact's document picker, not ID card. "id card"
    # only matches the ID card tile (its title and its own keywords).
    "id_card": "id card",
    "import_pdf": "import",
    "passport": "passport",
    "qr_code": "wifi",
    "merge": "merge",
    "split": "split",
    "extract": "extract",
    "organize_pages": "organize pages reorder",
    "insert_pages": "insert",
    "folders": "folders",
    "batch_tools": "batch tools",
    "compress": "compress smaller",
    "resize": "resize",
    "form_ready": "form ready",
    "pdf_to_images": "pdf to images",
    "long_image": "long image",
    "to_word": "to word",
    "to_powerpoint": "to powerpoint",
    "to_excel": "to excel",
    "zip": "zip export",
    "searchable_pdf": "searchable pdf",
    "pdfa": "pdfa",
    "sign": "sign signature ink",
    "add_text": "add text type",
    "draw": "freehand",
    "highlight": "highlight marker",
    "watermark": "watermark diagonal",
    "page_numbers": "page numbers footer",
    "stamp": "stamp paid",
    "redact": "confidential",
    "protect": "protect pdf password",
    "unlock": "unlock pdf password",
    "vault": "vault private",
    "remove_metadata": "clear metadata",
    "read_text": "ocr extract text",
    "link_index": "link index contents",
}
# Split and Extract are the two old doors to the single visible "Pages" tile
# (pages_by_range, whose canonicalId folds both). They keep separate required
# states because their outcomes differ (separate files vs one new PDF), even
# though both open the same setup screen; do not collapse them into one state.

# Positive tool-opened gate (ATLAS2 review §2): a tile only counts as reached when
# the top activity/root is that tool's own screen. This map is hand-written per
# tool so a renamed or new tile cannot pass silently; a test proves it covers
# every id in TOOLS.
#   activities    our activities that are this tool's first screen
#   roots         resource-id anchors for an in-app sheet / tab over the shell
#   picker        the app's own document-picker sheet is the tool's first step
#   system_picker a system document / photo picker is the tool's first step
#   system        an external package whose own UI is the tool's screen
# "scan" is the ML Kit document scanner: its UI is delivered by Play services, so
# a GMS module-download/error page is a failed capture, never the Scan screen.
TOOL_SCREENS = {
    # The GMS scanner UI is the Scan screen; where Play services cannot deliver
    # its module, the app's own "Scanner not available" sheet is the honest
    # fallback screen (recorded as a fallback, never as the camera).
    "scan": {"system": ("com.google.android.gms",),
             "system_activity_hints": ("documentscanner", "documentscan",
                                       "docscan", "mlkit", "scanner"),
             "activities": ("ScanReviewActivity",), "fallback_sheet": True},
    "id_card": {"activities": ("IdCardActivity",)},
    "import_pdf": {"system_picker": True},
    # Passport is a preset inside Form photo (launch decision 29 Nov): the door opens
    # FormReadyActivity with EXTRA_PRESET=passport. The state stays REQUIRED under its old
    # name so coverage cannot silently lose the passport outcome.
    "passport": {"activities": ("FormReadyActivity",)},
    "qr_code": {"activities": ("QrActivity",)},
    "merge": {"activities": ("ToolSetupActivity",)},
    "split": {"activities": ("ToolSetupActivity",)},
    "extract": {"activities": ("ToolSetupActivity",)},
    "organize_pages": {"activities": ("DocumentViewerActivity",), "picker": True},
    "insert_pages": {"activities": ("DocumentViewerActivity",), "picker": True},
    "folders": {"roots": ("swFolderSheet",)},
    "batch_tools": {"activities": ("BatchActivity",)},
    "compress": {"activities": ("ToolSetupActivity",)},
    "resize": {"system_picker": True},
    "form_ready": {"activities": ("FormReadyActivity",)},
    "pdf_to_images": {"activities": ("ToolSetupActivity",)},
    "long_image": {"activities": ("ToolSetupActivity",)},
    "to_word": {"activities": ("ToolSetupActivity",)},
    "to_powerpoint": {"activities": ("ToolSetupActivity",)},
    "to_excel": {"activities": ("ToolSetupActivity",)},
    "zip": {"activities": ("ToolSetupActivity",)},
    "searchable_pdf": {"picker": True},
    "pdfa": {"picker": True},
    "sign": {"activities": ("StampEditorActivity",), "picker": True},
    "add_text": {"activities": ("StampEditorActivity",), "picker": True},
    "draw": {"activities": ("StampEditorActivity",), "picker": True},
    "highlight": {"activities": ("StampEditorActivity",), "picker": True},
    "watermark": {"activities": ("StampEditorActivity",), "picker": True},
    "page_numbers": {"activities": ("StampEditorActivity",), "picker": True},
    "stamp": {"activities": ("StampEditorActivity",), "picker": True},
    "redact": {"activities": ("StampEditorActivity",), "picker": True},
    "protect": {"activities": ("LockToolsActivity",)},
    "unlock": {"activities": ("LockToolsActivity",)},
    "vault": {"activities": ("VaultActivity",)},
    "remove_metadata": {"activities": ("ToolSetupActivity",)},
    "read_text": {"picker": True},
    "link_index": {"activities": ("LinkIndexActivity",)},
}
# The app's own document chooser: DocumentPicker (docPickerSheetRoot) and the
# older searchable sheet (swDocPickerList). Both are in-app, never system screens.
PICKER_ROOTS = ("docPickerSheetRoot", "docPickerName", "swDocPickerList")
SYSTEM_PICKER_PACKAGES = frozenset({
    "com.google.android.documentsui", "com.android.documentsui",
    "com.google.android.providers.media.module",
    "com.android.providers.media.module",
    "com.android.providers.downloads.ui",
})

BOUNDS_RE = re.compile(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]")
PRIMARY_RE = re.compile(
    r"(swsheetprimary|primarybutton|btnprimary|swprobuy|backupnow|swvaultaction|swcreatescan)",
    re.I,
)
INSTRUCTION_ID_RE = re.compile(
    r"(message|hint|instruction|note|reason|summary|subtitle|body|receipt)", re.I
)
# Bottom-sheet window chrome: a full-screen "touch outside" surface legitimately
# overlaps every control in the sheet, so it is not a UI-quality finding.
NON_CONTENT_IDS = {"touch_outside", "design_bottom_sheet", "swSheetRoot"}

# Every READY tile in ToolRegistry (the Coming-soon tile is never rendered).
TOOLS = [
    ("scan", "Scan"), ("id_card", "ID card"), ("import_pdf", "Import PDF"),
    ("passport", "Passport"), ("qr_code", "QR code"), ("merge", "Merge"),
    ("split", "Split"), ("extract", "Extract"), ("organize_pages", "Reorder"),
    ("insert_pages", "Add pages"), ("folders", "Folders"), ("batch_tools", "Batch"),
    ("compress", "Compress"), ("resize", "Resize"), ("form_ready", "Form photo"),
    ("pdf_to_images", "PDF to JPG"), ("long_image", "Long image"),
    ("to_word", "Word"), ("to_powerpoint", "Slides"), ("to_excel", "Excel"),
    ("zip", "ZIP"), ("searchable_pdf", "OCR PDF"), ("pdfa", "PDF/A"),
    ("sign", "Sign"), ("add_text", "Add text"), ("draw", "Draw"),
    ("highlight", "Highlight"), ("watermark", "Watermark"),
    ("page_numbers", "Page numbers"), ("stamp", "Stamp"), ("redact", "Redact"),
    ("protect", "Protect"), ("unlock", "Unlock"), ("vault", "Vault"),
    ("remove_metadata", "Clear metadata"), ("read_text", "OCR"),
    ("link_index", "Link index"),
]

SCREENS = []
ERRORS = []
CAPTURE_FAILURES = []
REQUIRED_STATES = {}
OPTIONAL_STATES = {}
STATE_RESULTS = {}
MUST_DIFFER = set()  # frozenset({name_a, name_b}) that must not have equal hashes
COVERAGE = {"tools_total": len(TOOLS), "tools_visited": [], "tools_failed": []}
N = 0
DIALOGS = 0
CURRENT_STEP = "startup"
LAST_SCREEN = None
ANRS = []
CRASHES = []
HINDI_NODES = 0
HINDI_RATIO = 0.0
HINDI_MIN_CHARS = 20  # the always-visible "A/अ" chip is one character, not a Hindi UI
HINDI_MIN_RATIO = 0.25  # Devanagari share of letters in real labels (English UI is 0)
DENSITY = 1.0
WIDTH = 1080
HEIGHT = 2400
STARTED = time.monotonic()
STARTED_WALL = time.time()
PUSH_AT_RAW = os.environ.get("ATLAS_PUSH_AT", "").strip()


# ---------------------------------------------------------------- pure helpers
def parse_bounds(text):
    """Parse uiautomator [l,t][r,b] into a tuple, or None for bad/absent bounds."""
    match = BOUNDS_RE.fullmatch((text or "").strip())
    return tuple(int(v) for v in match.groups()) if match else None


def px_to_dp(px, density):
    """Convert device pixels to density-independent pixels."""
    return float(px) / float(density) if density else float(px)


def intersection(a, b):
    """Rectangle intersection; None when the rectangles do not overlap."""
    if not a or not b:
        return None
    x1, y1 = max(a[0], b[0]), max(a[1], b[1])
    x2, y2 = min(a[2], b[2]), min(a[3], b[3])
    return (x1, y1, x2, y2) if x2 > x1 and y2 > y1 else None


def rect_area(rect):
    return (rect[2] - rect[0]) * (rect[3] - rect[1]) if rect else 0


def rid_name(node):
    rid = node.get("resource-id") or ""
    return rid.rsplit("/", 1)[-1] if rid else ""


def node_label(node):
    return (node.get("text") or node.get("content-desc") or rid_name(node)
            or node.get("class", "node").rsplit(".", 1)[-1])


def is_system_node(node):
    rid = node.get("resource-id") or ""
    return rid.startswith(("com.android.", "com.google.android.", "android:id/"))


def words(text):
    return re.findall(r"[^\W_]+(?:['’-][^\W_]+)*", text or "", re.UNICODE)


def slugify(text, limit=64):
    slug = re.sub(r"[^a-zA-Z0-9]+", "-", text or "").strip("-").lower()
    return slug[:limit].rstrip("-") or "screen"


def classify_anr(title):
    """Which app owns an 'isn't responding' dialog? System apps are named too."""
    text = title or ""
    if re.search(r"ScanWhirl|" + re.escape(PKG), text, re.I):
        return "ScanWhirl"
    match = re.match(r"(.+?)\s+isn't responding", text, re.I)
    return match.group(1).strip() if match else (text.strip() or "unknown")


APP_PROCESSES = (PKG, "com.scanwhirl.app")


def is_app_process(name):
    """True only for ScanWhirl's own process names (a ':suffix' is the same app)."""
    name = (name or "").strip()
    return any(name == pkg or name.startswith(pkg + ":") for pkg in APP_PROCESSES)


def app_owned_crash(entry):
    """True only when the fatal crash's Process: line names ScanWhirl itself."""
    return is_app_process((entry or {}).get("app"))


def app_owned_anr(entry):
    """True only when classify_anr attributed the ANR to ScanWhirl's own UI."""
    return (entry or {}).get("app") == "ScanWhirl"


def parse_crash_log(raw, screens):
    """FATAL EXCEPTION blocks -> findings, attached to the nearest earlier screen."""
    findings = []
    lines = (raw or "").splitlines()
    for index, line in enumerate(lines):
        if "FATAL EXCEPTION" not in line:
            continue
        block = "\n".join(lines[index:index + 14])
        process = re.search(r"Process:\s*([^\s,]+)", block)
        app = process.group(1) if process else "unknown"
        try:
            epoch = float(line.split()[0])
        except (ValueError, IndexError):
            epoch = None
        screen = ""
        if epoch is not None:
            earlier = [s for s in screens if s.get("captured_at", 0) <= epoch + 2]
            if earlier:
                screen = earlier[-1]["slug"]
        findings.append({
            "app": app,
            "screen": screen,
            "at_epoch": epoch,
            "top": block[:1800],
        })
    return findings


def visible_nodes(root, width, height):
    """Nodes with nonzero bounds that touch the screen at least partly."""
    found = []
    screen = (0, 0, width, height)
    for node in root.iter("node"):
        bounds = parse_bounds(node.get("bounds"))
        if not bounds or bounds[2] <= bounds[0] or bounds[3] <= bounds[1]:
            continue
        if intersection(bounds, screen) is None:
            continue
        found.append((node, bounds))
    return found


def parent_map(root):
    return {child: parent for parent in root.iter() for child in parent}


def is_descendant(candidate, ancestor, parents):
    current = parents.get(candidate)
    seen = 0
    while current is not None and seen < 40:
        if current is ancestor:
            return True
        current = parents.get(current)
        seen += 1
    return False


def analyze(root, density=DENSITY, width=WIDTH, height=HEIGHT):
    """All automated UI-quality checks for one hierarchy, as plain JSON data."""
    flags = {
        "small_targets": [], "clipped_text": [], "overlaps": [],
        "multiple_primaries": [], "verbose_instructions": [],
    }
    if root is None:
        return flags
    parents = parent_map(root)
    nodes = visible_nodes(root, width, height)
    clickable = [(n, b) for n, b in nodes
                 if n.get("clickable") == "true" and not is_system_node(n)
                 and rid_name(n) not in NON_CONTENT_IDS]

    # 1. Touch targets below 48x48 dp (pixels converted with the display density).
    for node, bounds in clickable:
        w_dp = px_to_dp(bounds[2] - bounds[0], density)
        h_dp = px_to_dp(bounds[3] - bounds[1], density)
        if w_dp < MIN_TARGET_DP - 0.5 or h_dp < MIN_TARGET_DP - 0.5:
            flags["small_targets"].append({
                "label": node_label(node), "id": rid_name(node),
                "bounds": node.get("bounds"),
                "dp": [round(w_dp, 1), round(h_dp, 1)],
            })

    # 2. Text clipped by the screen or by a non-scrolling ancestor.
    for node, bounds in nodes:
        text = (node.get("text") or "").strip()
        if not text:
            continue
        entry_base = {"label": text[:80], "id": rid_name(node),
                      "bounds": node.get("bounds")}
        if (bounds[0] < -2 or bounds[1] < -2 or
                bounds[2] > width + 2 or bounds[3] > height + 2):
            entry = dict(entry_base, where="screen")
            flags["clipped_text"].append(entry)
            continue
        parent = parents.get(node)
        depth = 0
        while parent is not None and parent.tag == "node" and depth < 8:
            if parent.get("scrollable") == "true":
                break  # content larger than a viewport is expected inside a scroller
            parent_bounds = parse_bounds(parent.get("bounds"))
            if parent_bounds and (
                bounds[0] < parent_bounds[0] - 2 or bounds[1] < parent_bounds[1] - 2
                or bounds[2] > parent_bounds[2] + 2 or bounds[3] > parent_bounds[3] + 2
            ):
                entry = dict(entry_base, where="parent",
                             parent=rid_name(parent) or parent.get("class", "node"))
                flags["clipped_text"].append(entry)
                break
            parent = parents.get(parent)
            depth += 1

    # 3. Clickables visually covering each other (nested/ancestor pairs are normal).
    for index, (node_a, bounds_a) in enumerate(clickable):
        for node_b, bounds_b in clickable[index + 1:]:
            if is_descendant(node_a, node_b, parents) or is_descendant(node_b, node_a, parents):
                continue
            overlap = intersection(bounds_a, bounds_b)
            if not overlap:
                continue
            smaller = min(rect_area(bounds_a), rect_area(bounds_b))
            if smaller and rect_area(overlap) / smaller >= 0.25 and rect_area(overlap) >= 16:
                flags["overlaps"].append({
                    "a": node_label(node_a), "b": node_label(node_b),
                    "a_id": rid_name(node_a), "b_id": rid_name(node_b),
                    "bounds": str(overlap),
                })

    # 4. More than one visually primary button (resource-id based, best effort).
    primaries = [n for n, _ in nodes if PRIMARY_RE.search(rid_name(n))]
    if len(primaries) > 1:
        flags["multiple_primaries"] = [
            {"id": rid_name(n), "label": node_label(n)} for n in primaries[:8]
        ]

    # 5. Instruction copy over 25 words (sheet messages/hints/notes/summaries).
    instruction_texts = []
    total_screen_words = 0
    for node, _ in nodes:
        text = (node.get("text") or "").strip()
        if not text:
            continue
        count = len(words(text))
        total_screen_words += count
        in_sheet = any(
            (rid_name(ancestor) == "swSheetRoot")
            for ancestor in [node] + list(iter_parents(node, parents))
        )
        if in_sheet or INSTRUCTION_ID_RE.search(rid_name(node)):
            instruction_texts.append({"label": text[:160], "words": count})
    instruction_words = sum(item["words"] for item in instruction_texts)
    if instruction_words > INSTRUCTION_WORD_LIMIT:
        flags["verbose_instructions"] = {
            "words": instruction_words, "texts": instruction_texts[:10],
        }
    return flags


def iter_parents(node, parents):
    current = parents.get(node)
    seen = 0
    while current is not None and seen < 40:
        yield current
        current = parents.get(current)
        seen += 1


def page_art_present(record):
    """True only when the central page region carries real art, not blank cards."""
    try:
        width, height, rows, channels = _png_pixels(OUT / record["png"])
        x0, x1 = int(width * 0.12), int(width * 0.88)
        y0, y1 = int(height * 0.12), int(height * 0.88)
        step_x = max(1, (x1 - x0) // 120)
        step_y = max(1, (y1 - y0) // 120)
        colours = set()
        low, high = 255, 0
        for y in range(y0, y1, step_y):
            row = rows[y]
            for x in range(x0, x1, step_x):
                base = x * channels
                r, g, b = row[base], row[base + 1], row[base + 2]
                colours.add((r >> 4, g >> 4, b >> 4))
                value = (r + g + b) // 3
                low, high = min(low, value), max(high, value)
        return len(colours) >= 12 and (high - low) >= 20
    except Exception:  # noqa: BLE001 - a missing/broken frame is not art
        return False


def png_stats(path):
    """Mean brightness and sampled unique colours (secure/blank screenshot hint)."""
    try:
        width, height, rows, channels = _png_pixels(path)
        total = count = 0
        colours = set()
        step_x, step_y = max(1, width // 60), max(1, height // 60)
        for y in range(0, height, step_y):
            row = rows[y]
            for x in range(0, width, step_x):
                base = x * channels
                r, g, b = row[base], row[base + 1], row[base + 2]
                total += (r + g + b) // 3
                count += 1
                colours.add((r >> 3, g >> 3, b >> 3))
        return {"mean": round(total / max(1, count), 1),
                "unique": len(colours), "size": "%dx%d" % (width, height)}
    except Exception as exc:  # noqa: BLE001 - a broken PNG must not stop the walk
        # Never return a friendly mean here: a corrupt capture is a failure, not
        # a false green. classify_capture() turns this into a leg-report finding.
        return {"mean": None, "unique": 0, "error": str(exc)}


def secure_activity(window):
    """Activity name known to set FLAG_SECURE unconditionally, or None."""
    text = window or ""
    for name in SECURE_ACTIVITIES:
        if re.search(r"\b" + re.escape(name) + r"\b", text):
            return name
    return None


def is_blank_capture(stats):
    """All-black (or undecodable) frame, i.e. no visual evidence was captured."""
    if not stats or stats.get("error"):
        return True
    mean, unique = stats.get("mean"), stats.get("unique", 0)
    return mean is not None and mean <= 8 and unique <= 12


def classify_capture(payload, stats, secure, attempts=1):
    """Decide if a capture is OK, secure-by-design, or a leg-report failure.

    Pure so the offline gate can prove that a secure window is never a defect and
    that a 0-byte / all-black non-secure frame always fails the leg's report.
    """
    if secure:
        return {"status": "secure-by-design", "label": SECURE_LABEL,
                "failure": None, "secure": True}
    if not payload or not payload.startswith(b"\x89PNG\r\n\x1a\n"):
        return {"status": "capture-failed", "label": "capture failed (empty)",
                "failure": {"kind": "empty", "attempts": attempts,
                            "detail": "screencap produced no PNG after %d attempt(s)" % attempts},
                "secure": False}
    if stats and stats.get("error"):
        return {"status": "capture-failed", "label": "capture failed (undecodable PNG)",
                "failure": {"kind": "undecodable", "attempts": attempts,
                            "detail": stats["error"]},
                "secure": False}
    if is_blank_capture(stats):
        return {"status": "capture-failed", "label": "capture failed (all black)",
                "failure": {"kind": "black", "attempts": attempts,
                            "detail": "non-secure capture is all black"},
                "secure": False}
    return {"status": "ok", "label": "ok", "failure": None, "secure": False}


def tool_search_focused(root):
    """W5e self-check: a tool capture still sitting in the focused search box."""
    if root is None:
        return False
    return any(rid_name(node) == "swToolsSearch" and node.get("focused") == "true"
               for node in root.iter("node"))


def top_screen(window):
    """(package, simple activity name) from a `dumpsys activity` line, or ("", "")."""
    match = re.search(r"([A-Za-z][A-Za-z0-9_.]*)/([A-Za-z0-9_.$]+)", window or "")
    if not match:
        return "", ""
    return match.group(1), match.group(2).rsplit(".", 1)[-1]


def _tool_failure(kind, detail):
    return {"screen": None,
            "failure": {"kind": kind, "attempts": 1, "detail": detail}}


def tool_screen_verdict(tool_id, window, root):
    """Positive tool gate: is the top screen this tool's own first screen?

    Pure (no adb) so the offline gate can prove that a GMS error page, another
    tool's activity (QrActivity for add_text), or the Tools search results are
    failed captures, while a real activity/picker for the right tool counts.
    """
    contract = TOOL_SCREENS.get(tool_id)
    if contract is None:
        return _tool_failure("unknown-tool-contract",
                             "no expected screen is declared for %s" % tool_id)
    package, activity = top_screen(window)
    rids = {rid_name(node) for node in root.iter("node")} if root is not None else set()
    text = " ".join(node.get("text") or "" for node in root.iter("node")) \
        if root is not None else ""
    # Positive matches first: an in-app picker sheet can sit over the Tools hub,
    # so the search field may still be focused while the tool HAS opened.
    if package == PKG:
        if activity in contract.get("activities", ()):
            return {"screen": "own screen", "failure": None}
        if contract.get("roots") and rids.intersection(contract["roots"]):
            return {"screen": "own screen", "failure": None}
        if contract.get("picker") and rids.intersection(PICKER_ROOTS):
            return {"screen": "picker", "failure": None}
        if (contract.get("fallback_sheet") and {"swSheetRoot", "swSheetPrimary"}
                <= rids):
            return {"screen": "fallback sheet", "failure": None}
    if contract.get("system_picker") and package in SYSTEM_PICKER_PACKAGES:
        return {"screen": "system picker", "failure": None}
    if package and package in contract.get("system", ()):
        if "moduledownload" in activity.lower() or "something went wrong" in text.lower():
            return _tool_failure(
                "gms-module",
                "Play services module download failed (%s); the tool screen never opened"
                % (activity or package))
        hints = contract.get("system_activity_hints")
        if hints and not any(hint in activity.lower() for hint in hints):
            return _tool_failure(
                "system-screen",
                "GMS screen %s is not the known document scanner" % (activity or package))
        return {"screen": "system screen", "failure": None}
    # Only now the negatives: search results, another activity, a system page.
    if tool_search_focused(root):
        return _tool_failure("tool-search-focused",
                             "tool capture still shows the focused Tools search field")
    if package == PKG:
        if "swToolsSearch" in rids or "swToolLabel" in rids:
            return _tool_failure("tool-search-screen",
                                 "still on the Tools search results, not the tool")
        if activity:
            return _tool_failure("wrong-activity",
                                 "top activity %s is not this tool's screen" % activity)
    if package and package != PKG:
        return _tool_failure("system-screen",
                             "top package %s is not this tool's screen" % package)
    return _tool_failure("tool-not-opened", "the tool screen did not open")


def capture_succeeded(record):
    """Only a real capture (own screen or secure by design) counts as reached."""
    return (record is not None
            and record.get("capture_status") in ("ok", "secure-by-design"))


def normalize_query(text):
    return " ".join((text or "").split()).casefold()


def search_query_matches(root, alias):
    """The search field must hold exactly the alias before a result is tapped."""
    node = find(root, rid="swToolsSearch") if root is not None else None
    return (node is not None
            and normalize_query(node.get("text")) == normalize_query(alias))


def focused_text(root):
    """Text/description of the focused node and its children (API 24 TAB focus)."""
    if root is None:
        return ""
    for node in root.iter("node"):
        if node.get("focused") != "true":
            continue
        parts = [node.get("text") or "", node.get("content-desc") or ""]
        for child in node.iter("node"):
            parts.append(child.get("text") or "")
            parts.append(child.get("content-desc") or "")
        return " ".join(part for part in parts if part)
    return ""


def focused_matches(root, name):
    """True only when the focused row is exactly the file we mean to open."""
    return name in focused_text(root)


# ------------------------------------------------------- required-state manifest
# A leg only passes when every declared required state was reached and captured.
# The core shell/tools walk declares its own states here; journey plugins declare
# theirs in journeys/<name>.py (REQUIRED/OPTIONAL), registered on discovery.
def sha256_file(path):
    digest = hashlib.sha256()
    with open(path, "rb") as handle:
        for chunk in iter(lambda: handle.read(65536), b""):
            digest.update(chunk)
    return digest.hexdigest()


def iso_utc(timestamp):
    return time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime(timestamp))


def parse_timestamp(text):
    """Epoch seconds for an ISO-8601 'Z' timestamp, else None."""
    if not text:
        return None
    try:
        from datetime import datetime
        return datetime.fromisoformat(str(text).replace("Z", "+00:00")).timestamp()
    except ValueError:
        return None


def declare_state(name, optional=False, legs=None, modes=("full",), activity=None,
                  root=None, text=None, package=None, tool=None,
                  system_picker=False, fallback_sheet=False, hindi=False,
                  system_activity_hints=None, desc=None):
    """Register one expected screen/state. Returns the declaration."""
    entry = {"name": name, "legs": tuple(legs) if legs else None,
             "modes": tuple(modes), "activity": activity, "root": root,
             "text": text, "desc": desc, "package": package, "tool": tool,
             "system_picker": system_picker, "fallback_sheet": fallback_sheet,
             "hindi": hindi,
             "system_activity_hints": tuple(system_activity_hints or ())}
    existing = ("optional" if name in OPTIONAL_STATES else
                "required" if name in REQUIRED_STATES else None)
    if existing is not None:
        raise KeyError(
            "state %r is already declared as %s; refusing to overwrite it"
            % (name, existing))
    (OPTIONAL_STATES if optional else REQUIRED_STATES)[name] = entry
    return entry


def state_decl_applies(decl, leg, mode):
    if decl.get("legs") and leg not in decl["legs"]:
        return False
    return mode in decl.get("modes", ("full",))


def state_matches(decl, window, root):
    """(ok, detail, gate verdict) for one declared expected screen."""
    if decl.get("tool"):
        verdict = tool_screen_verdict(decl["tool"], window, root)
        if verdict["failure"] is not None:
            return False, verdict["failure"]["detail"], verdict
    if decl.get("hindi"):
        if not hindi_active(root):
            return (False, "UI is not Hindi (%d Devanagari chars, ratio %.2f)"
                    % (hindi_node_count(root), hindi_ratio(root)), None)
    package, activity = top_screen(window)
    rids = {rid_name(node) for node in root.iter("node")} if root is not None else set()
    text = " ".join(node.get("text") or "" for node in root.iter("node")) \
        if root is not None else ""
    if decl.get("package") and package != decl["package"]:
        return False, "package is %r, expected %r" % (package, decl["package"]), None
    if decl.get("activity") and activity != decl["activity"]:
        return False, "top activity is %r, expected %r" % (activity, decl["activity"]), None
    if decl.get("root") and decl["root"] not in rids:
        return False, "anchor %r is not on screen" % decl["root"], None
    if decl.get("text") and not re.search(decl["text"], text, re.I):
        return False, "text %r is not on screen" % decl["text"], None
    if decl.get("desc"):
        descs = [node.get("content-desc") or "" for node in root.iter("node")] \
            if root is not None else []
        if not any(re.search(decl["desc"], value, re.I) for value in descs):
            return False, "action anchor %r is not on screen" % decl["desc"], None
    if decl.get("system_picker") and package not in SYSTEM_PICKER_PACKAGES:
        return False, "system picker not on top (%r)" % package, None
    if decl.get("fallback_sheet") and not {"swSheetRoot", "swSheetPrimary"} <= rids:
        return False, "app fallback sheet not on top", None
    return True, "", None


def record_state(name, captured, detail="", window="", root=None, png=None,
                 sha256=None, xml=None):
    """Store one required/optional state result with its evidence and file hash."""
    if name not in REQUIRED_STATES and name not in OPTIONAL_STATES:
        raise KeyError("state %r was not declared" % name)
    rids = {rid_name(node) for node in root.iter("node")} if root is not None else set()
    package, activity = top_screen(window)
    decl = REQUIRED_STATES.get(name) or OPTIONAL_STATES.get(name) or {}
    entry = {
        "name": name, "status": "captured" if captured else "failed",
        "detail": detail, "window": window, "package": package, "activity": activity,
        "anchors_found": [decl["root"]] if decl.get("root") in rids else [],
        "png": png.name if png is not None else "",
        "sha256": sha256 or (sha256_file(png) if png is not None else ""),
        "xml": xml.name if xml is not None else "",
        "xml_sha256": sha256_file(xml) if xml is not None else "",
        "at": time.time(),
    }
    STATE_RESULTS[name] = entry
    print("state %-22s %-8s %s" % (name, entry["status"], detail or entry["window"]),
          flush=True)
    return entry


def checked_out_commit():
    """The commit actually checked out (matters for workflow_dispatch inputs.ref)."""
    try:
        result = subprocess.run(["git", "-C", str(ROOT), "rev-parse", "HEAD"],
                                stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                                timeout=15)
        sha = result.stdout.decode("utf-8", "replace").strip()
        return sha if re.fullmatch(r"[0-9a-f]{40}", sha) else ""
    except Exception:  # noqa: BLE001 - fall back to the event SHA
        return ""


def build_provenance():
    """Exact commit, APK, harness files and the leg's look for this report."""
    files = {}
    atlas_path = Path(__file__).resolve()
    files["tools/e2e/atlas.py"] = sha256_file(atlas_path)
    for path in sorted((HERE / "journeys").glob("*.py")):
        files["tools/e2e/journeys/" + path.name] = sha256_file(path)
    for rel in ("tools/e2e/atlas.sh", "tools/e2e/uitool.py",
                "tools/e2e/make_pdf.py", "tools/e2e/test_atlas.py",
                ".github/workflows/atlas.yml", ".circleci/config.yml"):
        path = ROOT / rel
        if path.exists():
            files[rel] = sha256_file(path)
    apk = os.environ.get("APK", "")
    apk_sha = ""
    if apk and Path(apk).exists():
        apk_sha = sha256_file(apk)
    return {"commit": checked_out_commit() or os.environ.get("GITHUB_SHA", ""),
            "event_sha": os.environ.get("GITHUB_SHA", ""),
            "apk_sha256": apk_sha, "files": files,
            "leg_setup": os.environ.get("LEG_SETUP", ""),
            "leg_teardown": os.environ.get("LEG_TEARDOWN", ""),
            "scope": SCOPE, "max_minutes": MAX_MINUTES,
            "journeys": list(JOURNEY_FILTER)}


def frame_audit(report):
    """(must-differ failures, identical-frame INFO) for captured required states.

    Identical images are only a failure inside a declared must_differ pair/group;
    an unchanged screen captured for two unrelated reasons is INFO.
    """
    required = report.get("required") or {}
    declared = required.get("declared", [])
    results = {rec["name"]: rec for rec in required.get("results", [])}
    names = [decl["name"] for decl in declared
             if decl["name"] in results
             and results[decl["name"]].get("status") == "captured"]
    must = {frozenset(pair) for pair in required.get("must_differ", [])}
    failures, infos = [], []
    for index, first in enumerate(names):
        for second in names[index + 1:]:
            left, right = results[first], results[second]
            if not left.get("sha256") or left["sha256"] != right.get("sha256"):
                continue
            if frozenset((first, second)) in must:
                failures.append("must differ but identical: %s and %s share sha256"
                                % (first, second))
            elif len(infos) < 20:
                infos.append("identical frame (undeclared, INFO): %s and %s"
                             % (first, second))
    return failures, infos


def report_infos(report):
    """INFO-only observations (do not fail the leg)."""
    infos = frame_audit(report)[1]
    for crash in report.get("crashes") or []:
        if not app_owned_crash(crash):
            infos.append("crash outside the app (INFO): %s near %s" % (
                crash.get("app") or "unattributed",
                crash.get("screen") or "unknown screen"))
    for anr in report.get("anrs") or []:
        if not app_owned_anr(anr):
            infos.append("ANR outside the app (INFO): %s (%s)" % (
                anr.get("app") or "unknown",
                anr.get("title") or "isn't responding"))
    return infos


def report_failures(report, leg=None, mode=None, expected_commit=None,
                    expected_dp_width=0.0, out_dir=None, check_files=True):
    """Every reason this leg report is not a pass (pure; negative-testable)."""
    reasons = []
    leg = leg or report.get("leg")
    mode = mode or (report.get("mode") or {}).get("name", "full")
    declared = (report.get("required") or {}).get("declared", [])
    results = {rec["name"]: rec for rec in
               (report.get("required") or {}).get("results", [])}
    for decl in declared:
        if not state_decl_applies(decl, leg, mode):
            continue
        rec = results.get(decl["name"])
        if rec is None:
            reasons.append("missing required state: %s" % decl["name"])
            continue
        if rec.get("status") != "captured":
            reasons.append("required state failed: %s (%s)"
                           % (decl["name"], rec.get("detail", "")))
        png = rec.get("png")
        if png and out_dir is not None and check_files:
            path = Path(out_dir) / png
            if not path.exists():
                reasons.append("stale capture: %s is missing" % png)
            elif not rec.get("sha256"):
                reasons.append("capture has no sha256: %s" % png)
            elif sha256_file(path) != rec["sha256"]:
                reasons.append("stale capture: %s hash changed" % png)
        xml = rec.get("xml")
        if xml and out_dir is not None and check_files:
            xpath = Path(out_dir) / xml
            if not xpath.exists():
                reasons.append("stale xml: %s is missing" % xml)
            elif rec.get("xml_sha256") and sha256_file(xpath) != rec["xml_sha256"]:
                reasons.append("stale xml: %s hash changed" % xml)
    for failure in (report.get("capture") or {}).get("failures", []):
        reasons.append("capture failure: %s %s (%s)" % (
            failure.get("kind"), failure.get("slug"), failure.get("detail")))
    for error in report.get("navigation_errors", []):
        if error.get("required"):
            reasons.append("required navigation failure: %s (%s)"
                           % (error.get("slug"), error.get("error")))
        if error.get("timeout"):
            reasons.append("timeout: %s" % error.get("slug"))
    # A crash or ANR owned by the app is a leg failure even when the walk
    # recovered and every required state still captured. Incidents attributed to
    # another process (or to no process at all) stay INFO, never a red leg.
    for crash in report.get("crashes") or []:
        if app_owned_crash(crash):
            reasons.append("app crash: %s near %s" % (
                crash.get("app"), crash.get("screen") or "unknown screen"))
    for anr in report.get("anrs") or []:
        if app_owned_anr(anr):
            reasons.append("app ANR: %s (%s)" % (
                anr.get("app"), anr.get("title") or "isn't responding"))
    if leg == "hindi" and report.get("hindi_ratio", 0.0) < HINDI_MIN_RATIO:
        reasons.append("wrong locale: Devanagari ratio %.2f is not Hindi"
                       % report.get("hindi_ratio", 0.0))
    if expected_dp_width and abs(report.get("dp_width", 0.0) - expected_dp_width) > 1.0:
        reasons.append("wrong width: %.1f dp, expected %.0f ±1"
                       % (report.get("dp_width", 0.0), expected_dp_width))
    reasons.extend(frame_audit(report)[0])
    provenance = report.get("provenance") or {}
    commit = provenance.get("commit") or ""
    if expected_commit and commit != expected_commit:
        reasons.append("wrong commit: report %s, expected %s"
                       % (commit or "missing", expected_commit))
    if not re.fullmatch(r"[0-9a-f]{40}", commit):
        reasons.append("provenance: commit is not a 40-hex SHA")
    if not re.fullmatch(r"[0-9a-f]{64}", provenance.get("apk_sha256") or ""):
        reasons.append("provenance: APK sha256 missing")
    files = provenance.get("files") or {}
    if not re.fullmatch(r"[0-9a-f]{64}", files.get("tools/e2e/atlas.py") or ""):
        reasons.append("provenance: atlas.py sha256 missing")
    for name, digest in files.items():
        if not re.fullmatch(r"[0-9a-f]{64}", digest or ""):
            reasons.append("provenance: %s sha256 invalid" % name)
    return list(dict.fromkeys(reasons))


def declare_core_states():
    """The core shell/tools walk's required screens (always declared)."""
    for name, anchor in (("tools", "swToolsSearch"), ("vault", "swVaultStatus"),
                         ("me", "swMeList"), ("library", "swHomeSearch")):
        declare_state("core-tab-" + name, activity="ShellActivityCyan", root=anchor,
                      modes=("full", "targeted"))
    declare_state("shell-final", activity="ShellActivityCyan", root="swHomeSearch",
                  modes=("full", "targeted"))
    declare_state("leg-width", modes=("full", "targeted"))
    # The light leg must prove it is really light: the toggle offers the inverse
    # action ("switch to dark") only while the current look is light.
    declare_state("leg-light", legs=("light",), modes=("full", "targeted"),
                  activity="ShellActivityCyan", root="swHomeSearch",
                  desc=THEME_TO_DARK)
    declare_state("fixture-imported", activity="DocumentViewerActivity",
                  root=VIEWER_ANCHOR)
    declare_state("viewer-main", activity="DocumentViewerActivity",
                  root=VIEWER_ANCHOR)
    declare_state("locale-hindi", legs=("hindi",), modes=("full", "targeted"),
                  hindi=True)
    for tool_id, _title in TOOLS:
        declare_state("tool-" + tool_id, tool=tool_id)


def display_dimensions(rotation):
    """uiautomator reports portrait/landscape separately from `wm size`."""
    if str(rotation) in ("1", "3") and WIDTH < HEIGHT:
        return HEIGHT, WIDTH
    return WIDTH, HEIGHT


def write_fictional_png(path, width, height, accent):
    """A tiny self-authored PNG fixture (pure zlib, no PIL/Gradle/adb needed)."""
    rows = bytearray()
    for y in range(height):
        rows.append(0)  # PNG filter: none
        for x in range(width):
            band = 1 if (x // 40 + y // 40) % 2 == 0 else 0
            r = (accent[0] + 40 * band) % 256
            g = (accent[1] + y // 12) % 256
            b = (accent[2] + x // 12) % 256
            rows += bytes((r, g, b))

    def chunk(kind, payload):
        return (struct.pack(">I", len(payload)) + kind + payload
                + struct.pack(">I", zlib.crc32(kind + payload) & 0xFFFFFFFF))

    header = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    data = (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header)
            + chunk(b"IDAT", zlib.compress(bytes(rows), 6))
            + chunk(b"IEND", b""))
    Path(path).write_bytes(data)
    return data


# ------------------------------------------------------------------- adb layer
def ci_runner():
    """True only on a GitHub Actions or CircleCI runner."""
    return (os.environ.get("GITHUB_ACTIONS") == "true"
            or os.environ.get("CIRCLECI") == "true")


def assert_ci_emulator():
    """Re-checked by every adb entry point, not just main(): a plugin imported
    outside main() (or a local harness) must never reach a physical device."""
    if not ci_runner():
        raise AssertionError("CI-only: adb runs only on a GitHub Actions or CircleCI runner")
    if not SERIAL or not re.fullmatch(r"emulator-\d+", SERIAL):
        raise AssertionError("Emulator serial required (ANDROID_SERIAL=emulator-N)")


def adb(*args, binary=False, timeout=45, check=False):
    assert_ci_emulator()
    global ADB_CALLS
    ADB_CALLS += 1
    command = ["adb"] + (["-s", SERIAL] if SERIAL else []) + [str(a) for a in args]
    result = subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                            timeout=timeout, check=check)
    return result.stdout if binary else result.stdout.decode("utf-8", "replace").strip()


def adb_ok(*args, timeout=30):
    try:
        adb(*args, timeout=timeout)
        return True
    except Exception:  # noqa: BLE001 - every adb call is best effort in a walk
        return False


def parse_wm_size(text):
    """Logical (width, height) from `wm size`; an Override beats the Physical line."""
    override = re.search(r"Override size:\s*(\d+)x(\d+)", text or "")
    if override:
        return int(override.group(1)), int(override.group(2))
    physical = re.search(r"(?:Physical size:\s*)?(\d+)x(\d+)", text or "")
    return (int(physical.group(1)), int(physical.group(2))) if physical else None


def parse_wm_density(text):
    """Overridden dpi from `wm density`, else the physical dpi, else None."""
    override = re.search(r"Override density:\s*(\d+)", text or "")
    if override:
        return int(override.group(1))
    physical = re.search(r"(?:Physical density:\s*)?(\d+)", text or "")
    return int(physical.group(1)) if physical else None


def dp_width(width, density_scale):
    """Usable width in dp: pixels / (dpi / 160)."""
    return float(width) / float(density_scale) if density_scale else 0.0


def device_size_and_density():
    global WIDTH, HEIGHT, DENSITY
    size = parse_wm_size(adb("shell", "wm", "size", timeout=20))
    if size:
        WIDTH, HEIGHT = size
    dpi = parse_wm_density(adb("shell", "wm", "density", timeout=20))
    if dpi:
        DENSITY = max(1, dpi) / 160.0


def current_window():
    try:
        output = adb("shell", "dumpsys", "activity", "activities", timeout=20)
    except Exception:  # noqa: BLE001
        return "unknown"
    for line in output.splitlines():
        if any(key in line for key in ("mResumedActivity", "topResumedActivity",
                                       "ResumedActivity:")):
            return line.strip()[:200]
    return "unknown"


def has_secure_flag():
    """FLAG_SECURE on one of OUR windows (not a system window that mentions it)."""
    try:
        output = adb("shell", "dumpsys", "window", "windows", timeout=20)
    except Exception:  # noqa: BLE001
        return False
    for block in re.split(r"(?=Window #)", output):
        if PKG in block and "FLAG_SECURE" in block:
            return True
    return bool(re.search(r"%s[^\n]*FLAG_SECURE|FLAG_SECURE[^\n]*%s" % (
        re.escape(PKG), re.escape(PKG)), output))


def collect_anr_evidence(title, step, screen):
    """Pull whatever ANR evidence this disposable CI emulator exposes."""
    chunks = ["ANR dialog: %s" % title, "leg: %s api: %s" % (LEG, API),
              "step: %s" % step, "screen: %s" % screen]
    for label, command in (
        ("dumpsys activity anr", ("shell", "dumpsys", "activity", "anr")),
        ("logcat -b events (am_anr)", ("shell", "logcat", "-d", "-b", "events")),
    ):
        try:
            output = adb(*command, timeout=30)
            chunks.append("--- %s ---\n%s" % (label, output[:12000]))
        except Exception as exc:  # noqa: BLE001 - evidence is best effort
            chunks.append("--- %s unavailable: %s ---" % (label, exc))
    try:
        listing = adb("shell", "ls", "-t", "/data/anr", timeout=20)
        for name in [n for n in listing.split() if n.endswith(".txt")][:2]:
            try:
                chunks.append("--- /data/anr/%s ---\n%s" % (
                    name, adb("shell", "cat", "/data/anr/" + name, timeout=30)[:12000]))
            except Exception as exc:  # noqa: BLE001
                chunks.append("--- /data/anr/%s unavailable: %s ---" % (name, exc))
    except Exception as exc:  # noqa: BLE001
        chunks.append("--- /data/anr listing unavailable: %s ---" % exc)
    path = OUT / ("anr-%02d.txt" % (len(ANRS) + 1))
    path.write_text("\n".join(chunks), encoding="utf-8", errors="replace")
    return path.name


# -------------------------------------------------------- uiautomator navigation
def invalidate_hierarchy():
    """Any tap, scroll, key or transition makes the cached dump stale."""
    _XML.update(raw=None, root=None, at=0.0)


def hierarchy(force=False):
    """Hierarchy with a short cache; tap 'Wait' on a system ANR dialog.

    A dump is reused only while no input has happened since and it is younger
    than XML_CACHE_SECONDS. tap_node/back/type_text/scroll_node/launch call
    invalidate_hierarchy(), so a cached tree can never describe a screen that a
    tap or scroll has already replaced.

    The Pixel Launcher routinely ANRs on a cold runner and its dialog becomes the
    focused window, hiding the app from every dump. It is emulator noise, not an
    app finding; smoke.sh handles it the same way. Never tap 'Close app'.
    """
    global DIALOGS
    if (not force and _XML["root"] is not None
            and time.monotonic() - _XML["at"] <= XML_CACHE_SECONDS):
        return _XML["root"]
    data = dump_xml()
    if not data:
        invalidate_hierarchy()
        return None
    try:
        root = ET.fromstring(data)
    except ET.ParseError:
        invalidate_hierarchy()
        return None
    for _ in range(4):
        dialog = find(root, rid="aerr_wait")
        if dialog is None:
            break
        title_node = find(root, rid="alertTitle")
        title = (title_node.get("text") if title_node is not None else "") or "isn't responding"
        recent = ANRS[-1] if ANRS else None
        if not (recent and recent["title"] == title and time.time() - recent["_t"] < 8):
            evidence = collect_anr_evidence(title, CURRENT_STEP,
                                            LAST_SCREEN["slug"] if LAST_SCREEN else "startup")
            ANRS.append({
                "leg": LEG, "api": API, "app": classify_anr(title), "title": title,
                "step": CURRENT_STEP,
                "screen": LAST_SCREEN["slug"] if LAST_SCREEN else "startup",
                "area": LAST_SCREEN["area"] if LAST_SCREEN else "startup",
                "evidence": evidence, "_t": time.time(),
            })
            print("ANR finding: %s at %s (%s)" % (title, CURRENT_STEP, evidence), flush=True)
        tap_node(root, dialog)
        DIALOGS += 1
        print("dismissed system 'not responding' dialog (#%d)" % DIALOGS, flush=True)
        time.sleep(1.2)
        data = dump_xml()
        if not data:
            invalidate_hierarchy()
            return None
        try:
            root = ET.fromstring(data)
        except ET.ParseError:
            invalidate_hierarchy()
            return None
    # API 24 can show a system "keyboard wants contacts" prompt over the app.
    # Deny (never allow) so the walk is not blocked by a permissions dialog.
    for _ in range(2):
        prompt = find(root, regex=r"Allow .{1,80} to access|Allow .{1,80} to use")
        deny = system_deny_node(root)
        if prompt is None or deny is None:
            break
        tap_node(root, deny)
        DIALOGS += 1
        print("denied system permission prompt (no data granted)", flush=True)
        time.sleep(0.8)
        data = dump_xml()
        if not data:
            invalidate_hierarchy()
            return None
        try:
            root = ET.fromstring(data)
        except ET.ParseError:
            invalidate_hierarchy()
            return None
    _XML.update(raw=data, root=root, at=time.monotonic())
    return root


def system_deny_node(root):
    """The Deny button of a system permission prompt (never its Allow button)."""
    if root is None:
        return None
    for node in root.iter("node"):
        if (node.get("clickable") == "true"
                and (node.get("text") or "").strip().lower() in ("deny", "don't allow")
                and (node.get("package") or "").startswith(
                    ("com.android.", "com.google.android."))):
            return node
    return None


def match(node, rid=None, desc=None, text=None, regex=None, cls=None,
          text_contains=None):
    resource_id = node.get("resource-id") or ""
    return (
        (rid is None or rid_name(node) == rid or resource_id.endswith("/" + rid))
        and (desc is None or (node.get("content-desc") or "") == desc)
        and (text is None or (node.get("text") or "") == text)
        and (text_contains is None or text_contains in (node.get("text") or ""))
        and (regex is None or re.search(
            regex, (node.get("text") or "") + "\n" + (node.get("content-desc") or ""),
            re.I | re.S))
        and (cls is None or node.get("class", "").endswith(cls))
    )


def find(root, **want):
    if root is None:
        return None
    for node in root.iter("node"):
        bounds = parse_bounds(node.get("bounds"))
        if match(node, **want) and bounds and rect_area(bounds) > 0:
            return node
    return None


def wait_for(want, timeout=8.0):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        node = find(hierarchy(), **want)
        if node is not None:
            return node
        time.sleep(0.35)
    return None


def clickable_ancestor(root, node):
    parents = parent_map(root)
    current = node
    seen = 0
    while current.get("clickable") != "true" and seen < 30:
        current = parents.get(current)
        if current is None or current.tag != "node":
            return None
        seen += 1
    return current if current.get("clickable") == "true" else None


def tap_node(root, node):
    if root is None or node is None:
        return False
    target = clickable_ancestor(root, node) or node
    bounds = parse_bounds(target.get("bounds"))
    if not bounds:
        return False
    x, y = (bounds[0] + bounds[2]) // 2, (bounds[1] + bounds[3]) // 2
    adb("shell", "input", "tap", x, y)
    invalidate_hierarchy()
    time.sleep(0.4)
    return True


def tap(want, timeout=8.0):
    root = hierarchy()
    node = find(root, **want) if root is not None else None
    if node is None and timeout > 0:
        node = wait_for(want, timeout)
        root = hierarchy()
    return tap_node(root, node)


def back():
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    invalidate_hierarchy()
    time.sleep(0.45)


def _escape_input(text):
    escaped = str(text).replace("\\", "\\\\")
    for char in "()<>|&;\"'*?":
        escaped = escaped.replace(char, "\\" + char)
    return escaped


def type_text(text, chunked=False):
    """Type into the focused field; chunked sends one word at a time.

    `input text` drops leading characters while the field takes focus (the
    Hindi "ID card" -> " card" flake). Callers verify the field and retry here.
    """
    words = str(text).split(" ") if chunked else [str(text)]
    for index, word in enumerate(words):
        prefix = "%s" if index and chunked else ""
        adb("shell", "input", "text", prefix + _escape_input(word))
        invalidate_hierarchy()
        if chunked:
            time.sleep(0.25)
    time.sleep(0.3)


# Hardware keycodes bypass the soft IME, which on the Hindi leg transliterates or
# autocorrects typed text ("aadhaar" -> आधार, "id" -> "I'd", "to powerpoint" ->
# "to power p"). Every search alias is lowercase letters, digits and spaces.
KEYCODE_SPACE = 62
KEYCODE_LETTERS = {chr(ord("a") + i): 29 + i for i in range(26)}
KEYCODE_DIGITS = {str(i): 7 + i for i in range(10)}


def keycodes_for(text):
    codes = []
    for char in str(text).lower():
        if char == " ":
            codes.append(KEYCODE_SPACE)
        elif char in KEYCODE_LETTERS:
            codes.append(KEYCODE_LETTERS[char])
        elif char in KEYCODE_DIGITS:
            codes.append(KEYCODE_DIGITS[char])
    return codes


def type_keys(text):
    """Type with hardware keyevents: the soft IME cannot rewrite it."""
    for code in keycodes_for(text):
        adb("shell", "input", "keyevent", code)
        invalidate_hierarchy()
        time.sleep(0.05)
    time.sleep(0.2)


# The Hindi leg's IME transliterates recognised words even through hardware key
# events ("aadhaar" -> आधार). The pinned ADBKeyBoard test helper commits base64
# text exactly, with no prediction. Installed ONLY on the throwaway CI emulator,
# never shipped; licence GPL-2.0 (third-party test helper).
ADBKEYBOARD_URL = ("https://raw.githubusercontent.com/senzhk/ADBKeyBoard/"
                   "d7b27288bc8c1c8348a79ea6896bd7352c30a9fc/ADBKeyboard.apk")
ADBKEYBOARD_SHA256 = "e698adea5633135a067b038f9a0cf41baa4de09888713a81593fb2b9682cdc59"
ADBKEYBOARD_IME = "com.android.adbkeyboard/.AdbIME"
ADBKEYBOARD_LICENCE = "GPL-2.0"
ADBKEYBOARD = {"active": False, "original": "", "sha256": "", "installed": False,
               "restored_to": "", "restored_ok": None}


def adbkeyboard_b64(text):
    return base64.b64encode(str(text).encode("utf-8")).decode("ascii")


def activate_adb_keyboard():
    """Install the pinned ADBKeyBoard on this throwaway Hindi emulator.

    If the download, hash or install fails, normal typing stays in place and the
    leg verdict judges the result; the helper is never trusted without its hash.
    """
    path = OUT / "ADBKeyboard.apk"
    try:
        with urllib.request.urlopen(ADBKEYBOARD_URL, timeout=30) as response:
            path.write_bytes(response.read())
    except Exception as exc:  # noqa: BLE001 - best effort helper
        print("ADBKeyBoard download failed: %s" % exc, flush=True)
        return False
    digest = sha256_file(path)
    if digest != ADBKEYBOARD_SHA256:
        print("ADBKeyBoard sha256 mismatch: %s (refusing to install)" % digest,
              flush=True)
        return False
    try:
        adb("install", "-r", str(path), timeout=180)
        original = adb("shell", "settings", "get", "secure", "default_input_method")
        adb("shell", "ime", "enable", ADBKEYBOARD_IME)
        adb("shell", "ime", "set", ADBKEYBOARD_IME)
        time.sleep(1.0)
    except Exception as exc:  # noqa: BLE001
        print("ADBKeyBoard install failed: %s" % exc, flush=True)
        return False
    ADBKEYBOARD.update(active=True, original=original.strip(), sha256=digest,
                       installed=True)
    print("ADBKeyBoard active sha256=%s ime=%s licence=%s"
          % (digest[:12], ADBKEYBOARD_IME, ADBKEYBOARD_LICENCE), flush=True)
    return True


def restore_adb_keyboard():
    if not ADBKEYBOARD["active"]:
        return
    original = ADBKEYBOARD["original"]
    current = ""
    try:
        if original and "/" in original:
            adb("shell", "ime", "set", original)
        adb("shell", "ime", "disable", ADBKEYBOARD_IME)
        current = adb("shell", "settings", "get", "secure",
                      "default_input_method").strip()
    except Exception as exc:  # noqa: BLE001
        print("ADBKeyBoard restore failed: %s" % exc, flush=True)
    restored_ok = (not original) or current == original
    ADBKEYBOARD.update(active=False, restored_to=current, restored_ok=restored_ok)
    if not restored_ok:
        ERRORS.append({"slug": "ime-restore", "required": True, "trace": "",
                       "error": "IME restore mismatch: %r != original %r"
                                % (current, original)})
        print("ADBKeyBoard restore mismatch: %r != %r" % (current, original),
              flush=True)
    else:
        print("ADBKeyBoard restored the original IME (%s)" % (original or "none"),
              flush=True)


def type_with_adbkeyboard(text):
    adb("shell", "am", "broadcast", "-a", "ADB_INPUT_B64", "--es", "msg",
        adbkeyboard_b64(text))
    invalidate_hierarchy()
    time.sleep(0.4)


def ime_shown():
    try:
        output = adb("shell", "dumpsys", "input_method", timeout=15)
    except Exception:  # noqa: BLE001 - absence of the IME is fine
        return False
    return ("mInputShown=true" in output or "mInputShown: true" in output
            or "mIsInputViewShown=true" in output)


def close_ime():
    """Hide the soft IME so injected key events go straight to the field."""
    deadline = time.monotonic() + 2.0
    while time.monotonic() < deadline:
        if ime_shown():
            back()
            time.sleep(0.35)
            return True
        time.sleep(0.2)
    return False


def clear_search_field():
    """Empty the Tools search box even if the clear (X) button was missed."""
    for _ in range(2):
        root = hierarchy()
        node = find(root, rid="swToolsSearch") if root is not None else None
        if node is None or not (node.get("text") or ""):
            return True
        tap({"rid": "swToolsClear"}, timeout=2)
        time.sleep(0.3)
    for _ in range(40):
        adb("shell", "input", "keyevent", "KEYCODE_DEL")
    invalidate_hierarchy()
    root = hierarchy()
    node = find(root, rid="swToolsSearch") if root is not None else None
    return node is not None and not (node.get("text") or "")


def scroll_node(node, up=False, horizontal=False, duration=420):
    bounds = parse_bounds(node.get("bounds")) if node is not None else None
    if not bounds:
        return False
    if horizontal:
        x1, x2 = bounds[0], bounds[2]
        y = (bounds[1] + bounds[3]) // 2
        pad = max(24, (x2 - x1) // 6)
        adb("shell", "input", "swipe", x1 + pad, y, x2 - pad, y, duration)
    else:
        x = (bounds[0] + bounds[2]) // 2
        y1, y2 = bounds[1], bounds[3]
        pad = max(24, (y2 - y1) // 6)
        if up:
            # Finger moves down: reveal the content above (Library header/search).
            adb("shell", "input", "swipe", x, y1 + pad, x, y2 - pad, duration)
        else:
            adb("shell", "input", "swipe", x, y2 - pad, x, y1 + pad, duration)
    invalidate_hierarchy()
    time.sleep(0.5)
    return True


def scroll_page(up=False):
    root = hierarchy()
    if root is None:
        return False
    containers = [n for n in root.iter("node") if n.get("scrollable") == "true"]
    if not containers:
        return False
    node = max(containers, key=lambda n: rect_area(parse_bounds(n.get("bounds")) or (0, 0, 0, 0)))
    return scroll_node(node, up=up)


def dismiss_sheet():
    root = hierarchy()
    if root is None or find(root, rid="swSheetRoot") is None:
        return False
    if not tap({"rid": "swSheetClose"}, timeout=2):
        back()
    for _ in range(3):
        time.sleep(0.35)
        root = hierarchy()
        if root is None or find(root, rid="swSheetRoot") is None:
            return True
    back()
    return False


def launch():
    adb("shell", "am", "force-stop", PKG, timeout=25)
    adb("shell", "am", "start", "-W", "-f", "0x10008000", "-n", SHELL, timeout=40)
    invalidate_hierarchy()
    deadline = time.monotonic() + 40
    while time.monotonic() < deadline:
        root = hierarchy()
        # A cold API 24 emulator can show Messenger's crash dialog over the
        # Library. Dismiss this exact system dialog; app crashes still fail.
        if API == 24:
            title = find(root, text="Messenger has stopped")
            close = find(root, rid="aerr_close")
            if (title is not None and title.get("package") == "android"
                    and close is not None and close.get("package") == "android"):
                print("startup: dismissed API 24 Messenger crash dialog", flush=True)
                tap_node(root, close)
                continue
        if root is not None and find(root, rid="swNavLibrary") is not None:
            return True
        # A stale sheet from the last session (e.g. "Resume unsaved scan?")
        # covers the nav dock. Its secondary is the dismissive choice; tapping
        # it clears the sheet so the walk can continue.
        secondary = find(root, rid="swSheetSecondary") if root is not None else None
        if secondary is not None:
            tap_node(root, secondary)
            continue
        time.sleep(0.35)
    return False


def discard_staged_scan():
    """Leave the scan fallback without an unfinished scan blocking future launches.

    Back on ScanReviewActivity opens its discard confirmation (SwSheet primary is
    "Discard"); tapping it clears PendingScans and finishes the activity.
    """
    back()
    time.sleep(0.6)
    root = hierarchy()
    node = find(root, rid="swSheetPrimary") if root is not None else None
    if node is None:
        return False
    tap_node(root, node)
    time.sleep(1.0)
    return True


HINDI_TEXT_RE = re.compile(r"[\u0900-\u097f]")
# The Library header's brightness toggle names the ACTION it offers, so the
# label on screen states the CURRENT look: "Switch to light theme" = dark now.
THEME_TO_LIGHT = r"switch to light theme"
THEME_TO_DARK = r"switch to dark theme"
# A light-theme frame is bright; the dark theme measured ~37 mean brightness.
LIGHT_MIN_MEAN = 128.0


def hindi_node_count(root):
    """Devanagari characters in real labels (not the persistent A/अ chip)."""
    if root is None:
        return 0
    return sum(len(HINDI_TEXT_RE.findall(node.get("text") or ""))
               for node in root.iter("node")
               if rid_name(node) != "swLanguageChip")


def hindi_ratio(root):
    """Devanagari share of all letters in real labels; an English UI scores 0."""
    if root is None:
        return 0.0
    letters = devanagari = 0
    for node in root.iter("node"):
        if rid_name(node) == "swLanguageChip":
            continue
        for char in node.get("text") or "":
            if char.isalpha():
                letters += 1
                if HINDI_TEXT_RE.match(char):
                    devanagari += 1
    return round(devanagari / letters, 3) if letters else 0.0


def hindi_active(root):
    """Hindi leg passes only with enough real Devanagari text in the UI."""
    return (hindi_node_count(root) >= HINDI_MIN_CHARS
            and hindi_ratio(root) >= HINDI_MIN_RATIO)


def theme_toggle_action(current, wanted):
    """The action a brightness toggle must offer to go from `current` to `wanted`.

    Pure: the header toggle names the action, never the current look, so the
    mapping is `wanted` when the look differs and None when it is already there.
    """
    return wanted if wanted != current else None


def theme_toggle(root, to):
    """The header brightness toggle that switches TO `to` ('light'/'dark')."""
    pattern = THEME_TO_LIGHT if to == "light" else THEME_TO_DARK
    if root is None:
        return None
    for node in root.iter("node"):
        if re.search(pattern, node.get("content-desc") or "", re.I):
            return node
    return None


def ensure_light_theme():
    """Light leg only: reach real light through the app's own header toggle.

    Prefs defaults to dark, so the "light" leg used to capture dark frames. This
    taps the normal sun/moon toggle (never a preference injection), waits through
    the activity recreation for the inverse action label, and captures the
    required leg-light state with a bright-frame proof.
    """
    launch()
    root = hierarchy()
    current = "light" if theme_toggle(root, "dark") is not None else "dark"
    action = theme_toggle_action(current, "light")
    if action is not None:
        toggle = theme_toggle(root, action)
        if toggle is not None:
            if not tap_node(root, toggle):  # AppCompatDelegate recreates the activity
                raise AssertionError("The Library theme toggle did not accept a tap")
        else:
            # Redesign v2 removed the header sun/moon toggle; switch through Settings.
            if not tap({"rid": "swNavMe"}, timeout=8):
                raise AssertionError("No Me tab to reach Settings for Light theme")
            if not tap({"rid": "swMeSettings"}, timeout=8):
                raise AssertionError("No Settings row on Me tab")
            wait_activity("SettingsActivity", timeout=10)
            if not tap({"rid": "rowTheme"}, timeout=8):
                raise AssertionError("No Theme row in Settings")
            if not (tap({"text": "Light"}, timeout=6) or tap({"text": "हल्का"}, timeout=3)):
                raise AssertionError("No Light option in theme sheet")
            time.sleep(0.8)
            launch()
        deadline = time.monotonic() + 25
        while time.monotonic() < deadline:
            root = hierarchy()
            if (theme_toggle(root, "dark") is not None
                    or find(root, rid="swHomeSearch") is not None):
                time.sleep(0.6)
                break
            time.sleep(0.4)
        else:
            raise AssertionError("Theme did not become light (Library anchor missing)")
    capture("shell", "theme-light", ["Library", "Theme: light"],
            "Light theme reached through the header toggle", state="leg-light",
            state_min_mean=LIGHT_MIN_MEAN)
    return "light theme active (toggle now offers dark)"


def ensure_hindi_locale():
    """Make the Hindi leg Hindi and verify it in the first dump.

    Order: the workflow's per-app locale (`cmd locale set-app-locales`) first,
    then the app's own A/अ language setting, then Settings > App language. The
    locale is deliberately NOT restored: this leg's emulator is thrown away and
    the whole leg is supposed to be Hindi. Main() fails the leg when the UI is
    still not Hindi, so this can never be a silent English false green.
    """
    global HINDI_NODES, HINDI_RATIO
    path = ["Library"]
    launch()
    first = hierarchy()
    HINDI_NODES = hindi_node_count(first)
    HINDI_RATIO = hindi_ratio(first)
    if not hindi_active(first):
        # The Home A/अ chip is the shortest human route to the app language.
        if tap({"rid": "swLanguageChip"}, timeout=7):
            path += ["A/अ language", "हिन्दी"]
            time.sleep(0.7)
            root = hierarchy()
            node = find(root, regex="हिन्दी") if root else None
            if node is not None:
                tap_node(root, node)
                time.sleep(2.5)
                HINDI_NODES = hindi_node_count(hierarchy())
                HINDI_RATIO = hindi_ratio(hierarchy())
        if not hindi_active(hierarchy()):  # older build: Settings > App language
            tap({"rid": "swNavMe"}, timeout=8)
            tap({"rid": "swMeSettings"}, timeout=7)
            if tap({"rid": "rowLanguage"}, timeout=7):
                time.sleep(0.8)
                root = hierarchy()
                node = find(root, regex="हिन्दी") if root else None
                if node is not None:
                    tap_node(root, node)
                    time.sleep(2.5)
                    HINDI_NODES = hindi_node_count(hierarchy())
                    HINDI_RATIO = hindi_ratio(hierarchy())
    capture("shell", "hindi-locale", path,
            "Hindi label characters: %d, Devanagari ratio %.2f"
            % (HINDI_NODES, HINDI_RATIO), state="locale-hindi")
    return "Hindi characters: %d ratio %.2f" % (HINDI_NODES, HINDI_RATIO)


def open_create_sheet():
    """Open the Import/Create sheet from the Library + Import pill (Scan pill launches camera directly)."""
    for _ in range(2):
        if tap({"rid": "cyb_lib_import"}, timeout=8):
            if wait_for({"rid": "swCreateScan"}, timeout=10) is not None:
                return True
        time.sleep(1.0)
    return False


def recover(reason):
    """Never leave the walk lost: try Back, then a cold relaunch of the shell."""
    print("recover: %s" % reason, flush=True)
    for _ in range(2):
        root = hierarchy()
        if root is not None and find(root, rid="swNavLibrary") is not None:
            return True
        back()
    root = hierarchy()
    if root is not None and find(root, rid="swNavLibrary") is not None:
        return True
    launch()
    return True


# ----------------------------------------------------------------- capture step
def wait_for_any(wants, timeout=12.0):
    """First matching node from a list of matchers, or None (bounded wait)."""
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        root = hierarchy()
        for want in wants:
            node = find(root, **want) if root is not None else None
            if node is not None:
                return node
        time.sleep(0.35)
    return None


def read_screencap(path, secure=False):
    """Retry a transient screencap race; never bypass FLAG_SECURE.

    A secure window on the API 24 x86 image can return zero bytes instead of a
    black PNG (V048). Retrying a truly secure window cannot help, so we take one
    frame and label it. Non-secure races get a short, bounded retry.
    """
    attempts = 0
    payload = b""
    for _ in range(1 if secure else SCREENCAP_ATTEMPTS):
        attempts += 1
        try:
            payload = adb("exec-out", "screencap", "-p", binary=True, timeout=30)
        except Exception as exc:  # noqa: BLE001 - report it, never stop the walk
            print("screencap attempt %d failed: %s" % (attempts, exc), flush=True)
            payload = b""
        path.write_bytes(payload)
        if payload.startswith(b"\x89PNG\r\n\x1a\n"):
            stats = png_stats(path)
            if secure or not stats.get("error") or attempts == SCREENCAP_ATTEMPTS:
                return payload, attempts, stats
        if not secure and attempts < SCREENCAP_ATTEMPTS:
            time.sleep(0.6)
    return payload, attempts, png_stats(path)


def capture(area, slug, path, note=None, tool_id=None, state=None, image_bytes=None,
            state_min_mean=None):
    global N, LAST_SCREEN
    N += 1
    name = "%03d-%s" % (N, slugify(slug))
    png_path = OUT / (name + ".png")
    xml_path = OUT / (name + ".xml")
    root = hierarchy(force=True)  # dismiss a launcher ANR dialog; one dump for evidence
    data = _XML["raw"] if root is not None else None
    if data:
        xml_path.write_bytes(data)
    else:
        xml_path.write_text("<!-- uiautomator dump unavailable -->\n", encoding="utf-8")
    window = current_window()
    window_secure = secure_activity(window)
    if image_bytes is not None:
        # A plugin may supply its own fictional frame (e.g. a bitmap it rendered);
        # it still goes through the same secure/black/state verdicts.
        payload = bytes(image_bytes)
        png_path.write_bytes(payload)
        attempts = 0
        stats = png_stats(png_path)
    else:
        # dumpsys window windows is only needed when a frame is blank or the
        # activity is known to set FLAG_SECURE; every normal capture skips it.
        payload, attempts, stats = read_screencap(png_path, secure=window_secure is not None)
    blank = (not payload.startswith(b"\x89PNG\r\n\x1a\n")
             or is_blank_capture(stats))
    flag_confirmed = has_secure_flag() if (blank or window_secure) else False
    secure = flag_confirmed or window_secure is not None
    verdict = classify_capture(payload, stats, secure, attempts)
    if flag_confirmed:
        reason = "FLAG_SECURE confirmed on the app window"
    elif window_secure:
        reason = "%s always sets FLAG_SECURE" % window_secure
    else:
        reason = ""
    if secure:
        note = ((note + "; ") if note else "") + SECURE_LABEL + " (" + reason + ")"
    if tool_id is not None:
        # Positive tool gate: the captured tree itself must be the tool's screen,
        # so a GMS error, another tool's activity or the search results fail.
        gate = tool_screen_verdict(tool_id, window, root)
        if gate["failure"] is not None:
            verdict = {"status": "capture-failed",
                       "label": "capture failed (%s)" % gate["failure"]["kind"],
                       "failure": dict(gate["failure"], attempts=attempts),
                       "secure": secure}
            note = ((note + "; ") if note else "") + "FAILED: " + gate["failure"]["detail"]
        elif gate["screen"] != "own screen":
            note = ((note + "; ") if note else "") + "tool screen: " + gate["screen"]
    width, height = display_dimensions(root.get("rotation") if root is not None else None)
    flags = analyze(root, DENSITY, width, height)
    score = sum(len(v) if isinstance(v, list) else 1 for v in flags.values() if v)
    record = {
        "n": N, "slug": slug, "area": area,
        "path": " > ".join(path), "png": png_path.name, "xml": xml_path.name,
        "window": window, "secure": secure, "secure_reason": reason,
        "capture_status": verdict["status"], "capture_label": verdict["label"],
        "screenshot": stats, "screen_size": [width, height],
        "flags": flags, "score": score, "note": note or "",
        "step": CURRENT_STEP, "captured_at": time.time(),
    }
    SCREENS.append(record)
    LAST_SCREEN = record
    if verdict["failure"] is not None:
        failure = dict(verdict["failure"], leg=LEG, slug=slug, area=area,
                       png=png_path.name, window=window)
        CAPTURE_FAILURES.append(failure)
        print("CAPTURE FAILURE (leg report): %s %s" % (slug, failure), flush=True)
    if state is not None:
        # The declared required/optional state is judged on this very tree and
        # frame: its status, positive-open evidence, file and sha256 are recorded.
        decl = REQUIRED_STATES.get(state) or OPTIONAL_STATES.get(state)
        if decl is None:
            raise KeyError("state %r was not declared" % state)
        matched, detail, _gate = state_matches(decl, window, root)
        if state_min_mean is not None:
            mean = stats.get("mean")
            if mean is None or mean < state_min_mean:
                matched = False
                detail = ((detail + "; ") if detail else "") + (
                    "frame mean %.1f is below the %.0f light threshold"
                    % (mean or 0.0, state_min_mean))
        if verdict["failure"] is not None:
            matched = False
            detail = verdict["failure"]["detail"]
        record_state(state, matched, detail, window=window, root=root,
                     png=png_path, xml=xml_path)
        record["state"] = state
    print("screen %s [%s] capture=%s secure=%s score=%d flags=%s" % (
        name, area, verdict["status"], secure, score,
        {k: len(v) if isinstance(v, list) else v.get("words", 0)
         for k, v in flags.items() if v}), flush=True)
    return record


def step(area, slug, path, action, required=True):
    """Run one navigation action; a failure is evidence, never a full-stop."""
    global CURRENT_STEP
    CURRENT_STEP = slug
    if (time.monotonic() - STARTED) / 60 > MAX_MINUTES:
        ERRORS.append({"slug": slug, "error": "atlas deadline reached",
                       "timeout": True, "required": required, "trace": ""})
        print("atlas deadline reached, skipping %s" % slug, flush=True)
        return None
    try:
        result = action()
        if result is False:
            raise AssertionError("action returned False")
        print("step ok: %s %s" % (slug, result or ""), flush=True)
        return result
    except Exception as exc:  # noqa: BLE001 - one bad screen must not stop the walk
        detail = "%s: %s" % (type(exc).__name__, exc)
        ERRORS.append({"slug": slug, "error": detail, "required": required,
                       "trace": traceback.format_exc()[-1200:]})
        print("step FAILED: %s %s" % (slug, detail), flush=True)
        try:
            capture(area, slug + "-error", path + ["ERROR"], note=detail)
        except Exception:  # noqa: BLE001
            traceback.print_exc()
        recover(detail)
        return None


# --------------------------------------------------------------------- fixtures
def seed():
    fixture = OUT / FIXTURE_PDF
    fixture.write_bytes(build([
        [FIXTURE + " / fictional page %d" % i,
         "Self-authored ScanWhirl atlas fixture, no real content"]
        for i in range(1, 4)
    ]))
    adb("shell", "mkdir", "-p", "/sdcard/Download")
    adb("shell", "mkdir", "-p", "/sdcard/Pictures")
    # The test APK's FixtureDocumentsProvider is the root DocumentsUI lists on
    # API 24 ("ScanWhirl test fixtures"); its Downloads root is DownloadManager
    # backed and shows "No items" for adb-pushed files. Seed BOTH locations.
    provider_dir = "/sdcard/Android/data/%s/files/m07_fixtures" % PKG
    adb("shell", "mkdir", "-p", provider_dir)
    adb("push", fixture, "/sdcard/Download/" + FIXTURE_PDF, timeout=40)
    adb("push", fixture, provider_dir + "/" + FIXTURE_PDF, timeout=40)
    for index, accent in enumerate(((40, 120, 200), (200, 90, 60)), 1):
        photo = OUT / ("atlas-photo-%d.png" % index)
        write_fictional_png(photo, 640, 480, accent)
        adb("push", photo, "/sdcard/Pictures/atlas-photo-%d.png" % index, timeout=40)
        # Make the pushed photos visible to Recent / the photo picker on every API.
        adb_ok("shell", "am", "broadcast", "-a",
               "android.intent.action.MEDIA_SCANNER_SCAN_FILE", "-d",
               "file:///sdcard/Pictures/atlas-photo-%d.png" % index)
    adb_ok("shell", "am", "broadcast", "-a",
           "android.intent.action.MEDIA_SCANNER_SCAN_FILE", "-d",
           "file:///sdcard/Download/" + FIXTURE_PDF)
    ok = (adb_ok("shell", "test", "-s", "/sdcard/Download/" + FIXTURE_PDF)
          and adb_ok("shell", "test", "-s", provider_dir + "/" + FIXTURE_PDF))
    print("fixtures seeded: pdf=%s (Downloads + fixture provider)" % ok, flush=True)
    return ok


def choose_picker_root(labels):
    """Open the DocumentsUI drawer and select the first listed root."""
    if not tap({"desc": "Show roots"}, timeout=4):
        return None
    for label in labels:
        if wait_for({"text": label}, timeout=4) is not None:
            tap({"text": label}, timeout=4)
            time.sleep(0.7)
            return label
    back()  # leave the drawer closed if nothing matched
    return None


def tab_to_fixture(tries=10, name=None):
    """TAB until the focused row is the fixture itself, then stop (bounded).

    Blind "4 x TAB then ENTER" can activate another row or the drawer; the
    mistake is only seen by the following long wait. Only ENTER when the focused
    node's own text matches the fixture name.
    """
    wanted = name or FIXTURE_PDF
    for _ in range(tries):
        adb("shell", "input", "keyevent", "KEYCODE_TAB")
        time.sleep(0.2)
        if focused_matches(hierarchy(force=True), wanted):
            return True
    return False


def import_fixture():
    """Import the generated PDF through DocumentsUI, as a person would.

    API 24's Downloads root is DownloadManager-backed and lists "No items" for
    adb-pushed files; the test APK's fixture-provider root is listed on every
    API and serves the same file from m07_fixtures. Try both, then open the
    file by tap or (on API 24) by TAB-to-focus / ENTER.
    """
    launch()
    if not open_create_sheet():
        return False
    capture("create", "create-sheet", ["Library", "Create"], "Create sheet before import")
    if not tap({"rid": "swCreateImport"}, timeout=6):
        return False
    # D1: a first-import notice ("Before you import") sits before DocumentsUI.
    first = wait_for_any(({"rid": "swSheetPrimary"}, {"desc": "Show roots"}),
                         timeout=10)
    if first is not None and rid_name(first) == "swSheetPrimary":
        tap({"rid": "swSheetPrimary"}, timeout=5)
    wait_for({"desc": "Show roots"}, timeout=20)
    capture("import", "picker-roots", ["Library", "Create", "Import PDF"])
    choose_picker_root(("Downloads", "Download", "This device", "Internal storage"))
    for label in ("Download", "Downloads"):
        if wait_for({"text": label}, timeout=4) is not None:
            tap({"text": label}, timeout=4)
            break
    if wait_for({"text": FIXTURE_PDF}, timeout=6) is None:
        root = choose_picker_root(("ScanWhirl test fixtures",))
        if root and wait_for({"text": FIXTURE_PDF}, timeout=6) is None:
            # Some DocumentsUI versions open the root's "fixtures" directory node.
            if wait_for({"text": "fixtures"}, timeout=4) is not None:
                tap({"text": "fixtures"}, timeout=4)
    if wait_for({"text": FIXTURE_PDF}, timeout=8) is None:
        capture("import", "picker-no-fixture", ["Library", "Create", "Import PDF"],
                "Generated PDF not listed by DocumentsUI (Downloads and fixture root tried)")
        return False
    capture("import", "picker-fixture", ["Library", "Create", "Import PDF", FIXTURE_PDF])
    opened = False
    for _ in range(2):
        tap({"text": FIXTURE_PDF}, timeout=5)
        opened = (wait_for({"rid": "ux130_l4_select_pages"}, timeout=45) is not None
                  or wait_for({"rid": VIEWER_ANCHOR}, timeout=6) is not None)
        if opened:
            break
        # Keyboard route that works on API 24: focus the exact row, then activate it.
        if tab_to_fixture():
            adb("shell", "input", "keyevent", "KEYCODE_ENTER")
            time.sleep(1.5)
            opened = (wait_for({"rid": "ux130_l4_select_pages"}, timeout=20) is not None
                      or wait_for({"rid": VIEWER_ANCHOR}, timeout=5) is not None)
        if opened:
            break
    if not opened:
        capture("import", "import-stuck", ["Library", "Create", "Import PDF", "open"],
                "Viewer did not appear after import")
        return False
    capture("viewer", "imported-document", ["Library", "Create", "Import PDF", "Viewer"],
            "Fictional PDF opened after import", state="fixture-imported")
    dismiss_sheet()
    launch()
    return True


# ------------------------------------------------------------------------ walks
def walk_library():
    launch()

    def search():
        tap({"rid": "swHomeSearch"}, timeout=8)
        type_text("atlas")
        time.sleep(0.6)
        capture("library", "search", ["Library", "Search: atlas"])
        tap({"rid": "swHomeClear"}, timeout=3)
        back()
        return "searched"

    step("library", "search", ["Library"], search)

    def sort_sheet():
        if tap({"rid": "swSort"}, timeout=6):
            wait_for({"rid": "swSheetRoot"}, timeout=6)
            capture("library", "sort-sheet", ["Library", "Sort sheet"])
            dismiss_sheet()
            return "sort sheet captured and dismissed"
        return "no sort control on screen"

    step("library", "sort-sheet", ["Library"], sort_sheet)

    def folder_sheet():
        if tap({"rid": "swAllFolders"}, timeout=5):
            wait_for({"rid": "swSheetRoot"}, timeout=6)
            capture("library", "folders-sheet", ["Library", "Folders sheet"])
            dismiss_sheet()
            return "folders sheet captured and dismissed"
        return "no folders control on screen"

    step("library", "folders-sheet", ["Library"], folder_sheet)

    def doc_actions():
        if not tap({"rid": "swDocMore"}, timeout=6):
            return "no document action control"
        wait_for({"rid": "swSheetRoot"}, timeout=6)
        capture("library", "document-actions-sheet", ["Library", "Document actions"])
        dismiss_sheet()
        return "document actions sheet captured and dismissed"

    step("library", "document-actions-sheet", ["Library"], doc_actions)

    def selection():
        root = hierarchy()
        node = find(root, regex=FIXTURE) if root else None
        if node is None:
            node = find(root, cls="TextView", text_contains="atlas") if root else None
        if node is None:
            return "no imported document to select"
        # Selection is entered by a long press (bounded swipe with no movement).
        bounds = parse_bounds(node.get("bounds"))
        x, y = (bounds[0] + bounds[2]) // 2, (bounds[1] + bounds[3]) // 2
        adb("shell", "input", "swipe", x, y, x, y, 900)
        time.sleep(0.6)
        if wait_for({"rid": "swSelectionBar"}, timeout=8) is None:
            return "selection bar did not appear"
        capture("library", "selection", ["Library", "Select document"])
        tap({"rid": "cbSelMore"}, timeout=4)
        # W5b round 4: More opens a sheet in the shared-selection build and reveals the inline
        # cbSelOverflow row in older builds. Accept either and capture the declared state.
        opened = (wait_for({"rid": "swSheetRoot"}, timeout=3) is not None
                  or wait_for({"rid": "cbSelOverflow"}, timeout=3) is not None)
        if opened:
            capture("library", "selection-overflow-sheet", ["Library", "Selection", "More"])
        # Always leave selection mode: its bar replaces the nav dock, so the tab
        # walk would find no swNav* control and every core-tab state would vanish.
        dismiss_sheet()
        if tap({"rid": "swSelDone"}, timeout=4):
            wait_for({"rid": "swNavLibrary"}, timeout=8)
        else:
            back()
        if not opened:
            return "selection overflow did not open (selection closed)"
        return "selection and overflow sheet captured"

    step("library", "selection", ["Library"], selection)


def library_top():
    """Scroll the Library to its first row; at 200 % font the header scrolls away."""
    for _ in range(4):
        if wait_for({"rid": "swHomeSearch"}, timeout=1.5) is not None:
            return True
        scroll_page(up=True)
    return wait_for({"rid": "swHomeSearch"}, timeout=2) is not None


def walk_tabs():
    for name, rid, anchor in (
        ("tools", "swNavTools", "swToolsSearch"),
        ("me", "swNavMe", "swMeList"),
        ("library", "swNavLibrary", "swHomeSearch"),
    ):
        def action(rid=rid, anchor=anchor, name=name):
            if not tap({"rid": rid}, timeout=8):
                # A leftover modal (selection bar, sheet) can hide the nav dock.
                # Return to a known shell state once, then retry the same tab.
                recover("tab %s missing" % name)
                if not tap({"rid": rid}, timeout=8):
                    return "tab %s missing" % name
            if name == "library":
                if not library_top():
                    raise AssertionError("Library header/search unreachable after scrolling to top")
            wait_for({"rid": anchor}, timeout=12)
            capture("shell", "tab-" + name, ["Library", "Tab: " + name.title()],
                    state="core-tab-" + name)
            return name
        step("shell", "tab-" + name, ["Library"], action)


def open_tool_tile(tool_id, title):
    """Search the Tools hub, verify the query, and tap the real result row.

    The row is the clickable ancestor of R.id.swToolLabel. The old regex match
    also hit the EditText containing the query, so the "tool" captures were
    really search-result screens. IDs work in the Hindi leg too. The search
    field's text is verified before the tap, so a lost keystroke cannot open a
    different tool (the Hindi "text" -> QR-code sheet failure).
    """
    alias = TOOL_ALIASES.get(tool_id, title)
    launch()
    if not tap({"rid": "swNavTools"}, timeout=10):
        return False, "Tools tab missing"
    if wait_for({"rid": "swToolsSearch"}, timeout=12) is None:
        return False, "Tools search missing"
    root = None
    for attempt in range(2):
        if attempt:
            clear_search_field()
        tap({"rid": "swToolsSearch"}, timeout=4)
        time.sleep(0.4)
        if ADBKEYBOARD["active"]:
            # Exact base64 commit through the pinned helper; verify below.
            type_with_adbkeyboard(alias)
        else:
            # Never type through the soft IME on the Hindi leg: close it, then
            # send hardware key events straight to the focused field.
            close_ime()
            type_keys(alias)
        root = hierarchy()
        if not search_query_matches(root, alias):
            continue  # lost/mangled keystroke: clear and retype once
        node = find(root, rid="swToolLabel")
        if node is None:
            node = wait_for({"rid": "swToolLabel"}, timeout=4)
            root = hierarchy()
        if node is None:
            continue
        if not tap_node(root, node):
            return False, "result row not tappable"
        time.sleep(1.0)  # let the activity/sheet start before the walk looks
        return True, alias
    if root is not None and not search_query_matches(root, alias):
        return False, "search text did not become %r" % alias
    return False, "no result for %s" % alias


# One-step in-app notices shown before a tool's real screen; the walk reads and
# continues past them (Import PDF explains that pages become images).
TOOL_NOTICES = frozenset({"import_pdf"})


def pass_tool_notice(tool_id):
    """Tap the primary of the tool's own one-step notice, if it is showing."""
    if tool_id not in TOOL_NOTICES:
        return False
    root = hierarchy()
    if root is None or find(root, rid="swSheetRoot") is None:
        return False
    node = find(root, rid="swSheetPrimary")
    if node is None:
        return False
    tap_node(root, node)
    return True


def wait_for_tool_screen(tool_id, timeout=12.0):
    """Bounded wait for the tool's own screen; returns the last gate verdict."""
    deadline = time.monotonic() + timeout
    verdict = tool_screen_verdict(tool_id, current_window(), hierarchy())
    passed_notice = False
    while verdict["failure"] is not None and time.monotonic() < deadline:
        if not passed_notice and pass_tool_notice(tool_id):
            passed_notice = True
        time.sleep(0.5)
        verdict = tool_screen_verdict(tool_id, current_window(), hierarchy())
    return verdict


def passport_preset_bound(root, *, compact=False):
    if root is None:
        return False
    title = find(root, rid="formReadyTitle")
    width = find(root, rid="formReadyWidth")
    height = find(root, rid="formReadyHeight")
    if not all(n is not None and n.get("package") == PKG for n in (title, width, height)):
        # Specs drawer starts collapsed in Form Studio v2; verify summary line instead.
        summary = find(root, rid="cyb_form_summary_line")
        if title is not None and summary is not None and "413" in (summary.get("text") or ""):
            return True
        return False
    if (title.get("text") not in ("Passport photo", "पासपोर्ट फ़ोटो")
            or title.get("content-desc") != title.get("text")
            or width.get("text") != "413" or height.get("text") != "531"):
        return False
    dpi = find(root, rid="formReadyDpi300")
    if dpi is None:
        return compact
    return (dpi.get("package") == PKG and dpi.get("text") == "300"
            and (dpi.get("selected") == "true" or dpi.get("checked") == "true"))


def walk_tools():
    for tool_id, title in TOOLS:
        def action(tool_id=tool_id, title=title):
            opened, detail = open_tool_tile(tool_id, title)
            if not opened:
                COVERAGE["tools_failed"].append(tool_id + " (" + detail + ")")
                capture("tools", "tool-" + tool_id + "-missing",
                        ["Library", "Tools", "Search: " + detail], "Search result tile not found")
                return detail
            gate = wait_for_tool_screen(tool_id)
            if gate["failure"] is not None and tool_id != "scan":
                # API 24 sometimes swallows the first tap on a search result (the
                # keyboard/animation eats it). Tap the same row again on the same
                # screen, then, if the tool still has not opened, reopen it once.
                # The positive gate must pass on the final screen either way.
                retry_root = hierarchy()
                retry_row = find(retry_root, rid="swToolLabel") if retry_root else None
                if retry_row is not None:
                    tap_node(retry_root, retry_row)
                    gate = wait_for_tool_screen(tool_id, timeout=8.0)
                if gate["failure"] is not None:
                    back()
                    time.sleep(0.8)
                    retried, _detail = open_tool_tile(tool_id, title)
                    if retried:
                        gate = wait_for_tool_screen(tool_id, timeout=12.0)
            note = None
            # Check the actual chosen preset, not a title/keyword that can match a field
            # or an offscreen catalogue pill. Keep the same required coverage state.
            if tool_id == "passport" and gate["failure"] is None:
                if not passport_preset_bound(hierarchy(), compact=API == "24" and LEG == "small24"):
                    gate = _tool_failure(
                        "passport-preset",
                        "Passport photo did not open with its localized heading and dimensions")
            fallback_used = False
            if tool_id == "scan" and gate["failure"] is not None:
                # The google_apis runner cannot install the Play services scanner
                # module. Follow the app's own documented photo fallback to its
                # real scan review; the GMS error page is never recorded as Scan.
                back()
                time.sleep(1.0)
                fallback_used = scan_photo_fallback()
                if fallback_used:
                    gate = tool_screen_verdict("scan", current_window(), hierarchy())
                    note = ("Play services scanner module unavailable; app's own "
                            "photo-fallback scan review (ScanReviewActivity)")
            picker = gate["screen"] in ("picker", "system picker")
            failed_kind = (gate["failure"] or {}).get("kind", "")
            if picker:
                suffix = "-picker"
            elif failed_kind == "gms-module":
                suffix = "-gms"
            elif failed_kind == "system-screen":
                suffix = "-system"
            else:
                suffix = ""
            record = capture(
                "tools", "tool-" + tool_id + suffix,
                ["Library", "Tools", "Search: " + title, title]
                + (["Picker"] if picker else []),
                "Tile opened its document picker first (labelled picker)" if picker
                else (note or "Tile opened; first screen after launch"),
                tool_id=tool_id, state="tool-" + tool_id)
            # Coverage counts only a real capture of this tool's own screen.
            if capture_succeeded(record):
                COVERAGE["tools_visited"].append(tool_id)
            else:
                COVERAGE["tools_failed"].append(
                    tool_id + " (" + record.get("capture_label", "not opened") + ")")
            if fallback_used:
                discard_staged_scan()
            else:
                dismiss_sheet()
                back()
            return title
        step("tools", "tool-" + tool_id, ["Library", "Tools"], action)


def node_at_bounds(root, bounds):
    if root is None:
        return None
    for node in root.iter("node"):
        if node.get("bounds") == bounds:
            return node
    return None


def picker_items(root):
    """Selectable fictional photos in either the Media picker or DocumentsUI."""
    items = []
    if root is None:
        return items
    for node in root.iter("node"):
        if node.get("clickable") != "true":
            continue
        label = (node.get("text") or "") + " " + (node.get("content-desc") or "")
        media_thumb = any(rid_name(child) == "icon_thumbnail"
                          for child in node.iter("node"))
        if media_thumb or "atlas-photo-" in label:
            items.append(node)
    return items


def wait_for_picker(timeout=12):
    """Modern Media picker or API 24 DocumentsUI image picker."""
    return wait_for_any(({"rid": "picker_tab_recyclerview"},
                         {"desc": "Show roots"}, {"text": "Open from"},
                         {"text": "Recent"}, {"text": "Photos"}), timeout)


def select_picker_photos(count=2):
    """Select the two fictional photos; returns how many were tapped."""
    root = hierarchy()
    if not picker_items(root) and tap({"desc": "Show roots"}, timeout=3):
        for label in ("Recent", "Downloads", "Download", "Pictures", "Images"):
            if wait_for({"text": label}, timeout=3) is not None:
                tap({"text": label}, timeout=3)
                break
        root = hierarchy()
    targets = [(node.get("bounds"), (node.get("text") or "") + " " +
                (node.get("content-desc") or "")) for node in picker_items(root)[:count]]
    tapped = 0
    for bounds, _label in targets:
        fresh = hierarchy()
        node = node_at_bounds(fresh, bounds)
        if node is not None and tap_node(fresh, node):
            tapped += 1
            time.sleep(0.3)
    return tapped


def confirm_picker():
    """Press the picker's Add/Done control, or ENTER if it has no label.

    The Media picker also has a clickable "Selected" checkbox; matching "select"
    here would toggle it instead of the "Add (2)" button (observed in run 1).
    """
    root = hierarchy()
    if root is not None:
        candidates = []
        for node in root.iter("node"):
            if node.get("clickable") != "true":
                continue
            rid = rid_name(node)
            text = (node.get("text") or "").strip().lower()
            score = (2 if re.search(r"(confirm|apply|add|done)", rid, re.I)
                     or text.startswith("add") else
                     1 if text in ("done", "use", "ok", "open") else 0)
            if score:
                candidates.append((score, node))
        if candidates:
            tap_node(root, sorted(candidates, key=lambda pair: -pair[0])[0][1])
            return True
    adb("shell", "input", "keyevent", "KEYCODE_ENTER")
    time.sleep(0.5)
    return False


def walk_deep_tools():
    """Two steps past the first screen for the J1 journeys named in ATLAS-README."""
    def photo_form():
        opened, detail = open_tool_tile("form_ready", "Form photo")
        if not opened:
            return detail
        capture("tools", "tool-form-ready-setup",
                ["Library", "Tools", "Form photo", "Setup"], "J1 setup with presets")
        if not tap({"rid": "formReadyPick"}, timeout=7):
            return "Form photo pick button missing"
        wait_for_picker()
        count = select_picker_photos(1)
        capture("tools", "tool-form-ready-photo-picker",
                ["Library", "Tools", "Form photo", "Pick", "Selected %d" % count],
                "Fictional photo selected in the system picker")
        edit_wants = ({"rid": "formReadyCrop"}, {"rid": "formReadyApplyBar"},
                      {"rid": "formReadyReadout"})
        # A single-photo picker returns on the tap; a multi-photo picker needs Add.
        arrived = wait_for_any(edit_wants, timeout=6)
        if arrived is None:
            confirm_picker()
            arrived = wait_for_any(edit_wants, timeout=15)
        if arrived is None:
            capture("tools", "tool-form-ready-photo-stuck",
                    ["Library", "Tools", "Form photo", "Pick", "open"],
                    "Photo edit screen did not appear")
            return "photo edit screen not reached"
        capture("tools", "tool-form-ready-photo-edit",
                ["Library", "Tools", "Form photo", "Pick", "Photo edit"],
                "J1: fictional photo picked, edit screen reached")
        return "photo edit reached"

    def setup_tool(tool_id, title):
        opened, detail = open_tool_tile(tool_id, title)
        if not opened:
            return detail
        if wait_for_any(({"rid": "toolSetupRun"}, {"rid": "toolSetupScroll"}),
                        timeout=15) is None:
            return "%s setup screen missing" % tool_id
        root = hierarchy()
        fixture = (find(root, regex=FIXTURE) if root else None)
        capture("tools", "tool-%s-setup" % tool_id,
                ["Library", "Tools", title, "Setup"],
                "Fixture source: %s" % ("yes" if fixture else "not visible"))
        scroll_page()
        capture("tools", "tool-%s-options" % tool_id,
                ["Library", "Tools", title, "Setup", "Options"],
                "Setup screen scrolled to the tool options")
        return "%s setup and options captured" % tool_id

    def picker_tool(tool_id, title, arrive_rids, slug):
        opened, detail = open_tool_tile(tool_id, title)
        if not opened:
            return detail
        if wait_for_any(({"rid": "docPickerSheetRoot"}, {"rid": "docPickerName"}),
                        timeout=12) is None:
            return "%s document picker missing" % tool_id
        capture("tools", "tool-%s-picker" % tool_id,
                ["Library", "Tools", title, "Pick a document"])
        node = wait_for({"rid": "docPickerName", "text_contains": FIXTURE}, timeout=6)
        if node is None:
            root = hierarchy()
            node = find(root, text_contains=FIXTURE) if root else None
        if node is None:
            return "fixture not offered by %s picker" % tool_id
        root = hierarchy()
        tap_node(root, find(root, rid="docPickerName", text_contains=FIXTURE) or node)
        time.sleep(1.2)
        if wait_for_any([{"rid": rid} for rid in arrive_rids], timeout=20) is None:
            return "%s editor/grid did not appear" % tool_id
        capture("tools", slug, ["Library", "Tools", title, "Pick " + FIXTURE, "Editor"],
                "Fixture picked; setup/editor screen reached")
        return "%s editor reached" % tool_id

    step("tools", "deep-form-ready", ["Library", "Tools", "Form photo"], photo_form)
    step("tools", "deep-compress", ["Library", "Tools", "Compress"],
         lambda: setup_tool("compress", "Compress"))
    # StampEditorActivity's layout is activity_stamp_editor.xml: stampToolRow / canvas.
    step("tools", "deep-sign", ["Library", "Tools", "Sign"],
         lambda: picker_tool("sign", "Sign", ("stampToolRow", "canvas", "saveCopy"),
                             "tool-sign-editor"))
    step("tools", "deep-redact", ["Library", "Tools", "Redact"],
         lambda: picker_tool("redact", "Redact", ("stampToolRow", "canvas", "saveCopy"),
                             "tool-redact-editor"))
    step("tools", "deep-organize-pages", ["Library", "Tools", "Reorder"],
         lambda: picker_tool("organize_pages", "Reorder",
                             ("ux130_l4_select_pages", VIEWER_ANCHOR, "pageDock"),
                             "tool-organize-pages-grid"))


def own_visible_anchor(root, rid):
    return root is not None and any(
        node.get("package") == PKG and node.get("resource-id") == PKG + ":id/" + rid
        and rect_area(parse_bounds(node.get("bounds")) or (0, 0, 0, 0)) > 0
        for node in root.iter("node"))


def review_photo_anchors(root):
    return all(own_visible_anchor(root, rid) for rid in ("reviewStatus", "saveDock"))


def wait_for_photos_return(timeout=20):
    """Keep the legacy destinations and recognize a staged own-app Scan Review."""
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        root = hierarchy()
        if any(find(root, rid=rid) is not None
               for rid in ("swDocMore", VIEWER_ANCHOR, "toolResultName", "swHomeSearch")):
            return True
        # Do not confuse matching hierarchy nodes under a different top window
        # with the actual post-picker Review; check window only for this route.
        if review_photo_anchors(root) and top_screen(current_window()) == (PKG, "ScanReviewActivity"):
            return True
        time.sleep(0.35)
    return False


def walk_photos():
    """Import both fictional photos through the system photo picker."""
    def action():
        launch()
        if not open_create_sheet():
            return "Create sheet missing"
        if not tap({"rid": "swCreatePhotos"}, timeout=7):
            return "Photos entry missing"
        wait_for_picker()
        count = select_picker_photos(2)
        capture("create", "photos-picker-selected",
                ["Library", "Create", "Photos", "Selected %d" % count],
                "Both fictional photos selected in the system picker")
        confirm_picker()
        arrived = wait_for_photos_return()
        capture("create", "photos-imported",
                ["Library", "Create", "Photos", "Imported %d" % count],
                "Photo picker returned to the app%s" %
                ("" if arrived else " (no app anchor within 20s)"))
        if count < 2:
            return "only %d/2 photos selected" % count
        return "photos imported"
    step("create", "photos-imported", ["Library", "Create", "Photos"], action)


def open_viewer():
    """Reach the fictional document grid from Library (Reader-first opens PdfViewerActivity first)."""
    launch()
    root = hierarchy()
    node = find(root, regex=FIXTURE) if root else None
    if node is None and root:
        node = find(root, text_contains="atlas")
    if node is None:
        return False
    root = hierarchy()
    tap_node(root, find(root, regex=FIXTURE) or find(root, text_contains="atlas"))
    if wait_for({"rid": "readerDockPages"}, timeout=15) is not None:
        tap({"rid": "readerDockPages"}, timeout=6)
    return (wait_for({"rid": "ux130_l4_select_pages"}, timeout=25) is not None
            or wait_for({"rid": VIEWER_ANCHOR}, timeout=8) is not None)


def walk_viewer():
    def open():
        if not open_viewer():
            return "no imported document available"
        record = capture("viewer", "main", ["Library", FIXTURE, "Viewer"], state="viewer-main")
        if not page_art_present(record):
            raise AssertionError("viewer page region is blank (no page art)")
        return "viewer opened"

    step("viewer", "main", ["Library"], open)

    def dock_action(want, slug):
        if not open_viewer():
            return "viewer unavailable for %s" % slug
        if not tap(want, timeout=7):
            return "%s not on screen" % (want.get("desc") or want)
        time.sleep(1.0)
        capture("viewer", slug, ["Library", FIXTURE, "Viewer", slug])
        dismiss_sheet()
        back()
        return slug

    # The viewer dock exposes localized accessibility descriptions, not resource IDs.
    edit_desc = "बदलें और काटें" if LEG == "hindi" else "Edit & crop"
    for english, hindi, slug in (
        ("More", "और", "actions-sheet"),
        ("Edit & crop", "बदलें और काटें", "editor"),
        ("Read text", "लिखा हुआ पढ़ें", "ocr"),
        ("Share", "भेजें", "share-sheet"),
    ):
        desc = hindi if LEG == "hindi" else english
        step("viewer", slug, ["Library", FIXTURE, "Viewer"],
             lambda desc=desc, slug=slug: dock_action({"desc": desc}, slug))

    def editor_row():
        if not open_viewer():
            return "viewer unavailable"
        if not tap({"desc": edit_desc}, timeout=7):
            return "editor unavailable"
        if wait_for({"rid": "pageDock"}, timeout=12) is None:
            return "editor tools row missing"
        capture("viewer", "editor-tools", ["Library", FIXTURE, "Viewer", "Edit & crop"])
        presets = wait_for({"rid": "cropPresets"}, timeout=5)
        if presets is not None:
            scroll_node(presets, horizontal=True)
            capture("viewer", "editor-tools-scrolled",
                    ["Library", FIXTURE, "Viewer", "Edit & crop", "Presets scrolled"])
        back()
        return "editor tools row captured"

    step("viewer", "editor-tools", ["Library", FIXTURE, "Viewer"], editor_row)

    def selection():
        if not open_viewer():
            return "viewer unavailable"
        if not tap({"rid": "ux130_l4_select_pages"}, timeout=7):
            return "Select pages control missing"
        time.sleep(0.8)
        capture("viewer", "select-pages", ["Library", FIXTURE, "Viewer", "Select pages"])
        tap({"rid": "btnSelAll"}, timeout=4)
        time.sleep(0.4)
        capture("viewer", "select-pages-actions",
                ["Library", FIXTURE, "Viewer", "Select pages", "Actions"])
        tap({"rid": "btnSelClose"}, timeout=4)
        return "selection captured"

    step("viewer", "select-pages", ["Library", FIXTURE, "Viewer"], selection)
    recover("after viewer walk")


def walk_vault():
    def action():
        launch()
        tap({"rid": "cyb_lib_locked_chip"}, timeout=8)
        time.sleep(1.0)
        capture("vault", "entry", ["Library", "Locked chip", "Open Vault"])
        if tap({"rid": "vaultSetupButton"}, timeout=6):
            time.sleep(0.8)
            capture("vault", "passcode-setup",
                    ["Library", "Locked chip", "Open Vault", "Set up passcode"],
                    "Stopped at passcode setup; no secret entered")
            dismiss_sheet()
        back()
        return "vault entry captured, stopped before any secret"
    step("vault", "entry", ["Library", "Locked chip"], action)


def settings_sample_me_ready(root, window):
    return (top_screen(window) == (PKG, "ShellActivityCyan")
            and own_visible_anchor(root, "swMeList") and own_visible_anchor(root, "swMeSettings")
            and find(root, rid="swSheetRoot") is None)


def enter_settings_sample(reuse_me):
    """Each sample opens a fresh Settings screen; cold start only if needed."""
    if reuse_me and settings_sample_me_ready(hierarchy(), current_window()):
        if (tap({"rid": "swMeSettings"}, timeout=7)
                and wait_activity("SettingsActivity", timeout=6)
                and top_screen(current_window()) == (PKG, "SettingsActivity")):
            return True
    launch()
    tap({"rid": "swNavMe"}, timeout=8)
    return tap({"rid": "swMeSettings"}, timeout=7)


def walk_me():
    def pro():
        launch()
        tap({"rid": "swNavMe"}, timeout=8)
        wait_for({"rid": "swMeList"}, timeout=12)
        if tap({"rid": "swMePro"}, timeout=6):
            wait_for({"rid": "swProScreen"}, timeout=10)
            capture("me", "pro", ["Library", "Me", "Pro"])
            tap({"rid": "swProClose"}, timeout=4)
        return "pro screen"

    step("me", "pro", ["Library", "Me"], pro)

    def backup():
        launch()
        tap({"rid": "swNavMe"}, timeout=8)
        if not tap({"rid": "swMeBackup"}, timeout=7):
            return "Backup row missing"
        time.sleep(1.0)
        capture("backup", "screen", ["Library", "Me", "Backup & restore"])
        if tap({"rid": "backupNow"}, timeout=6):
            wait_for({"rid": "swSheetRoot"}, timeout=6)
            capture("backup", "create-choice-sheet",
                    ["Library", "Me", "Backup & restore", "Create backup"],
                    "Choice sheet only; no passphrase entered")
            dismiss_sheet()
        back()
        return "backup screen captured"

    step("backup", "screen", ["Library", "Me"], backup)

    def trash():
        launch()
        tap({"rid": "swNavMe"}, timeout=8)
        if tap({"rid": "swMeTrash"}, timeout=6):
            time.sleep(0.9)
            capture("me", "trash", ["Library", "Me", "Trash"])
            back()
        return "trash"

    step("me", "trash", ["Library", "Me"], trash)

    def about():
        launch()
        tap({"rid": "swNavMe"}, timeout=8)
        if tap({"rid": "swMeAbout"}, timeout=6):
            wait_for({"rid": "swSheetRoot"}, timeout=6)
            capture("me", "about-sheet", ["Library", "Me", "About"])
            dismiss_sheet()
        return "about sheet"

    step("me", "about-sheet", ["Library", "Me"], about)

    settings_rows = (
        ("rowTheme", "theme-sheet"), ("rowFont", "font-sheet"),
        ("rowTextSize", "text-size-sheet"), ("rowLanguage", "language-sheet"),
        ("rowViewer", "viewer-sheet"), ("rowPrivacy", "privacy-sheet"),
        ("rowAbout", "about-row-sheet"),
    )
    for index, (rid, slug) in enumerate(settings_rows):
        def action(rid=rid, slug=slug, reuse_me=index > 0):
            if not enter_settings_sample(reuse_me):
                return "Settings row missing"
            wait_for({"rid": "rowLanguage"}, timeout=12)
            capture("settings", "screen", ["Library", "Me", "Settings"])
            if not tap({"rid": rid}, timeout=6):
                return "%s missing" % rid
            time.sleep(0.9)
            capture("settings", slug, ["Library", "Me", "Settings", slug])
            dismiss_sheet()
            back()
            return slug
        step("settings", slug, ["Library", "Me", "Settings"], action)




# ------------------------------------------------------------ journey plugins
# A lane adds a walker as tools/e2e/journeys/<name>.py with walk(ctx) instead of
# editing this core file. See tools/e2e/journeys/README.md for the ctx helpers.
def wait_activity(name, timeout=10.0):
    """Wait until the top activity has this simple name (bounded)."""
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        _package, activity = top_screen(current_window())
        if activity == name:
            return True
        time.sleep(0.4)
    return False


def scan_photo_fallback():
    """The app's own no-scanner path: Create > Photos -> ScanReviewActivity.

    The google_apis runner cannot install the Play services document-scanner
    module, so the GMS page is never the Scan screen. The app documents the
    gallery route on its own "Scanner not available" sheet; following it reaches
    the app's real scan review. The capture says exactly that.
    """
    launch()
    if not open_create_sheet():
        return False
    if not tap({"rid": "swCreatePhotos"}, timeout=8):
        return False
    if wait_for_picker() is None:
        return False
    select_picker_photos(1)
    confirm_picker()
    return wait_activity("ScanReviewActivity", timeout=25)


def discover_journeys(folder=None):
    """(plugins, failures): every journeys/*.py with a callable walk(ctx)."""
    folder = Path(folder) if folder is not None else HERE / "journeys"
    plugins, failures = [], []
    if not folder.is_dir():
        return plugins, failures
    for path in sorted(folder.glob("*.py")):
        if path.name.startswith("_"):
            continue
        spec = importlib.util.spec_from_file_location("atlas_journey_" + path.stem, path)
        if spec is None or spec.loader is None:
            failures.append((path.stem, "cannot load %s" % path))
            continue
        module = importlib.util.module_from_spec(spec)
        try:
            spec.loader.exec_module(module)
        except Exception as exc:  # noqa: BLE001 - one broken plugin must not hide others
            failures.append((path.stem, "%s: %s" % (type(exc).__name__, exc)))
            continue
        if callable(getattr(module, "walk", None)):
            plugins.append((path.stem, module))
        else:
            failures.append((path.stem, "no callable walk(ctx)"))
    return plugins, failures


def journeys_need_old_apk(folder=None):
    """True when any journey plugin declares NEEDS_OLD_APK = True.

    The CI atlas build jobs call this (`python3 tools/e2e/atlas.py --needs-old-apk`)
    so a normal run never pays for the 1.3.0 downgrade APK.
    """
    plugins, _failures = discover_journeys(folder)
    return any(getattr(module, "NEEDS_OLD_APK", False) for _name, module in plugins)


class JourneyContext:
    """The stable helpers a journey plugin may use (see journeys/README.md)."""

    def __init__(self, name="journey"):
        self.name = name
        # Same applicationId (com.scanwhirl.app.test) and same CI debug key as
        # the APK under test, so a downgrade install (-r -d) is allowed.
        self.apk_path = APK
        self.old_apk_path = OLD_APK

    # -- navigation
    def tap(self, rid=None, text=None, desc=None, regex=None, timeout=8.0):
        want = {}
        for key, value in (("rid", rid), ("text", text), ("desc", desc),
                           ("regex", regex)):
            if value is not None:
                want[key] = value
        if not want:
            raise ValueError("tap needs one of rid/text/desc/regex")
        return tap(want, timeout)

    def wait_for(self, rid=None, text=None, desc=None, regex=None, timeout=8.0):
        want = {}
        for key, value in (("rid", rid), ("text", text), ("desc", desc),
                           ("regex", regex)):
            if value is not None:
                want[key] = value
        if not want:
            raise ValueError("wait_for needs one of rid/text/desc/regex")
        return wait_for(want, timeout)

    def wait_activity(self, name, timeout=10.0):
        return wait_activity(name, timeout)

    def back(self):
        back()

    def close_ime(self):
        return close_ime()

    def launch(self):
        return launch()

    def adb(self, *args, timeout=45, binary=False, check=False):
        """One counted adb call; the guard runs here too, not only in main()."""
        assert_ci_emulator()
        return adb(*args, timeout=timeout, binary=binary, check=check)

    def sleep(self, seconds):
        time.sleep(seconds)

    def hierarchy(self, force=False):
        return hierarchy(force=True) if force else hierarchy()

    def current_window(self):
        return current_window()

    def open_tool_tile(self, tool_id, title):
        return open_tool_tile(tool_id, title)

    def open_create_sheet(self):
        return open_create_sheet()

    def dismiss_sheet(self):
        return dismiss_sheet()

    def import_fixture(self):
        return import_fixture()

    def wait_for_picker(self, timeout=12):
        return wait_for_picker(timeout)

    def tab_to_fixture(self, name=FIXTURE_PDF, tries=10):
        """Bounded TAB-until-focused picker; True only when the fixture is focused."""
        return tab_to_fixture(tries, name)

    def type_text(self, text):
        """Type into the focused field: ADBKeyBoard when active (exact Hindi),
        otherwise the harness's normal ASCII typing."""
        if ADBKEYBOARD["active"]:
            return type_with_adbkeyboard(text)
        return type_text(text)

    def type_keys(self, text):
        return type_keys(text)

    def scroll_page(self, up=False):
        return scroll_page(up=up)

    def scroll_node(self, node, up=False, horizontal=False):
        return scroll_node(node, up=up, horizontal=horizontal)

    def find(self, root, **want):
        return find(root, **want)

    def tap_node(self, root, node):
        return tap_node(root, node)

    def wait_for_any(self, wants, timeout=12.0):
        return wait_for_any(wants, timeout)

    def select_picker_photos(self, count=2):
        return select_picker_photos(count)

    def confirm_picker(self):
        return confirm_picker()

    def recover(self, reason):
        return recover(reason)

    # -- evidence
    def step(self, area, slug, path, action, required=True):
        return step(area, slug, path, action, required=required)

    def capture(self, area, slug, path, note=None, tool_id=None, state=None,
                image_bytes=None):
        return capture(area, slug, path, note, tool_id=tool_id, state=state,
                       image_bytes=image_bytes)

    def capture_tool(self, tool_id, title, area="journeys", note=None, state=None):
        """Capture the tool screen with the positive-open gate; (record, reached).

        Pass ``state=`` to satisfy a declared REQUIRED state from this capture.
        """
        record = capture(area, "tool-" + tool_id, ["Journey", title], note,
                         tool_id=tool_id, state=state)
        return record, capture_succeeded(record)

    def tool_screen_verdict(self, tool_id, window=None, root=None):
        return tool_screen_verdict(tool_id, window or current_window(),
                                   hierarchy() if root is None else root)

    def deadline_reached(self):
        return (time.monotonic() - STARTED) / 60 > MAX_MINUTES


def select_journeys(plugins, requested, failures=()):
    """(selected plugins, required errors) for a full or targeted run.

    A requested name that is not a discovered plugin must fail the leg: a typo
    would otherwise run only the core smoke and report a green targeted run.
    """
    requested = tuple(requested)
    available = {name for name, _module in plugins}
    broken = {name for name, _detail in failures}
    selected = [(name, module) for name, module in plugins
                if not requested or name in requested]
    errors = []
    for name in requested:
        if name in available:
            continue
        if name in broken:
            detail = ("requested journey %r failed to load; fix the plugin "
                      "problem reported above" % name)
        else:
            detail = ("requested journey %r was not found; available journeys: %s"
                      % (name, ", ".join(sorted(available)) or "none"))
        errors.append({"slug": "journey-" + name, "error": detail,
                       "required": True, "trace": ""})
    return selected, errors


def register_journey_states(plugins):
    """Register each selected plugin's REQUIRED/OPTIONAL state declarations."""
    for name, module in plugins:
        legs = tuple(getattr(module, "LEGS", ()) or ()) or None
        for optional, attr in ((False, "REQUIRED"), (True, "OPTIONAL")):
            for decl in getattr(module, attr, []):
                data = dict(decl)
                data.setdefault("legs", legs)
                data.setdefault("modes", ("full", "targeted"))
                data["optional"] = optional
                unknown = set(data) - {"name", "optional", "legs", "modes", "activity",
                                       "root", "text", "package", "tool",
                                       "system_picker", "fallback_sheet", "hindi",
                                       "system_activity_hints"}
                if unknown:
                    raise KeyError("journey %s declares unknown state keys %s"
                                   % (name, sorted(unknown)))
                try:
                    declare_state(**data)
                except KeyError as exc:
                    raise KeyError("journey %s: %s" % (name, exc)) from exc
        for group in getattr(module, "MUST_DIFFER", []):
            names = tuple(group)
            if len(names) < 2:
                raise KeyError("journey %s must_differ needs a pair or group" % name)
            for state in names:
                if state in OPTIONAL_STATES:
                    raise KeyError("journey %s must_differ names optional state %r"
                                   % (name, state))
                if state not in REQUIRED_STATES:
                    raise KeyError("journey %s must_differ names undeclared state %r"
                                   % (name, state))
            for first in range(len(names)):
                for second in range(first + 1, len(names)):
                    MUST_DIFFER.add(frozenset((names[first], names[second])))


def walk_journeys(plugins):
    """Run the selected journey plugins after the core walks (deadline-aware)."""
    for name, module in plugins:
        if getattr(module, "NEEDS_OLD_APK", False) and not (
                OLD_APK and Path(OLD_APK).is_file()):
            detail = ("NEEDS_OLD_APK is True but OLD_APK is not a file (%r); "
                      "the atlas build must publish the 1.3.0 APK" % (OLD_APK,))
            ERRORS.append({"slug": "journey-" + name, "error": detail,
                           "required": True, "trace": ""})
            print("journey FAILED: %s %s" % (name, detail), flush=True)
            continue
        legs = tuple(getattr(module, "LEGS", ()) or ())
        if legs and LEG not in legs:
            print("journey %s does not run on the %s leg" % (name, LEG), flush=True)
            continue
        if (time.monotonic() - STARTED) / 60 > MAX_MINUTES:
            detail = "atlas deadline reached before journey %s" % name
            ERRORS.append({"slug": "journey-" + name, "error": detail,
                           "required": True, "trace": ""})
            print("journey FAILED: %s %s" % (name, detail), flush=True)
            continue
        try:
            module.walk(JourneyContext(name))
            print("journey ok: %s" % name, flush=True)
        except Exception as exc:  # noqa: BLE001 - a plugin must not stop the walk
            detail = "%s: %s" % (type(exc).__name__, exc)
            ERRORS.append({"slug": "journey-" + name, "error": detail,
                           "required": True,
                           "trace": traceback.format_exc()[-1200:]})
            print("journey FAILED: %s %s" % (name, detail), flush=True)


# ---------------------------------------------------------------- report output
def collect_crashes():
    """Save the crash buffer and parse FATAL EXCEPTION blocks into findings."""
    raw = ""
    for args in (("logcat", "-d", "-b", "crash", "-v", "epoch"),
                 ("logcat", "-d", "-v", "epoch")):
        try:
            raw = adb(*args, timeout=35)
            if raw and "FATAL EXCEPTION" in raw:
                break
        except Exception:  # noqa: BLE001 - a missing buffer is not an app finding
            raw = ""
    (OUT / "atlas-crash-log.txt").write_text(raw, encoding="utf-8", errors="replace")
    seen = set()
    for finding in parse_crash_log(raw, SCREENS):
        key = finding["top"].splitlines()[0][:180]
        if key not in seen:
            seen.add(key)
            CRASHES.append(finding)
    print("crash findings: %d" % len(CRASHES), flush=True)
    return len(CRASHES)


def write_outputs():
    by_flag = {
        key: sum(len(s["flags"][key]) if isinstance(s["flags"][key], list)
                 else (1 if s["flags"][key] else 0) for s in SCREENS)
        for key in ("small_targets", "clipped_text", "overlaps",
                    "multiple_primaries", "verbose_instructions")
    }
    worst = [{"slug": s["slug"], "area": s["area"], "score": s["score"],
              "flags": {k: (len(v) if isinstance(v, list) else v.get("words", 0))
                        for k, v in s["flags"].items() if v}}
             for s in sorted(SCREENS, key=lambda s: -s["score"])[:10]]
    capture_verdict = "FAIL" if CAPTURE_FAILURES else "PASS"
    verdict_wall = time.time()
    push_at = parse_timestamp(PUSH_AT_RAW)
    timing = {
        "push_at": PUSH_AT_RAW or None,
        "leg_started_at": iso_utc(STARTED_WALL),
        "verdict_at": iso_utc(verdict_wall),
        "leg_minutes": round((verdict_wall - STARTED_WALL) / 60, 1),
        "push_to_verdict_minutes": (round((verdict_wall - push_at) / 60, 1)
                                    if push_at is not None else None),
    }
    declared = [decl for decl in REQUIRED_STATES.values()
                if state_decl_applies(decl, LEG, MODE)]
    results = [STATE_RESULTS[decl["name"]] for decl in declared
               if decl["name"] in STATE_RESULTS]
    optional_declared = [decl for decl in OPTIONAL_STATES.values()
                         if state_decl_applies(decl, LEG, MODE)]
    optional_results = [STATE_RESULTS[decl["name"]] for decl in optional_declared
                        if decl["name"] in STATE_RESULTS]
    provenance = build_provenance()
    report = {
        "leg": LEG, "api": API, "sha": provenance["commit"] or "unknown",
        "device": (adb("shell", "getprop", "ro.product.model") if SERIAL else "unknown"),
        "generated_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
        "density": round(DENSITY, 3), "screen_size": [WIDTH, HEIGHT],
        "dp_width": round(dp_width(WIDTH, DENSITY), 1),
        "expected_dp_width": EXPECT_DP_WIDTH or None,
        "elapsed_minutes": round((time.monotonic() - STARTED) / 60, 1),
        "timing": timing,
        "mode": {"name": MODE, "scope": SCOPE, "journeys": list(JOURNEY_FILTER),
                 "merge_evidence": MODE == "full" and SCOPE == "full"},
        "provenance": provenance,
        "ime_helper": ({"name": "ADBKeyBoard", "sha256": ADBKEYBOARD["sha256"],
                        "licence": ADBKEYBOARD_LICENCE,
                        "installed": ADBKEYBOARD["installed"],
                        "original": ADBKEYBOARD["original"],
                        "restored_to": ADBKEYBOARD["restored_to"],
                        "restored_ok": ADBKEYBOARD["restored_ok"],
                        "active_at_end": ADBKEYBOARD["active"]}
                       if LEG == "hindi" else None),
        "adb_calls": ADB_CALLS,
        "screens": SCREENS, "coverage": COVERAGE, "navigation_errors": ERRORS,
        "hindi_labels": HINDI_NODES, "hindi_ratio": HINDI_RATIO,
        "anrs": [{k: v for k, v in item.items() if k != "_t"} for item in ANRS],
        "crashes": CRASHES,
        "required": {"declared": declared, "results": results,
                     "must_differ": sorted((sorted(pair) for pair in MUST_DIFFER),
                                           key=lambda pair: pair),
                     "missing": [d["name"] for d in declared
                                 if d["name"] not in STATE_RESULTS],
                     "failed": [r["name"] for r in results
                                if r.get("status") != "captured"]},
        "optional": {"declared": optional_declared, "results": optional_results},
        "capture": {"verdict": capture_verdict, "failures": CAPTURE_FAILURES,
                    "secure_by_design": [s["slug"] for s in SCREENS if s["secure"]]},
        "totals": {"screens": len(SCREENS), "secure": sum(1 for s in SCREENS if s["secure"]),
                   "system_dialogs_dismissed": DIALOGS,
                   "anrs": len(ANRS), "crashes": len(CRASHES),
                   "capture_failures": len(CAPTURE_FAILURES),
                   "tools_visited": len(COVERAGE["tools_visited"]),
                   "tools_failed": len(COVERAGE["tools_failed"]),
                   "by_flag": by_flag, "worst": worst},
    }
    reasons = report_failures(
        report, leg=LEG, mode=MODE,
        expected_commit=provenance["commit"] or None,
        expected_dp_width=EXPECT_DP_WIDTH, out_dir=OUT)
    infos = report_infos(report)
    verdict = {"status": "PASS" if not reasons else "FAIL",
               "reasons": reasons, "infos": infos,
               "merge_evidence": report["mode"]["merge_evidence"]}
    report["verdict"] = verdict
    (OUT / "report.json").write_text(json.dumps(report, indent=2, ensure_ascii=False),
                                     encoding="utf-8")

    doc = ["<!doctype html><html><head><meta charset='utf-8'>",
           "<meta name='viewport' content='width=device-width,initial-scale=1'>",
           "<title>ScanWhirl screen atlas - %s</title>" % html.escape(LEG),
           "<style>body{font:14px system-ui,sans-serif;background:#0b1116;color:#e7f2f7;"
           "margin:20px}h1,h2{color:#5ff}a{color:#5ff}section{margin:24px 0}"
           ".grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(250px,1fr));gap:14px}"
           ".card{background:#14202a;border:1px solid #27404d;border-radius:10px;padding:10px}"
           ".card img{width:100%;border-radius:6px;background:#000}.card b{display:block;margin:6px 0}"
           ".path{color:#9fb3bf;font-size:12px;word-break:break-word}.flag{color:#ffb86b;font-size:12px}"
           ".secure{color:#8fd3ff}.failure{color:#ff7b7b;font-weight:bold}table{border-collapse:collapse}td,th{padding:4px 10px;border:1px solid #27404d}"
           "</style></head><body>",
           "<h1>ScanWhirl screen atlas - %s (API %s)</h1>" % (html.escape(LEG), html.escape(str(API))),
           "<p>%d screens, %d secure (by design), %d capture failures, "
            "%d system dialogs dismissed, %.1f min. "
           "Density %.2f, %dx%d (%.1f dp). Commit %s.</p>" % (
               len(SCREENS), report["totals"]["secure"],
                report["totals"]["capture_failures"], DIALOGS,
               report["elapsed_minutes"], DENSITY, WIDTH, HEIGHT,
               report["dp_width"], html.escape(str(report["sha"])[:12])),
           "<p>Mode: <b>%s</b>/<b>%s</b>%s. Merge evidence: <b>%s</b>.</p>" % (
               html.escape(MODE), html.escape(SCOPE),
               "" if not JOURNEY_FILTER else " (journeys: " + html.escape(
                   ", ".join(JOURNEY_FILTER)) + ")",
               "yes" if (MODE == "full" and SCOPE == "full")
               else "no - correction round / supplementary provider"),
           "<p>Leg report: <b class='%s'>%s</b> - every required state must be "
            "reached and captured; %d/%d required states, %d reasons.</p>" % (
               "failure" if verdict["status"] == "FAIL" else "secure",
               verdict["status"], len(results), len(declared), len(reasons)),
           "<p>Tool coverage: <b>%d/%d</b> reached%s</p>" % (
               len(COVERAGE["tools_visited"]), COVERAGE["tools_total"],
               ("" if not COVERAGE["tools_failed"] else " - failed: " + html.escape(
                   ", ".join(COVERAGE["tools_failed"])))),
           "<h2>Verdict reasons (%d)</h2><ul>" % len(reasons)]
    for reason in reasons:
        doc.append("<li class='failure'>%s</li>" % html.escape(reason))
    doc.append("</ul>")
    if infos:
        doc.append("<h2>INFO (does not fail the leg)</h2><ul>")
        for info in infos:
            doc.append("<li>%s</li>" % html.escape(info))
        doc.append("</ul>")
    doc.append("<h2>Required states (%d/%d)</h2><table>"
               "<tr><th>state</th><th>status</th><th>evidence</th></tr>"
               % (len(results), len(declared)))
    for rec in results:
        doc.append("<tr><td>%s</td><td class='%s'>%s</td><td>%s</td></tr>" % (
            html.escape(rec["name"]),
            "" if rec["status"] == "captured" else "failure", rec["status"],
            html.escape((rec.get("activity") or "") + " " + (rec.get("detail") or "")
                        + " " + (rec.get("sha256") or "")[:12])))
    doc.append("</table><h2>Capture failures (%d)</h2><ul>" % len(CAPTURE_FAILURES))
    for failure in CAPTURE_FAILURES:
        doc.append("<li class='failure'>%s / %s: %s (%s attempts)</li>" % (
            html.escape(failure["area"]), html.escape(failure["slug"]),
            html.escape(failure["detail"]), failure["attempts"]))
    doc.append("</ul><h2>Flags by type</h2><table><tr><th>check</th><th>hits</th></tr>")
    for key, count in by_flag.items():
        doc.append("<tr><td>%s</td><td>%d</td></tr>" % (html.escape(key), count))
    doc.append("</table><h2>Worst 10 screens</h2><ol>")
    for item in worst:
        doc.append("<li>%s (%s) - score %d: %s</li>" % (
            html.escape(item["slug"]), html.escape(item["area"]), item["score"],
            html.escape(json.dumps(item["flags"]))))
    doc.append("</ol>")
    doc.append("<h2>ANRs (%d) - recovered, reported separately from layout flags</h2><ul>" % len(ANRS))
    for finding in ANRS:
        doc.append("<li>%s: <b>%s</b> in %s screen / %s step - <a href='%s'>evidence</a></li>" % (
            html.escape(finding["app"]), html.escape(finding["title"]),
            html.escape(finding["screen"]), html.escape(finding["step"]),
            html.escape(finding["evidence"])))
    doc.append("</ul><h2>App crashes (%d)</h2><ul>" % len(CRASHES))
    for finding in CRASHES:
        doc.append("<li>%s near %s screen%s</li>" % (
            html.escape(finding["app"]), html.escape(finding["screen"]),
            ": %s" % html.escape(finding["top"].splitlines()[0][:160])
            if finding["top"] else ""))
    doc.append("</ul>")
    areas = {}
    for screen in SCREENS:
        areas.setdefault(screen["area"], []).append(screen)
    for area in sorted(areas):
        doc.append("<section><h2>%s</h2><div class='grid'>" % html.escape(area))
        for screen in areas[area]:
            doc.append("<div class='card'><a href='%s'><img src='%s' loading='lazy' alt='%s'></a>"
                       "<b>%03d %s</b><div class='path'>%s</div>" % (
                           html.escape(screen["xml"]), html.escape(screen["png"]),
                           html.escape(screen["slug"]), screen["n"],
                           html.escape(screen["slug"]), html.escape(screen["path"])))
            if screen["secure"]:
                doc.append("<div class='secure'>secure (by design) - %s; black/empty "
                           "screenshot expected, not a defect</div>" %
                           html.escape(screen["secure_reason"] or "FLAG_SECURE"))
            if screen["capture_status"] == "capture-failed":
                doc.append("<div class='failure'>CAPTURE FAILURE: %s</div>" %
                           html.escape(screen["capture_label"]))
            for key, value in screen["flags"].items():
                if not value:
                    continue
                count = len(value) if isinstance(value, list) else value.get("words", 0)
                doc.append("<div class='flag'>%s (%s): %s</div>" % (
                    html.escape(key), count,
                    html.escape(json.dumps(value[:3] if isinstance(value, list) else value))))
            if screen["note"]:
                doc.append("<div class='path'>%s</div>" % html.escape(screen["note"]))
            doc.append("</div>")
        doc.append("</div></section>")
    doc.append("</body></html>")
    (OUT / "index.html").write_text("\n".join(doc), encoding="utf-8")

    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as handle:
            handle.write("\n### Atlas %s (%s)\n\n- screens: %d\n- secure (by design): %d\n"
                         "- leg verdict: %s (%d reasons, %d required states, %d missing)\n"
                         "- mode: %s/%s%s (merge evidence: %s)\n"
                         "- timing: leg %.1f min; push-to-verdict %s\n"
                         "- flags: %s\n- width: %.1f dp (%dx%d at %.2f)\n"
                         "- tools reached: %d/%d%s\n- navigation errors: %d\n"
                         "- adb calls: %d\n- ANRs (recovered): %d\n- crashes: %d\n"
                         "- INFO: %s\n" % (
                             LEG, API, len(SCREENS), report["totals"]["secure"],
                             verdict["status"], len(reasons), len(declared),
                             len(report["required"]["missing"]),
                             MODE, SCOPE,
                             ("" if not JOURNEY_FILTER else " " + ",".join(JOURNEY_FILTER)),
                             "yes" if (MODE == "full" and SCOPE == "full") else "no",
                             timing["leg_minutes"],
                             ("%.1f min" % timing["push_to_verdict_minutes"]
                              if timing["push_to_verdict_minutes"] is not None else "n/a"),
                             by_flag,
                             report["dp_width"], WIDTH, HEIGHT, DENSITY,
                             len(COVERAGE["tools_visited"]), COVERAGE["tools_total"],
                             ("" if not COVERAGE["tools_failed"] else
                              " (failed: %s)" % "; ".join(COVERAGE["tools_failed"])),
                             len(ERRORS), ADB_CALLS, len(ANRS), len(CRASHES),
                             ("; ".join(verdict["infos"]) if verdict["infos"] else "none")))
            for reason in reasons[:20]:
                handle.write("- FAIL: %s\n" % reason)
    print(json.dumps({"screens": len(SCREENS), "by_flag": by_flag,
                      "tools": len(COVERAGE["tools_visited"]),
                      "errors": len(ERRORS), "verdict": verdict["status"],
                      "reasons": len(reasons), "mode": MODE,
                      "adb_calls": ADB_CALLS,
                      "capture_failures": len(CAPTURE_FAILURES)}, sort_keys=True), flush=True)
    return verdict


# ------------------------------------------------------------------------- main
def run_leg_teardown():
    """Undo LEG_SETUP after the walk (e.g. reset wm size/density on a throwaway emulator)."""
    command = os.environ.get("LEG_TEARDOWN", "").strip()
    if not command:
        return
    try:
        result = subprocess.run(["bash", "-c", command], timeout=90,
                                stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        print("leg teardown exit=%d %s" % (
            result.returncode,
            result.stdout.decode("utf-8", "replace").strip()[:300]), flush=True)
    except Exception as exc:  # noqa: BLE001 - teardown is best effort
        print("leg teardown failed: %s" % exc, flush=True)


def main():
    global HINDI_NODES, HINDI_RATIO
    # A plugin that still writes `import atlas` must get THIS module, not a
    # second copy with separate SCREENS/STATE_RESULTS.
    sys.modules.setdefault("atlas", sys.modules[__name__])
    # CI build jobs probe this before spending minutes on the 1.3.0 APK.
    if "--needs-old-apk" in sys.argv:
        print("true" if journeys_need_old_apk() else "false")
        return 0
    if not ci_runner():
        raise AssertionError("CI-only: atlas never runs on a local/physical device")
    if not SERIAL:
        raise AssertionError("Emulator serial required (ANDROID_SERIAL=emulator-N)")
    if adb("shell", "getprop", "ro.kernel.qemu") != "1":
        raise AssertionError("Not an emulator")
    devices = adb("devices")
    if len(re.findall(r"^emulator-\d+\s+device\r?$", devices, re.M)) != 1:
        raise AssertionError("Atlas requires exactly one booted emulator")
    OUT.mkdir(parents=True, exist_ok=True)
    adb_ok("logcat", "-c")
    device_size_and_density()
    measured_dp = dp_width(WIDTH, DENSITY)
    print("atlas leg=%s api=%s mode=%s device=%s %dx%d density=%.2f dp_width=%.1f" % (
        LEG, API, MODE, adb("shell", "getprop", "ro.product.model"),
        WIDTH, HEIGHT, DENSITY, measured_dp), flush=True)

    declare_core_states()
    plugins, plugin_failures = discover_journeys()
    for name, detail in plugin_failures:
        ERRORS.append({"slug": "journey-" + name, "error": detail,
                       "required": True, "trace": ""})
        print("journey plugin problem: %s %s" % (name, detail), flush=True)
    selected, journey_errors = select_journeys(plugins, JOURNEY_FILTER,
                                               plugin_failures)
    ERRORS.extend(journey_errors)
    for error in journey_errors:
        print("journey FAILED: %s %s" % (error["slug"], error["error"]), flush=True)
    register_journey_states(selected)

    width_ok = (not EXPECT_DP_WIDTH
                or abs(measured_dp - EXPECT_DP_WIDTH) <= 1.0)
    record_state("leg-width", width_ok, "%.1f dp" % measured_dp, window="")
    if not width_ok:
        CAPTURE_FAILURES.append({
            "kind": "wrong-width", "attempts": 1, "leg": LEG, "slug": "leg-width",
            "area": "leg", "png": "", "window": current_window(),
            "detail": ("leg is %.1f dp wide (%dx%d at %.2f density); expected %.0f ±1"
                       % (measured_dp, WIDTH, HEIGHT, DENSITY, EXPECT_DP_WIDTH)),
        })

    try:
        if LEG == "light":
            # The app defaults to dark; the light leg must switch with the real
            # UI toggle before any baseline capture (never by injecting a pref).
            step("shell", "light-theme", ["Library"], ensure_light_theme)
        step("fixtures", "seed", [], lambda: seed())
        if LEG == "hindi":
            step("locale", "hindi", ["Library", "Me", "Settings", "Language"],
                 ensure_hindi_locale)
            root = hierarchy()
            HINDI_NODES = hindi_node_count(root)
            HINDI_RATIO = hindi_ratio(root)
            if not hindi_active(root):
                # The capture above records locale-hindi as a failed state; this
                # is the leg-level print, not a second failure entry.
                print("HINDI LEG FAILED: not Hindi", flush=True)
        if MODE == "targeted":
            # Correction rounds: a short core smoke, then only the named plugins.
            step("shell", "smoke-launch", [], lambda: launch() and "launched")
            walk_tabs()
            if any(getattr(module, "NEEDS_FIXTURE", False)
                   for _name, module in selected):
                # A plugin that declares NEEDS_FIXTURE gets the imported PDF.
                step("import", "fixture", ["Library", "Create", "Import PDF"],
                     import_fixture)
        else:
            step("import", "fixture", ["Library", "Create", "Import PDF"], import_fixture)
            walk_library()
            walk_tabs()
            try:
                if LEG == "hindi":
                    activate_adb_keyboard()
                walk_tools()
                walk_deep_tools()
            finally:
                if LEG == "hindi":
                    restore_adb_keyboard()
            walk_viewer()
            walk_vault()
            walk_journeys(selected)
            if SCOPE == "full":
                walk_me()
                walk_photos()
        if MODE == "targeted":
            walk_journeys(selected)
        # The last flow (Photos) can leave the system picker on top; the declared
        # final state is the app's own shell, so land on Library first.
        def final_launch():
            if not launch():
                raise RuntimeError("relaunch for the final state failed")
            tap({"rid": "swNavLibrary"}, timeout=5)
            if not library_top():
                raise RuntimeError("final Library home did not reach the top")
            return "library home at top"

        step("shell", "final-launch", [], final_launch)
        capture("shell", "final", ["Library"], "Final state after the walk",
                state="shell-final")
    finally:
        try:
            logs = adb("logcat", "-d", "-v", "brief", timeout=30)
            (OUT / "atlas-logcat.txt").write_text(logs, encoding="utf-8", errors="replace")
        except Exception:  # noqa: BLE001 - the report must survive a logcat failure
            traceback.print_exc()
        try:
            collect_crashes()
        except Exception:  # noqa: BLE001
            traceback.print_exc()
        run_leg_teardown()
        restore_adb_keyboard()
        verdict = write_outputs()
    return 0 if verdict["status"] == "PASS" else 2


if __name__ == "__main__":
    raise SystemExit(main())
