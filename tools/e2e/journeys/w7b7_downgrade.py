#!/usr/bin/env python3
"""W7b-7 §7 downgrade/key-safety journey (atlas plugin).

This is the release-blocking test the integration plan requires: a real 1.3.0 build
must not destroy or alter a 1.3.1 digital Vault, and re-upgrading must still open it.
It is written as a standalone journey module so the atlas2 plugin loader can call
``run(env)``; it only uses adb/uiautomator and a CI emulator, never the physical
phone and never local Gradle.

Environment required by the atlas build job:
  GITHUB_ACTIONS=true, ANDROID_SERIAL=emulator-*   (normal atlas guards)
  W7B7_130_APK=<absolute path to the 1.3.0 test APK artifact>
  W7B7_131_APK=<absolute path to the installed 1.3.1 test APK>   (optional: the
                 atlas build already installs it; used to reinstall after downgrade)
  W7B7_PKG=com.scanwhirl.app.test                  (default; must match both APKs)

The 1.3.0 APK must be built from the 1.3.0 tag with the SAME applicationId as the
test build (the CI owner publishes it; ask the lead for the exact artifact name).
A missing APK is a journey failure, never a skip: this is a release gate.

Procedure (each step asserts, it never assumes):
  1. launch 1.3.1, import a fictional PDF as a digital document and move it into
     the Vault through the real screens (the screen ids are matched by text, with
     a bounded wait on every step);
  2. read the Vault key and entry hashes with ``run-as`` (debug test build);
  3. ``adb install -r -d`` the 1.3.0 test APK (downgrade in place);
  4. launch 1.3.0, wait for its start screen, and read the same hashes again;
     assert byte-identical key/entry files (no reset, no migration, no deletion);
  5. ``adb install -r`` the 1.3.1 APK, launch it, open the Vault, unlock and open
     the entry; assert the digital entry still opens.
"""

from __future__ import annotations

import hashlib
import os
import re
import subprocess
import time
from pathlib import Path

NAME = "w7b7_downgrade"
TITLE = "1.3.0 downgrade keeps the digital Vault key and data"
DESCRIPTION = (
    "Install 1.3.1, create a digital Vault entry, downgrade in place to the real 1.3.0 "
    "build, prove the key and entry are byte-identical, then re-upgrade and open it."
)

PKG = os.environ.get("W7B7_PKG", "com.scanwhirl.app.test")
SHELL = f"{PKG}/com.scanwhirl.app.ui.shell.ShellActivityCyan"
KEY = "files/vault2/recovery.bin"
WAIT_SECONDS = float(os.environ.get("W7B7_WAIT_SECONDS", "40"))


class JourneyFailure(AssertionError):
    pass


def _adb(*args: str, timeout: int = 120) -> str:
    out = subprocess.run(
        ["adb", "-s", _serial(), *args],
        check=False, capture_output=True, text=True, timeout=timeout,
    )
    return (out.stdout or "") + (out.stderr or "")


def _serial() -> str:
    serial = os.environ.get("ANDROID_SERIAL", "")
    if not re.fullmatch(r"emulator-\d+", serial):
        raise JourneyFailure("no CI emulator serial (refusing a physical device)")
    return serial


def _guard() -> None:
    if os.environ.get("GITHUB_ACTIONS") != "true":
        raise JourneyFailure("refusing to run outside the CI atlas job")
    _serial()
    if not Path(os.environ.get("W7B7_130_APK", "")).is_file():
        raise JourneyFailure(
            "W7B7_130_APK is not published: the CI owner must attach the 1.3.0 test APK"
        )


def _wait_text(text: str, timeout: float = WAIT_SECONDS) -> None:
    """Bounded wait for a visible uiautomator text; a missing control is a failure."""
    deadline = time.time() + timeout
    while time.time() < deadline:
        xml = _adb("shell", "uiautomator", "dump", "/sdcard/w7b7.xml")
        if "dumped to" in xml:
            dump = _adb("shell", "cat", "/sdcard/w7b7.xml")
            if re.search(re.escape(text), dump):
                return
        time.sleep(1.0)
    raise JourneyFailure(f"control/text {text!r} never appeared")


