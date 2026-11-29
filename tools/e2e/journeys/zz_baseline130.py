"""Baseline 1.3.0 vs RC: the same main screens, same names, same leg.

EVIDENCE BRANCH ONLY (cc/atlas-baseline130). NEEDS_OLD_APK installs the 1.3.0
APK; this walk captures the requested screens on 1.3.0 (unsuffixed) and then on
the RC (same names + "-rc"). It runs on light, font200 and hindi only.
"""

import os
import time

NEEDS_OLD_APK = True
LEGS = ("light", "font200", "hindi")

PKG = "com.scanwhirl.app.test"
FIXTURE = r"atlas-qa-fixture"


def _capture(ctx, name, suffix, note="", path=None):
    return ctx.capture("baseline", "baseline-" + name + suffix,
                       path or ["Baseline", name], note=note)


def _open_tool(ctx, tool_id, title):
    result = ctx.open_tool_tile(tool_id, title)
    if isinstance(result, tuple):
        result = result[0]
    return bool(result)


def _library_with_doc(ctx):
    ctx.launch()
    return ctx.wait_for(text=FIXTURE, timeout=25) is not None


def _views(ctx, suffix):
    """Every requested screen; each returns True only when its own screen is up."""
    done = []

    def mark(name):
        _capture(ctx, name, suffix, path=["Baseline", name])
        done.append(name)
        return True

    # Empty Library only exists on 1.3.0 (fresh clear) and on the RC after the
    # final clear; the caller controls when this one runs.
    def library_empty():
        ctx.launch()
        if ctx.wait_for(text=FIXTURE, timeout=3) is not None:
            return False
        return mark("library-empty")

    def library():
        if not _library_with_doc(ctx):
            return False
        return mark("library")

    def header():
        ctx.scroll_page(up=True)
        if not _library_with_doc(ctx):
            return False
        return mark("header")

    def tools():
        if not ctx.tap(rid="swNavTools", timeout=10):
            return False
        if ctx.wait_for(rid="swToolsSearch", timeout=15) is None:
            return False
        return mark("tools")

    def tools_recent():
        ctx.scroll_page(up=True)
        if ctx.wait_for(rid="swToolsSearch", timeout=8) is None:
            return False
        return mark("tools-recent")

    def tools_quick():
        ctx.scroll_page(up=True)
        if ctx.wait_for(rid="swToolsSearch", timeout=8) is None:
            return False
        return mark("tools-quick")

    def me():
        if not ctx.tap(rid="swNavMe", timeout=10):
            return False
        if ctx.wait_for(rid="swMeList", timeout=15) is None:
            return False
        return mark("me")

    def pro():
        if not ctx.tap(rid="swMePro", timeout=8):
            return False
        if ctx.wait_for(rid="swProScreen", timeout=12) is None:
            return False
        mark("pro")
        ctx.tap(rid="swProClose", timeout=5)
        return True

    def settings():
        if not ctx.tap(rid="swMeSettings", timeout=8):
            return False
        if ctx.wait_for(rid="swMeTheme", timeout=12) is None:
            return False
        mark("settings")
        ctx.back()
        return True

    def backup():
        if not ctx.tap(rid="swMeBackup", timeout=8):
            return False
        if ctx.wait_for(rid="backupNow", timeout=12) is None:
            return False
        mark("backup")
        ctx.back()
        return True

    def vault():
        if not ctx.tap(rid="swNavVault", timeout=10):
            return False
        if ctx.wait_for(rid="swVaultStatus", timeout=15) is None:
            return False
        mark("vault")
        ctx.tap(rid="swNavLibrary", timeout=6)
        return True

    def viewer():
        if not _library_with_doc(ctx):
            return False
        if not ctx.tap(text=FIXTURE, timeout=12):
            return False
        if not ctx.wait_activity("DocumentViewerActivity", timeout=25):
            return False
        time.sleep(2)
        return mark("viewer")

    def select_pages():
        if not ctx.tap(rid="ux130_l4_select_pages", timeout=10):
            return False
        if ctx.wait_for(rid="btnSelAll", timeout=12) is None:
            return False
        mark("select-pages")
        ctx.tap(rid="btnSelClose", timeout=5)
        ctx.back()
        return True

    def organize():
        if not _open_tool(ctx, "organize_pages", "Reorder"):
            return False
        time.sleep(1)
        mark("organize")
        mark("page-grid")
        ctx.back()
        ctx.dismiss_sheet()
        return True

    def result():
        if not _open_tool(ctx, "compress", "Compress"):
            return False
        if ctx.wait_for(text=FIXTURE, timeout=6) is not None:
            ctx.tap(text=FIXTURE, timeout=6)
            ctx.confirm_picker()
        if ctx.wait_for(rid="toolSetupRun", timeout=10) is None:
            ctx.back()
            return False
        if not ctx.tap(rid="toolSetupRun", timeout=12):
            ctx.back()
            return False
        if not ctx.wait_activity("ToolResultActivity", timeout=90):
            ctx.back()
            return False
        time.sleep(2)
        mark("result")
        ctx.back()
        return True

    def form_photo():
        if not _open_tool(ctx, "form_ready", "Form photo"):
            return False
        time.sleep(1)
        mark("form-photo")
        ctx.back()
        ctx.dismiss_sheet()
        return True

    def sign_entry():
        if not _open_tool(ctx, "sign", "Sign"):
            return False
        time.sleep(1)
        mark("sign")
        ctx.back()
        ctx.dismiss_sheet()
        return True

    def stamp_entry():
        if not _open_tool(ctx, "stamp", "Stamp"):
            return False
        time.sleep(1)
        mark("stamp")
        ctx.back()
        ctx.dismiss_sheet()
        return True

    def redact_entry():
        if not _open_tool(ctx, "redact", "Redact"):
            return False
        time.sleep(1)
        mark("redact")
        ctx.back()
        ctx.dismiss_sheet()
        return True

    sequence = [
        ("library-empty", library_empty),
        ("library", library),
        ("header", header),
        ("tools", tools),
        ("tools-recent", tools_recent),
        ("tools-quick", tools_quick),
        ("me", me),
        ("pro", pro),
        ("settings", settings),
        ("backup", backup),
        ("vault", vault),
        ("viewer", viewer),
        ("select-pages", select_pages),
        ("organize", organize),
        ("result", result),
        ("form-photo", form_photo),
        ("sign", sign_entry),
        ("stamp", stamp_entry),
        ("redact", redact_entry),
    ]
    for name, action in sequence:
        try:
            action()
        except Exception as exc:  # noqa: BLE001 - one screen must not stop the rest
            print("baseline %s failed on %s: %s" % (name, suffix or "130", exc), flush=True)
    return done


