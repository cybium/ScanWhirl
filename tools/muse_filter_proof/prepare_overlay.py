"""Add only the supplemental probes, in a disposable hosted checkout."""
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys

LIGHT_ANCHOR = '    ctx.step("scan-review", "review", ["Library", "Create", "Photos"], review)'
LIGHT_TOKEN = "\n# Scope the first run"
COPY_ANCHOR = ('        raise AssertionError("name sheet missing")\n'
               '    ctx.tap(rid="swSheetPrimary", timeout=4)\n'
               '    ctx.sleep(2)\n')
COPY_TOKEN = "\nimport re\n"


def rewritten(source, leg):
    if leg == "light":
        module = "filter_native_probe"
        token = LIGHT_TOKEN
        anchor = LIGHT_ANCHOR
        extended = anchor + (
            '\n    ctx.step("muse-filter-proof", "real-compare-cancel-apply-undo", '
            '["Review", "Filter", "Compare"], lambda: native_filter_check(ctx))'
        )
        import_line = "from filter_native_probe import run as native_filter_check"
    elif leg == "small24":
        module = "copy_name_probe"
        token = COPY_TOKEN
        anchor = COPY_ANCHOR
        extended = anchor.replace('    ctx.tap(rid="swSheetPrimary", timeout=4)\n',
                                  '    native_copy_name_before_save(ctx)\n'
                                  '    ctx.tap(rid="swSheetPrimary", timeout=4)\n', 1)
        import_line = "from copy_name_probe import first_paint as native_copy_name_before_save"
    else:
        raise AssertionError("Unsupported supplemental leg")
    if source.count(token) != 1 or source.count(anchor) != 1 or import_line in source:
        raise AssertionError("Exact stock journey anchors unavailable")
    text = source.replace(token, "\n" + import_line + "\n" + token, 1)
    text = text.replace(anchor, extended, 1)
    compile(text, "<disposable-native-supplement>", "exec")
    return text, module


def main():
    sha = os.environ.get("MUSE_FILTER_EXPECTED_SHA", "")
    leg = os.environ.get("LEG")
    journey = {"light": "scan_review", "small24": "j34_editor"}.get(leg)
    if (len(sys.argv) != 2 or not re.fullmatch(r"[a-f0-9]{40}", sha) or not journey or
            os.environ.get("ATLAS_JOURNEYS") != journey or
            os.environ.get("GITHUB_ACTIONS") != "true" or
            os.environ.get("GITHUB_REPOSITORY") != "cybium/ScanWhirl"):
        raise SystemExit("Hosted exact synthetic verification only")
    root = Path(sys.argv[1]).resolve(strict=True)
    scratch = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    workspace = Path(os.environ["GITHUB_WORKSPACE"]).resolve(strict=True)
    if (root.parent != scratch or root == workspace or workspace in root.parents or
            root.name != "muse-filter-product-" + leg):
        raise SystemExit("Expected its disposable source copy")
    actual = subprocess.check_output(["git", "-C", str(root), "rev-parse", "HEAD"], text=True).strip()
    if actual != sha:
        raise SystemExit("Wrong exact synthetic APK source")
    status = subprocess.check_output(["git", "-C", str(root), "status", "--porcelain"], text=True)
    if status:
        raise SystemExit("Fresh stock source expected")
    target = root / f"tools/e2e/journeys/{journey}.py"
    transformed, module = rewritten(target.read_text(encoding="utf-8"), leg)
    mod = root / f"tools/e2e/{module}.py"
    if mod.exists() or target.is_symlink() or mod.parent.resolve() != root / "tools/e2e":
        raise SystemExit("Wrong supplemental overlay path")
    shutil.copyfile(Path(__file__).with_name(module + ".py"), mod)
    target.write_text(transformed, encoding="utf-8")


if __name__ == "__main__":
    main()
