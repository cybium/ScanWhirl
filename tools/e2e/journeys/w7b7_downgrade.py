"""Journey plugin: the real 1.3.0 downgrade keeps the Vault key and entry (W7b-7 §7).

NEEDS_OLD_APK makes the atlas build job produce the 1.3.0 test APK (same
applicationId, same debug key); ctx.old_apk_path points at it. Only the light
leg runs this walker: a second downgrade adds no evidence and costs a lot.
"""

LEGS = ("light",)
NEEDS_OLD_APK = True
NEEDS_FIXTURE = True

REQUIRED = [
    # The final proof: after the 1.3.0 round trip the Vault entry still opens.
    {"name": "w7b7-downgrade-entry-open", "activity": "PdfViewerActivity"},
]

# Intermediate states are useful evidence but must not be the only proof.
OPTIONAL = [
    {"name": "w7b7-downgrade-vault", "activity": "VaultActivity"},
    {"name": "w7b7-downgrade-130", "package": "com.scanwhirl.app.test"},
]

PKG = "com.scanwhirl.app.test"
CHECKED = "w7b7-downgrade"


def _sha(ctx, path):
    out = ctx.adb("shell", "run-as", PKG, "sha256sum", path)
    parts = (out or "").split()
    if not parts or len(parts[0]) != 64:
        raise AssertionError("cannot hash %s: %r" % (path, out))
    return parts[0]


def _vault_hashes(ctx):
    """Every file under files/vault2, keyed by path."""
    listing = ctx.adb("shell", "run-as", PKG, "find", "files/vault2", "-type", "f")
    hashes = {}
    for line in (listing or "").splitlines():
        path = line.strip()
        if path.startswith("files/vault2/"):
            hashes[path] = _sha(ctx, path)
    if "files/vault2/recovery.bin" not in hashes:
        raise AssertionError("the 1.3.1 fixture has no Vault recovery key")
    return hashes


def _setup_vault(ctx):
    """Create a real Vault with a passcode and a saved recovery file."""
    ctx.launch()
    if not ctx.tap(rid="swNavVault", timeout=8):
        raise AssertionError("Vault tab missing")
    ctx.wait_for(rid="swVaultStatus", timeout=12)
    if not ctx.tap(rid="swVaultAction", timeout=8):
        raise AssertionError("Vault action missing")
    ctx.wait_for(text="Set up", timeout=10)
    if not ctx.tap(rid="vaultSetupButton", timeout=8):
        # An already set-up test build: unlock with the known passcode instead.
        if ctx.wait_for(rid="vaultUnlockButton", timeout=4):
            return
        raise AssertionError("Vault setup button missing")
    ctx.wait_for(rid="vaultPasscodeInput", timeout=10)
    ctx.tap(rid="vaultPasscodeInput", timeout=5)
    ctx.type_text("246810")
    ctx.tap(rid="vaultPasscodeConfirm", timeout=5)
    ctx.type_text("246810")
    if not ctx.tap(rid="swSheetPrimary", timeout=8):
        raise AssertionError("Vault passcode primary missing")
    # The one-time code is on screen; save it to the system picker and read it back.
    code_node = ctx.wait_for(rid="vaultRecoveryCode", timeout=15)
    code = "".join(ch for ch in (code_node.get("text") or "") if ch.isalnum())
    if len(code) < 8:
        raise AssertionError("Vault recovery code not readable: %r" % (code,))
    if not ctx.tap(rid="vaultRecoveryCopy", timeout=8):
        raise AssertionError("Save recovery file button missing")
    ctx.wait_for_picker()
    # CREATE_DOCUMENT: keep the suggested name and press Save.
    ctx.sleep(1.0)
    for matcher in ({"regex": "(?i)^save$"}, {"text": "SAVE"}, {"text": "Save"},
                    {"rid": "android:id/button1"}):
        if ctx.tap(timeout=4, **matcher):
            break
    ctx.sleep(2.0)
    if not ctx.tap(rid="swSheetPrimary", timeout=8):
        raise AssertionError("Saved-code primary missing")
    ctx.wait_for(rid="vaultRecoveryInput", timeout=10)
    ctx.tap(rid="vaultRecoveryInput", timeout=5)
    ctx.type_text(code[:4])
    if not ctx.tap(rid="swSheetPrimary", timeout=8):
        raise AssertionError("Vault finish primary missing")
    ctx.sleep(1.5)
    ctx.capture("journeys", "w7b7-vault-setup", ["Library", "Vault", "Setup"],
                "Vault set up with a saved recovery file (fictional passcode)",
                state="w7b7-downgrade-vault")


