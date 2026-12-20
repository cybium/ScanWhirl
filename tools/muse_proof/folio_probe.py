"""Separate native evidence probe for the opt-in synthetic folio APK, not official Atlas.

Use only on a fresh GitHub Actions emulator after installing that exact debug APK.
Never reads app storage or URI data, modifies the regular app, or visits a secure surface.
"""
from __future__ import annotations

import hashlib
import json
import os
import pathlib
import re
import statistics
from xml.etree.ElementTree import Element
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

# Use the repository's existing 8-bit native PNG decoder, not a new image dependency.
sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1] / "e2e"))
from uitool import _png_pixels

PKG = "com.scanwhirl.app.test"
INSTRUMENTATION = PKG + "/com.scanwhirl.app.submissionproof.SubmissionPacketProofInstrumentation"
DUMP = "/sdcard/scanwhirl-optical-folio.xml"
PNG = b"\x89PNG\r\n\x1a\n"
RUNNER = None
HIT_48_PX = 0
EMULATOR_DIALOGS = []


def command(*args, timeout=25):
    return subprocess.run(args, check=True, timeout=timeout, stdout=subprocess.PIPE,
                          stderr=subprocess.PIPE).stdout


def adb(*args, timeout=25):
    return command("adb", *args, timeout=timeout)


def wait_for(get, deadline=35, name="native control"):
    last = None
    until = time.monotonic() + deadline
    while time.monotonic() < until:
        if RUNNER is not None and RUNNER.poll() is not None:
            native_log, _ = RUNNER.communicate(timeout=5)
            raise AssertionError("Private instrumentation exited before the next state: " +
                                 native_log[-1600:].decode(errors="replace"))
        try:
            last = get()
            if last:
                return last
        except (subprocess.TimeoutExpired, subprocess.CalledProcessError, ET.ParseError) as error:
            output = getattr(error, "stderr", b"") or b""
            last = f"{error!s}: {output[:200].decode(errors='replace')}"
        time.sleep(0.4)
    raise AssertionError(f"Required native folio state not observed for {name}: {last!r}")


def freshly_dump():
    adb("shell", "rm", "-f", DUMP, timeout=5)
    confirmation = adb("shell", "uiautomator", "dump", DUMP, timeout=16)
    if b"dumped to" not in confirmation.lower():
        raise ET.ParseError(f"Fresh Android hierarchy not created: {confirmation[:180]!r}")
    raw = adb("exec-out", "cat", DUMP, timeout=8)
    root = ET.fromstring(raw)
    return raw, root


def dump():
    """Ignore only a positively named stock launcher ANR, never an app failure."""
    raw, root = freshly_dump()
    for _ in range(2):
        android_nodes = [n for n in root.iter("node") if n.get("package") == "android"]
        wait_buttons = [n for n in android_nodes if n.get("resource-id") == "android:id/aerr_wait"
                        and n.get("clickable") == n.get("enabled") == "true"]
        headlines = [(n.get("text") or "").strip().replace("\u2019", "'") for n in android_nodes
                     if n.get("resource-id") == "android:id/alertTitle"]
        if not wait_buttons or not headlines:
            break
        title = headlines[0]
        if not re.fullmatch(r"(?:Pixel Launcher|Launcher3|Quickstep) isn't responding\.?", title, re.I):
            raise AssertionError("Unexpected Android not-responding dialog: " + title[:180])
        if len(wait_buttons) != 1 or len(EMULATOR_DIALOGS) >= 2:
            raise AssertionError("Repeated or ambiguous stock launcher ANR on the disposable emulator")
        click_node(wait_buttons[0])
        EMULATOR_DIALOGS.append(title)
        print("Acknowledged stock emulator launcher Wait dialog: " + title, flush=True)
        time.sleep(1.2)
        raw, root = freshly_dump()
    return raw, root


def require_no_app_faults():
    # Stock Atlas also makes the CI emulator suppress modal crash popups; the
    # events buffer is independently checked so even an app failure without a popup is fatal.
    output = adb("shell", "logcat", "-d", "-b", "events", "-s", "am_anr:I", "am_crash:I",
                 timeout=12).decode(errors="replace")
    own = re.compile(r"(?<![\w.])com\.scanwhirl\.app(?:\.test)?(?=[:,\]\s]|$)")
    app_faults = [line[:360] for line in output.splitlines()
                  if re.search(r"\bam_(?:anr|crash)\b", line) and own.search(line)]
    if app_faults:
        raise AssertionError(f"An actual app ANR/crash invalidates native proof: {app_faults[:4]!r}")


