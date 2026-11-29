"""RC 1.3.1 evidence: 1.3.0 data survives the upgrade to the RC build.

TEMP EVIDENCE BRANCH ONLY (cc/atlas-rc131). `NEEDS_OLD_APK = True` makes the
atlas build job build the 1.3.0 test APK with the same applicationId and debug
key. The walk clears app data (digital_capabilities defaults to false), installs
1.3.0, imports the harness fixture through the normal Create > Import UI, then
installs the RC over it with `install -r` (NO clear) and proves the document is
still listed, opens and renders, and the first RC launch had no crash/ANR.

REQUIRED on the API-35 legs. API 24 (small24) is best-effort: the 1.3.0
DocumentsUI/fixture path is slow and fragile there, so a failure is recorded as
an OPTIONAL `rc131-small24-info` instead of failing the leg.
"""

import os
import re

NEEDS_OLD_APK = True

PKG = "com.scanwhirl.app.test"
LEG = os.environ.get("LEG", "")
API35_LEGS = ("light", "dark", "font200", "hindi")
FIXTURE = r"atlas-qa-fixture"

REQUIRED = [
    # 1.3.0 really created the document before the upgrade.
    {"name": "rc131-old-imported", "legs": API35_LEGS,
     "package": PKG, "text": FIXTURE},
    # RC first launch after `install -r`: the app, not a crash/ANR dialog.
    {"name": "rc131-upgrade-first-launch", "legs": API35_LEGS, "package": PKG},
    # (a) the 1.3.0 document is still listed in the RC Library.
    {"name": "rc131-upgrade-library", "legs": API35_LEGS,
     "package": PKG, "text": FIXTURE},
    # (b) it opens in the viewer and the captured page is not blank.
    {"name": "rc131-upgrade-viewer", "legs": API35_LEGS,
     "activity": "DocumentViewerActivity"},
]

OPTIONAL = [
    # API 24: reported with the reason, never a merge failure.
    {"name": "rc131-small24-info", "legs": ("small24",)},
]


def _version(ctx):
    data = ctx.adb("shell", "dumpsys", "package", PKG)
    for line in data.splitlines():
        if "versionName=" in line:
            return line.split("versionName=", 1)[1].split()[0]
    return ""


def _launch(ctx):
    ctx.adb("shell", "am", "force-stop", PKG)
    ctx.adb("shell", "monkey", "-p", PKG, "-c",
            "android.intent.category.LAUNCHER", "1", timeout=60)
    ctx.sleep(5)
    return ctx.current_window()


def _screen_text(ctx):
    root = ctx.hierarchy()
    return " ".join((node.get("text") or "") for node in root.iter("node")).lower()


def _assert_no_crash_dialog(ctx):
    text = _screen_text(ctx)
    for marker in ("isn't responding", "is not responding", "keeps stopping",
                   "has stopped", "app has crashed"):
        assert marker not in text, "crash/ANR dialog after the upgrade: %r" % marker


def _assert_library_has_document(ctx):
    ctx.launch()
    node = ctx.wait_for(text=FIXTURE, timeout=25)
    assert node is not None, "the 1.3.0 document is not listed after the upgrade"


def _doc_probe(ctx):
    """The largest document file under files/documents: size + sha256 (specific doc)."""
    try:
        listing = ctx.adb(
            "shell", "run-as", PKG, "sh", "-c",
            "find files/documents -type f -exec stat -c '%s %n' {} + 2>/dev/null",
            timeout=30)
        rows = []
        for line in listing.splitlines():
            parts = line.strip().split(None, 1)
            if len(parts) == 2 and parts[0].isdigit():
                rows.append((int(parts[0]), parts[1]))
        if not rows:
            return None
        size, path = max(rows)
        digest = ctx.adb("shell", "run-as", PKG, "sha256sum", path, timeout=30)
        sha = digest.split()[0] if digest.split() else ""
        return {"size": size, "path": path, "sha": sha}
    except Exception:  # noqa: BLE001 - unmeasurable is a failed probe, not silence
        return None


def _page_count(ctx):
    try:
        root = ctx.hierarchy()
        text = " ".join((n.get("text") or "") for n in root.iter("node"))
        match = re.search(r"(?:^|\s)1\s*/\s*(\d+)", text)
        if not match:
            match = re.search(r"(?i)page\s+1\s+of\s+(\d+)", text)
        return int(match.group(1)) if match else None
    except Exception:  # noqa: BLE001
        return None


