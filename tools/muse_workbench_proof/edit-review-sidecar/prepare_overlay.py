
"""Strict optional hook installer for the exact Workbench scan_review journey."""
from pathlib import Path
import os, subprocess, sys, shutil

EXPECTED="9ed615c117ef632a4a0a837e9965be879e019273"


def rewrite(source):
    review='state="sr-review")'
    editor='state="sr-page-viewer")'
    if source.count(review)!=1 or source.count(editor)!=1 or "edit_review_probe" in source:
        raise AssertionError("Exact native review/Editor anchors unavailable")
    s=source.replace('\n# Scope the first run', '\nfrom edit_review_probe import probe_retake, probe_crop, probe_page_jump\n\n# Scope the first run',1)
    assert s.count("from edit_review_probe") == 1
    s=s.replace(review,review+"\n        probe_retake(ctx)",1)
    s=s.replace(editor,editor+"\n        probe_crop(ctx)",1)
    anchor = '    ctx.step("scan-review", "save", ["Review", "Save"], save)'
    assert s.count(anchor) == 1
    s=s.replace(anchor,anchor+'\n    ctx.step("edit-review-native-sidecar", "must-jump-and-return", ["Library", "Edit", "Go to page"], lambda: probe_page_jump(ctx))',1)
    s=s.replace('LEGS = ("light",)', 'LEGS = ("light",)\nNEEDS_FIXTURE = True', 1)
    assert s.count('NEEDS_FIXTURE = True')==1 and s.count('probe_page_jump(ctx)')==1
    compile(s,"<strict-disposable-scan-review-probe>","exec")
    return s


def main():
    if (os.environ.get("GITHUB_ACTIONS")!="true" or len(sys.argv)!=2 or
            os.environ.get("MUSE_EDIT_EXPECTED_SHA")!=EXPECTED):
        raise SystemExit("Use only isolated, authorized GitHub Actions")
    root=Path(sys.argv[1]).resolve(strict=True)
    temp=Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    original=Path(os.environ["GITHUB_WORKSPACE"]).resolve(strict=True)
    if root in (temp,original) or not root.is_relative_to(temp):
        raise SystemExit("Refusing edits outside the disposable exact-source worktree")
    actual=subprocess.check_output(["git","-C",str(root),"rev-parse","HEAD"],text=True).strip()
    if actual!=EXPECTED: raise SystemExit("Wrong exact APK source")
    target=root/"tools/e2e/journeys/scan_review.py"
    module=root/"tools/e2e/edit_review_probe.py"
    if module.exists(): raise SystemExit("Overlay already present")
    transformed=rewrite(target.read_text(encoding="utf-8"))
    shutil.copyfile(Path(__file__).with_name("edit_review_probe.py"),module)
    target.write_text(transformed,encoding="utf-8")


if __name__=="__main__":
    main()
