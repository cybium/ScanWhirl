"""Exact test APK supplement. Only generated/empty data on one hosted Android 15 emulator."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

import search_focus_checks as checks

PRODUCT = "1d62506822fe3e9069f072a4b3ab47ea42a00e79"
APK_DIGEST = "efa39eff2029858ebf04437b82be93d6084f265b6cd69935715479e0c672f200"
BRANCH = "refs/heads/review/muse-search-focus-actions-ime-1d62506"
RUNS = {
    "MUSE_GATE_RUN": 50739285456,
    "MUSE_STOCK_ATLAS_RUN": 50740414511,
    "MUSE_STOCK_APK_ID": 17411513292,
    "MUSE_BASELINE_RUN": 50703150868,
}
ROOT = Path(__file__).resolve().parents[2]
NEED = checks.need
DENSITY = 2.625
LABELS = {"en": "English", "hi": "हिन्दी"}


def guards():
    for key, val in {
        "GITHUB_ACTIONS": "true", "GITHUB_REPOSITORY": "cybium/ScanWhirl",
        "GITHUB_REF": BRANCH, "GITHUB_EVENT_NAME": "push", "RUNNER_OS": "Linux",
        "MUSE_PRODUCT_SHA": PRODUCT, "MUSE_APK_SHA256": APK_DIGEST,
        **{key: str(value) for key, value in RUNS.items()},
    }.items():
        NEED(os.environ.get(key) == val, f"Missing or wrong exact hosted proof pin: {key}")
    NEED(os.name == "posix", "Proof does not permit local Windows Android")
    subprocess.run(["git", "-C", str(ROOT), "diff", "--quiet", "HEAD", "--",
                    "app", "tools/e2e", ".github/workflows/atlas.yml", ".github/workflows/gate.yml"],
                   check=True, timeout=15)
    head = subprocess.check_output(["git", "-C", str(ROOT), "rev-parse", "HEAD", "HEAD^"],
                                   text=True, timeout=15).splitlines()
    NEED(head == [os.environ.get("GITHUB_SHA"), PRODUCT], "Wrong review checkout or product parent")
    temp = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    paths = [Path(os.environ[key]).resolve(strict=key != "OUT") for key in
             ("APK", "MUSE_BASELINE", "MUSE_HINDI_STOCK", "OUT")]
    NEED(all(temp in p.parents for p in paths), "All evidence belongs in disposable runner temp")
    apk, old, hindi, out = paths
    NEED(apk.is_file() and apk.stat().st_size == 58884791 and
         hashlib.sha256(apk.read_bytes()).hexdigest() == APK_DIGEST,
         "Not the exact stock test APK")
    sys.path.insert(0, str(ROOT / "tools/e2e"))
    import flow_driver as f
    NEED(f.PKG == checks.PACKAGE and f.OUT == out, "Unexpected stock driver package/output")
    return f, apk, old, hindi, out


def archived_inputs(f, old, hindi):
    baseline = checks.one(old.rglob("task-finder-native.json"), "old proof receipt")
    report = checks.one(hindi.rglob("report.json"), "official Hindi Atlas report")
    script = subprocess.check_output(["git", "-C", str(ROOT), "show", PRODUCT + ":tools/e2e/atlas.py"],
                                     timeout=15)
    source_hash = hashlib.sha256(script).hexdigest()
    NEED((ROOT / "tools/e2e/atlas.py").read_bytes() == script,
         "Hosted checkout differs from canonical Atlas bytes")
    return {
        "baseline": checks.baseline_metrics(baseline.parent),
        "baseline_pair_sha256": checks.BASE_CAPTURE,
        "stock_hindi_aliases": checks.stock_hindi(report.parent, PRODUCT, APK_DIGEST,
                                                 source_hash, f.strings("hi")),
        "stock_atlas_source_sha256": source_hash,
    }


def guarded_device(f):
    raw = subprocess.check_output(["adb", "devices"], text=True, timeout=15)
    devices = [line.split() for line in raw.splitlines()[1:] if line.strip()]
    NEED(len(devices) == 1 and len(devices[0]) == 2, "Exactly one disposable emulator required")
    serial, state = devices[0]
    NEED(state == "device" and re.fullmatch(r"emulator-\d+", serial), "Refusing physical/unknown device")
    os.environ["ANDROID_SERIAL"] = serial
    NEED(f.adb("shell", "getprop", "ro.kernel.qemu") == "1" and
         f.adb("shell", "getprop", "ro.build.version.sdk") == "35", "Wrong verified Android SDK or device")
    profile = checks.effective_wm(f.adb("shell", "wm", "size"), f.adb("shell", "wm", "density"))
    NEED(profile == checks.PROFILES["modern"], f"Wrong matched 411.4dp profile: {profile}")
    return profile


def active(f, cls, timeout=20):
    end = time.monotonic() + timeout
    pattern = re.compile(re.escape(f.PKG) + r"/(\S+)")
    while time.monotonic() < end:
        for line in f.adb("shell", "dumpsys", "activity", "activities").splitlines():
            if "ResumedActivity" not in line:
                continue
            match = pattern.search(line)
            if match and match.group(1).endswith(cls):
                return
        time.sleep(0.35)
    raise AssertionError("Exact app Activity not resumed: " + cls)


def eventually(probe, timeout=20):
    end = time.monotonic() + timeout
    while True:
        try:
            return probe()
        except AssertionError:
            if time.monotonic() >= end:
                raise
            time.sleep(0.35)


def full(n, minimum_dp=48):
    NEED(checks.available(n) and n.get("focusable") == "true" and
         min(checks.dims(checks.rect(n))) >= DENSITY * minimum_dp,
         f"Not a full named {minimum_dp}dp focusable app target")
    return n


def shot(f, out, tag):
    f.capture(tag)
    png = (out / f"{tag}.png").read_bytes()
    NEED(checks.png_size(png) == checks.PROFILES["modern"][0], "Unexpected raw screenshot geometry")
    root = ET.parse(out / f"{tag}.xml").getroot()
    NEED(root.get("rotation") == "0", "Not a portrait native capture")
    return root


def home(f, lang):
    return eventually(lambda: checks.language_chip(f.hierarchy(), f.strings, lang), timeout=40)


def radios(root, selected):
    options = checks.rid(root, "swSheetItems")
    results = {}
    for key, label in LABELS.items():
        node = checks.one((n for n in options.iter("node") if checks.owned(n) and
                          n.get("class") == "android.widget.RadioButton" and
                          n.get("content-desc") == label), label)
        NEED(node.get("checked") == ("true" if key == selected else "false"),
             "Unexpected actual language picker selection")
        results[key] = full(node)
    return results


def choose_language(f, out, source, target, tag):
    home(f, source)
    root = f.hierarchy()
    f.tap_node(root, checks.language_chip(root, f.strings, source))
    eventually(lambda: radios(f.hierarchy(), source))
    root = shot(f, out, tag)
    f.tap_node(root, radios(root, source)[target])
    home(f, target)


def dark_home(f):
    en = f.strings("en")
    wanted, alternate = en["theme_switch_to_light"], en["theme_switch_to_dark"]
    root = f.hierarchy()
    triggers = [n for n in root.iter("node") if checks.available(n) and
                n.get("content-desc") in (wanted, alternate)]
    trigger = full(checks.one(triggers, "real quick theme action"))
    if trigger.get("content-desc") == alternate:
        f.tap_node(root, trigger)
    home(f, "en")
    theme = f.wait(desc=wanted)
    full(theme)
    NEED(theme.get("content-desc") == wanted, "Not the old proof's actual dark appearance")


def ime_flags(raw, windows):
    # Android 15 can retain an input view after hiding its containing window. Its
    # public visibility uses the decor/window state, not the cached view alone.
    # AOSP Android 15: InputMethodService#hideWindow, #dump, InsetsSource#dump.
    info = {name: [v == "true" for v in values]
            for name in ("mInputShown", "mIsInputViewShown")
            if (values := re.findall(rf"\b{name}\s*[:=]\s*(true|false)\b", raw))}
    masks = re.findall(r"\bmImeWindowVis\s*[:=]\s*(0x[0-9a-fA-F]+|-?\d+)\b", raw)
    decorations = re.findall(r"\bmDecorViewVisible=(true|false)[^\n]*?"
                             r"\bmWindowVisible=(true|false)\b", raw)
    insets = re.findall(
        r"(?m)\bInsetsSource(?:\s+id=|:\s*\{)[^\n]*?\b(?:mType|type)=ime\b"
        r"[^\n]*?\b(?:mVisible|visible)=(true|false)\b", windows)
    return dict(
        diagnostics=info,
        ime_visible_bit=[bool(int(v, 16 if v.startswith("0x") else 10) & 2) for v in masks],
        ime_service_window_visible=[a == "true" and b == "true" for a, b in decorations],
        window_ime_insets_visible=[v == "true" for v in insets],
    )


def observed_ime(f):
    return ime_flags(f.adb("shell", "dumpsys", "input_method"),
                     f.adb("shell", "dumpsys", "window", "displays"))


def visible(flags):
    return any(v for key in ("ime_visible_bit", "ime_service_window_visible", "window_ime_insets_visible")
               for v in flags[key])


def hidden(flags):
    # Fail closed unless actual WindowManager IME insets and at least one
    # independent IME window signal are recognized and all report hidden.
    return bool(flags["window_ime_insets_visible"] and
                (flags["ime_visible_bit"] or flags["ime_service_window_visible"])) and not visible(flags)


def settled_hidden(f):
    def both_samples():
        first = observed_ime(f)
        NEED(hidden(first), f"IME not conclusively hidden: {first}")
        time.sleep(0.25)
        second = observed_ime(f)
        NEED(hidden(second), f"IME did not remain hidden: {second}")
        return second
    return eventually(both_samples, timeout=15)


def enter_query(f):
    root = f.hierarchy()
    field = checks.rid(root, "swToolsSearch")
    NEED(field.get("class") == "android.widget.EditText" and checks.available(field) and
         field.get("focusable") == "true" and checks.dims(checks.rect(field))[1] >= 126,
         "Search is not the full real input")
    f.tap_node(root, field)
    f.adb("shell", "input", "text", "aadhaar")
    f.wait(rid="swToolsSearch", text="aadhaar")
    if visible(observed_ime(f)):
        f.back()  # Dismiss an actually visible IME only, never Back out of Tools.
    settled_hidden(f)
    f.wait(rid="swToolsSearch", text="aadhaar")


def clear_query(f, root):
    f.tap_node(root, full(checks.rid(root, "swToolsClear")))
    hint = f.strings("en")["tools_search_hint"]

    def catalogue():
        fresh = f.hierarchy()
        field, body = checks.rid(fresh, "swToolsSearch"), checks.rid(fresh, "swToolsBody")
        NEED(field.get("text") in ("", hint) and not any(
            checks.owned(n) and n.get("resource-id", "").endswith("/swToolsClear")
            for n in fresh.iter("node")), "Real clear did not reset text")
        buttons = [n for n in body.iter("node") if checks.available(n) and
                   n.get("class") == "android.widget.Button"]
        NEED(len(buttons) >= 3 and not any(
            p in n.get("content-desc", "") for p in checks.PURPOSES for n in buttons),
            "Real browse catalogue did not return")
        return fresh
    return catalogue


def proof(f, apk, out, archive):
    out.mkdir(exist_ok=False)
    try:
        NEED("Success" in f.adb("install", "-r", apk), "Exact test APK did not install")
        f.adb("shell", "settings", "put", "system", "font_scale", "1.0")
        NEED(f.adb("shell", "settings", "get", "system", "font_scale") == "1.0",
             "Unmatched device system text setting")
        f.adb("shell", "cmd", "locale", "set-app-locales", f.PKG, "--locales", "en")
        f.adb("shell", "am", "start", "-W", "-f", "0x10008000", "-n",
              f"{f.PKG}/com.scanwhirl.app.ui.shell.ShellActivityCyan")
        home(f, "en")
        choose_language(f, out, "en", "hi", "00-english-language-chooser")
        checks.language_chip(shot(f, out, "01-hindi-active"), f.strings, "hi")
        choose_language(f, out, "hi", "en", "02-hindi-language-chooser")
        dark_home(f)
        checks.language_chip(shot(f, out, "03-english-restored"), f.strings, "en")

        f.tap(rid="swNavTools")
        enter_query(f)
        eventually(lambda: checks.ranked_rows(f.hierarchy(), "modern"))
        before = settled_hidden(f)
        ranked = shot(f, out, "04-aadhaar-two-ranked-commands")
        after = observed_ime(f)
        NEED(hidden(after), f"Post-capture IME not conclusively hidden: {after}")
        _, metrics = checks.ranked_rows(ranked, "modern")
        delta = round(archive["baseline"]["section_extent_dp"] - metrics["section_extent_dp"], 2)
        NEED(metrics["section_extent_dp"] <= 220 and delta >= 80,
             f"Compared complete sections did not achieve the adjudicated reduction: {metrics}, saved {delta}dp")

        cleared = clear_query(f, ranked)
        eventually(cleared)
        shot(f, out, "05-clear-restores-real-catalogue")
        cleared()
        enter_query(f)
        root = f.hierarchy()
        row_buttons, _ = checks.ranked_rows(root, "modern")
        settled_hidden(f)
        f.tap_node(root, row_buttons[0])
        active(f, ".ui.tools.IdCardActivity")
        front = f.strings("en")["tools_id_front_title"]
        f.wait(rid="swSheetTitle", text=front)
        root = shot(f, out, "06-id-card-real-front-side")
        NEED(checks.rid(root, "swSheetTitle").get("text") == front, "Wrong reachable action")
        en = f.strings("en")
        for node_id, string in (("swSheetPrimary", "tools_id_scan_camera"),
                                ("swSheetSecondary", "tools_id_pick_gallery")):
            button = full(checks.rid(root, node_id), 56 if node_id == "swSheetPrimary" else 48)
            NEED(button.get("text") == en[string], "Not both whole Front side choices")
        full(checks.rid(root, "swSheetClose"))
        NEED(not re.search(r"(?:am_crash|am_anr).*" + re.escape(f.PKG),
                           f.adb("logcat", "-d", "-b", "events")),
             "Test app crash/ANR observed")
        result = {
            "product_sha": PRODUCT, "review_sha": os.environ["GITHUB_SHA"],
            "apk_sha256": APK_DIGEST, "gate_run": RUNS["MUSE_GATE_RUN"],
            "stock_atlas_run": RUNS["MUSE_STOCK_ATLAS_RUN"],
            "stock_apk_artifact_id": RUNS["MUSE_STOCK_APK_ID"], "baseline_run": RUNS["MUSE_BASELINE_RUN"],
            "mode": "synthetic-native-supplemental", "merge_evidence": False,
            "profile": {"api": 35, "width_px": 1080, "height_px": 2400, "dpi": 420,
                        "width_dp": round(1080 / DENSITY, 2), "system_text_scale": 1.0,
                        "theme": "dark matched to prior native capture", "rotation": 0},
            "actual_flows": ["chooser-en-hi-en", "aadhaar-id-card-ranked-first",
                             "clear-restores-real-catalogue", "real-front-side-chooser"],
            "no_camera_gallery_billing_action_or_pdf_creation": True,
            **archive, "candidate": metrics, "section_extent_saved_dp": delta,
            "observed_pre_and_post_capture_ime": [before, after],
            "sha256": {p.name: hashlib.sha256(p.read_bytes()).hexdigest()
                       for p in sorted(out.iterdir()) if p.suffix in (".png", ".xml")},
        }
        NEED(len(result["sha256"]) == 14, "Incomplete alternate-language/search evidence")
        (out / "search-focus-native.json").write_text(
            json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    except (AssertionError, OSError, subprocess.SubprocessError, ET.ParseError):
        try:
            f.capture("99-synthetic-proof-stopped")
        except Exception as exc:
            print("Synthetic boundary capture unavailable: " + type(exc).__name__)
        raise
    finally:
        f.adb("shell", "am", "force-stop", f.PKG)


if __name__ == "__main__":
    NEED(sys.argv[1:] in ([], ["--verify-inputs"]), "Unknown proof command")
    driver, exact_apk, old_pair, hindi_report, output = guards()
    inputs = archived_inputs(driver, old_pair, hindi_report)
    if sys.argv[1:] == ["--verify-inputs"]:
        print("Verified exact test APK and old native comparison + stock Hindi aliases (no Android launched)")
    else:
        guarded_device(driver)
        proof(driver, exact_apk, output, inputs)
