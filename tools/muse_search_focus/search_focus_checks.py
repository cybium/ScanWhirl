"""Read-only shape/route checks for the exact Search Focus native supplement.

The guarded native_probe driver owns real actions; this helper does not launch a
process, emulator, workflow, billing flow or device operation. Call only on
raw captures from the matched synthetic run. A cold PNG review is separate.
"""
import hashlib
import json
import re
import struct
import xml.etree.ElementTree as ET

PACKAGE = "com.scanwhirl.app.test"
CANDIDATE = "1d62506822fe3e9069f072a4b3ab47ea42a00e79"
BASELINE = {
    "product_sha": "c3e820c62194274086f61805ceee027244d57645",
    "apk_sha256": "3093c212072ac70a9799a4aa9d5e3473b9e0fb2bcd4260792eaa819690d199ce",
    "official_atlas_run": 50697174027,
}
BASE_CAPTURE = {
    "02-id-card-is-first.png": "ef04a0449fa265c40e963876ee8361281b9493aba8b0781a59f365936ac04f8d",
    "02-id-card-is-first.xml": "944a7147792dcbc691b811c1a9a1bb7abab9218b569c98a85f0eb79819d1fcaa",
}
PROFILES = {
    "modern": ((1080, 2400), 420),
    "small24": ((640, 1136), 320),
}
PURPOSES = ("Scan one or both sides", "Hide details in a copy")


def need(condition, message):
    if not condition:
        raise AssertionError(message)


def one(matches, label):
    nodes = list(matches)
    need(len(nodes) == 1, f"Missing/ambiguous {label}: {len(nodes)}")
    return nodes[0]


def owned(n):
    return n.get("package") == PACKAGE


def rid(root, name):
    return one((n for n in root.iter("node") if owned(n) and
                n.get("resource-id") == f"{PACKAGE}:id/{name}"), name)


def rect(n):
    match = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds", ""))
    need(match, "Missing non-negative hierarchy bounds")
    box = tuple(map(int, match.groups()))
    need(box[0] < box[2] and box[1] < box[3], "Clipped empty hierarchy bounds")
    return box


def dims(box):
    return box[2] - box[0], box[3] - box[1]


def contains(outer, inner):
    return all((outer[0] <= inner[0] < inner[2] <= outer[2],
                outer[1] <= inner[1] < inner[3] <= outer[3]))


def available(n):
    return owned(n) and n.get("enabled") == "true" and n.get("clickable") == "true"


def controlled_hash(folder, name, digest):
    need(name and name not in {".", ".."} and "/" not in name and "\\" not in name,
         "Capture must be a normal filename")
    path = folder / name
    need(path.is_file() and not path.is_symlink(), f"Missing exact original file {name}")
    data = path.read_bytes()
    need(hashlib.sha256(data).hexdigest() == digest, f"Byte hash mismatch in {name}")
    return data


def png_size(data):
    need(len(data) > 24 and data[:8] == b"\x89PNG\r\n\x1a\n" and data[12:16] == b"IHDR", "Wrong PNG")
    return struct.unpack(">II", data[16:24])


def effective_wm(size_output, density_output):
    """Use physical fallback only when no override line is present (Android 24)."""
    def read(raw, kind, value):
        physical = re.findall(rf"(?m)^Physical {kind}:[ \t]*({value})[ \t]*\r?$", raw)
        override = re.findall(rf"(?m)^Override {kind}:[ \t]*({value})[ \t]*\r?$", raw)
        mentioned = re.findall(rf"(?m)^(Physical|Override) {kind}:", raw)
        need(len(physical) == 1 and len(override) <= 1 and len(mentioned) == 1 + len(override),
             f"Unknown or conflicting WM {kind}")
        return override[0] if override else physical[0]
    dims_px = tuple(map(int, read(size_output, "size", r"\d+x\d+").split("x")))
    dpi = int(read(density_output, "density", r"\d+"))
    need(min(dims_px) > 0 and dpi > 0, "Invalid logical WM metrics")
    return dims_px, dpi


