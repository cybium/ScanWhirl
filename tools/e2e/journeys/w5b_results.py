"""Journey plugin: the W5b shared result screen, reached through real tools.

Only the documented `ctx` helpers from tools/e2e/journeys/README.md are used.

* PDF result: Compress the imported fictional fixture, selected EXPLICITLY by name.
* Image result: Form photo -> the seeded fictional photo through the system picker.
  On API 24 the picker is DocumentsUI, which restores its last stack on launch (the
  fixture-provider stack left by the PDF import throws FileNotFoundException and the
  picker finishes before it can be driven). The walker clears that state, re-stamps and
  re-scans the seeded photo so it is at the top of Recent/Images, then matches the row
  by its text/content-desc or its `android:id/title` row id from a dump taken here.
"""

LEGS = ()          # every leg: light, dark, font200, small24 and hindi
NEEDS_FIXTURE = True

FIXTURE = "atlas-qa-fixture"
PHOTO = "/sdcard/Pictures/atlas-photo-1.png"
PHOTO_ROOTS = ("Images", "Pictures", "Recent")
EDIT_RIDS = [{"rid": "formReadyCrop"}, {"rid": "formReadyApplyBar"}]
EDIT_WAIT = 25.0

REQUIRED = [
    {"name": "w5b-result-pdf", "activity": "ToolResultActivity"},
    {"name": "w5b-result-image", "activity": "ToolResultActivity"},
    {"name": "w5b-form-documents", "activity": "ToolResultActivity",
     "text": r"Saved to Documents"},
]

OPTIONAL = [
    {"name": "w5b-result-pdf-where", "activity": "ToolResultActivity"},
]

# The two states must be different screens, never the same frame twice.
MUST_DIFFER = [("w5b-result-pdf", "w5b-result-image")]


def _label(node):
    return ((node.get("text") or "") + " " + (node.get("content-desc") or "")).lower()


def _photo_rows(root):
    """Photo rows in the Media picker or API-24 DocumentsUI (list or grid).

    On the API 33+ Media picker the tiles are `icon_thumbnail` ImageViews whose tap is handled
    by a RecyclerView row that uiautomator does not mark clickable; the same is true of an
    API-24 DocumentsUI row. Matching by the thumbnail/title node and tapping its own bounds
    (tap_node falls back to the node) is what actually opens the picture.
    """
    rows = []
    if root is None:
        return rows
    for node in root.iter("node"):
        label = _label(node)
        if "atlas-photo" in label:
            rows.append(node)
            continue
        rid = (node.get("resource-id") or "")
        if rid.endswith("icon_thumbnail"):
            rows.append(node)
            continue
        if rid.endswith("android:id/title") and label.strip().endswith((".png", ".jpg", ".jpeg")):
            rows.append(node)
    return rows


def _open_photo_picker(ctx):
    """Opens the system image picker and proves it stayed on screen.

    API 24 DocumentsUI can restore a stale fixture-provider stack, throw
    FileNotFoundException and finish; clearing its data and re-tapping Choose photo opens a
    fresh picker. The picker's own toolbar text ("Show roots" / "Recent" / "Photos") is the
    proof it is on screen; a dumpsys window filter rejected a real picker on API 24.
    """
    for attempt in range(3):
        if attempt > 0:
            try:
                ctx.adb("shell", "pm", "clear", "com.android.documentsui", timeout=30)
            except Exception:  # noqa: BLE001 - a locked build keeps its own state
                pass
            ctx.sleep(1.0)
            # Drop any dead picker window, then come back to the Form photo setup.
            ctx.back()
            ctx.sleep(0.6)
        if ctx.wait_for(rid="formReadyPick", timeout=15) is None:
            ctx.back()
            ctx.sleep(0.5)
            if ctx.wait_for(rid="formReadyPick", timeout=10) is None:
                continue
        if not ctx.tap(rid="formReadyPick", timeout=8):
            continue
        if not ctx.wait_for_picker(timeout=25):
            continue
        ctx.sleep(1.5)
        return True
    return False


def _pick_photo(ctx):
    """Picks the seeded photo and returns True once the crop/edit screen is on top."""
    # Newest mtime first: DocumentsUI's Recent/Images lists the seeded photo at the top.
    try:
        ctx.adb("shell", "touch", PHOTO, timeout=20)
        ctx.adb("shell", "am", "broadcast", "-a",
                "android.intent.action.MEDIA_SCANNER_SCAN_FILE", "-d",
                "file://" + PHOTO, timeout=20)
    except Exception:  # noqa: BLE001 - the pick below reports a missing photo
        pass
    ctx.sleep(3.0)
    for _attempt in range(4):
        root = ctx.hierarchy()
        rows = _photo_rows(root)
        if rows:
            ctx.tap_node(root, rows[0])
            ctx.sleep(1.5)
            if ctx.wait_for_any(EDIT_RIDS, timeout=EDIT_WAIT) is not None:
                return True
            # A selection that did not open the file: confirm it (multi-select picker).
            ctx.confirm_picker()
            if ctx.wait_for_any(EDIT_RIDS, timeout=EDIT_WAIT) is not None:
                return True
            continue
        # API-24 DocumentsUI opens on Recent; walk to a root that lists the seeded photo.
        # The API 33+ Media picker has no roots drawer, so a failed tap is harmless.
        if ctx.tap(desc="Show roots", timeout=4):
            ctx.sleep(1.8)
            for label in PHOTO_ROOTS:
                if ctx.tap(text=label, timeout=3):
                    ctx.sleep(2.0)
                    break
        else:
            ctx.sleep(1.5)
    # Last resort: the bounded TAB-until-focused / ENTER path the PDF import uses.
    if ctx.tab_to_fixture(name="atlas-photo", tries=16):
        ctx.adb("shell", "input", "keyevent", "KEYCODE_ENTER")
        ctx.sleep(1.5)
        if ctx.wait_for_any(EDIT_RIDS, timeout=EDIT_WAIT) is not None:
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
        ctx.capture("journeys", "w5b-photo-picker", ["Tools", "Form photo", "Pick"])
        if not _pick_photo(ctx):
            ctx.capture("journeys", "w5b-photo-stuck", ["Tools", "Form photo", "Pick", "open"])
            return "no seeded photo could be picked"
        if not ctx.tap(rid="formReadyApply", timeout=15):
            return "Make photo unavailable"
        if ctx.wait_activity("ToolResultActivity", timeout=90) is None:
            return "the shared result did not open"
        ctx.sleep(1.5)
        ctx.capture("journeys", "w5b-result-image", ["Tools", "Form photo", "Result"],
                    state="w5b-result-image")
        if ctx.wait_for(rid="toolResultAlsoSave", timeout=3) is None:
            ctx.tap(rid="toolResultMore", timeout=8)
        if not ctx.tap(rid="toolResultAlsoSave", timeout=10):
            return "Also save in Documents missing"
        if ctx.wait_for(regex=r"Saved to Documents", timeout=45) is None:
            return "Documents save receipt missing"
        ctx.capture("journeys", "w5b-form-documents",
                    ["Tools", "Form photo", "Result", "Documents"],
                    state="w5b-form-documents")
        return "image result saved to Documents"

    ctx.step("journeys", "w5b-result-pdf", ["Tools", "Compress"], pdf)
    ctx.step("journeys", "w5b-result-image", ["Tools", "Form photo"], image)