def node_in(root, *, rid=None, text=None, desc=None, package=PKG):
    for node in root.iter("node"):
        if node.get("package") != package:
            continue
        if rid is not None and node.get("resource-id") != PKG + ":id/" + rid:
            continue
        if text is not None and node.get("text") != text:
            continue
        if desc is not None and (node.get("content-desc") != desc or node.get("clickable") != "true"):
            continue
        if node.get("bounds") in (None, "[0,0][0,0]"):
            continue
        return node
    return None


def target(rid=None, text=None, predicate=lambda _n: True, deadline=35, *, desc=None):
    def probe():
        raw, root = dump()
        found = node_in(root, rid=rid, text=text, desc=desc)
        return (raw, root, found) if found is not None and predicate(found) else None

    return wait_for(probe, deadline=deadline, name=rid or text or desc or "native control")


def rect(node):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds", "")))
    if not (x2 > x1 and y2 > y1):
        raise AssertionError(f"Native node has no hit bounds: {node.attrib!r}")
    return x1, y1, x2, y2


def click_node(node):
    if node.get("enabled") != "true":
        raise AssertionError("Required native control is disabled")
    x1, y1, x2, y2 = rect(node)
    adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))


def click(rid=None, text=None, *, desc=None):
    click_node(target(rid, text, lambda n: n.get("enabled") == "true", desc=desc)[2])