def language_chip(root, f_strings, active):
    """Assert the active locale from real localized nav and literal visible text."""
    target = {"en": "हिन्दी", "hi": "English"}[active]
    nav = rid(root, "swNavLibrary")
    chip = rid(root, "swLanguageChip")
    need(nav.get("content-desc") == f_strings(active)["shell_nav_library"],
         "Visible library language does not identify the requested locale")
    need(available(chip) and chip.get("text") == target and min(dims(rect(chip))) >= 126,
         "Expected a visible and tappable named alternate language, not the former glyph")
    return chip


def ranked_rows(root, profile, *, baseline=False, free=False):
    """Audit exact synthetic aadhaar query. Returns live ID/Hide nodes and metrics."""
    wh, density = PROFILES[profile]
    need(not baseline or (profile == "modern" and not free), "Baseline has one fixed profile")
    body, field = rid(root, "swToolsBody"), rid(root, "swToolsSearch")
    clear = rid(root, "swToolsClear")
    viewport = rect(rid(root, "swTabContent"))
    screen = (0, 0, *wh)
    need(contains(screen, viewport) and field.get("text") == "aadhaar",
         "Wrong logical screen or actual Search query")
    pixels_per_dp = density / 160
    need(available(clear) and contains(viewport, rect(clear)) and
         min(dims(rect(clear))) >= 48 * pixels_per_dp, "Search Clear is not a full reachable control")
    nav_y = min(rect(rid(root, name))[1] for name in ("swNavLibrary", "swNavTools", "swNavScan", "swNavMe"))
    names = ("ID card", "Hide info")
    wanted = names if baseline else (
        f"{names[0]}, {PURPOSES[0]}",
        f"{names[1]}, {'PRO, ' if free else ''}{PURPOSES[1]}",
    )
    buttons = [n for n in body.iter("node") if available(n) and n.get("class") == "android.widget.Button"]
    need([n.get("content-desc") for n in buttons] == list(wanted),
         "Expected exactly two separate originally ranked English Button actions")
    groups, boxes = [], []
    for btn in buttons:
        group = one((g for g in body if any(child is btn for child in g.iter("node"))), "visible tool section")
        rail = rid(group, "swToolsJobRows")
        b = rect(btn)
        need(btn.get("focusable") == "true" and contains(viewport, b) and contains(rect(rail), b) and
             b[3] <= nav_y and min(dims(b)) >= (48 if baseline else 56) * pixels_per_dp,
             "A result lacks a full focusable target above the dock")
        if not baseline:
            need((b[0], b[2]) == (rect(rail)[0], rect(rail)[2]) and dims(b)[0] >= wh[0] - 32 * pixels_per_dp,
                 "The command is clipped or not the full gutter-to-gutter row")
        groups.append(rect(group))
        boxes.append(b)
    need(all(contains(viewport, box) for box in groups) and groups[0][3] <= groups[1][1] and
         boxes[0][3] <= boxes[1][1], "Search sections or actions overlap or are clipped")
    extent = (groups[1][3] - groups[0][1]) / pixels_per_dp
    return buttons, {
        "logical_size": list(wh), "dpi": density, "section_extent_dp": round(extent, 2),
        "action_start_gap_dp": round((boxes[1][1] - boxes[0][1]) / pixels_per_dp, 2),
        "action_widths_dp": [round(dims(b)[0] / pixels_per_dp, 2) for b in boxes],
        "action_heights_dp": [round(dims(b)[1] / pixels_per_dp, 2) for b in boxes],
        "section_bounds_px": [list(b) for b in groups], "action_bounds_px": [list(b) for b in boxes],
        "clear_bounds_px": list(rect(clear)), "disclosure": "semantic and geometry evidence, not raw PNG readability",
    }