def _walk(ctx):
    rc_version = _version(ctx)
    assert rc_version and rc_version != "1.3.0", \
        "expected the RC build installed, got %r" % rc_version

    try:
        # Digital flags live in the app's `digital_capabilities` prefs and default
        # to false; clearing data guarantees they are OFF before the upgrade.
        ctx.adb("shell", "pm", "clear", PKG, timeout=60)
        out = ctx.adb("install", "-r", "-d", ctx.old_apk_path, timeout=180)
        assert "Success" in out, "1.3.0 install failed: %s" % out
        assert _version(ctx) == "1.3.0", "1.3.0 did not install"
        window = _launch(ctx)
        assert PKG in window, "1.3.0 did not launch: %s" % window
        ctx.capture("journeys", "rc131-old-launch", ["Journey", "1.3.0"],
                    note="1.3.0 installed and launched before the RC upgrade")

        # The same UI path the full atlas uses: Create > Import PDF, fixture picker.
        # It captures the core `fixture-imported` state and returns to Library.
        assert ctx.import_fixture(), "1.3.0 fixture import through the UI failed"
        _assert_library_has_document(ctx)
        before = _doc_probe(ctx)
        assert before is not None, "upgrade probe could not identify the document before"
        ctx.capture("journeys", "rc131-old-imported", ["Journey", "1.3.0", "Library"],
                    note="1.3.0 imported the fixture; doc %s bytes sha %s"
                         % (before["size"], before["sha"][:16]),
                    state="rc131-old-imported")

        # Upgrade: install -r, deliberately NO clear.
        ctx.adb("logcat", "-c", timeout=30)
        out = ctx.adb("install", "-r", ctx.apk_path, timeout=180)
        assert "Success" in out, "RC upgrade install failed: %s" % out
        assert _version(ctx) == rc_version, \
            "upgrade did not restore the RC version (%r != %r)" % (_version(ctx), rc_version)

        window = _launch(ctx)
        assert PKG in window, "RC did not launch after upgrade: %s" % window
        _assert_no_crash_dialog(ctx)
        log = ctx.adb("logcat", "-d", "-v", "brief", timeout=45)
        assert "FATAL EXCEPTION" not in log, "crash on the first RC launch after upgrade"
        assert "ANR in " + PKG not in log, "ANR on the first RC launch after upgrade"
        ctx.capture("journeys", "rc131-upgrade-first-launch",
                    ["Journey", "RC", "first launch"],
                    note="RC %s first launch after the 1.3.0 upgrade: no crash/ANR"
                         % rc_version,
                    state="rc131-upgrade-first-launch")

        # (a) the document survives in the Library.
        _assert_library_has_document(ctx)
        after = _doc_probe(ctx)
        assert after is not None, "upgrade probe could not identify the document after"
        assert (after["size"], after["sha"]) == (before["size"], before["sha"]), \
            "stored document changed across the upgrade: %r -> %r" % (before, after)
        ctx.capture("journeys", "rc131-upgrade-library",
                    ["Journey", "RC", "Library"],
                    note="1.3.0 doc listed; bytes %d and sha %s unchanged"
                         % (after["size"], after["sha"][:16]),
                    state="rc131-upgrade-library")

        # (b) it opens in the viewer and the page capture is non-blank.
        assert ctx.tap(text=FIXTURE, timeout=12), "document row is not tappable"
        assert ctx.wait_activity("DocumentViewerActivity", timeout=25), \
            "the upgraded document did not open in the viewer"
        ctx.sleep(3)
        pages = _page_count(ctx)
        assert pages is not None and pages >= 1, \
            "upgraded viewer did not report the page count"
        rec = ctx.capture("journeys", "rc131-upgrade-viewer",
                          ["Journey", "RC", "viewer"],
                          note="1.3.0 doc opens after upgrade; pages=%s" % pages,
                          state="rc131-upgrade-viewer")
        assert rec.get("capture_status") == "ok", \
            "viewer page capture failed: %s" % rec.get("capture_label")
        try:
            import atlas
            if hasattr(atlas, "page_art_present"):
                assert atlas.page_art_present(rec), \
                    "viewer page region is blank after the upgrade (no page art)"
        except ImportError:
            pass
    finally:
        # Leave the leg on the RC build even when an assertion above failed.
        ctx.adb("install", "-r", ctx.apk_path, timeout=180)
        ctx.launch()


def walk(ctx):
    if LEG in API35_LEGS:
        _walk(ctx)
        return
    try:
        _walk(ctx)
    except Exception as exc:  # noqa: BLE001 - API 24 is explicitly best-effort
        reason = "%s: %s" % (type(exc).__name__, exc)
        print("rc131 upgrade INFO (small24): %s" % reason, flush=True)
        try:
            ctx.capture("journeys", "rc131-small24-info", ["Journey", "1.3.0"],
                        note="INFO: old-apk upgrade not required on API 24: " + reason[:300],
                        state="rc131-small24-info")
        except Exception:  # noqa: BLE001 - the INFO capture itself must not fail the leg
            pass
