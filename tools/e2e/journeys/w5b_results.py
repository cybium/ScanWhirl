"""Journey plugin: the W5b shared result screen, reached through real tools.

Only the documented `ctx` helpers from tools/e2e/journeys/README.md are used.

* PDF result: Compress the imported fictional fixture, selected EXPLICITLY by name.
* Image result: Form photo -> the seeded fictional photo through the system picker.
  The picker is driven explicitly (roots navigation + waits) because on API 24
  DocumentsUI opens on an empty "Recent" and the one-shot helper selects nothing
  there; the app itself is fine (logcat: GET_CONTENT resolves to
  com.android.documentsui/.DocumentsActivity and opens in ~330 ms).
"""

LEGS = ()          # every leg: light, dark, font200, small24 and hindi
NEEDS_FIXTURE = True

FIXTURE = "atlas-qa-fixture"
PHOTO_ROOTS = ("Images", "Pictures", "Recent", "Downloads", "Download")
EDIT_RIDS = [{"rid": "formReadyCrop"}, {"rid": "formReadyApplyBar"}]

REQUIRED = [
    {"name": "w5b-result-pdf", "activity": "ToolResultActivity"},
    {"name": "w5b-result-image", "activity": "ToolResultActivity"},
]

OPTIONAL = [
    {"name": "w5b-result-pdf-where", "activity": "ToolResultActivity"},
]

# The two states must be different screens, never the same frame twice.
MUST_DIFFER = [("w5b-result-pdf", "w5b-result-image")]


def _photo_item(node):
    """A selectable seeded photo in the Media picker or in API-24 DocumentsUI."""
    label = ((node.get("text") or "") + " " + (node.get("content-desc") or "")).lower()
    if "atlas-photo-" in label:
        return True
    if node.get("clickable") != "true":
        return False
    for child in node.iter("node"):
        if (child.get("resource-id") or "").endswith("icon_thumbnail"):
            return True
    return label.strip().endswith((".png", ".jpg", ".jpeg"))


def _photo_items(root):
    if root is None:
        return []
    return [node for node in root.iter("node") if _photo_item(node)]


def _open_photo_picker(ctx):
    """Opens the system image picker and proves it is the resumed activity.

    API 24's DocumentsUI restores its last stack on launch; when that stack points at the
    test fixture provider (left over from the PDF import) it throws FileNotFoundException and
    the picker finishes before it can be driven. Clearing DocumentsUI's own state opens a fresh
    picker; the loop re-taps Choose photo if it closes again.
    """
    for _attempt in range(2):
        try:
            ctx.adb("shell", "pm", "clear", "com.android.documentsui", timeout=30)
        except Exception:  # noqa: BLE001 - a locked-down build just keeps its state
            pass
        ctx.sleep(0.8)
        if ctx.wait_for(rid="formReadyPick", timeout=10) is None:
            return False
        if not ctx.tap(rid="formReadyPick", timeout=8):
            return False
        if not ctx.wait_for_picker(timeout=25):
            continue
        ctx.sleep(1.2)
        window = ctx.current_window() or ""
        if ("documentsui" in window or "photopicker" in window or
                "media.module" in window):
            return True
    return False


def _pick_photo(ctx):
    """Opens a photo and returns True once the crop/edit screen is on top."""
    # API 24's Recent only lists scanned media: make sure the seeded photo is indexed.
    try:
        ctx.adb("shell", "am", "broadcast", "-a",
                "android.intent.action.MEDIA_SCANNER_SCAN_FILE", "-d",
                "file:///sdcard/Pictures/atlas-photo-1.png", timeout=20)
    except Exception:  # noqa: BLE001 - a missing photo is reported by the pick itself
        pass
    ctx.sleep(1.0)
    for _attempt in range(3):
        root = ctx.hierarchy()
        items = _photo_items(root)
        if items:
            ctx.tap_node(root, items[0])
            ctx.sleep(1.2)
            if ctx.wait_for_any(EDIT_RIDS, timeout=12) is not None:
                return True
            continue
        # DocumentsUI starts on Recent; go to a root that lists Pictures.
        if ctx.tap(desc="Show roots", timeout=3):
            ctx.sleep(1.2)
            for label in PHOTO_ROOTS:
                if ctx.tap(text=label, timeout=2):
                    ctx.sleep(1.5)
                    break
        else:
            ctx.sleep(1.0)
    # API-24 DocumentsUI grid items are not always exposed as clickable nodes; the same
    # TAB-until-focused / ENTER path the PDF import uses works there (bounded, name-checked).
    if ctx.tab_to_fixture(name="atlas-photo", tries=14):
        ctx.adb("shell", "input", "keyevent", "KEYCODE_ENTER")
        ctx.sleep(1.2)
        if ctx.wait_for_any(EDIT_RIDS, timeout=12) is not None:
            return True
    return False


def walk(ctx):
    def pick_fixture():
        """Selects the fictional PDF on the tool setup screen (tap = select)."""
        for _ in range(5):
            root = ctx.hierarchy()
            node = ctx.find(root, text_contains=FIXTURE) if root is not None else None
            if node is not None:
                ctx.tap_node(root, node)
                return True
            ctx.scroll_page()
        return False

    def pdf():
        ctx.launch()
        if not ctx.open_tool_tile("compress", "Compress"):
            return "Compress tile unavailable"
        if ctx.wait_for(rid="toolSetupRun", timeout=15) is None:
            return "Compress setup missing"
        if not pick_fixture():
            return "the fictional PDF is not listed"
        ctx.sleep(0.8)
        if not ctx.tap(rid="toolSetupRun", timeout=8):
            return "Compress action unavailable"
        if ctx.wait_activity("ToolResultActivity", timeout=90) is None:
            return "the shared result did not open"
        ctx.sleep(1.2)
        ctx.capture("journeys", "w5b-result-pdf", ["Tools", "Compress", "Result"],
                    state="w5b-result-pdf")
        ctx.scroll_page()
        ctx.capture("journeys", "w5b-result-pdf-where",
                    ["Tools", "Compress", "Result", "Facts and location"],
                    state="w5b-result-pdf-where")
        return "pdf result captured"

    def image():
        ctx.launch()
        if not ctx.open_tool_tile("form_ready", "Form photo"):
            return "Form photo tile unavailable"
        if ctx.wait_for(rid="formReadyPick", timeout=15) is None:
            return "Choose photo unavailable"
        if not _open_photo_picker(ctx):
            return "photo picker did not stay open"
        if not _pick_photo(ctx):
            return "no seeded photo could be picked"
        if not ctx.tap(rid="formReadyApply", timeout=15):
            return "Make photo unavailable"
        if ctx.wait_activity("ToolResultActivity", timeout=90) is None:
            return "the shared result did not open"
        ctx.sleep(1.5)
        ctx.capture("journeys", "w5b-result-image", ["Tools", "Form photo", "Result"],
                    state="w5b-result-image")
        return "image result captured"

    ctx.step("journeys", "w5b-result-pdf", ["Tools", "Compress"], pdf)
    ctx.step("journeys", "w5b-result-image", ["Tools", "Form photo"], image)