def _add_entry_to_vault(ctx):
    ctx.launch()
    if not ctx.tap(rid="swNavVault", timeout=8):
        raise AssertionError("Vault tab missing")
    ctx.wait_for(rid="swVaultStatus", timeout=12)
    if not ctx.tap(rid="swVaultAction", timeout=8):
        raise AssertionError("Open Vault missing")
    ctx.wait_for(rid="vaultAddFiles", timeout=12)
    if not ctx.tap(rid="vaultAddFiles", timeout=8):
        raise AssertionError("Add-to-Vault button missing")
    # The picker lists library document names; choose the imported fixture.
    if not ctx.tap(regex="(?i)atlas-qa-fixture", timeout=10):
        raise AssertionError("imported fixture not listed for the Vault")
    ctx.sleep(3.0)
    ctx.capture("journeys", "w7b7-vault-entry", ["Library", "Vault", "Added"],
                "The fixture is in the Vault (encrypted entry)", state="w7b7-downgrade-vault")


def _install_downgrade(ctx, path):
    out = ctx.adb("install", "-r", "-d", path, timeout=180)
    if "Success" not in (out or ""):
        raise AssertionError("1.3.0 install failed: %r" % (out[-300:],))
    version = ctx.adb("shell", "dumpsys", "package", PKG)
    if "versionName=1.3.0" not in (version or ""):
        raise AssertionError("the downgrade did not install versionName=1.3.0")


def _launch_plain(ctx):
    ctx.adb("shell", "am", "force-stop", PKG)
    ctx.adb("shell", "monkey", "-p", PKG, "-c",
            "android.intent.category.LAUNCHER", "1")
    ctx.sleep(4.0)


def walk(ctx):
    def setup():
        _setup_vault(ctx)
        return "vault set up"

    ctx.step("journeys", "w7b7-vault-setup", ["Library", "Vault"], setup)

    def imported():
        if not ctx.import_fixture():
            raise AssertionError("the fictional fixture did not import")
        return "fixture imported"

    ctx.step("journeys", "w7b7-import", ["Library", "Import"], imported)

    def added():
        _add_entry_to_vault(ctx)
        return "entry added"

    ctx.step("journeys", "w7b7-vault-entry", ["Library", "Vault"], added)

    before = None

    def downgrade():
        nonlocal before
        before = _vault_hashes(ctx)
        ctx.capture("journeys", "w7b7-before", ["Vault", "1.3.1"],
                    "Vault key and entry before the downgrade",
                    state="w7b7-downgrade-vault")
        _install_downgrade(ctx, ctx.old_apk_path)
        _launch_plain(ctx)
        ctx.sleep(3.0)
        ctx.capture("journeys", "w7b7-130", ["Downgrade", "1.3.0"],
                    "The real 1.3.0 build started on the 1.3.1 data",
                    state="w7b7-downgrade-130")
        after = _vault_hashes(ctx)
        if after != before:
            raise AssertionError(
                "1.3.0 changed the Vault: missing=%r new=%r"
                % (sorted(set(before) - set(after)), sorted(set(after) - set(before)))
            )
        if ctx.apk_path:
            out = ctx.adb("install", "-r", ctx.apk_path, timeout=180)
            if "Success" not in (out or ""):
                raise AssertionError("1.3.1 reinstall failed: %r" % (out[-300:],))
        return "key and entry byte-identical under 1.3.0"

    ctx.step("journeys", "w7b7-downgrade", ["Vault", "1.3.0"], downgrade)

    def reopened():
        _launch_plain(ctx)
        if not ctx.tap(rid="swNavVault", timeout=10):
            raise AssertionError("Vault tab missing after re-upgrade")
        ctx.wait_for(rid="swVaultStatus", timeout=15)
        if not ctx.tap(rid="swVaultAction", timeout=10):
            raise AssertionError("Open Vault missing after re-upgrade")
        if not ctx.tap(regex="(?i)atlas-qa-fixture", timeout=15):
            raise AssertionError("the restored Vault entry is not listed")
        if not ctx.wait_for(text="Open", timeout=10):
            raise AssertionError("the Vault entry action sheet did not open")
        if not ctx.tap(text="Open", timeout=8):
            raise AssertionError("Open action missing")
        ctx.wait_for_activity("PdfViewerActivity", timeout=20)
        ctx.capture("journeys", "w7b7-reopened", ["Vault", "1.3.1", "Entry"],
                    "The entry still opens after re-upgrading",
                    state="w7b7-downgrade-entry-open")
        return "entry opens after re-upgrade"

    ctx.step("journeys", "w7b7-reopened", ["Vault", "Entry"], reopened)
