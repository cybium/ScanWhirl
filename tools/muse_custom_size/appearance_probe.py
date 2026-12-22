"""Private draft: exact hosted Appearance witness (no install, dispatch, or entry point).

Host owns fresh .test install, fictional fixture import, crash checks, artifact gate
and emulator teardown. Do not call ensure_light_theme or reset app data around this
lane. Pin previous stock run, APK and wrapper before calling.
"""

from pathlib import Path
import hashlib
import os
import re
import sys
import time
import xml.etree.ElementTree as ET

from uitool import _png_pixels


PRODUCT = "1b491ee405ee09a3bef4d51a6ea8175f1ddb0a83"
PKG = "com.scanwhirl.app.test"
SHELL = "com.scanwhirl.app.ui.shell.ShellActivityCyan"
SETTINGS = "com.scanwhirl.app.ui.SettingsActivity"
GALLERY = "com.scanwhirl.app.ui.ThemeGalleryActivity"
DISPLAY = (1080, 2400)
MODE = {"Light": "themeBrightnessLight", "Dark": "themeBrightnessDark",
        "Same as phone": "themeBrightnessSystem"}
DEFAULT, SEPIA = "Signature Teal", "Paper Sepia"
SHA = r"[0-9a-f]{64}"
FIXTURE = r"atlas-qa-[A-Za-z0-9 ()_-]{1,45}"
HEX = {
    (DEFAULT, "Light"): ("006873", "E8BF9A", "795837"),
    (DEFAULT, "Dark"): ("00F0FF", "795837", "E8BF9A"),
    (SEPIA, "Light"): ("795837", "006873", "E8BF9A"),
    (SEPIA, "Dark"): ("E8BF9A", "00F0FF", "795837"),
}
CAPTURES = {
    "appearance-sepia-selected",
    "appearance-explicit-light-library",
    "appearance-system-dark-library",
    "appearance-system-light-library",
    "appearance-system-persisted",
    "appearance-explicit-dark-library",
    "appearance-restored",
}


def need(condition, code):
    if not condition:
        raise AssertionError(code)
    return condition


def digest(path):
    with path.open("rb") as reader:
        return hashlib.file_digest(reader, "sha256").hexdigest()


def nodes(root, rid=None, text=None, desc=None):
    return [n for n in root.iter("node")
            if n.get("package") == PKG
            and (rid is None or n.get("resource-id") == f"{PKG}:id/{rid}")
            and (text is None or n.get("text") == text)
            and (desc is None or n.get("content-desc") == desc)]


def sole(items, code):
    need(len(items) == 1, code)
    return items[0]


def box(node):
    match = need(re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]",
                              node.get("bounds", "")), "appearance-bounds")
    x, y, right, bottom = map(int, match.groups())
    need(0 <= x < right <= DISPLAY[0] and 0 <= y < bottom <= DISPLAY[1],
         "appearance-display-bounds")
    return x, y, right, bottom


def touch(node, within=None):
    x, y, r, b = box(node)
    need(r-x >= 126 and b-y >= 126 and node.get("clickable") == "true"
         and node.get("enabled") == "true", "appearance-full-48dp-target")
    if within is not None:
        X, Y, R, B = box(within)
        need(X <= x < r <= R and Y < y < b < B, "appearance-target-clipped-by-scroll")
    return node


def is_owner(window, owner):
    activity = r"(?:" + re.escape(owner) + "|" + re.escape("." + owner.removeprefix(
        "com.scanwhirl.app.")) + r")"
    return bool("ResumedActivity" in window and re.search(
        re.escape(PKG) + "/" + activity + r"(?=[\s}]|$)", window))


