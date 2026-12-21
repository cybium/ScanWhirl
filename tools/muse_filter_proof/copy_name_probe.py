"""Observe the fictional J34 prefilled naming sheet before stock Save (API 24)."""
import json
import os
from pathlib import Path
import re
import xml.etree.ElementTree as ET

APP = "com.scanwhirl.app.test"
COPY_NAME = "atlas-qa-fixture - hidden"
SLUG = "copy-name-before-any-edit"
DIMENSIONS = [640, 1136]


def node(root, rid):
    matches = [n for n in root.iter("node")
               if n.get("package") == APP and n.get("resource-id") == f"{APP}:id/{rid}"]
    if len(matches) != 1:
        raise AssertionError("Expected one app-owned node: " + rid)
    return matches[0]


def box(n):
    bounds = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds", ""))
    if not bounds:
        raise AssertionError("Missing visible bounds on actual copy-name content")
    x, y, w, h = map(int, bounds.groups())
    if not (0 <= x < w <= DIMENSIONS[0] and 0 <= y < h <= DIMENSIONS[1]):
        raise AssertionError("Copy-name node outside compact screen")
    return (x, y, w, h)


def check_tree(root):
    title = node(root, "swSheetTitle")
    disclosure = node(root, "swSheetMessage")
    field = node(root, "swNameInput")
    save = node(root, "swSheetPrimary")
    sheet = box(node(root, "swSheetRoot"))
    if (title.get("text") != "Save as a new copy" or
            disclosure.get("text") != "Your original stays unchanged." or
            field.get("class") != "android.widget.EditText" or field.get("text") != COPY_NAME or
            field.get("enabled") != "true" or field.get("focusable") != "true" or
            save.get("text") != "Save copy" or save.get("enabled") != "true" or
            save.get("clickable") != "true"):
        raise AssertionError("Not the operative prefilled fictional copy-name sheet")
    field_box, save_box = box(field), box(save)
    for control in (field_box, save_box):
        if not (sheet[0] <= control[0] < control[2] <= sheet[2] and
                sheet[1] <= control[1] < control[3] <= sheet[3]):
            raise AssertionError("App sheet clips its prefilled name or Save")
    if (min(field_box[2] - field_box[0], field_box[3] - field_box[1]) < 96 or
            min(save_box[2] - save_box[0], save_box[3] - save_box[1]) < 112 or
            field_box[3] > save_box[1]):
        raise AssertionError("The compact name or 56dp Save target is clipped")
    return dict(name_bounds_px=list(field_box), save_bounds_px=list(save_box), copy_name=COPY_NAME)


def ime_shown(observed):
    states = re.findall(r"\bmInputShown\s*[:=]\s*(true|false)\b", observed)
    # AOSP 24 prints both the manager show state and the IME window visibility bits.
    # Refuse to treat a transient visible window as hidden just because hide was requested.
    windows = re.findall(r"^[ \t]*mImeWindowVis[ \t]*=[ \t]*([^\r\n]*)", observed, re.MULTILINE)
    windows = {v.strip() for v in windows}
    if (not states or len(set(states)) != 1 or len(windows) != 1 or
            not windows <= {"", "Active", "Visible", "Active|Visible"}):
        raise AssertionError("API 24 input-method visibility could not be authenticated")
    return states[0] == "true" or "Visible" in next(iter(windows))


def effective_wm_value(observed, field, value_re):
    # Keep the same exact effective profile as stock, independently of whether Android
    # reports a value as Physical or Override. An override, if present, always wins.
    for prefix in (r"Override\s+" + field + r"\s*:\s*",
                   r"Physical\s+" + field + r"\s*:\s*", ""):
        values = set(re.findall(r"^[ \t]*" + prefix + "(" + value_re + r")[ \t]*\r?$",
                                observed, re.MULTILINE | re.IGNORECASE))
        if values:
            return next(iter(values)) if len(values) == 1 else None
    return None


def first_paint(ctx):
    if (os.environ.get("GITHUB_ACTIONS") != "true" or os.environ.get("LEG") != "small24" or
            os.environ.get("ATLAS_JOURNEYS") != "j34_editor"):
        raise AssertionError("Synthetic GitHub-hosted Small24 journey only")
    qemu = ctx.adb("shell", "getprop", "ro.kernel.qemu", check=True).strip()
    api = ctx.adb("shell", "getprop", "ro.build.version.sdk", check=True).strip()
    raw_size = ctx.adb("shell", "wm", "size", check=True)
    raw_density = ctx.adb("shell", "wm", "density", check=True)
    measured = (effective_wm_value(raw_size, "size", r"\d+x\d+"),
                effective_wm_value(raw_density, "density", r"\d+"))
    if qemu != "1" or api != "24" or measured != ("640x1136", "320"):
        raise AssertionError(f"Wrong effective API24 320dp emulator profile: qemu={qemu!r} "
                             f"api={api!r} size={raw_size!r} density={raw_density!r}")
    before = ime_shown(ctx.adb("shell", "dumpsys", "input_method", timeout=12, check=True))
    if before:
        raise AssertionError("The keyboard was visible on entry before any naming action")
    rec = ctx.capture("muse-copy-name", SLUG, ["Hide info", "Review", "Save as a new copy"],
                      "First stable app frame sampled before touching the prefilled name or Save")
    after = ime_shown(ctx.adb("shell", "dumpsys", "input_method", timeout=12, check=True))
    if (after or rec.get("screen_size") != DIMENSIONS or rec.get("capture_status") != "ok" or
            rec.get("secure") or "StampEditorActivity" not in rec.get("window", "")):
        raise AssertionError("No authenticated compact before-Save frame with hidden IME")
    out = Path(os.environ["OUT"])
    xml = rec["xml"]
    if Path(xml).name != xml:
        raise AssertionError("Unexpected native capture path")
    data = check_tree(ET.parse(out / xml).getroot())
    (out / "copy-name-observation.json").write_text(json.dumps({
        **data, "ime_shown_before": before, "ime_shown_after": after,
        "field_tapped": False, "typing_exercised": False, "merge_evidence": False,
    }, indent=2) + "\n", encoding="utf-8")
