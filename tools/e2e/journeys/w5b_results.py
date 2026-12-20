"""Journey plugin: the W5b shared result screen, reached through real tools.

Only the documented `ctx` helpers from tools/e2e/journeys/README.md are used.

* PDF result: Compress the imported fictional fixture, selected EXPLICITLY by name.
* Image result: Form photo -> the seeded fictional photo through the system picker.
  On API 24, clear the disposable emulator's DocumentsUI state before opening it:
  the previous PDF pick can otherwise leave a stale fixture-provider stack.
  Focus and activate the exact filename with the picker's keyboard controls.
"""

LEGS = ()          # every leg: light, dark, font200, small24 and hindi
NEEDS_FIXTURE = True

FIXTURE = "atlas-qa-fixture"
PHOTO = "/sdcard/Pictures/atlas-photo-1.png"
PHOTO_NAME = "atlas-photo-1.png"
PHOTO_ROOTS = ("Images", "Pictures", "Recent")
USE_SAVED = ("Use saved version", "सहेजा संस्करण इस्तेमाल करें")
EDIT_RIDS = [{"rid": "formReadyCrop"}, {"rid": "formReadyApplyBar"}]
EDIT_WAIT = 25.0

REQUIRED = [
    {"name": "w5b-result-pdf", "activity": "ToolResultActivity"},
    {"name": "w5b-result-image", "activity": "ToolResultActivity"},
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
    exact = [node for node in rows if PHOTO_NAME in _label(node)]
    return exact or rows


def _reveal_photo_picker_button(ctx):
    """Find Choose photo below the preset controls on a short display."""
    # Form photo opens with its keyboard hidden. A focused field is not proof
    # of a visible IME; Back here can close the activity on API 24.
    if not ctx.wait_activity("FormReadyActivity", timeout=5):
        return False
    for attempt in range(5):
        root = ctx.hierarchy()
        if ctx.find(root, rid="formReadyPick") is not None:
            return True
        if root is None or attempt == 4:
            return False
        viewport = next((node for node in root.iter("node")
                         if node.get("class") == "android.widget.ScrollView"
                         and node.get("scrollable") == "true"), None)
        if viewport is None or not ctx.scroll_node(viewport):
            return False


def _open_photo_picker(ctx, legacy):
    """Opens the system image picker and proves it stayed on screen.

    A failed API 24 stack restore can leave Recent visible and still fail to return
    a photo. Reset the picker before its first launch on this disposable leg.
    """
    for attempt in range(3):
        if legacy:
            cleared = ctx.adb("shell", "pm", "clear", "com.android.documentsui",
                              timeout=30, check=True)
            if cleared.strip() != "Success":
                raise AssertionError(f"DocumentsUI reset did not succeed: {cleared!r}")
        if attempt > 0:
            # Clearing a dead picker often returns us to the form already.
            if not ctx.wait_activity("FormReadyActivity", timeout=4):
                ctx.back()
                if not ctx.wait_activity("FormReadyActivity", timeout=5):
                    raise AssertionError("Could not return from the system picker to Form photo")
        if not _reveal_photo_picker_button(ctx):
            raise AssertionError("Choose photo is not reachable in Form photo")
        if not ctx.tap(rid="formReadyPick", timeout=8):
            continue
        if ctx.wait_for_picker(timeout=25) is None:
            continue
        ctx.sleep(1.5)
        return True
    return False


def _pick_photo(ctx, legacy):
    """Picks the seeded photo and returns True once the crop/edit screen is on top."""
    if legacy:
        # Do not rescan while DocumentsUI has focus: a media reload can reorder
        # Recent. List view gives a vertical D-pad path; TAB leaves the file
        # pane rather than moving focus from one photo row to the next.
        if ctx.wait_for(rid="menu_list", desc="List view", timeout=2) is not None:
            ctx.tap(rid="menu_list", desc="List view", timeout=2)
        if ctx.wait_for(rid="menu_grid", desc="Grid view", timeout=5) is None:
            raise AssertionError("Legacy photo picker did not switch to list view")
        for _ in range(6):
            root = ctx.hierarchy(force=True)
            if root is None:
                break
            rows = [node.get("text") for node in root.iter("node")
                    if node.get("resource-id") == "android:id/title"
                    and _label(node).startswith("atlas-photo-")]
            if PHOTO_NAME not in rows:
                raise AssertionError(f"{PHOTO_NAME} is missing from the fresh photo picker")
            focused = _focused_legacy_photo(root)
            if focused == PHOTO_NAME:
                ctx.capture("journeys", "w5b-photo-focused",
                            ["Tools", "Form photo", "Pick", PHOTO_NAME])
                if _focused_legacy_photo(ctx.hierarchy(force=True)) != PHOTO_NAME:
                    continue
                ctx.adb("shell", "input", "keyevent", "KEYCODE_DPAD_CENTER", check=True)
                return ctx.wait_for_any(EDIT_RIDS, timeout=EDIT_WAIT) is not None
            direction = "DOWN"
            if focused in rows and rows.index(focused) > rows.index(PHOTO_NAME):
                direction = "UP"
            ctx.adb("shell", "input", "keyevent", "KEYCODE_DPAD_" + direction, check=True)
        raise AssertionError(f"Could not focus {PHOTO_NAME} in the photo picker")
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


def _focused_legacy_photo(root):
    if root is None:
        return None
    for node in root.iter("node"):
        if node.get("focused") == "true":
            titles = [child.get("text") for child in node.iter("node")
                      if child.get("resource-id") == "android:id/title"]
            return titles[0] if len(titles) == 1 else None
    return None


def walk(ctx):
    def pick_fixture():
        """Selects the fictional PDF on the tool setup screen (tap = select)."""
        for _ in range(5):
            root = ctx.hierarchy()
            node = ctx.find(root, text=FIXTURE)
            if node is not None:
                return ctx.tap_node(root, node)
            ctx.scroll_page()
        return False

    def pdf():
        ctx.launch()
        opened, detail = ctx.open_tool_tile("compress", "Compress")
        if not opened:
            raise AssertionError(f"Compress tile unavailable: {detail}")
        if ctx.wait_for(rid="toolSetupRun", timeout=15) is None:
            raise AssertionError("Compress setup missing")
        if not pick_fixture():
            raise AssertionError("The fictional PDF is not listed")
        ctx.sleep(0.8)
        if not ctx.tap(rid="toolSetupRun", timeout=8):
            raise AssertionError("Compress action unavailable")
        # Earlier editor coverage may leave a draft on the exact original.
        # Exercise the app's explicit saved-copy choice without editing the draft.
        next_control = ctx.wait_for_any(
            [{"rid": "toolResultShare"}] + [{"text": label} for label in USE_SAVED],
            timeout=20)
        if next_control is not None and next_control.get("text") in USE_SAVED:
            root = ctx.hierarchy()
            saved = ctx.find(root, text=next_control.get("text"))
            message = ctx.find(root, rid="swSheetMessage", text_contains=FIXTURE)
            if saved is None or message is None or not ctx.tap_node(root, saved):
                raise AssertionError("Could not choose the saved version of the exact fixture")
        if not ctx.wait_activity("ToolResultActivity", timeout=90):
            raise AssertionError("The PDF result did not open")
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
        opened, detail = ctx.open_tool_tile("form_ready", "Form photo")
        if not opened:
            raise AssertionError(f"Form photo tile unavailable: {detail}")
        if not ctx.wait_activity("FormReadyActivity", timeout=15):
            raise AssertionError("Form photo did not open")
        legacy = int(ctx.adb("shell", "getprop", "ro.build.version.sdk", check=True)) == 24
        if not _open_photo_picker(ctx, legacy):
            raise AssertionError("Photo picker did not stay open")
        ctx.capture("journeys", "w5b-photo-picker", ["Tools", "Form photo", "Pick"])
        if not _pick_photo(ctx, legacy):
            ctx.capture("journeys", "w5b-photo-stuck", ["Tools", "Form photo", "Pick", "open"])
            raise AssertionError("No seeded photo could be picked")
        if not ctx.tap(rid="formReadyApply", timeout=15):
            raise AssertionError("Make photo unavailable")
        if not ctx.wait_activity("ToolResultActivity", timeout=90):
            raise AssertionError("The image result did not open")
        ctx.sleep(1.5)
        if legacy and ctx.wait_for(rid="toolResultName",
                                   regex=r"\batlas-photo-1 photo\.jpg\b", timeout=6) is None:
            raise AssertionError("The JPG result did not name the exact photo fixture")
        ctx.capture("journeys", "w5b-result-image", ["Tools", "Form photo", "Result"],
                    state="w5b-result-image")
        if legacy and ctx.find(ctx.hierarchy(), rid="rsPreviewHint") is None and ctx.scroll_page():
            ctx.capture("journeys", "w5b-result-image-preview",
                        ["Tools", "Form photo", "Result", "Preview"])
        return "image result captured"

    ctx.step("journeys", "w5b-result-pdf", ["Tools", "Compress"], pdf)
    ctx.step("journeys", "w5b-result-image", ["Tools", "Form photo"], image)
