"""Read-only native visual claims from one fictional GitHub test APK; never run locally."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import time
import xml.etree.ElementTree as ET

PRODUCT = "c493a308ef08c967718602823a02d542df82f3a2"
PROOF_REF = "refs/heads/review/proofline-faultline-native-r3"
PACKAGE = "com.scanwhirl.app.test"
MODES = (("themeBrightnessSystem", "Same as phone"),
         ("themeBrightnessLight", "Light"), ("themeBrightnessDark", "Dark"))
SIGNATURE_LIGHT = (216, 207, 192)
SIGNATURE_DARK = (17, 24, 23)
FAULTLINE_LIGHT = {"bg": (244, 240, 248), "canvas": (228, 221, 240), "accent": (85, 54, 132),
                   "body": (33, 24, 44), "text2": (69, 59, 84)}
FAULTLINE_DARK = {"bg": (18, 16, 33), "canvas": (27, 21, 48), "accent": (205, 177, 255),
                  "body": (246, 236, 255), "text2": (218, 204, 232),
                  "on_accent": (38, 22, 67), "danger": (255, 166, 154)}
PIGMENTS = {"left": (56, 59, 117), "right": (160, 68, 56), "amber_highlight": (255, 224, 161),
            "fictional_stock": (255, 243, 218)}
NEUTRAL_PAPER = (252, 248, 239)
FRAMES = {}

def insist(ok, message):
    if not ok:
        raise AssertionError(message)

def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()

def host_guard():
    for key, expected in (("GITHUB_ACTIONS", "true"),
                          ("RUNNER_ENVIRONMENT", "github-hosted"),
                          ("GITHUB_REPOSITORY", "cybium/ScanWhirl"),
                          ("GITHUB_REF", PROOF_REF),
                          ("PRODUCT_SHA", PRODUCT)):
        insist(os.environ.get(key) == expected, "not the pinned hosted proof: " + key)
    product = Path(os.environ["RUNNER_TEMP"]) / "proofline-product"
    source = subprocess.check_output(["git", "-C", str(product), "rev-parse", "HEAD"],
                                     text=True).strip()
    insist(source == PRODUCT, "wrong detached product source")
    definition = (product / "app/src/main/java/com/scanwhirl/app/ui/kit/SwThemeDef.kt").read_text(encoding="utf-8")
    insist(re.search(r'\bFAULTLINE\s*\(\s*"faultline"\s*,\s*R\.string\.theme_def_faultline\b', definition),
           "selected palette label is not bound to the stable faultline ID")
    apk = Path(os.environ["APK"]).resolve()
    insist(apk.is_relative_to(product.resolve()), "test APK not built from exact source tree")
    digest = sha(apk)
    insist(re.fullmatch("[a-f0-9]{64}", digest) and digest == os.environ["APK_SHA256"],
           "APK changed between build and launch")
    raw = subprocess.check_output(["adb", "devices"], text=True)
    devices = [line.split() for line in raw.splitlines()[1:] if line.strip()]
    insist(len(devices) == 1 and devices[0][1:] == ["device"] and
           re.fullmatch(r"emulator-[0-9]+", devices[0][0]), "expected one emulator and no other device")
    os.environ["ANDROID_SERIAL"] = devices[0][0]
    return apk, digest

def root():
    return atlas.hierarchy(force=True)

def own(top, simple):
    insist(atlas.top_screen(top) == (PACKAGE, simple), "wrong activity: " + simple)

def widget(tree, *, rid=None, text=None, desc=None, target=0):
    node = atlas.find(tree, rid=rid, text=text, desc=desc)
    label = rid or text or desc
    insist(node is not None and node.get("package") == PACKAGE, "missing native control: " + label)
    x0, y0, x1, y1 = atlas.parse_bounds(node.get("bounds"))
    insist(0 <= x0 < x1 <= atlas.WIDTH and 0 <= y0 < y1 <= atlas.HEIGHT, "out of frame: " + label)
    if target:
        # Android dp() rounds measured bounds to integer pixels.
        floor = round(target * atlas.DENSITY)
        insist(node.get("clickable") == "true" and node.get("enabled") == "true"
               and x1 - x0 >= floor and y1 - y0 >= floor, "small or inactive action: " + label)
    return node, (x0, y0, x1, y1)

def tap(*, rid=None, text=None, desc=None, target=48):
    tree = root()
    node, _ = widget(tree, rid=rid, text=text, desc=desc, target=target)
    insist(atlas.tap_node(tree, node), "tap failed")

def wait_until(check, detail, seconds=18):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        tree = root()
        if tree is not None and check(tree):
            return tree
        time.sleep(.25)
    raise AssertionError(detail)

def shot(slug, simple):
    record = atlas.capture("proofline", slug, [simple])
    own(record["window"], simple)
    insist(record["capture_status"] == "ok" and not record["secure"], "missing native pixels: " + slug)
    png, xml = (atlas.OUT / record[key] for key in ("png", "xml"))
    tree = ET.parse(xml).getroot()
    FRAMES[slug] = {"png": png.name, "png_sha256": sha(png),
                    "xml": xml.name, "xml_sha256": sha(xml)}
    return png, tree

def record_completed_frame(slug):
    # A subsequent failure must not erase already-validated raw observations.
    # This line does not certify the full journey, comparison, or release.
    row = {
        "scope": "individual_frame_checks_only",
        "merge_evidence": False,
        "product_sha": PRODUCT,
        "proof_sha": os.environ["GITHUB_SHA"],
        "apk_sha256": os.environ["APK_SHA256"],
        "android_api": 35,
        "width_dp": atlas.dp_width(atlas.WIDTH, atlas.DENSITY),
        "slug": slug,
        **FRAMES[slug],
    }
    with (atlas.OUT / "completed-frames.jsonl").open("a", encoding="utf-8") as out:
        out.write(json.dumps(row, sort_keys=True) + "\n")

def raster(path):
    w, h, lines, channels = atlas._png_pixels(path)
    insist((w, h) == (atlas.WIDTH, atlas.HEIGHT), "screenshot dimensions changed")
    def px(x, y):
        x, y = round(x), round(y)
        insist(0 <= x < w and 0 <= y < h, "sample outside frame")
        index = x * channels
        return tuple(lines[y][index:index + 3])
    return px

def paint_counts(px, box, colors, stride=4):
    x0, y0, x1, y1 = (round(v) for v in box)
    counts = dict.fromkeys(colors, 0)
    by_rgb = {rgb: role for role, rgb in colors.items()}
    for y in range(y0 + 2, y1 - 2, stride):
        for x in range(x0 + 2, x1 - 2, stride):
            role = by_rgb.get(px(x, y))
            if role is not None:
                counts[role] += 1
    return counts

def visible_ink(px, box, ink, label, *, start=.14, end=.90):
    # A real text/icon color must be painted within the interior of the
    # expected control, not just reported as an XML node under an obstruction.
    # This is a positive pixel witness, not OCR or independent visual sign-off.
    x0, y0, x1, y1 = box
    w, h = x1 - x0, y1 - y0
    count = paint_counts(px, (x0 + .12 * w, y0 + start * h,
                               x1 - .12 * w, y0 + end * h), {"ink": ink}, stride=1)["ink"]
    insist(count >= 8, "expected foreground not painted: " + label)
    return count

def start_library_in_light():
    insist(atlas.launch(), "Library not ready")
    tree = root()
    if atlas.theme_toggle(tree, "dark") is None:
        toggle = atlas.theme_toggle(tree, "light")
        insist(toggle is not None and toggle.get("package") == PACKAGE, "missing Light toggle")
        insist(atlas.tap_node(tree, toggle), "Light toggle did not accept a tap")
        wait_until(lambda frame: atlas.theme_toggle(frame, "dark") is not None,
                   "Light did not apply in Library")

def empty_faultline_library():
    # Capture only the actual empty document tab, not the retained Me destination.
    wait_until(lambda frame: is_selected(frame, "swNavLibrary")
               and atlas.find(frame, rid="swHomeSearch") is not None
               and atlas.find(frame, rid="swEmptyTitle", text="Nothing scanned yet") is not None,
               "selected empty Library did not become visible")
    png, tree = shot("faultline-empty-library", "ShellActivityCyan")
    insist(is_selected(tree, "swNavLibrary"), "captured a non-Library tab")
    _, title = widget(tree, rid="swEmptyTitle", text="Nothing scanned yet")
    _, scan = widget(tree, rid="swEmptyScan", text="Scan a document", target=56)
    _, import_button = widget(tree, rid="swEmptyImport", text="Import photos or a PDF", target=48)
    insist(title[3] < scan[1] < scan[3] <= import_button[1], "empty actions not clear and separate")
    insist(atlas.find(tree, rid="swDocName") is None, "Library is not the clean fictional case")

    # Decorative cover is deliberately omitted from accessibility. Its exact
    # modern slot is 280 x 110dp with a 10dp gap to the title.
    px = raster(png)
    d = atlas.DENSITY
    y1 = title[1] - round(10 * d)
    y0 = y1 - round(110 * d)
    x0 = round(atlas.WIDTH / 2 - 140 * d)
    counts = paint_counts(px, (x0, y0, atlas.WIDTH - x0, y1), PIGMENTS, stride=2)
    insist(all(n >= 12 for n in counts.values()), "Faultline cover pigments missing: " + repr(counts))
    FRAMES["faultline-empty-library"].update({"cover_exact_color_samples": counts,
        "critical_control_ink_samples": {
            "Scan a document": visible_ink(px, scan, FAULTLINE_DARK["on_accent"], "Scan a document"),
            "Import photos or a PDF": visible_ink(px, import_button, FAULTLINE_DARK["accent"], "Import photos or a PDF")}})

    record_completed_frame("faultline-empty-library")
    tap(rid="swEmptyImport")
    wait_until(lambda frame: atlas.find(frame, rid="importPdf") is not None,
               "empty Import did not open the real chooser")
    png, tree = shot("faultline-empty-import-chooser", "ShellActivityCyan")
    px = raster(png)
    widget(tree, rid="importPhotos", target=48)
    widget(tree, rid="importPdf", target=48)
    _, close = widget(tree, rid="importClose", target=48)
    title_roles = {"Photos": "importPhotosTitle", "PDF file": "importPdfTitle"}
    counts = {}
    for label, rid in title_roles.items():
        _, bounds = widget(tree, rid=rid, text=label)
        counts[label] = visible_ink(px, bounds, FAULTLINE_DARK["body"], label)
    # Close itself is required by its native target; caption the raw controls
    # only after cold viewing confirms the icon is visible.
    FRAMES["faultline-empty-import-chooser"].update({"painted_title_samples": counts,
                                                      "dismiss_bounds": close})
    tap(rid="importClose")
    wait_until(lambda frame: atlas.find(frame, rid="importPdf") is None,
               "Import chooser did not close")
    record_completed_frame("faultline-empty-import-chooser")

def palette(tree, name, selected=None):
    for node in tree.iter("node"):
        if (atlas.rid_name(node) == "themeCardRoot" and node.get("package") == PACKAGE
                and (node.get("content-desc") or "").split(", ", 1)[0] == name
                and (selected is None or node.get("selected") == str(selected).lower())):
            bounds = atlas.parse_bounds(node.get("bounds"))
            if bounds is not None and atlas.rect_area(bounds) > 0:
                return node
    return None

def is_selected(tree, rid):
    n = atlas.find(tree, rid=rid)
    return n is not None and n.get("selected") == "true"

def tap_palette(name):
    tree = root()
    node = palette(tree, name, False)
    insist(node is not None and node.get("clickable") == "true" and node.get("enabled") == "true",
           "missing live palette: " + name)
    x0, y0, x1, y1 = atlas.parse_bounds(node.get("bounds"))
    min_px = round(48 * atlas.DENSITY)
    insist(x1 - x0 >= min_px and y1 - y0 >= min_px, "small palette: " + name)
    insist(atlas.tap_node(tree, node), "palette tap failed: " + name)

def appearance_frame(slug, mode, name, expected):
    wait_until(lambda frame: is_selected(frame, mode) and palette(frame, name, True) is not None,
               "mode or palette did not become selected: " + slug)
    time.sleep(.65)  # settle AppCompat recreation, not a motion assertion
    png, tree = shot(slug, "ThemeGalleryActivity")
    mode_bounds = {}
    widget(tree, rid="swHeaderTitle", text="Appearance")
    for rid, label in MODES:
        node, bounds = widget(tree, rid=rid, text=label, target=48)
        insist((node.get("selected") == "true") == (rid == mode), "incorrect mode selection")
        mode_bounds[rid] = bounds
    chosen = palette(tree, name, True)
    insist(chosen is not None, "captured wrong palette")
    _, sample_label = widget(tree, rid="themeProofLabel", text="Sample page")
    px = raster(png)
    d = atlas.DENSITY
    y0 = sample_label[1] - round(6 * d) - round(156 * d)
    obs = {"selected_palette": name, "selected_mode": mode}
    if name == "Faultline":
        # On Faultline the old centered registration drawing is replaced by the
        # literal two-plate vector. Check exact pixels for both inks, amber, the
        # fictional stock, and the exposed canvas. Check selected mode text
        # separately for the actual palette accent, not the hero's pigments.
        obs["stable_palette_id"] = "faultline"
        x0 = round(16 * d)
        y1 = sample_label[1] - round(6 * d)
        counts = paint_counts(px, (x0, y0, atlas.WIDTH - x0, y1),
                              {**PIGMENTS, "canvas": expected["canvas"]}, stride=2)
        outer = px(8 * d, y0 + 34 * d)
        mode_samples = {label: visible_ink(px, mode_bounds[rid],
                        expected["accent"] if rid == mode else expected["text2"], label)
                        for rid, label in MODES}
        card_bounds = atlas.parse_bounds(chosen.get("bounds"))
        card_name_ink = visible_ink(px, card_bounds, expected["body"], "Faultline card", start=.35)
        insist(outer == expected["bg"] and all(n >= 12 for n in counts.values()),
               "wrong Faultline colors in " + slug + ": " + repr((outer, counts)))
        obs.update({"rgb": expected, "cover_exact_color_samples": counts,
                    "mode_label_ink_samples": mode_samples, "faultline_card_ink_samples": card_name_ink})
    else:
        platen = px(atlas.WIDTH * .16, y0 + 156 * d * .23)
        paper = px(atlas.WIDTH * .51, y0 + 156 * d * .20)
        insist(platen == expected and paper == NEUTRAL_PAPER, "wrong Signature sample: " + slug)
        obs.update({"platen_rgb": list(platen), "sample_rgb": list(paper)})
    FRAMES[slug].update(obs)
    record_completed_frame(slug)

def enter_appearance():
    tap(rid="swNavMe")
    tap(rid="swMeSettings")
    insist(atlas.wait_activity("SettingsActivity", timeout=12), "Settings not opened")
    tap(rid="rowThemeGallery")
    insist(atlas.wait_activity("ThemeGalleryActivity", timeout=12), "Appearance not opened")

def leave_appearance(expected_palette):
    atlas.back()
    insist(atlas.wait_activity("SettingsActivity", timeout=12), "failed to return to Settings")
    wait_until(lambda frame: atlas.find(frame, rid="subThemeGallery", text=expected_palette) is not None,
               "Settings did not reflect selected palette: " + expected_palette)
    atlas.back()
    insist(atlas.wait_activity("ShellActivityCyan", timeout=12), "failed to return to Shell")
    tap(rid="swNavLibrary")
    wait_until(lambda frame: is_selected(frame, "swNavLibrary")
               and atlas.find(frame, rid="swHomeSearch") is not None,
               "Library did not become the selected shell tab")

def start_faultline():
    enter_appearance()
    appearance_frame("signature-light-reference", "themeBrightnessLight", "Signature Teal", SIGNATURE_LIGHT)
    tap_palette("Faultline")
    appearance_frame("faultline-light", "themeBrightnessLight", "Faultline", FAULTLINE_LIGHT)
    tap(rid="themeBrightnessDark")
    appearance_frame("faultline-dark", "themeBrightnessDark", "Faultline", FAULTLINE_DARK)
    leave_appearance("Faultline")

def restore_signature():
    enter_appearance()
    tree = root()
    insist(is_selected(tree, "themeBrightnessDark") and palette(tree, "Faultline", True) is not None,
           "Faultline Dark did not persist through fictional editing")
    tap_palette("Signature Teal")
    appearance_frame("signature-restored-dark", "themeBrightnessDark", "Signature Teal", SIGNATURE_DARK)
    leave_appearance("Signature Teal")

def edit_fictional_pdf(slug, *, seed=False, matte=None):
    # Atlas supplies only its fictional PDF and the proven native picker/import
    # route. Declared states here are used for that helper, not a full Atlas run.
    if seed:
        atlas.declare_core_states()
        insist(atlas.seed() and atlas.import_fixture(), "stock fictional PDF import did not finish")
    insist(atlas.open_viewer(), "fixture could not be opened from Library")
    tree = wait_until(lambda frame: atlas.find(frame, rid="docName", text=atlas.FIXTURE) is not None,
                      "correct fixture was not the open document")
    widget(tree, rid="docName", text=atlas.FIXTURE)
    tap(desc="Edit & crop")
    insist(atlas.wait_activity("PageViewerActivity", timeout=12), "Edit action did not open native editor")
    wait_until(lambda frame: atlas.find(frame, rid="pageImage", desc="Page 1 of 3") is not None,
               "wrong fixture page in editor")
    time.sleep(.8)
    png, tree = shot(slug, "PageViewerActivity")
    _, img = widget(tree, rid="pageImage", desc="Page 1 of 3")
    _, count = widget(tree, rid="pageIndicator", target=48)
    _, back = widget(tree, rid="btnClose", desc="Back", target=48)
    _, pager = widget(tree, rid="pager")
    _, dock = widget(tree, rid="pageDock")
    buttons = {command: widget(tree, desc=command, target=48)[1]
               for command in ("Rotate", "Crop", "Filter", "Delete")}
    insist(count[3] <= img[1] and img[3] <= dock[1], "editor chrome overlays paper")
    # Atlas builds an A4 first page with two printed lines around its upper
    # quarter. Require both white sheet and dark ink within that fitted region.
    px = raster(png)
    iw, ih = img[2] - img[0], img[3] - img[1]
    h = min(ih, iw * 842 / 595)
    w = h * 595 / 842
    top = img[1] + (ih - h) / 2
    left = img[0] + (iw - w) / 2
    samples = [px(left + w * x / 120, top + h * y / 160)
               for x in range(13, 87) for y in range(13, 25)]
    insist(sum(min(c) > 220 for c in samples) >= 100 and
           sum(max(c) < 100 for c in samples) >= 10, "fictional PDF paper/ink missing")
    # Compare a second, page-wide sampling grid and the actual printed band
    # under both palettes. Only chrome pixels may change when the palette changes.
    page = samples + [px(left + w * x / 37, top + h * y / 53)
                      for x in range(2, 36) for y in range(2, 52)]
    insist(all(max(c) - min(c) <= 2 for c in page), "document pixels carry palette color")
    paper_hash = hashlib.sha256(bytes(b for c in page for b in c)).hexdigest()
    info = {"fixture_sha256": sha(atlas.OUT / atlas.FIXTURE_PDF),
            "paper_sample_count": len(page), "paper_sample_sha256": paper_hash,
            "fitted_paper_rectangle": [round(x, 2) for x in (left, top, w, h)]}
    if matte is not None:
        checked_labels = {label: visible_ink(px, bounds,
                          FAULTLINE_DARK["danger" if label == "Delete" else "text2"], label, start=.56, end=.98)
                          for label, bounds in buttons.items()}
        checked_labels["1 / 3"] = visible_ink(px, count, FAULTLINE_DARK["body"], "1 / 3")
        checked_labels["Back"] = visible_ink(px, back, FAULTLINE_DARK["body"], "Back")
        x0, y0, x1, y1 = pager
        margin = 4 * atlas.DENSITY
        mat_pixels = []
        for x in range(1, 20):
            for y in range(1, 20):
                sx, sy = x0 + (x1 - x0) * x / 20, y0 + (y1 - y0) * y / 20
                if (sx < left - margin or sx > left + w + margin or
                        sy < top - margin or sy > top + h + margin):
                    mat_pixels.append(px(sx, sy))
        insist(mat_pixels.count(matte) >= 8 and not set(mat_pixels).intersection(PIGMENTS.values()),
               "Faultline Edit does not have plain indigo matte outside the paper")
        info.update({"outside_paper_matte_rgb": list(matte),
                     "outside_paper_matte_samples": mat_pixels.count(matte),
                     "critical_label_ink_samples": checked_labels})
    FRAMES[slug].update(info)
    record_completed_frame(slug)
    return info

def require_install_success(stdout):
    lines = [line.strip() for line in stdout.splitlines() if line.strip()]
    insist(bool(lines) and lines[-1] == "Success" and lines.count("Success") == 1
           and not any(line.startswith(("Failure", "Error", "adb: failed")) for line in lines),
           "ADB did not return exactly one final Success; see adb-install.json")

def install_exact_test_apk(apk, digest):
    diagnostic = {"package": PACKAGE, "apk_sha256": digest, "phase": "adb_install"}
    try:
        out = atlas.adb("install", "-r", apk, check=True, timeout=100)
        diagnostic["stdout"] = out[:1500]
        print("bounded adb install stdout:", repr(diagnostic["stdout"]), flush=True)
        require_install_success(out)
        diagnostic["phase"] = "test_package_postcondition"
        paths = atlas.adb("shell", "pm", "path", PACKAGE, check=True).splitlines()
        listed = atlas.adb("shell", "pm", "list", "packages", "--user", "0", PACKAGE,
                           check=True).splitlines()
        diagnostic["pm_path"] = paths
        diagnostic["listed_packages"] = listed
        insist(listed == ["package:" + PACKAGE] and len(paths) == 1
               and paths[0].startswith("package:/data/app/") and paths[0].endswith("/base.apk"),
               "expected one installed, exact test package after ADB Success")
        insist(sha(apk) == digest, "installed APK source changed")
        diagnostic["phase"] = "verified"
    except subprocess.CalledProcessError as failure:
        diagnostic["returncode"] = failure.returncode
        for key in ("stdout", "stderr"):
            value = getattr(failure, key, None)
            if isinstance(value, bytes):
                value = value.decode("utf-8", "replace")
            if value:
                diagnostic[key] = str(value)[:1500]
        raise
    finally:
        (atlas.OUT / "adb-install.json").write_text(
            json.dumps(diagnostic, indent=2) + "\n", encoding="utf-8")

def main():
    apk, digest = host_guard()
    global atlas
    import atlas
    insist(atlas.adb("shell", "getprop", "ro.kernel.qemu", check=True) == "1"
           and atlas.adb("shell", "getprop", "ro.build.version.sdk", check=True) == "35",
           "not the approved API35 emulator")
    atlas.device_size_and_density()
    dp = atlas.dp_width(atlas.WIDTH, atlas.DENSITY)
    insist(abs(dp - 411.43) < 1 and atlas.HEIGHT > atlas.WIDTH, "wrong modern portrait profile")
    insist(not atlas.adb("shell", "pm", "path", PACKAGE), "emulator already has the app")
    install_exact_test_apk(apk, digest)
    atlas.adb("logcat", "-c", check=True)
    start_library_in_light()
    start_faultline()
    empty_faultline_library()
    under_faultline = edit_fictional_pdf("faultline-fictional-page-edit", seed=True, matte=FAULTLINE_DARK["canvas"])
    insist(atlas.launch(), "could not return to Library after read-only Edit")
    restore_signature()
    under_signature = edit_fictional_pdf("signature-restored-fictional-page-edit")
    for key in ("fixture_sha256", "paper_sample_sha256", "paper_sample_count", "fitted_paper_rectangle"):
        insist(under_faultline[key] == under_signature[key], "expected same fictional paper: " + key)
    atlas.collect_crashes()
    insist(not any(atlas.app_owned_crash(x) for x in atlas.CRASHES)
           and not any(atlas.app_owned_anr(x) for x in atlas.ANRS), "app crash or ANR")
    report = {"product_sha": PRODUCT, "proof_sha": os.environ["GITHUB_SHA"],
              "apk_sha256": digest, "android_api": 35, "width_dp": dp,
              "language": "en", "synthetic_only": True, "merge_evidence": False,
              "palette_restored_by": "actual Signature palette tap, not Undo",
              "paper_comparison": "same saved fictional page and rendered samples; no edit or export invoked",
              "candidate_share_frames_after_independent_cold_review": [
                  "faultline-empty-library", "faultline-light", "faultline-dark", "faultline-fictional-page-edit"],
              "frames": FRAMES}
    (atlas.OUT / "proofline-native.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(report, indent=2), flush=True)

if __name__ == "__main__":
    main()
