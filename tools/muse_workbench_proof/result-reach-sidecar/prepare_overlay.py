"""Apply an exact-once fixture hook to a disposable GitHub checkout, never the main repo."""
from __future__ import annotations
import os
from pathlib import Path
import shutil
import subprocess
import sys

EXPECTED = {
    "827651c44f30106486a33e97d4703b67ed3ea79a",
    "a1bfdbbec524cfa958fe6989d971508a2a200e23",
    "9ed615c117ef632a4a0a837e9965be879e019273",
}


def rewrite(source):
    pdf = 'state="w5b-result-pdf")'
    photo = 'state="w5b-result-image")'
    if source.count(pdf) != 1 or source.count(photo) != 1 or "result_reach_sidecar" in source:
        raise AssertionError("Exact W5b synthetic capture anchors changed or overlay already applied")
    source = source.replace(pdf, pdf + "\n        return probe_pdf(ctx)", 1)
    source = source.replace(photo, photo + "\n        return probe_photo(ctx)", 1)
    # The private targeted fixture lane stops after the actual proof. The original
    # optional generic scroll is not part of the proof; it can trigger Save.
    source = source.replace("\nLEGS = ", "\nfrom result_reach_sidecar import probe_pdf, probe_photo\n\nLEGS = ", 1)
    compile(source, "<sandboxed-targeted-w5b>", "exec")
    return source


def main():
    if os.environ.get("GITHUB_ACTIONS") != "true" or len(sys.argv) != 2:
        raise SystemExit("Only syntax/anchor checks are done locally; overlay requires its hosted runner")
    root = Path(sys.argv[1]).resolve(strict=True)
    temp = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    workspace = Path(os.environ["GITHUB_WORKSPACE"]).resolve(strict=True)
    if root == temp or not root.is_relative_to(temp) or root == workspace:
        raise SystemExit("Refusing to overlay the main workflow checkout")
    sha = subprocess.check_output(["git", "-C", str(root), "rev-parse", "HEAD"], text=True).strip()
    if sha not in EXPECTED or sha != os.environ.get("MUSE_RESULT_EXPECTED_SHA"):
        raise SystemExit("Unexpected or unauthorised capture revision")
    current = root / "tools/e2e/journeys/w5b_results.py"
    module = root / "tools/e2e/result_reach_sidecar.py"
    if current.resolve().parent != module.parent.resolve() / "journeys" or module.exists():
        raise SystemExit("Unexpected exact overlay destination")
    rewritten = rewrite(current.read_text(encoding="utf-8"))
    shutil.copyfile(Path(__file__).with_name("result_reach_sidecar.py"), module)
    current.write_text(rewritten, encoding="utf-8")


if __name__ == "__main__":
    main()
