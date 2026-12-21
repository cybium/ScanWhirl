#!/usr/bin/env python3
"""Seed a single generated fictional PDF via the real native DocumentsUI route."""
import json
import os
from pathlib import Path
import re
import sys

from cohort_inputs import APP, REF, REPO, need, sha

need(os.environ.get("GITHUB_ACTIONS") == "true" and os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted"
     and os.environ.get("GITHUB_REPOSITORY") == REPO and os.environ.get("GITHUB_REF") == REF
     and os.environ.get("LEG") == "light" and re.fullmatch(r"emulator-\d+", os.environ.get("ANDROID_SERIAL", "")),
     "Refuse non-hosted setup")
job = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True) / "cohort-a-exact"
pins = json.loads((job / "appearance-pins.json").read_text())
src = job / "appearance-product"
tmp = job / "appearance-seed"
need(not tmp.exists() and src.is_dir() and not src.is_symlink(), "Use the fresh detached setup")
os.environ["OUT"] = str(tmp)
sys.path.insert(0, str(src / "tools/e2e"))
import flow_driver as f  # reuse exact product fixture generation and native selectors

need(f.PKG == APP and f.NAME == pins["fixture_name"] == "e2e-three-pages" and f.OUT == tmp,
     "Only owned fictional F1 scope")
need(f.adb("shell", "getprop", "ro.kernel.qemu") == "1" and
     f.adb("shell", "getprop", "ro.build.version.sdk") == "35", "Wrong hosted profile")
# Fail early before creating fixture data. Use the exact same installed-base read demanded
# by the unchanged Appearance adapter. Do not root, use alternate APIs or weaken if denied.
installed = f.adb("shell", "pm", "path", APP).splitlines()
need(len(installed) == 1 and re.fullmatch(r"package:/data/app/[a-zA-Z0-9_./~=+-]+/base\.apk", installed[0])
     and f"/{APP}-" in installed[0], "No isolated installed base APK")
import hashlib
try:
    binary = f.adb("exec-out", "cat", installed[0].removeprefix("package:"), binary=True)
except Exception:
    raise SystemExit("Installed base APK is not readable via emulator shell; no Appearance evidence") from None
need(len(binary) == pins["apk_bytes"] and hashlib.sha256(binary).hexdigest() == pins["apk_sha256"],
     "Installed base digest mismatch, no Appearance evidence")
del binary

tmp.mkdir()
f.locale("en", "1.0")


def matches(root, **selector):
    return [n for n in f._visible_matches(root, **selector) if n.get("package") == APP]


def until(check, seconds, message):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        try:
            if check(f.hierarchy()):
                return
        except AssertionError:
            pass  # transition while a new native activity/window settles
        time.sleep(0.5)
    raise AssertionError(message)


need(not matches(f.hierarchy(), rid="swDocName"), "Expected clean Library before fixture")
fixture = tmp / f"{f.NAME}.pdf"
fixture.write_bytes(f.build([[f"Fictional QA document / page {i}", "Self-generated ScanWhirl emulator fixture"]
                             for i in range(1, 4)]))
f.adb("push", fixture, f"/sdcard/Download/{fixture.name}")
for attempt in range(2):
    f.tap(desc=f.strings("en")["create_disc_desc"])
    try:
        f.wait(timeout=7, text="Import PDF")
        break
    except AssertionError:
        if attempt == 1:
            raise
f.tap(text="Import PDF")
notice = f.wait(text="Before you import", rid="swSheetTitle")
consent = f.wait(text="Import", rid="swSheetPrimary")
need(notice.get("package") == consent.get("package") == APP, "Expected real app-owned import notice")
f.tap(text="Import", rid="swSheetPrimary")
roots = f.wait(desc="Show roots")
need(roots.get("package") in {"com.android.documentsui", "com.google.android.documentsui"},
     "Expected the native DocumentsUI picker")
f.tap(desc="Show roots")
f.tap(text=f.adb("shell", "getprop", "ro.product.model"))
f.wait(text="Download")
f.tap(text="Download")
picked = f.wait(text=fixture.name)
need(picked.get("package") == roots.get("package"), "Only the named native picker fixture may be selected")
f.tap(text=fixture.name)


def imported(root):
    names = matches(root, rid="docName", text=f.NAME)
    counts = matches(root, rid="pageCount", regex=r"^3 pages\b")
    lists = matches(root, rid="pageList")
    if len(names) != 1 or len(counts) != 1 or len(lists) != 1 or len(matches(lists[0], rid="pageThumb")) != 3:
        return False
    # Compress has its own More action; it is not a valid import witness.
    foreground = f.adb("shell", "dumpsys", "activity", "activities").splitlines()
    component = APP + "/com.scanwhirl.app.ui.DocumentViewerActivity"
    return any(re.search(r"\b(?:mResumedActivity|topResumedActivity)\s*[:=]", line)
               and component in line for line in foreground)


until(imported, 100, "Expected the owned fictional three-page PDF in the real document viewer")
f.back()


def kept(root):
    prompt = matches(root, rid="swSheetTitle", text="Keep imported document?")
    if prompt:
        need(len(prompt) == 1 and len(matches(root, text="Keep", rid="swSheetPrimary")) == 1,
             "Exact import-retention choice not visible")
        f.tap(text="Keep", rid="swSheetPrimary")
        return False
    return [n.get("text") for n in matches(root, rid="swDocName")] == [f.NAME]


until(kept, 35, "Expected one exact fictional record in the Library")
(job / "fixture-source.json").write_text(json.dumps({
    "fixture": f.NAME, "fixture_sha256": sha(fixture), "route": "Create/Import PDF through DocumentsUI",
    "owned_record_count": 1, "synthetic_only": True,
}) + "\n", encoding="utf-8")
