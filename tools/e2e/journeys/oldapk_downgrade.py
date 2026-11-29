"""Atlas proof for the real 1.3.1 -> 1.3.0 digital-Vault downgrade path.

PROOF BRANCH ONLY. `NEEDS_OLD_APK = True` makes the atlas build job build the
1.3.0 test APK (same applicationId and debug key); `LEGS = ("light",)` keeps the
proof to one emulator. The walk installs 1.3.0 over 1.3.1 with `-r -d`, checks
that it really launched as 1.3.0, then restores the 1.3.1 APK for the rest of
the leg.
"""

NEEDS_OLD_APK = True
LEGS = ("light",)

PKG = "com.scanwhirl.app.test"


def walk(ctx):
    assert ctx.old_apk_path, "OLD_APK was not provided to the atlas leg"
    out = ctx.adb("install", "-r", "-d", ctx.old_apk_path, timeout=180)
    assert "Success" in out, "1.3.0 downgrade install failed: %s" % out

    version = ctx.adb("shell", "dumpsys", "package", PKG)
    assert "versionName=1.3.0" in version, version[:400]

    try:
        ctx.adb("shell", "am", "force-stop", PKG)
        ctx.adb("shell", "monkey", "-p", PKG, "-c",
                "android.intent.category.LAUNCHER", "1", timeout=60)
        ctx.sleep(5)
        window = ctx.current_window()
        assert PKG in window, "1.3.0 did not reach the foreground: %s" % window
        ctx.capture("journeys", "oldapk-1.3.0", ["Journey", "1.3.0"],
                    note="1.3.0 test APK installed over 1.3.1 and launched")
    finally:
        restored = ctx.adb("install", "-r", ctx.apk_path, timeout=180)
        assert "Success" in restored, "1.3.1 restore failed: %s" % restored
        ctx.launch()