def _version(ctx):
    data = ctx.adb("shell", "dumpsys", "package", PKG)
    for line in data.splitlines():
        if "versionName=" in line:
            return line.split("versionName=", 1)[1].split()[0]
    return ""


def walk(ctx):
    rc_version = _version(ctx)
    assert rc_version and not rc_version.startswith("1.3.0"), "RC not installed"

    # ---- 1.3.0 pass (unsuffixed) -----------------------------------------
    ctx.adb("shell", "pm", "clear", PKG, timeout=60)
    out = ctx.adb("install", "-r", "-d", ctx.old_apk_path, timeout=180)
    assert "Success" in out, "1.3.0 install failed: %s" % out
    ctx.launch()
    ctx.capture("baseline", "baseline-library-empty", ["Baseline", "library-empty"],
                note="1.3.0 empty Library before any import")

    # Import the fixture through the same UI path as the full atlas; this returns
    # to Library. The shared Downloads copy survives pm clear.
    ctx.import_fixture()
    _views(ctx, "")

    # ---- RC pass (same names + -rc), data kept ---------------------------------
    out = ctx.adb("install", "-r", ctx.apk_path, timeout=180)
    assert "Success" in out, "RC install failed: %s" % out
    ctx.launch()
    _views(ctx, "-rc")

    # RC empty library at the very end (wipes data; this plugin is last).
    ctx.adb("shell", "pm", "clear", PKG, timeout=60)
    ctx.adb("install", "-r", ctx.apk_path, timeout=180)
    ctx.launch()
    try:
        ctx.capture("baseline", "baseline-library-empty-rc", ["Baseline", "library-empty"],
                    note="RC empty Library after the baseline wipe")
    except Exception as exc:  # noqa: BLE001
        print("baseline empty-rc capture failed: %s" % exc, flush=True)