def enter_limit(value, target_height, field_id="packetFolioLimit"):
    # Scroll only the vertical body using the actual scrollable container,
    # never fall back to a swipe over the dock or a different axis.
    for _ in range(5):
        _, tree = dump()
        field = node_in(tree, rid=field_id)
        if field is not None and rect(field)[3] - rect(field)[1] >= target_height:
            click_node(field)
            adb("shell", "input", "keyevent", "123", *("67" for _ in range(8)))
            adb("shell", "input", "text", str(value))
            target(field_id, text=str(value))
            # The real IME may not open on every CI image. Do not press Back if it is absent.
            ime = adb("shell", "dumpsys", "input_method").decode(errors="replace")
            if re.search(r"mInputShown=true|mIsInputViewShown=true", ime):
                adb("shell", "input", "keyevent", "4")
            return
        body = next((n for n in tree.iter("node") if n.get("package") == PKG and
                     n.get("class") == "android.widget.ScrollView" and n.get("scrollable") == "true"), None)
        if body is None:
            raise AssertionError("Size limit absent and no vertical folio body available")
        x1, y1, x2, y2 = rect(body)
        x = (x1 + x2) // 2
        h = y2 - y1
        adb("shell", "input", "swipe", str(x), str(y1 + h * 3 // 4), str(x),
            str(y1 + h // 4), "320")
    raise AssertionError("The actual size input was not reachable")


def see_page(ordinal, source, receipt_expected=False):
    target("packetFolioPosition", text=ordinal)
    target("packetFolioSource", text="Source: " + source)
    target("packetFolioPaper", predicate=lambda n: n.get("content-desc") == source)
    if receipt_expected:
        target("packetFolioExactSizes", predicate=lambda n: "PDF " in n.get("text", ""))


def confirm_native_paper_pixels(png_path, paper, named_source, *, rasters=None, radius=2):
    expected = {
        "Fictional application, page 1": (165, 41, 33),
        "Fictional application, page 2": (8, 97, 120),
        "Fictional declaration, page 1": (40, 53, 154),
        "Fictional declaration, page 2": (100, 36, 119),
    }[named_source]
    frame_w, frame_h, rows, channels = rasters if rasters is not None else _png_pixels(png_path)
    left, top, right, bottom = rect(paper)
    if not (0 <= left < right <= frame_w and 0 <= top < bottom <= frame_h):
        raise AssertionError("Native paper was outside the captured frame")
    scale = min((right - left) / 640.0, (bottom - top) / 860.0)
    width, height = 640 * scale, 860 * scale
    x0, y0 = (left + right - width) / 2, (top + bottom - height) / 2

    def median_rgb(x, y):
        x, y = round(x0 + width * x), round(y0 + height * y)
        return tuple(statistics.median(rows[yy][xx * channels + c]
                                      for yy in range(y - radius, y + radius + 1)
                                      for xx in range(x - radius, x + radius + 1)) for c in range(3))

    actual = [median_rgb(.30, .14), median_rgb(.60, .14)]
    paper_white = median_rgb(.50, .72)
    if min(paper_white) < 235 or any(max(abs(a - b) for a, b in zip(rgb, expected)) > 20 for rgb in actual):
        raise AssertionError(f"Actual Android paper not {named_source}: got {actual}, body {paper_white}, expected {expected}")
    return actual

def result_sizes(line):
    match = re.fullmatch(r"PDF ([\d,]+) B \u00b7 Limit ([\d,]+) B", line)
    return tuple(int(v.replace(",", "")) for v in match.groups()) if match else None


def assert_control_group(tree, ids):
    for rid in ids:
        node = node_in(tree, rid=rid)
        if node is None or node.get("enabled") != "true" or node.get("clickable") != "true":
            raise AssertionError("A critical visible action is absent or inactive: " + rid)
        x1, y1, x2, y2 = rect(node)
        if min(x2 - x1, y2 - y1) < HIT_48_PX:
            raise AssertionError("A critical native action is clipped below 48dp: " + rid)


def match_rail_pixels(folder, root, raster, order):
    """The source miniatures must be real native paper pixels, not just slot descriptions."""
    measurements = []
    density = HIT_48_PX / 48.0
    for position, source in enumerate(order, 1):
        tile = node_in(root, rid=f"packetFolioSlot{position}")
        if tile is None or not tile.get("content-desc", "").endswith(source):
            raise AssertionError(f"Wrong source at native slot {position}: {source}")
        x1, y1, x2, y2 = rect(tile)
        if min(x2 - x1, y2 - y1) < HIT_48_PX:
            raise AssertionError("Native source tile is not a 48dp target")
        miniature = node_in(root, rid=f"packetFolioThumb{position}")
        if miniature is None:
            # This decorative exact Id can be omitted by an Android hierarchy;
            # sample the centered paper in its documented native tile padding instead.
            pad_x, pad_y, height = round(4*density), round(5*density), round(38*density)
            miniature = Element("node", bounds=f"[{x1+pad_x},{y1+pad_y}][{x2-pad_x},{y1+pad_y+height}]")
        measurements.append(confirm_native_paper_pixels(folder, miniature, source, rasters=raster, radius=1))
    return measurements


def shot(out, name, ordinal, named_source, order, check_limit=None):
    raw, tree = dump()
    paper = node_in(tree, rid="packetFolioPaper")
    position = node_in(tree, rid="packetFolioPosition", text=ordinal)
    source = node_in(tree, rid="packetFolioSource", text="Source: " + named_source)
    if paper is None or paper.get("content-desc") != named_source or position is None or source is None:
        raise AssertionError("Refusing capture without the expected native paper, position and source")
    details = {}
    if check_limit is not None:
        status = node_in(tree, rid="packetFolioStatus")
        exact = node_in(tree, rid="packetFolioExactSizes")
        note = status.get("text", "") if status is not None else ""
        sizes = result_sizes(exact.get("text", "") if exact is not None else "")
        if not sizes or note not in ("Within limit", "Over limit"):
            raise AssertionError("Exactly measured native output proof is absent")
        actual, entered = sizes
        if not (entered == check_limit and actual > 0 and
                (note == "Within limit") == (actual <= entered)):
            raise AssertionError("Byte comparison does not match the exact native receipt")
        if (node_in(tree, rid="packetFolioChoose") is not None or
                node_in(tree, rid="packetFolioLimit") is not None):
            raise AssertionError("Draft controls displaced the checked PDF screen")
        assert_control_group(tree, ("packetFolioInspect", "packetFolioChangeLimit", "packetFolioEditPacket"))
        details = {"actual_bytes": actual, "limit_bytes": entered, "fits": actual <= entered}
    else:
        assert_control_group(tree, ("packetFolioMove", "packetFolioReplace", "packetFolioBuild"))
    screenshot = adb("exec-out", "screencap", "-p")
    if not screenshot.startswith(PNG):
        raise AssertionError("Native screenshot unavailable")
    png_path = out / (name + ".png")
    xml_path = out / (name + ".xml")
    for attempt in range(4):
        xml_path.write_bytes(raw)
        png_path.write_bytes(screenshot)
        raster = _png_pixels(png_path)
        native_pixels = confirm_native_paper_pixels(png_path, paper, named_source, rasters=raster)
        try:
            rail_pixels = match_rail_pixels(png_path, tree, raster, order)
            break
        except AssertionError:
            if attempt == 3:
                raise
            # Thumbnails decode after real foreground paper. Await and rebind a fresh
            # matched XML/PNG, without changing state or weakening source checks.
            time.sleep(.4)
            raw, tree = dump()
            paper = node_in(tree, rid="packetFolioPaper")
            if (paper is None or paper.get("content-desc") != named_source or
                    node_in(tree, rid="packetFolioPosition", text=ordinal) is None):
                raise AssertionError("Native paper identity changed while waiting for its source rail")
            if check_limit is not None:
                exact = node_in(tree, rid="packetFolioExactSizes")
                if exact is None or result_sizes(exact.get("text", "")) != (actual, entered):
                    raise AssertionError("Checked result changed while waiting for thumbnail evidence")
                assert_control_group(tree, ("packetFolioInspect", "packetFolioChangeLimit", "packetFolioEditPacket"))
            else:
                assert_control_group(tree, ("packetFolioMove", "packetFolioReplace", "packetFolioBuild"))
            screenshot = adb("exec-out", "screencap", "-p")
            if not screenshot.startswith(PNG):
                raise AssertionError("Fresh native screenshot unavailable")
    return {"name": name, "png_sha256": hashlib.sha256(screenshot).hexdigest(),
            "xml_sha256": hashlib.sha256(raw).hexdigest(), "native_paper_rgb": native_pixels,
            "native_source_thumbnails": rail_pixels, **details}


def visible_lens_scroll(folder):
    """Prove that the marked native enlarged paper actually pans, not only a scroll flag."""
    _, _, viewport = target("packetFolioLensVertical", predicate=lambda n: n.get("scrollable") == "true")
    x1, y1, x2, y2 = rect(viewport)
    sx, sy = x2 - x1, y2 - y1
    probe_png = folder / ".lens-pixel-probe.png"

    def pixels():
        probe_png.write_bytes(adb("exec-out", "screencap", "-p"))
        width, height, rows, channels = _png_pixels(probe_png)
        if not (0 <= x1 < x2 <= width and 0 <= y1 < y2 <= height):
            raise AssertionError("Visible lens viewport is outside the real screenshot")
        return [tuple(rows[y][x*channels:x*channels+3])
                for y in range(y1 + sy//8, y2 - sy//8, max(1, sy//22))
                for x in range(x1 + sx//8, x2 - sx//8, max(1, sx//18))]

    try:
        before = pixels()
        x = (x1+x2)//2
        adb("shell", "input", "swipe", str(x), str(y1 + sy*4//5),
            str(x), str(y1 + sy//4), "480")
        target("packetFolioLensZoom", text="Fit page")
        after = pixels()
        changed = sum(max(abs(a-b) for a,b in zip(initial, final)) > 40
                      for initial, final in zip(before, after))
        if changed < 12:
            raise AssertionError(f"A real vertical pan did not move the enlarged paper: {changed} samples changed")
        return changed
    finally:
        probe_png.unlink(missing_ok=True)


def failure_details(folder, error):
    """Bounded metadata only, no screenshot or app files when the proof fails."""
    report = {"status": "proof failed; no accepted device outcome", "error": str(error)[:600]}
    try:
        output = adb("shell", "dumpsys", "activity", "activities", timeout=10).decode(errors="replace")
        report["private_activity_records"] = [line.strip()[:500] for line in output.splitlines()
                                               if "SubmissionPacketProofActivity" in line][:10]
        output = adb("shell", "dumpsys", "window", "windows", timeout=10).decode(errors="replace")
        report["window_focus"] = [line.strip()[:500] for line in output.splitlines()
                                    if "mCurrentFocus=" in line or "mFocusedApp=" in line][:6]
    except (subprocess.TimeoutExpired, subprocess.CalledProcessError) as lookup:
        report["window_lookup_error"] = str(lookup)[:300]
    try:
        _, root = dump()
        report["visible_packages"] = sorted({n.get("package") for n in root.iter("node") if n.get("package")})
        report["system_dialog_titles"] = [(n.get("text") or "")[:140] for n in root.iter("node")
                                          if n.get("package") == "android" and
                                          n.get("resource-id") == "android:id/alertTitle"][:3]
        report["emulator_wait_dialogs"] = EMULATOR_DIALOGS
        report["folio_controls"] = [{key: n.get(key) for key in ("resource-id", "class", "enabled", "clickable", "bounds", "text")}
                                     for n in root.iter("node") if n.get("package") == PKG and
                                     n.get("resource-id", "").rsplit("/", 1)[-1]
                                     in {"packetFolioChoose", "packetFolioStatus", "packetFolioPosition"}]
    except (subprocess.TimeoutExpired, subprocess.CalledProcessError, ET.ParseError) as lookup:
        report["fresh_tree_error"] = str(lookup)[:300]
    (folder / "failure-diagnostics.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print("Bounded native launch diagnostics: " + json.dumps(report), flush=True)

def attempt_cleanup(proc):
    """Close only the positively identified proof (or its own sheet) on failure."""
    for _ in range(5):
        if proc.poll() is not None:
            break
        try:
            _, tree = dump()
            in_folio = (node_in(tree, rid="packetFolioStatus") is not None and
                        any(node_in(tree, rid=rid) is not None for rid in (
                            "packetFolioChoose", "packetFolioBuild", "packetFolioInspect")))
            in_lens = (node_in(tree, rid="packetFolioLensZoom") is not None and
                       node_in(tree, rid="packetFolioLensPaper") is not None)
            in_sheet = (node_in(tree, rid="swSheetRoot") is not None and
                        any(node_in(tree, rid="swSheetTitle", text=label) is not None for label in (
                            "Choose pages", "Move", "Replace", "Source order", "Change limit", "Size unit")))
            if not (in_folio or in_lens or in_sheet):
                break
            adb("shell", "input", "keyevent", "4")
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired, ET.ParseError):
            break
    try:
        native_log, _ = proc.communicate(timeout=35)
        print("Native cleanup: " + ("confirmed" if b"private proof closed and workspace removed"
                                   in native_log else "unconfirmed"))
    except subprocess.TimeoutExpired:
        print("Native cleanup: unconfirmed after bounded close")
        proc.terminate()


def main():
    global RUNNER, HIT_48_PX
    # Do not operate on a developer machine, physical device or any personal files.
    if (os.environ.get("GITHUB_ACTIONS") != "true" or
            not re.fullmatch(r"[a-f0-9]{40}", os.environ.get("GITHUB_SHA", "")) or
            not os.environ.get("GITHUB_REF", "").startswith("refs/heads/review/native-folio-proof-")):
        raise SystemExit("This native probe runs only in its isolated GitHub Actions lane")
    listed = adb("devices").decode().splitlines()[1:]
    devices = [line.split() for line in listed if line.strip()]
    if (len(devices) != 1 or devices[0][1:] != ["device"] or
            not devices[0][0].startswith("emulator-") or
            adb("shell", "getprop", "ro.kernel.qemu").strip() != b"1"):
        raise SystemExit("Expected one freshly created GitHub Actions Android emulator")
    artifact_dir = pathlib.Path(os.environ["RUNNER_TEMP"]).resolve() / "scanwhirl-optical-folio"
    artifact_dir.mkdir(exist_ok=False)
    apk_hash = os.environ["MUSE_APK_SHA256"]
    if not re.fullmatch(r"[a-f0-9]{64}", apk_hash):
        raise SystemExit("Expected verified exact test APK SHA-256")
    density_text = adb("shell", "wm", "density").decode().strip()
    target_height = HIT_48_PX = round(48 * int(re.findall(r"density:\s*(\d+)", density_text)[-1]) / 160)
    tests = []
    registered = adb("shell", "pm", "list", "instrumentation", PKG).decode().splitlines()
    component = f"instrumentation:{INSTRUMENTATION} (target={PKG})"
    if component not in {line.strip() for line in registered}:
        raise AssertionError(f"Installed synthetic instrumentation registration mismatch: {registered!r}")
    proc = subprocess.Popen(["adb", "shell", "am", "instrument", "-w", INSTRUMENTATION],
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    RUNNER = proc
    a1 = "Fictional application, page 1"
    a2 = "Fictional application, page 2"
    b1 = "Fictional declaration, page 1"
    b2 = "Fictional declaration, page 2"
    try:
        click("packetFolioChoose")
        for label in (a2, b1, a1):
            click(text=label)
        click("swSheetPrimary", text="Use these pages")
        see_page("Packet page 1 of 3", a2)
        tests.append(shot(artifact_dir, "01-source-a2-in-slot-1", "Packet page 1 of 3", a2, (a2, b1, a1)))
        click("packetFolioMove")
        click(desc="One position later")
        see_page("Packet page 2 of 3", a2)
        tests.append(shot(artifact_dir, "02-moved-a2-keeps-source", "Packet page 2 of 3", a2, (b1, a2, a1)))
        click("packetFolioReplace")
        click(desc=b2)
        see_page("Packet page 2 of 3", b2)
        tests.append(shot(artifact_dir, "03-replaced-only-slot-2", "Packet page 2 of 3", b2, (b1, b2, a1)))
        click("packetFolioUnit")
        click(desc="MB")
        enter_limit(2, target_height)
        click("packetFolioBuild")
        see_page("PDF page 2 of 3", b2, receipt_expected=True)
        target("packetFolioStatus", text="Within limit")
        tests.append(shot(artifact_dir, "04-measured-output-slot-2", "PDF page 2 of 3", b2, (b1, b2, a1), check_limit=2000000))
        click("packetFolioSourceOrder")
        target("swSheetTitle", text="Source order")
        receipt = target("swSheetMessage")[2].get("text", "")
        if receipt != f"1. {b1}\n2. {b2}\n3. {a1}":
            raise AssertionError("Actual output receipt did not preserve both neighbor positions")
        click("swSheetPrimary", text="OK")
        click("packetFolioInspect")
        target("packetFolioLensZoom", text="Enlarge page")
        lens_raw, _, lens_paper = target("packetFolioLensPaper")
        lens_png = artifact_dir / "06-real-full-page.png"
        lens_png.write_bytes(adb("exec-out", "screencap", "-p"))
        (artifact_dir / "06-real-full-page.xml").write_bytes(lens_raw)
        lens_colors = confirm_native_paper_pixels(lens_png, lens_paper, b2)
        tests.append({"name": "06-real-full-page", "png_sha256": hashlib.sha256(lens_png.read_bytes()).hexdigest(),
                      "xml_sha256": hashlib.sha256(lens_raw).hexdigest(), "native_paper_rgb": lens_colors})
        click("packetFolioLensZoom", text="Enlarge page")
        target("packetFolioLensZoom", text="Fit page")
        target("packetFolioLensHorizontal", predicate=lambda n: n.get("scrollable") == "true")
        tests[-1]["vertical_pan_changed_pixels"] = visible_lens_scroll(artifact_dir)
        click("packetFolioLensZoom", text="Fit page")
        target("packetFolioLensZoom", text="Enlarge page")
        adb("shell", "input", "keyevent", "4")
        see_page("PDF page 2 of 3", b2, receipt_expected=True)
        click("packetFolioChangeLimit")
        target("swSheetTitle", text="Change limit")
        click("packetFolioRecheckUnit")
        click(desc="KB")
        enter_limit(90, target_height, field_id="packetFolioRecheckLimit")
        click("swSheetSecondary", text="Cancel")
        target("packetFolioStatus", text="Within limit")
        target("packetFolioExactSizes", predicate=lambda n:
               (result_sizes(n.get("text", "")) or (0, 0))[1] == 2_000_000)
        click("packetFolioChangeLimit")
        target("swSheetTitle", text="Change limit")
        click("packetFolioRecheckUnit")
        click(desc="B")
        enter_limit(1, target_height, field_id="packetFolioRecheckLimit")
        click("swSheetPrimary", text="Check again")
        see_page("PDF page 2 of 3", b2, receipt_expected=True)
        target("packetFolioStatus", text="Over limit")
        tests.append(shot(artifact_dir, "05-honest-over-limit", "PDF page 2 of 3", b2, (b1, b2, a1), check_limit=1))
        adb("shell", "input", "keyevent", "4")
        log, _ = proc.communicate(timeout=45)
        if b"private proof closed and workspace removed" not in log:
            raise AssertionError("Private synthetic workspace cleanup not confirmed by native entry")
        require_no_app_faults()
        (artifact_dir / "report.json").write_text(json.dumps({
            "sha": os.environ["GITHUB_SHA"], "apk_sha256": apk_hash, "serial": devices[0][0],
            "api": adb("shell", "getprop", "ro.build.version.sdk").decode().strip(),
            "viewport": adb("shell", "wm", "size").decode().strip(),
            "density": density_text,
            "language": "English", "kind": "opt-in native proof, not official Atlas",
            "cleanup": True, "app_anrs_or_crashes": 0,
            "emulator_wait_dialogs": EMULATOR_DIALOGS, "captures": tests
        }, indent=2) + "\n", encoding="utf-8")
    except Exception as error:
        failure_details(artifact_dir, error)
        raise
    finally:
        if proc.poll() is None:
            attempt_cleanup(proc)
        try:
            adb("shell", "rm", "-f", DUMP, timeout=5)
        except (subprocess.TimeoutExpired, subprocess.CalledProcessError):
            pass


if __name__ == "__main__":
    main()