def verify_environment(ctx, pins, fixture_name):
    env = os.environ
    # Fail before any Android call. The workflow must ALSO verify fresh install and
    # bind product checkout/APK to its official run; this helper authenticates the
    # installed package content again rather than taking a variable on trust.
    need(sys.platform.startswith("linux") and env.get("GITHUB_ACTIONS") == "true"
         and env.get("RUNNER_ENVIRONMENT") == "github-hosted"
         and env.get("GITHUB_REPOSITORY") == "cybium/ScanWhirl"
         and env.get("GITHUB_EVENT_NAME") == "push"
         and env.get("GITHUB_REF") == pins["review_ref"]
         and re.fullmatch(r"refs/heads/review/[a-z0-9-]+", pins["review_ref"])
         and env.get("GITHUB_SHA") == pins["wrapper_sha"]
         and re.fullmatch(r"[a-f0-9]{40}", pins["wrapper_sha"])
         and type(pins["stock_run"]) is int and pins["stock_run"] > 0
         and pins["product_sha"] == env.get("MUSE_FEATURE_PRODUCT_SHA") == PRODUCT
         and pins["apk_sha256"] == env.get("MUSE_FEATURE_APK_SHA256")
         and re.fullmatch(SHA, pins["apk_sha256"])
         and re.fullmatch(FIXTURE, fixture_name), "appearance-host-pins")
    out = Path(env["OUT"]).resolve(strict=True)
    need(out.is_dir() and out.is_relative_to(Path(env["RUNNER_TEMP"]).resolve(strict=True)),
         "appearance-host-output")
    apk = Path(ctx.apk_path)
    need(apk.is_file() and digest(apk) == pins["apk_sha256"], "appearance-local-apk")
    serial = env.get("ANDROID_SERIAL", "")
    need(re.fullmatch(r"emulator-\d+", serial), "appearance-emulator-serial")
    devices = [line.split() for line in ctx.adb("devices", check=True, timeout=15).splitlines()
               if line.strip() and not line.startswith("List of devices")]
    need(devices == [[serial, "device"]], "appearance-single-device")
    def shell(*args):
        return ctx.adb("shell", *args, check=True, timeout=18)

    need(shell("getprop", "ro.kernel.qemu") == "1"
         and shell("getprop", "ro.build.version.sdk") == "35"
         and shell("settings", "get", "system", "font_scale") in ("1", "1.0"),
         "appearance-emulator-profile")
    for key, want in (("size", "1080x2400"), ("density", "420")):
        observed = re.findall(rf"(?m)^(?:Override|Physical) {key}:\s*(\S+)\s*$",
                              shell("wm", key))
        need(observed and observed[-1] == want, "appearance-display-profile")
    packages = shell("pm", "list", "packages", "com.scanwhirl.app").splitlines()
    need(packages == ["package:" + PKG], "appearance-only-test-package")
    installed = shell("pm", "path", PKG).splitlines()
    path = sole(installed, "appearance-one-installed-apk").removeprefix("package:")
    need(re.fullmatch(r"/data/app/[a-zA-Z0-9_./~=+-]+/base\.apk", path)
         and f"/{PKG}-" in path, "appearance-test-apk-path")
    payload = ctx.adb("exec-out", "cat", path, binary=True, check=True, timeout=30)
    need(len(payload) == apk.stat().st_size and
         hashlib.sha256(payload).hexdigest() == pins["apk_sha256"],
         "appearance-installed-apk")
    return out


def nav_ink(png, bounds, palette, effective):
    """Positive connected flat tint in the Library glyph/underline, not luminance."""
    raster = _png_pixels(png)
    need(raster[:2] == DISPLAY, "appearance-pixel-profile")
    _, _, rows, ch = raster
    wanted, *wrong = (bytes.fromhex(h) for h in HEX[(palette, effective)])
    x, y, r, b = bounds
    # Scope only the icon/underline around the middle of the selected Library
    # target. Omit the lower label and all other tabs including the Scan plate.
    left, right = x + (r-x)//4, r - (r-x)//4
    top, bottom = y + 5, y + (b-y)*2//3

    def patch(colour):
        # At least six contiguous flat pixels on each of three rows, same x.
        # Per-channel tolerance of 2 allows sRGB rounding, not a dimmed overlay.
        prior = before = set()
        count = 0
        for dy in range(top, bottom):
            row = rows[dy]
            run = 0
            hits = set()
            for dx in range(left, right):
                part = row[dx*ch:dx*ch+3]
                run = run + 1 if max(abs(a-b) for a,b in zip(part, colour)) <= 2 else 0
                count += int(run > 0)
                if run >= 6:
                    hits.add(dx)
            if hits & prior & before:
                return count
            before, prior = prior, hits
        return 0

    hit = patch(wanted)
    need(hit > 0 and not any(patch(c) for c in wrong), "appearance-library-palette-pixels")
    return {"sample": "library-selected-tab-flat-ink", "rgb": wanted.hex().upper(),
            "min_contiguous_shape_px": [6, 3], "region_px": [left, top, right, bottom]}


