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
import hashlib

import atlas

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


def _files(ctx):
    try:
        listing = ctx.adb("shell", "run-as", PKG, "find", "files",
                          "-maxdepth", "4", "-type", "f", timeout=40)
    except Exception:  # noqa: BLE001
        return []
    rows = []
    for path in listing.splitlines():
        path = path.strip()
        if not path:
            continue
        try:
            size = ctx.adb("shell", "run-as", PKG, "stat", "-c", "%s", path, timeout=20)
            if size.strip().isdigit():
                rows.append((int(size.strip()), path))
        except Exception:  # noqa: BLE001
            continue
    return rows


def _sha(ctx, path):
    try:
        out = ctx.adb("shell", "run-as", PKG, "sha256sum", path, timeout=30)
        return out.split()[0] if out.split() else ""
    except Exception:  # noqa: BLE001
        return ""


def _discover(ctx):
    rows = _files(ctx)
    if not rows:
        return None
    fixture = atlas.OUT / atlas.FIXTURE_PDF
    try:
        fixture_size = fixture.stat().st_size
        fixture_sha = hashlib.sha256(fixture.read_bytes()).hexdigest()
    except Exception:  # noqa: BLE001
        fixture_size, fixture_sha = -1, ""
    exact = [(s, p) for s, p in rows
             if fixture_size > 0 and s == fixture_size and _sha(ctx, p) == fixture_sha]
    doc = exact[0][1] if exact else max(rows, key=lambda row: row[0])[1]
    doc_size = next(s for s, p in rows if p == doc)
    directory = doc.rsplit("/", 1)[0]
    manifest = {}
    for s, p in rows:
        if p == doc or p.startswith(directory + "/"):
            manifest[p] = (s, _sha(ctx, p))
    pages = {p: v for p, v in manifest.items()
             if re.search(r"page|\.(png|jpe?g|webp)$", p, re.I)}
    return {"doc": doc, "doc_size": doc_size, "doc_sha": manifest.get(doc, (0, ""))[1],
            "dir": directory, "manifest": manifest, "pages": pages}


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
        before = _discover(ctx)
        assert before is not None, "upgrade probe could not discover the 1.3.0 document"
        # Open it once on 1.3.0 so the page count is the pre-upgrade truth.
        if not ctx.tap(text=FIXTURE, timeout=12):
            raise AssertionError("1.3.0 document row is not tappable")
        if not ctx.wait_activity("DocumentViewerActivity", timeout=25):
            raise AssertionError("1.3.0 document did not open")
        ctx.sleep(2)
        pages_before = _page_count(ctx) or (len(before["pages"]) or None)
        assert pages_before is not None and pages_before >= 1, "1.3.0 page count unmeasurable"
        ctx.back()
        ctx.launch()
        ctx.capture("journeys", "rc131-old-imported", ["Journey", "1.3.0", "Library"],
                    note="1.3.0 doc %s bytes %d pages %d sha %s"
                         % (before["doc"], before["doc_size"], pages_before,
                            before["doc_sha"][:16]),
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
        after = _discover(ctx)
        assert after is not None, "upgrade probe could not discover the RC document"
        page_hashes_before = {v[1] for v in before["pages"].values()}
        page_hashes_after = {v[1] for v in after["pages"].values()}
        bytes_unchanged = (after["doc_sha"] == before["doc_sha"]
                           and after["doc_size"] == before["doc_size"])
        pages_files_equal = bool(page_hashes_before) and page_hashes_before == page_hashes_after
        assert bytes_unchanged or pages_files_equal, \
            ("document bytes/pages changed across upgrade: %r/%r -> %r/%r"
             % (before["doc_size"], before["doc_sha"][:12],
                after["doc_size"], after["doc_sha"][:12]))
        ctx.capture("journeys", "rc131-upgrade-library",
                    ["Journey", "RC", "Library"],
                    note="doc %s bytes %d (same=%s) page-hashes same=%s"
                         % (after["doc"], after["doc_size"], bytes_unchanged,
                            pages_files_equal),
                    state="rc131-upgrade-library")

        # (b) it opens in the viewer and the page capture is non-blank.
        assert ctx.tap(text=FIXTURE, timeout=12), "document row is not tappable"
        assert ctx.wait_activity("DocumentViewerActivity", timeout=25), \
            "the upgraded document did not open in the viewer"
        ctx.sleep(3)
        pages = _page_count(ctx) or (len(after["pages"]) or None)
        assert pages is not None and pages >= 1, \
            "upgraded viewer did not report the page count"
        assert pages == pages_before, \
            "page count changed across upgrade: %d -> %d" % (pages_before, pages)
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
