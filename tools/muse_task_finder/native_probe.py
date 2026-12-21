"""Synthetic native Task Finder evidence. Run only on the exact hosted test emulator."""
import hashlib
import json
import os
import pathlib
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

SHA = "c3e820c62194274086f61805ceee027244d57645"
BRANCH = "refs/heads/review/muse-task-finder-actions-c3e820c"
OUT = pathlib.Path(os.environ.get("OUT", "unavailable"))
APK = pathlib.Path(os.environ.get("APK", "unavailable"))


def guarded_device():
    assert os.environ.get("GITHUB_ACTIONS") == "true", "GitHub CI only"
    assert os.environ.get("GITHUB_REPOSITORY") == "cybium/ScanWhirl"
    assert os.environ.get("GITHUB_REF") == BRANCH
    assert os.environ.get("GITHUB_EVENT_NAME") == "push"
    assert APK.is_file()
    digest = hashlib.sha256(APK.read_bytes()).hexdigest()
    assert re.fullmatch(r"[0-9a-f]{64}", os.environ.get("MUSE_APK_SHA256", ""))
    assert digest == os.environ["MUSE_APK_SHA256"], "Unexpected test APK"
    raw = subprocess.check_output(["adb", "devices"], text=True, timeout=15)
    found = [line.split() for line in raw.splitlines()[1:] if line.strip()]
    assert len(found) == 1 and len(found[0]) == 2
    serial, state = found[0]
    assert state == "device" and re.fullmatch(r"emulator-\d+", serial)
    os.environ["ANDROID_SERIAL"] = serial
    root = pathlib.Path(__file__).resolve().parents[2]
    sys.path.insert(0, str(root / "tools" / "e2e"))
    import flow_driver as f
    assert f.adb("shell", "getprop", "ro.kernel.qemu") == "1"
    assert f.adb("shell", "getprop", "ro.build.version.sdk") == "35"
    density = re.findall(r"(?m)^(?:Override|Physical) density: (\d+)", f.adb("shell", "wm", "density"))
    assert density and int(density[-1]) == 420, "Not the expected modern 411.4dp proxy"
    size = re.findall(r"(?m)^(?:Override|Physical) size: (\d+x\d+)", f.adb("shell", "wm", "size"))
    assert size and size[-1] == "1080x2400"
    assert f.PKG == "com.scanwhirl.app.test"
    assert f.OUT == OUT
    return f, digest


def active(f, class_name, timeout=20):
    end = time.monotonic() + timeout
    pattern = re.compile(re.escape(f.PKG) + r"/(\S+)")
    while time.monotonic() < end:
        dump = f.adb("shell", "dumpsys", "activity", "activities")
        for line in dump.splitlines():
            if "ResumedActivity" in line:
                match = pattern.search(line)
                if match and match.group(1).endswith(class_name):
                    return
        time.sleep(0.35)
    raise AssertionError("Exact app activity not resumed: " + class_name)


def target(f, scope, label):
    matches = [
        n for n in scope.iter("node")
        if n.get("package") == f.PKG and n.get("clickable") == "true"
        and n.get("enabled") == "true" and n.get("class", "").endswith("Button")
        and n.get("content-desc", "").split(", ", 1)[0] == label
    ]
    assert len(matches) == 1, (label, len(matches))
    rect = f.bounds(matches[0])
    # Pixel 6 API35 runner uses 420dpi (2.625 px/dp); tolerate 1px rounding.
    assert min(rect[2] - rect[0], rect[3] - rect[1]) >= 125, (label, rect)
    return matches[0]


def query(f, term):
    assert re.fullmatch(r"[a-z]+", term), term
    f.tap(rid="swToolsSearch")
    f.adb("shell", "input", "text", term)
    f.wait(rid="swToolsSearch", text=term)
    # Dismiss only a positively shown IME, never an unverified Back on the app.
    ime = f.adb("shell", "dumpsys", "input_method")
    if any(flag in ime for flag in ("mInputShown=true", "mInputShown: true", "mIsInputViewShown=true")):
        f.back()
    f.wait(rid="swToolsSearch", text=term)
    f.wait(rid="swToolsBody")


def checked_shot(f, tag, **want):
    f.capture(tag)
    x = OUT / (tag + ".xml")
    p = OUT / (tag + ".png")
    assert p.read_bytes().startswith(b"\x89PNG\r\n\x1a\n")
    root = ET.parse(x).getroot()
    node = f.find(root, **want)
    assert node.get("package") == f.PKG, (tag, want)
    return root


def home(f, lang):
    visible_nav = f.strings(lang)["shell_nav_library"]
    alternate = "English" if lang == "hi" else "हिन्दी"
    f.wait(timeout=40, rid="swNavLibrary", desc=visible_nav)
    return f.wait(rid="swLanguageChip", text=alternate)


def restart_home(f, lang):
    # Determine language from the real app window, never localized shell-command output.
    f.adb("shell", "am", "force-stop", f.PKG)
    f.adb("shell", "am", "start", "-W", "-f", "0x10008000", "-n",
          f"{f.PKG}/com.scanwhirl.app.ui.shell.ShellActivityCyan")
    home(f, lang)


