"""Reuses exact 7fd3cbe W5B hook for the Compress loop; stock image leg is untouched."""
from pathlib import Path
import hashlib
import json
import os
import re
import subprocess
import sys

SOURCE = "tools/e2e/journeys/w5b_results.py"
MODULE = "tools/e2e/cohort_a_result.py"
RESULT_CAPTURE = 'state="w5b-result-pdf")'


def rewrite(text):
    for anchor in (RESULT_CAPTURE, "\nLEGS = "):
        assert text.count(anchor) == 1, "Expected exact untouched W5B anchor"
    assert "cohort_a_result" not in text
    text = text.replace("\nLEGS = ", "\nfrom cohort_a_result import probe\n\nLEGS = ", 1)
    text = text.replace(RESULT_CAPTURE, RESULT_CAPTURE + "\n        return probe(ctx)", 1)
    compile(text, "<disposable-cohort-a-result>", "exec")
    return text


def git(work, *args):
    return subprocess.check_output(["git", "-C", str(work), *args], text=True).strip()


def main():
    assert len(sys.argv) == 2
    expected = {"GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted",
                "GITHUB_REPOSITORY": "cybium/ScanWhirl", "ATLAS_JOURNEYS": "w5b_results",
                "LEG": "small24"}
    assert all(os.environ.get(k) == v for k, v in expected.items()), "Hosted proof only"
    own = Path(__file__).resolve().parent
    pins = json.loads((own / "cohort_a_pins.json").read_text(encoding="utf-8"))
    exact, apk = pins["product_sha"], pins["apk_sha256"]
    assert isinstance(exact, str) and re.fullmatch(r"[a-f0-9]{40}", exact)
    assert isinstance(apk, str) and re.fullmatch(r"[a-f0-9]{64}", apk)
    assert exact == os.environ.get("MUSE_COHORT_PRODUCT") and apk == os.environ.get("MUSE_COHORT_APK_SHA256")
    assert type(pins["atlas_run_id"]) is int and type(pins["gate_run_id"]) is int
    assert type(pins["official_apk_artifact_id"]) is int and type(pins["apk_bytes"]) is int
    assert all(pins[k] > 0 for k in ("atlas_run_id", "gate_run_id", "official_apk_artifact_id", "apk_bytes"))
    runner = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    checkout = Path(os.environ["GITHUB_WORKSPACE"]).resolve(strict=True)
    work = Path(sys.argv[1]).resolve(strict=True)
    assert work.parent == runner and work.name == "muse-cohort-a-result-product" and checkout != work
    assert git(work, "rev-parse", "HEAD") == exact and not git(work, "status", "--porcelain")
    pdf = work / SOURCE
    target = work / MODULE
    assert not pdf.is_symlink() and not target.exists()
    source = pdf.read_bytes()
    assert hashlib.sha256(source).hexdigest() == pins["stock_w5b_sha256"]
    candidate = Path(os.environ["APK"])
    assert candidate.is_file() and not candidate.is_symlink() and candidate.stat().st_size == pins["apk_bytes"]
    with candidate.open("rb") as f:
        assert hashlib.file_digest(f, "sha256").hexdigest() == apk
    # Preflight must already authenticate official Gate/Atlas with the exact artifact IDs and all
    # source hashes. These local pins and targeted shape are a second guard before input.
    target.write_bytes((own / "cohort_a_result.py").read_bytes())
    pdf.write_text(rewrite(source.decode("utf-8")), encoding="utf-8")
    assert set(git(work, "status", "--porcelain", "--untracked-files=all").splitlines()) == {
        "M " + SOURCE, "?? " + MODULE
    }


if __name__ == "__main__":
    main()