class Probe:
    def __init__(self, ctx, out, fixture):
        self.ctx, self.out, self.fixture = ctx, out, fixture
        self.frames, self.witnesses = {}, {}

    def shell(self, *args):
        return self.ctx.adb("shell", *args, check=True, timeout=18)

    def wait(self, owner, check):
        deadline = time.monotonic() + 24
        last = None
        while time.monotonic() < deadline:
            root = self.ctx.hierarchy(force=True)
            if root is not None and root.get("rotation") == "0" and is_owner(
                    self.ctx.current_window(), owner):
                try:
                    return root, check(root)
                except AssertionError as error:
                    last = error
            self.ctx.sleep(.3)
        raise AssertionError(f"appearance-owner-state-not-settled:{last or 'no-owner'}")

    def tap(self, root, node):
        need(self.ctx.tap_node(root, touch(node)), "appearance-approved-target-did-not-tap")

    def library(self, root, effective=None):
        nav = touch(sole(nodes(root, "swNavLibrary", desc="Library"), "appearance-library-tab"))
        need(nav.get("selected") == "true" and len(nodes(root, "swHomeSearch")) == 1
             and not nodes(root, "swSheetRoot"), "appearance-library-not-ready")
        names = [n.get("text", "") for n in nodes(root, "swDocName")]
        need(names.count(self.fixture) == 1 and all(re.fullmatch(FIXTURE, n) for n in names),
             "appearance-only-named-fictional-docs")
        if effective:
            desc = "Switch to dark theme" if effective == "Light" else "Switch to light theme"
            control = touch(sole(nodes(root, desc=desc), "appearance-library-effective-mode"))
            need(control.get("class") == "android.widget.Button", "appearance-theme-button-role")
        return nav

    def settings(self, root, palette=None, mode=None):
        need(len(nodes(root, "swHeaderTitle", "Settings")) == 1, "appearance-settings-title")
        row = touch(sole(nodes(root, "rowThemeGallery"), "appearance-settings-palette-entry"))
        if palette:
            sole(nodes(row, "subThemeGallery", palette), "appearance-settings-palette-persisted")
        if mode:
            option = touch(sole(nodes(root, "rowTheme"), "appearance-settings-mode-entry"))
            sole(nodes(option, "subTheme", mode), "appearance-settings-mode-persisted")
        return row

    def open_gallery(self, palette=None, mode=None):
        root, _ = self.wait(SHELL, self.library)
        self.tap(root, sole(nodes(root, "swNavMe", desc="Me"), "appearance-me-tab"))

        def me(r):
            group = sole(nodes(r, "swMeList"), "appearance-me-list")
            return touch(sole(nodes(group, "swMeSettings"), "appearance-me-settings"))

        root, target = self.wait(SHELL, me)
        self.tap(root, target)
        root, target = self.wait(SETTINGS, lambda r: self.settings(r, palette, mode))
        self.tap(root, target)
        return self.wait(GALLERY, lambda r: self.gallery(r, palette, mode))

    def gallery(self, root, palette=None, mode=None):
        panel = sole(nodes(root, "themeGalleryRoot"), "appearance-gallery-root")
        sole(nodes(panel, "swHeaderTitle", "Appearance"), "appearance-gallery-title")
        scroll = sole(nodes(panel, "themeGalleryScroll"), "appearance-gallery-scroll")
        field = sole(nodes(scroll, "themeBrightnessRow"), "appearance-brightness-row")
        cells = {label: touch(sole(nodes(field, ident, label, label),
                                   "appearance-complete-radio:" + ident), scroll)
                 for label, ident in MODE.items()}
        need(all(x.get("class") == "android.widget.RadioButton" and
                 x.get("checkable") == "true" for x in cells.values()),
             "appearance-radio-role")
        selected_mode = sole([label for label, cell in cells.items() if cell.get("checked") == "true"],
                             "appearance-one-checked-mode")
        name = sole(nodes(scroll, "themeGalleryCurrentName"), "appearance-current-palette")
        current = name.get("text")
        need(current in (DEFAULT, SEPIA), "appearance-unexpected-initial-palette")
        cards = {label: touch(sole([card for card in nodes(scroll, "themeCardRoot")
                                 if len(nodes(card, "themeCardName", label)) == 1],
                                 "appearance-card:" + label), scroll)
                 for label in (DEFAULT, SEPIA)}
        need(all((card.get("selected") == "true") == (label == current)
                 for label, card in cards.items())
             and len(nodes(cards[current], "themeCardCurrentPill")) == 1,
             "appearance-palette-selection-marker")
        need(palette in (None, current) and mode in (None, selected_mode),
             "appearance-gallery-mode-or-palette-state")
        return selected_mode, current, cells, cards

    def choose_mode(self, mode):
        root, (prior, palette, cells, _) = self.wait(GALLERY, self.gallery)
        need(prior != mode, "appearance-mode-tap-must-change-selection")
        self.tap(root, cells[mode])
        self.wait(GALLERY, lambda r: self.gallery(r, palette, mode))

    def choose_palette(self, name, *, settle_undo=True):
        root, (mode, prior, _, cards) = self.wait(GALLERY, self.gallery)
        need(prior != name, "appearance-palette-tap-must-change-selection")
        self.tap(root, cards[name])
        self.wait(GALLERY, lambda r: self.gallery(r, name, mode))
        if settle_undo:
            # Gallery has a five-second Undo; don't capture through it.
            self.ctx.sleep(5.4)
            self.wait(GALLERY, lambda r: self.gallery(r, name, mode))

    def pid(self):
        value = self.ctx.adb("shell", "pidof", PKG, timeout=12)
        need(not value or re.fullmatch(r"[1-9]\d*", value), "appearance-test-process")
        return value

    def cold(self, *, expect_existing=True):
        before = self.pid()
        need(not expect_existing or before, "appearance-missing-process-before-relaunch")
        need(self.ctx.launch(), "appearance-cold-launch")
        self.wait(SHELL, self.library)
        after = self.pid()
        need(after and before != after, "appearance-no-new-process-after-cold-relaunch")

    def os_policy(self):
        # Deliberately only explicit no/yes on disposable emulator. An auto/custom
        # schedule cannot be deterministically restored as an effective appearance.
        text = self.shell("cmd", "uimode", "night").strip()
        match = need(re.fullmatch(r"Night mode:\s*(yes|no)", text, re.I),
                     "appearance-os-policy-not-explicit-or-unreadable")
        return match.group(1).lower()

    def os_effective(self):
        config = self.shell("am", "get-config")
        match = need(re.search(r"(?m)^config:\s+([^\r\n]+)$", config),
                     "appearance-no-independent-os-configuration")
        flags = set(match.group(1).strip().split("-")) & {"night", "notnight"}
        need(len(flags) == 1, "appearance-os-rendered-night-bit-unreadable")
        return "yes" if "night" in flags else "no"

    def verify_os(self, expected):
        end = time.monotonic() + 18
        while time.monotonic() < end:
            if self.os_policy() == expected and self.os_effective() == expected:
                return
            self.ctx.sleep(.4)
        raise AssertionError("appearance-host-policy-and-effective-night-bit-differ")

    def set_os(self, value):
        need(value in ("yes", "no"), "appearance-host-toggle-scope")
        if self.os_policy() != value:
            self.shell("cmd", "uimode", "night", value)
        self.verify_os(value)

    def ordinary_flag(self, owner):
        # No raw capture until an allowlisted ordinary owner has focus and no
        # app-owned window is marked secure. Do not print the window dump.
        need(is_owner(self.ctx.current_window(), owner), "appearance-owner-before-capture")
        windows = self.shell("dumpsys", "window", "windows")
        displays = self.shell("dumpsys", "window", "displays")
        names = set(re.findall(
            r"(?m)^\s*mCurrentFocus=Window\{[^\r\n]* ([^}\s]+)\}", windows + "\n" + displays))
        expected = {PKG + "/" + owner, PKG + "/." + owner.removeprefix("com.scanwhirl.app.")}
        need(names and names <= expected, "appearance-no-focused-ordinary-app-window")
        app = [s for s in re.split(r"(?m)(?=^[ \t]*Window #\d+ Window\{)", windows)
               if re.match(r"[ \t]*Window #\d+ Window\{", s) and
               PKG + "/" in s.lstrip("\r\n").splitlines()[0]]
        need(app and not any(re.search(r"\b(?:FLAG_)?SECURE\b", s) for s in app),
             "appearance-secure-or-unidentified-window")

    def capture(self, slug, owner, verified, witness=None):
        need(slug in CAPTURES and slug not in self.frames, "appearance-unique-allowlisted-capture")
        self.wait(owner, verified)
        self.ordinary_flag(owner)
        rec = self.ctx.capture("appearance", slug, ["Fictional native appearance", slug])
        need(rec.get("capture_status") == "ok" and rec.get("secure") is False
             and rec.get("screen_size") == list(DISPLAY)
             and is_owner(rec.get("window", ""), owner), "appearance-ordinary-raw-capture")
        names = [rec.get(k, "") for k in ("png", "xml")]
        files = []
        for name, kind in zip(names, ("png", "xml")):
            need(re.fullmatch(rf"\d{{3}}-{slug}\.{kind}", name), "appearance-capture-filename")
            p = self.out / name
            need(not p.is_symlink() and p.resolve().parent == self.out
                 and 0 < p.stat().st_size <= 3_000_000, "appearance-capture-bounds")
            files.append(p)
        root = ET.parse(files[1]).getroot()
        need(root.get("rotation") == "0", "appearance-capture-rotation")
        node = verified(root)
        if witness:
            self.witnesses[slug] = witness(files[0], box(node))
        self.frames[slug] = {p.name: digest(p) for p in files}

    def phase_library(self, slug, *, target, effective, os_mode):
        self.verify_os(os_mode)
        self.cold()
        self.capture(slug, SHELL, lambda r: self.library(r, effective),
                     lambda png, bounds: nav_ink(png, bounds, SEPIA, effective))
        self.verify_os(os_mode)
        # Re-enter the real Settings and Gallery after relaunch; inherit no
        # previous RadioButton node, screenshot theme, or stock preference seed.
        self.open_gallery(SEPIA, target)


