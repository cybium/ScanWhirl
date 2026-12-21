#!/usr/bin/env python3
"""Future Cohort A synthetic native supplement. Runs only after exact stock pins are reviewed."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import statistics
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

PKG = "com.scanwhirl.app.test"
HOME = "com.scanwhirl.app.ui.shell.ShellActivityCyan"
SETTINGS = "com.scanwhirl.app.ui.SettingsActivity"
GALLERY = "com.scanwhirl.app.ui.ThemeGalleryActivity"
LEG_COUNTS = {"light": 85, "dark": 75, "hindi": 76, "font200": 77, "small24": 77}
WIDTH, HEIGHT, DPI = 1080, 2400, 420
DP = DPI / 160
MIN_TOUCH = round(48 * DP)
ENDONYMS = {"en": "English", "hi": "\u0939\u093f\u0928\u094d\u0926\u0940"}
CHIP = {"en": "Language", "hi": "\u092d\u093e\u0937\u093e"}
MODE_IDS = {"system": "themeBrightnessSystem", "light": "themeBrightnessLight", "dark": "themeBrightnessDark"}
MODE_LABEL = {"system": "Same as phone", "light": "Light", "dark": "Dark"}
STOCK_NAMES = ("signature", "midnight", "graphite", "sepia", "forest", "amber", "rose", "arctic", "amoled", "auto")


def need(ok, message):
    if not ok:
        raise AssertionError(message)


def sha(path):
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def check_pins(pins):
    for key, length in (("product_sha", 40), ("apk_sha256", 64), ("wrapper_sha", 40)):
        need(re.fullmatch(rf"[a-f0-9]{{{length}}}", pins.get(key) or ""), "Unset/invalid reviewed pin: " + key)
    need(type(pins.get("apk_bytes")) is int and pins["apk_bytes"] > 0, "Unset APK byte count")
    need(type(pins.get("stock_run")) is int and pins["stock_run"] > 0, "Unset stock run")
    need(re.fullmatch(r"refs/heads/review/[a-z0-9-]+", pins.get("review_ref") or ""), "Unset approved review ref")
    reports = pins.get("stock_reports") or {}
    need(set(reports) == set(LEG_COUNTS), "Every stock leg must be pinned")
    need(all(re.fullmatch(r"[a-f0-9]{64}", val or "") for val in reports.values()), "Unset stock report digest")
    need(pins.get("fixture_name") == "e2e-three-pages", "Only the approved stock fictional fixture is allowed")


def check_report(report, leg, pins):
    required = report.get("required", {})
    observed = required.get("results", [])
    needed = LEG_COUNTS[leg]
    need(report.get("leg") == leg and report.get("sha") == pins["product_sha"], "Wrong stock leg/source: " + leg)
    need(report.get("provenance", {}).get("apk_sha256") == pins["apk_sha256"], "Wrong stock APK: " + leg)
    verdict = report.get("verdict", {})
    need(verdict.get("status") == "PASS" and verdict.get("merge_evidence") is True,
         "Missing full stock PASS for leg: " + leg)
    need(len(required.get("declared", [])) == len(observed) == needed and
         all(row.get("status") == "captured" for row in observed) and
         not required.get("missing") and not required.get("failed"), "Incomplete stock required states: " + leg)


def guard(args, pins):
    # This is intentionally the first step. The committed template cannot inspect an APK or device.
    check_pins(pins)
    for key, val in (("GITHUB_ACTIONS", "true"), ("GITHUB_REPOSITORY", "cybium/ScanWhirl"),
                     ("GITHUB_EVENT_NAME", "push"), ("GITHUB_REF", pins["review_ref"]),
                     ("GITHUB_SHA", pins["wrapper_sha"])):
        need(os.environ.get(key) == val, "Not the approved hosted execution: " + key)
    need(args.reports.resolve().name.endswith("-" + str(pins["stock_run"])), "Stock archive directory/run does not match")
    for leg, report_sha in pins["stock_reports"].items():
        report_path = args.reports / ("atlas-" + leg) / leg / "report.json"
        need(sha(report_path) == report_sha, "Stock report digest mismatch: " + leg)
        check_report(json.loads(report_path.read_text(encoding="utf-8")), leg, pins)

    git = lambda *cmd: subprocess.check_output(["git", "-C", str(args.source), *cmd], text=True, timeout=20).strip()
    need(git("rev-parse", "HEAD") == pins["product_sha"], "Action helper checkout is not the exact product")
    need(not git("status", "--porcelain"), "Use a clean, detached product checkout")
    need(args.apk.stat().st_size == pins["apk_bytes"] and sha(args.apk) == pins["apk_sha256"], "APK length or digest mismatch")
    need(not args.output.exists() and not args.output.resolve().is_relative_to(args.source.resolve()),
         "Evidence directory must be new and outside the checkout")

    devices = subprocess.check_output(["adb", "devices"], text=True, timeout=15)
    rows = [n.split() for n in devices.splitlines()[1:] if n.strip()]
    need(len(rows) == 1 and len(rows[0]) == 2 and rows[0][1] == "device"
         and re.fullmatch(r"emulator-\d+", rows[0][0]), "Expected exactly one disposable emulator")
    os.environ["ANDROID_SERIAL"] = rows[0][0]
    os.environ["OUT"] = str(args.output.resolve())
    sys.dont_write_bytecode = True
    sys.path.insert(0, str(args.source / "tools" / "e2e"))
    import flow_driver as f
    import uitool

    need(f.PKG == PKG and f.OUT == args.output.resolve(), "Unexpected helper scope")
    need(f.adb("shell", "getprop", "ro.kernel.qemu") == "1", "Not an emulator")
    need(f.adb("shell", "getprop", "ro.build.version.sdk") == "35", "Not the stock API35 profile")
    for metric, wanted in (("size", "1080x2400"), ("density", str(DPI))):
        found = re.findall(rf"(?m)^(?:Physical|Override) {metric}: (.+)$", f.adb("shell", "wm", metric))
        need(found and found[-1] == wanted, "Unexpected effective profile: " + metric)
    need(f.adb("shell", "settings", "get", "system", "font_scale") in ("1", "1.0"), "Use stock 1.0 text for this proof")
    # No install here. Prove the already-provisioned disposable package is byte-exact.
    files = f.adb("shell", "pm", "path", PKG).splitlines()
    need(len(files) == 1 and re.fullmatch(r"package:/data/app/[a-zA-Z0-9_./~=+-]+/base\.apk", files[0])
         and f"/{PKG}-" in files[0], "Expected only the isolated test package base APK")
    installed = f.adb("exec-out", "cat", files[0].removeprefix("package:"), binary=True)
    need(len(installed) == pins["apk_bytes"] and hashlib.sha256(installed).hexdigest() == pins["apk_sha256"],
         "Installed package is not the pinned APK")
    args.output.mkdir(parents=True, exist_ok=False)
    return f, uitool


def one(f, root, **query):
    nodes = [n for n in root.iter("node") if n.get("package") == PKG and f.match(n, **query)
             and f.bounds(n)[2] > f.bounds(n)[0] and f.bounds(n)[3] > f.bounds(n)[1]]
    need(len(nodes) == 1, "Expected one visible owned node: " + repr(query))
    return nodes[0]


def box(f, node, touch=False):
    x1, y1, x2, y2 = f.bounds(node)
    need(0 <= x1 < x2 <= WIDTH and 0 <= y1 < y2 <= HEIGHT, "Node bounds outside display")
    if touch:
        need(node.get("enabled") == node.get("clickable") == "true", "Target not actionable")
        need(min(x2 - x1, y2 - y1) >= MIN_TOUCH, "Target smaller than 48 dp")
    return x1, y1, x2, y2


def tap(f, root, node):
    box(f, node, touch=True)
    f.tap_node(root, node)


def nonoverlap(a, b):
    return max(a[0], b[0]) >= min(a[2], b[2]) or max(a[1], b[1]) >= min(a[3], b[3])


def radio_states(f, root, items):
    states = {}
    for value, selector in items.items():
        node = one(f, root, cls="RadioButton", **selector)
        box(f, node, touch=True)
        need(node.get("checkable") == "true" and node.get("checked") in ("true", "false"), "Missing checked state")
        states[value] = node.get("checked") == "true"
    need(sum(states.values()) == 1, "Radio group must expose one checked choice")
    return next(value for value, on in states.items() if on)


def resumed(f, activity):
    dump = f.adb("shell", "dumpsys", "activity", "activities")
    # Both topResumedActivity and mResumedActivity have appeared in stock runners.
    qualified = {activity, "." + activity.removeprefix("com.scanwhirl.app.")}
    return any("ResumedActivity" in line and any(f"{PKG}/{name} " in line for name in qualified)
               for line in dump.splitlines())


def wait_screen(f, activity, check, timeout=35):
    end = time.monotonic() + timeout
    last = "waiting for resumed activity"
    while time.monotonic() < end:
        if resumed(f, activity):
            try:
                root = f.hierarchy()
                data = check(root)
                return root, data
            except AssertionError as exc:
                last = str(exc)
        time.sleep(.4)
    raise AssertionError(activity + ": " + last)


class Proof:
    def __init__(self, f, uitool, out, source, fixture):
        self.f, self.uitool, self.out, self.source, self.fixture = f, uitool, out, source, fixture
        self.names = f.strings("en")
        self.modes = {k: {"rid": rid, "text": MODE_LABEL[k]} for k, rid in MODE_IDS.items()}
        self.steps = {}
        self.language_actions = []
        self.at = "start"

    def shot(self, tag, activity, check):
        self.at = tag
        f = self.f
        wait_screen(f, activity, check)
        f.capture(tag)
        xml, png = (self.out / (tag + ext) for ext in (".xml", ".png"))
        need(resumed(f, activity) and png.is_file() and xml.is_file(), "Missing matched owned capture")
        data = check(ET.parse(xml).getroot())
        _, settled = wait_screen(f, activity, check)
        need(data == settled, "Captured state did not remain settled around image")
        with png.open("rb") as stream:
            header = stream.read(24)
        need(header[:8] == b"\x89PNG\r\n\x1a\n" and len(header) == 24 and
             int.from_bytes(header[16:20], "big") == WIDTH and int.from_bytes(header[20:24], "big") == HEIGHT,
             "Capture PNG is not from the expected profile")
        self.steps[tag] = {"activity": activity, "state": data, "png_sha256": sha(png), "xml_sha256": sha(xml)}
        return png

    def home(self, lang):
        f = self.f
        words = f.strings(lang)
        nav_label = words["shell_nav_library"]
        theme_names = {words["theme_switch_to_light"], words["theme_switch_to_dark"]}
        def check(root):
            one(f, root, rid="swNavLibrary", desc=nav_label)
            loc = box(f, one(f, root, rid="swLanguageChip", text=CHIP[lang]), touch=True)
            controls = [n for n in root.iter("node") if n.get("package") == PKG
                        and n.get("content-desc") in theme_names]
            need(len(controls) == 1, "Quick appearance control is not uniquely named")
            theme = box(f, controls[0], touch=True)
            need(nonoverlap(loc, theme), "Language and quick appearance targets overlap")
            doc = box(f, one(f, root, rid="swDocName", text=self.fixture))
            need(len([n for n in root.iter("node") if f.match(n, rid="swDocName")]) == 1,
                 "Proof must expose exactly one fictional record")
            return {"localization": lang, "language_box": loc, "appearance_box": theme, "fixture_box": doc}
        return check

    def restart_home(self):
        f = self.f
        f.adb("shell", "am", "force-stop", PKG)
        f.adb("shell", "am", "start", "-W", "-f", "0x10008000", "-n", f"{PKG}/{HOME}")
        wait_screen(f, HOME, self.home("en"))

    def chooser(self, lang):
        def check(root):
            one(self.f, root, rid="swSheetItems")
            items = {k: {"desc": text} for k, text in ENDONYMS.items()}
            observed = radio_states(self.f, root, items)
            need(observed == lang, "Language chooser checked the wrong endonym")
            return {"checked": observed}
        return check

    def choose_language(self, old, new):
        f = self.f
        root, _ = wait_screen(f, HOME, self.home(old))
        tap(f, root, one(f, root, rid="swLanguageChip", text=CHIP[old]))
        root, before = wait_screen(f, HOME, self.chooser(old))
        target = one(f, root, cls="RadioButton", desc=ENDONYMS[new])
        choice_box = box(f, target, touch=True)
        tap(f, root, target)
        _, after = wait_screen(f, HOME, self.home(new))
        self.language_actions.append({"checked_before": before["checked"], "selected": ENDONYMS[new],
                                      "selected_box": choice_box, "visible_after": after["localization"]})

    def mode(self, root):
        return radio_states(self.f, root, self.modes)

    def gallery(self, mode=None, palette=None):
        f = self.f
        def check(root):
            one(f, root, rid="themeGalleryRoot")
            one(f, root, rid="themeBrightnessRow")
            current = one(f, root, rid="themeGalleryCurrentName").get("text")
            observed = self.mode(root)
            need(current and (palette is None or current == palette), "Gallery current palette mismatch")
            need(mode is None or observed == mode, "Gallery mode mismatch")
            proof = box(f, one(f, root, rid="themeGalleryProof"))
            boxes = {key: box(f, one(f, root, rid=rid), touch=True) for key, rid in MODE_IDS.items()}
            need(all(bb[3] <= proof[1] for bb in boxes.values()), "Mode controls overlap the palette sample")
            need(all(nonoverlap(a, b) for i, a in enumerate(boxes.values()) for b in list(boxes.values())[i + 1:]),
                 "Mode controls overlap one another")
            return {"mode": observed, "palette": current, "proof_box": proof, "mode_boxes": boxes}
        return check

    def open_gallery(self, mode=None, palette=None):
        f = self.f
        root, _ = wait_screen(f, HOME, self.home("en"))
        tap(f, root, one(f, root, rid="swNavMe"))
        root, _ = wait_screen(f, HOME, lambda r: one(f, r, rid="swMeSettings"))
        tap(f, root, one(f, root, rid="swMeSettings"))
        root, _ = wait_screen(f, SETTINGS, lambda r: one(f, r, rid="rowThemeGallery"))
        tap(f, root, one(f, root, rid="rowThemeGallery"))
        return wait_screen(f, GALLERY, self.gallery(mode, palette))

    def set_mode(self, mode, palette):
        f = self.f
        root, before = wait_screen(f, GALLERY, self.gallery(palette=palette))
        need(before["mode"] != mode, "Mode trial already selected: " + mode)
        tap(f, root, one(f, root, cls="RadioButton", **self.modes[mode]))
        wait_screen(f, GALLERY, self.gallery(mode, palette))

    def color(self, palette):
        path = self.source / "app/src/main/res/values" / ("colors_sw_" + palette + ".xml")
        value = ET.parse(path).find(f".//color[@name='{palette}_theme_night_tok_accent']").text.strip()
        need(re.fullmatch(r"#[0-9a-fA-F]{6}", value), "Unexpected expected accent")
        return tuple(int(value[i:i + 2], 16) for i in (1, 3, 5))

    def painted(self, tag, accent=None):
        # Reuse the checked-in RGB decoder; no dependency or installation.
        _, _, rows, channels = self.uitool._png_pixels(self.out / (tag + ".png"))
        x1, y1, x2, y2 = self.steps[tag]["state"]["proof_box"]
        def pix(x, y):
            at = x * channels
            return tuple(rows[y][at:at + 3])
        # Gutter left of the proof card avoids decorative ink, controls, IME/snackbar and system bars.
        gutter = [sum(pix(x, y)) / 3 for x in range(round(4 * DP), round(9 * DP), 2)
                  for y in range(y1 + (y2 - y1) // 3, y1 + 2 * (y2 - y1) // 3, 4)]
        need(gutter, "No painted gutter samples")
        result = {"gutter_rgb_mean_median": round(statistics.median(gutter), 2)}
        if accent is not None:
            # Only the right half of the current-palette proof, never a lower preview card.
            patch = [pix(x, y) for x in range((x1 + x2) // 2 + round(10 * DP), x2 - round(12 * DP), 2)
                     for y in range(y1 + round(8 * DP), y2 - round(8 * DP), 2)]
            hits = sum(max(abs(a - b) for a, b in zip(pixel, accent)) <= 8 for pixel in patch)
            need(hits >= 10, "Current proof accent did not render in real screenshot")
            result.update(audited_current_sample_accent=accent, accent_samples=hits)
        self.steps[tag]["painted"] = result
        return result["gutter_rgb_mean_median"]

    def return_settings(self, palette, mode):
        f = self.f
        f.back()
        wait_screen(f, SETTINGS, lambda r: (
            one(f, r, rid="subThemeGallery", text=palette),
            one(f, r, rid="subTheme", text=MODE_LABEL[mode]),
        ))
        f.back()
        root, _ = wait_screen(f, HOME, lambda r: one(f, r, rid="swNavLibrary", desc="Library"))
        tap(f, root, one(f, root, rid="swNavLibrary", desc="Library"))
        wait_screen(f, HOME, self.home("en"))

    def choose_forest(self):
        f = self.f
        forest = self.names["theme_def_forest"]
        allowed_names = [self.names[f"theme_def_{key}"] for key in STOCK_NAMES]
        need(len(set(allowed_names)) == 10, "Unexpected slate names")
        seen = set()
        picked = False
        # Visit only the gallery scroll region, then make the positively identified tap.
        for _ in range(9):
            root = f.hierarchy()
            scroll = one(f, root, rid="themeGalleryScroll")
            cards = [n for n in scroll.iter("node") if n.get("package") == PKG and f.match(n, rid="themeCardRoot")]
            for card in cards:
                l, t, r, b = f.bounds(card)
                if l < r and t < b:
                    seen.add(card.get("content-desc", "").split(", ", 1)[0])
            if len(seen) == 10:
                break
            f.swipe_reveal_below(scroll)
        need(seen == set(allowed_names), "Ten known palette cards not found in bounded browse")
        # Back to the named, free Forest card. A clipped or wrong card is never tapped.
        for _ in range(9):
            root = f.hierarchy()
            scroll = one(f, root, rid="themeGalleryScroll")
            targets = [n for n in scroll.iter("node") if n.get("package") == PKG
                       and f.match(n, rid="themeCardRoot") and
                       n.get("content-desc", "").split(", ", 1)[0] == forest]
            if len(targets) == 1:
                x1, y1, x2, y2 = f.bounds(targets[0])
                if min(x2 - x1, y2 - y1) >= MIN_TOUCH:
                    need(targets[0].get("selected") == "false", "Forest already marked current")
                    tap(f, root, targets[0])
                    picked = True
                    break
            l, t, r, b = box(f, scroll)
            f.adb("shell", "input", "swipe", (l+r)//2, t+(b-t)//5, (l+r)//2, b-(b-t)//5, 550)
            time.sleep(.6)
        need(picked, "Named free palette was not reachable")
        # Android may restore scroll on recreation; return to the real sample if needed.
        for _ in range(8):
            if resumed(f, GALLERY):
                root = f.hierarchy()
                try:
                    self.gallery("dark", forest)(root)
                    return
                except AssertionError:
                    scroll = one(f, root, rid="themeGalleryScroll")
                    l, t, r, b = box(f, scroll)
                    f.adb("shell", "input", "swipe", (l+r)//2, t+(b-t)//5, (l+r)//2, b-(b-t)//5, 550)
            time.sleep(.6)
        wait_screen(f, GALLERY, self.gallery("dark", forest))

    def system_follow(self, enabled, forest):
        f = self.f
        if not enabled:
            return "not run: optional real emulator System transition disabled"
        # Only this opt-in path issues an emulator OS appearance command.
        help_text = f.adb("shell", "cmd", "uimode", "help")
        if not re.search(r"(?im)^\s*night\b", help_text):
            return "not verified: emulator exposes no supported night-mode switch"
        old = re.fullmatch(r"Night mode:\s*(yes|no|auto|custom)", f.adb("shell", "cmd", "uimode", "night").strip(), re.I)
        if not old:
            return "not verified: current emulator mode could not be read for restoration"
        self.set_mode("system", forest)
        try:
            f.adb("shell", "cmd", "uimode", "night", "no")
            time.sleep(1)
            self.shot("08-system-follows-light", GALLERY, self.gallery("system", forest))
            a = self.painted("08-system-follows-light")
            f.adb("shell", "cmd", "uimode", "night", "yes")
            time.sleep(1)
            self.shot("09-system-follows-dark", GALLERY, self.gallery("system", forest))
            b = self.painted("09-system-follows-dark")
            need(a >= 145 and b <= 110 and a - b >= 60, "Actual System rendering did not follow both OS modes")
        finally:
            f.adb("shell", "cmd", "uimode", "night", old.group(1).lower())
        return "observed actual rendering while System remained checked under both emulator appearances"

    def run(self, system):
        sig, forest = (self.names[k] for k in ("theme_def_signature", "theme_def_forest"))
        self.restart_home()
        self.shot("00-library-en-first", HOME, self.home("en"))
        # Archived sidecar's real-label roundtrip, with additional checked-state assertions.
        self.choose_language("en", "hi")
        self.shot("01-library-hi", HOME, self.home("hi"))
        self.choose_language("hi", "en")
        self.shot("02-library-en-restored", HOME, self.home("en"))
        self.open_gallery(palette=sig)
        self.shot("03-gallery-first", GALLERY, self.gallery(palette=sig))
        if self.steps["03-gallery-first"]["state"]["mode"] == "light":
            self.set_mode("system", sig)
        self.set_mode("light", sig)
        self.shot("04-gallery-light", GALLERY, self.gallery("light", sig))
        light = self.painted("04-gallery-light")
        self.set_mode("dark", sig)
        self.shot("05-gallery-dark", GALLERY, self.gallery("dark", sig))
        dark = self.painted("05-gallery-dark", self.color("signature"))
        need(light >= 145 and dark <= 110 and light - dark >= 60, "Light/Dark labels changed without expected rendered shade")
        self.choose_forest()
        self.shot("06-gallery-forest", GALLERY, self.gallery("dark", forest))
        self.painted("06-gallery-forest", self.color("forest"))
        self.return_settings(forest, "dark")
        self.restart_home()
        self.open_gallery("dark", forest)
        self.shot("07-gallery-persisted", GALLERY, self.gallery("dark", forest))
        self.painted("07-gallery-persisted", self.color("forest"))
        return self.system_follow(system, forest)


def main():
    p = argparse.ArgumentParser()
    for name in ("pins", "apk", "reports", "source", "output"):
        p.add_argument("--" + name, required=True, type=Path)
    p.add_argument("--system-follow", action="store_true")
    args = p.parse_args()
    pins = json.loads(args.pins.read_text(encoding="utf-8"))
    f, uitool = guard(args, pins)
    proof = Proof(f, uitool, args.output, args.source, pins["fixture_name"])
    try:
        system = proof.run(args.system_follow)
    except Exception as exc:
        print("Proof stopped after", proof.at, ":", str(exc), file=sys.stderr)
        raise
    finally:
        f.adb("shell", "am", "force-stop", PKG)
    report = {"status": "verified-synthetic-native", "product_sha": pins["product_sha"],
              "apk_sha256": pins["apk_sha256"], "stock_run": pins["stock_run"],
              "stock_reports": pins["stock_reports"], "wrapper_sha": pins["wrapper_sha"],
              "run_id": os.environ.get("GITHUB_RUN_ID"), "profile": "api35-1080x2400-420dpi",
              "system": system, "synthetic_only": True, "merge_evidence": False,
              "language_actions": proof.language_actions, "captures": proof.steps}
    (args.output / "appearance-library-native.json").write_text(
        json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
    )


if __name__ == "__main__":
    main()