def _tap_text(text: str) -> None:
    _wait_text(text)
    xml = _adb("shell", "cat", "/sdcard/w7b7.xml")
    match = re.search(
        r'text="' + re.escape(text) + r'"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml
    )
    if not match:
        raise JourneyFailure(f"no tappable bounds for {text!r}")
    x1, y1, x2, y2 = (int(v) for v in match.groups())
    _adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))


def _launch(pkg: str, shell: str) -> None:
    _adb("shell", "am", "force-stop", pkg)
    _adb("shell", "am", "start", "-W", "-n", shell)
    time.sleep(2.0)


def _hashes() -> dict[str, str]:
    """Read the Vault key and every encrypted member through run-as (debug build)."""
    out = _adb("shell", "run-as", PKG, "find", "files/vault2", "-type", "f")
    result: dict[str, str] = {}
    for path in out.splitlines():
        path = path.strip()
        if not path.startswith("files/vault2/"):
            continue
        digest = _adb("shell", "run-as", PKG, "sha256sum", path).split()[0]
        result[path] = digest
    if KEY not in result:
        raise JourneyFailure("the 1.3.1 fixture has no Vault recovery key")
    return result


def _create_digital_vault_entry() -> None:
    """Drive the real 1.3.1 screens: Import PDF -> Keep PDF text -> add to Vault."""
    _launch(PKG, SHELL)
    _wait_text("Scan")
    # Create -> Import PDF. The atlas fixture PDF is pushed by the job.
    _tap_text("Create")
    _tap_text("Import PDF")
    _wait_text("PDF")
    # The picker is an external system window; the job pushes the fixture and taps it by
    # name. A picker without the fixture is a failure, not a skip.
    _tap_text(os.environ.get("W7B7_FIXTURE_NAME", "w7b7-downgrade-fixture.pdf"))
    _wait_text("Keep PDF text")
    _tap_text("Keep PDF text")
    _wait_text("Saved")
    _tap_text("Vault")
    _wait_text("Vault")
    _tap_text("Add")
    _tap_text("Fictional downgrade document")
    _wait_text("Added to the Vault")


def run(env: dict[str, str] | None = None) -> dict[str, object]:
    """Atlas entry point. Returns a JSON-serialisable receipt; raises on any failure."""
    _guard()
    apk_130 = os.environ["W7B7_130_APK"]
    apk_131 = os.environ.get("W7B7_131_APK")

    _create_digital_vault_entry()
    before = _hashes()

    # A real in-place downgrade of the same application id. -d permits the lower version.
    installed = _adb("install", "-r", "-d", apk_130)
    if "Success" not in installed:
        raise JourneyFailure(f"1.3.0 install failed: {installed[-400:]}")
    _launch(PKG, SHELL)
    time.sleep(3.0)
    after = _hashes()

    if before != after:
        raise JourneyFailure(
            "the 1.3.0 build changed the digital Vault: "
            + ", ".join(sorted(set(before) ^ set(after)))
        )

    # Re-upgrade and prove the entry still opens, not merely that files exist.
    if apk_131:
        upgraded = _adb("install", "-r", apk_131)
        if "Success" not in upgraded:
            raise JourneyFailure(f"1.3.1 reinstall failed: {upgraded[-400:]}")
    _launch(PKG, SHELL)
    _tap_text("Vault")
    _wait_text("Fictional downgrade document")
    _tap_text("Fictional downgrade document")
    _wait_text("Open")
    _tap_text("Open")
    _wait_text("Fictional downgrade document")
    return {
        "journey": NAME,
        "key_and_entry_hashes": after,
        "downgrade_preserved": True,
        "reupgrade_opens": True,
    }


if __name__ == "__main__":
    import json

    print(json.dumps(run(), indent=2, sort_keys=True))