def baseline_metrics(folder):
    """Hash the original native pair; never call old reference pixels a new capture."""
    receipt = json.loads((folder / "task-finder-native.json").read_text(encoding="utf-8"))
    need(all(receipt.get(key) == val for key, val in BASELINE.items()) and receipt.get("api") == 35 and
         receipt.get("merge_evidence") is False and "aadhaar-id-front-choice" in receipt["actual_flows"],
         "Mismatched prior exact synthetic run")
    data = {}
    for name, digest in BASE_CAPTURE.items():
        need(receipt["sha256"][name] == digest, "Pinned old native pair not declared by its run")
        data[name] = controlled_hash(folder, name, digest)
    need(png_size(data["02-id-card-is-first.png"]) == PROFILES["modern"][0], "Old raw PNG geometry changed")
    return ranked_rows(ET.fromstring(data["02-id-card-is-first.xml"]), "modern", baseline=True)[1]


def setup_mode(root, labels):
    """Independent positive localized route anchors, not a file-result claim."""
    title = rid(root, "swHeaderTitle").get("text")
    need(title == labels["tool_pages_by_range"], "Not the actual localized page-range setup")
    mode = rid(root, "toolSetupRangeMode")
    for key, checked in (("range_mode_one", True), ("range_mode_separate", False)):
        desc = labels["kit_a11y_checked" if checked else "kit_a11y_not_checked"].replace("%1$s", labels[key])
        radio = one((n for n in mode.iter("node") if owned(n) and
                     n.get("class") == "android.widget.RadioButton" and n.get("content-desc") == desc), key)
        need(radio.get("checked") == ("true" if checked else "false") and radio.get("enabled") == "true",
             f"Incorrect actual {key} state")
    return title


def stock_hindi(folder, product, apk, atlas_source_sha, labels):
    """Check whether official, full exact Hindi Atlas already proves both alias routes.

    Caller verifies the official run/commit and its authenticated artifact IDs.
    atlas_source_sha is the exact product tools/e2e/atlas.py byte SHA-256;
    canonical engine verifies query input before tap, with stock split/extract aliases.
    """
    report = json.loads((folder / "report.json").read_text(encoding="utf-8"))
    prov, mode = report["provenance"], report["mode"]
    req = report["required"]
    need(re.fullmatch(r"[0-9a-f]{40}", product) and re.fullmatch(r"[0-9a-f]{64}", apk) and
         report.get("sha") == prov.get("commit") == prov.get("event_sha") == product and
         prov.get("apk_sha256") == apk and prov["files"]["tools/e2e/atlas.py"] == atlas_source_sha and
         report["leg"] == "hindi" and str(report["api"]) == "35" and
         report["density"] == 2.625 and abs(report["dp_width"] - 411) <= 1 and
         mode["name"] == "full" and mode["merge_evidence"] is True and
         report["verdict"]["status"] == "PASS" and not req["missing"] and not req["failed"],
         "Cannot reuse unauthenticated/non-full/wrong locale stock proof")
    successes = {}
    for alias in ("split", "extract"):
        slug = "tool-" + alias
        row = one((r for r in req["results"] if r["name"] == slug), slug)
        cap = one((c for c in report["screens"] if c["slug"] == slug and c["png"] == row["png"]), slug + " capture")
        need(row["status"] == "captured" and row["package"] == PACKAGE and row["activity"] == "ToolSetupActivity"
             and cap["capture_status"] == "ok" and not cap["secure"] and cap["xml"] == row["xml"],
             "No exact app-owned setup capture")
        png = controlled_hash(folder, row["png"], row["sha256"])
        xml = controlled_hash(folder, row["xml"], row["xml_sha256"])
        need(png_size(png) == PROFILES["modern"][0], "Hindi raw frame not the matched Pixel 6 profile")
        successes[alias] = {
            "title": setup_mode(ET.fromstring(xml), labels),
            "png": row["png"], "png_sha256": row["sha256"],
            "xml": row["xml"], "xml_sha256": row["xml_sha256"],
        }
    return successes