def choose_language(f, from_lang, to_lang, chooser_shot=None):
    expected = "English" if to_lang == "en" else "हिन्दी"
    switch = home(f, from_lang)
    x1, y1, x2, y2 = f.bounds(switch)
    assert switch.get("enabled") == switch.get("clickable") == "true"
    assert min(x2 - x1, y2 - y1) >= 125
    f.tap(rid="swLanguageChip", text=expected)
    f.wait(rid="swSheetItems")
    for label in ("English", "हिन्दी"):
        row = f.wait(cls="RadioButton", desc=label)
        assert row.get("enabled") == row.get("clickable") == "true"
    if chooser_shot:
        checked_shot(f, chooser_shot, cls="RadioButton", desc=expected)
    f.tap(cls="RadioButton", desc=expected)
    home(f, to_lang)


def proof(f, digest):
    OUT.mkdir(parents=True, exist_ok=True)
    f.adb("logcat", "-c")
    try:
        installed = f.adb("install", "-r", APK)
        assert "Success" in installed
        # A fresh emulator app defaults to English; validate real navigation and switch labels.
        # The initializer may suggest a locale, but it is never a substitute for user taps.
        f.adb("shell", "cmd", "locale", "set-app-locales", f.PKG, "--locales", "en")
        restart_home(f, "en")
        choose_language(f, "en", "hi", "00-real-language-chooser")
        checked_shot(f, "01-hindi-active", rid="swLanguageChip", text="English")
        choose_language(f, "hi", "en")
        checked_shot(f, "01-english-restored", rid="swLanguageChip", text="हिन्दी")
        f.tap(desc="Tools")
        query(f, "aadhaar")
        root = checked_shot(f, "02-id-card-is-first", rid="swToolsSearch", text="aadhaar")
        body = f.find(root, rid="swToolsBody")
        id_card, hide = target(f, body, "ID card"), target(f, body, "Hide info")
        assert f.bounds(id_card)[1] < f.bounds(hide)[1], "Privacy still supersedes ID card"
        f.tap_node(root, id_card)
        active(f, ".ui.tools.IdCardActivity")
        choice = f.strings("en")["tools_id_front_title"]
        f.wait(rid="swSheetTitle", text=choice)
        checked_shot(f, "03-real-id-front-choice", rid="swSheetTitle", text=choice)
        # No capture or gallery action is taken. Restart the same test app via its shell.
        for term in ("split", "extract"):
            restart_home(f, "en")
            f.tap(desc="Tools")
            query(f, term)
            root = checked_shot(f, "04-" + term + "-names-the-same-tool", rid="swToolsSearch", text=term)
            item = target(f, f.find(root, rid="swToolsBody"), "Split or extract")
            f.tap_node(root, item)
            active(f, ".ui.tools.ToolSetupActivity")
            f.wait(rid="swHeaderTitle", text="Split or extract")
            f.wait(rid="toolSetupRangeMode")
            root = checked_shot(f, "05-" + term + "-opens-real-pages",
                                rid="swHeaderTitle", text="Split or extract")
            modes = f.find(root, rid="toolSetupRangeMode")
            en = f.strings("en")
            radio_one = en["kit_a11y_checked"].replace("%1$s", en["range_mode_one"])
            radio_separate = en["kit_a11y_not_checked"].replace("%1$s", en["range_mode_separate"])
            one = f.find_within(modes, cls="RadioButton", desc=radio_one)
            separate = f.find_within(modes, cls="RadioButton", desc=radio_separate)
            assert one.get("checked") == "true" and separate.get("checked") == "false"
            assert f.find(root, rid="toolSetupRun").get("enabled") == "false", "Empty input can commit"
        restart_home(f, "en")
        choose_language(f, "en", "hi")
        f.tap(rid="swNavTools")
        query(f, "split")
        root = checked_shot(f, "06-hindi-page-action", rid="swToolsSearch", text="split")
        target(f, f.find(root, rid="swToolsBody"), "बाँटें या निकालें")
        events = f.adb("logcat", "-d", "-b", "events")
        crash = re.search(r"(?:am_crash|am_anr).*" + re.escape(f.PKG), events)
        assert not crash, "ScanWhirl crash or ANR"
        captures = {}
        for filename in sorted(OUT.iterdir()):
            if filename.suffix in (".xml", ".png"):
                captures[filename.name] = hashlib.sha256(filename.read_bytes()).hexdigest()
        (OUT / "task-finder-native.json").write_text(json.dumps({
            "product_sha": SHA, "apk_sha256": digest, "official_atlas_run": 50697174027,
            "scope": "native synthetic tool and locale actions only", "api": 35,
            "actual_flows": ["english-hindi-english", "aadhaar-id-front-choice",
                             "split-and-extract-to-pages-setup", "hindi-split-label"],
            "no_id_capture_no_created_file": True, "merge_evidence": False,
            "sha256": captures,
        }, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    except (AssertionError, subprocess.SubprocessError):
        # Disposable test emulator only. Preserve the observed boundary but never mark it a pass.
        try:
            f.capture("99-synthetic-proof-stopped")
        except Exception as exc:
            print("Synthetic boundary capture unavailable: " + type(exc).__name__)
        raise
    finally:
        try:
            f.adb("shell", "am", "force-stop", f.PKG)
        except Exception as exc:
            print("Synthetic cleanup could not be confirmed: " + type(exc).__name__)


if __name__ == "__main__":
    flow, exact_digest = guarded_device()
    proof(flow, exact_digest)