def walk_appearance(ctx, *, pins, fixture_name="atlas-qa-fixture"):
    """Run only on trusted hosted runner, after real fictional fixture import.

    Set initial OS mode explicitly to no/yes in the disposable host, not app
    prefs. Pass prior host pins product_sha/apk_sha256/review_ref/wrapper_sha/
    stock_run. Publish only this return value's rehashed PNG/XML paths.
    """
    out = verify_environment(ctx, pins, fixture_name)
    proof = Probe(ctx, out, fixture_name)
    incoming_os = proof.os_policy()
    proof.verify_os(incoming_os)
    proof.cold(expect_existing=False)
    _, (incoming_mode, incoming_palette, _, _) = proof.open_gallery()
    need(incoming_palette == DEFAULT, "appearance-requires-fresh-default-palette")
    failure = None
    phase = "choose-paper-sepia"
    try:
        proof.choose_palette(SEPIA)
        proof.capture("appearance-sepia-selected", GALLERY,
                      lambda r: proof.gallery(r, SEPIA, incoming_mode))

        # If initial mode already Light, switch to System first, then actually
        # tap Light. System is later tested from both independently observed OS modes.
        phase = "explicit-light-over-dark-host"
        proof.set_os("yes")
        if incoming_mode == "Light":
            proof.choose_mode("Same as phone")
        proof.choose_mode("Light")
        proof.phase_library("appearance-explicit-light-library", target="Light",
                            effective="Light", os_mode="yes")

        phase = "same-as-phone-over-dark-host"
        proof.choose_mode("Same as phone")
        proof.phase_library("appearance-system-dark-library", target="Same as phone",
                            effective="Dark", os_mode="yes")

        phase = "same-as-phone-after-real-host-change"
        proof.set_os("no")
        proof.phase_library("appearance-system-light-library", target="Same as phone",
                            effective="Light", os_mode="no")
        proof.capture("appearance-system-persisted", GALLERY,
                      lambda r: proof.gallery(r, SEPIA, "Same as phone"))

        phase = "explicit-dark-over-light-host"
        proof.choose_mode("Dark")
        proof.phase_library("appearance-explicit-dark-library", target="Dark",
                            effective="Dark", os_mode="no")
    except Exception as error:
        failure = (phase, error)
    finally:
        # Restore via real app UI. Try emulator cleanup even after UI restoration
        # fails and do not promote partial evidence or lose the original phase.
        restored_app = restored_os = False
        try:
            proof.cold(expect_existing=False)
            _, (mode, palette, _, _) = proof.open_gallery()
            if mode != incoming_mode:
                proof.choose_mode(incoming_mode)
            if palette != incoming_palette:
                proof.choose_palette(incoming_palette, settle_undo=False)
            restored_app = True
        except Exception:
            pass
        try:
            proof.set_os(incoming_os)
            restored_os = True
        except Exception:
            pass
        need(restored_app and restored_os,
             "appearance-restore-failed:" + (failure[0] if failure else "after-proof"))
        try:
            proof.cold()
            effective = (("Dark" if incoming_os == "yes" else "Light")
                         if incoming_mode == "Same as phone" else incoming_mode)
            proof.wait(SHELL, lambda r: proof.library(r, effective))
            proof.open_gallery(incoming_palette, incoming_mode)
            proof.verify_os(incoming_os)
            if failure is None:
                proof.capture("appearance-restored", GALLERY,
                              lambda r: proof.gallery(r, incoming_palette, incoming_mode))
            # Leave the next lane on the same ordinary Library entry.
            proof.cold()
        except Exception as error:
            raise AssertionError("appearance-restore-not-verified:" +
                                 (failure[0] if failure else "after-proof")) from error
    if failure:
        stage, error = failure
        reason = str(error) if isinstance(error, AssertionError) else type(error).__name__
        reason = re.sub(r"[^a-zA-Z0-9 :_-]", "", reason)[:145]
        raise AssertionError("appearance-held:" + stage + ":" + reason) from error
    need(set(proof.frames) == CAPTURES and len(proof.witnesses) == 4, "appearance-coverage")
    return {
        "status": "PASS",
        "merge_evidence": False,
        "product_sha": PRODUCT,
        "apk_sha256": pins["apk_sha256"],
        "stock_run": pins["stock_run"],
        "scope": "English hosted API35 411.4dp test app, fictional Library only",
        "restored": {"os": incoming_os, "mode": incoming_mode, "palette": incoming_palette},
        "system_follow_scope": "effective dark and light after cold process restarts; not live animation",
        "library_tints": proof.witnesses,
        "raw_png_xml_sha256": {k: v for pair in proof.frames.values() for k, v in pair.items()},
    }
