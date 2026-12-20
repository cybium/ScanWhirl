"""Run the fictional anonymous-memory Folio check only on this lane's disposable emulator."""

import hashlib
import json
import os
import re
import subprocess
from pathlib import Path

from folio_probe import INSTRUMENTATION, adb, require_no_app_faults

REF = "refs/heads/review/native-folio-proof-volatile"


def parse_success(log: str) -> dict:
    pairs = re.findall(r"(?m)^INSTRUMENTATION_RESULT: ([a-z_]+)=(.*)$", log)
    fields = dict(pairs)
    expected = {
        "state": "volatile Folio native synthetic checks passed",
        "real_output_renderings": "5",
        "anonymous_links": "0",
        "secure_window": "true",
        "camera_entry_ready": "true",
    }
    if (len(pairs) != len(fields) or set(fields) != {*expected, "actual_pdf_bytes"} or
            re.findall(r"(?m)^INSTRUMENTATION_CODE: (-?\d+)$", log) != ["-1"] or
            any(fields.get(key) != value for key, value in expected.items()) or
            not re.fullmatch(r"[1-9]\d{0,7}", fields.get("actual_pdf_bytes", "")) or
            not 1 < int(fields["actual_pdf_bytes"]) <= 8_000_000):
        # The probe reports only a fixed step and exception type, never whole output or paths.
        diagnostic = "/".join(re.sub(r"[^a-zA-Z0-9 _-]", "", fields.get(k, ""))[:100]
                              for k in ("stage", "failure_class"))
        raise AssertionError(f"Native memory Folio proof did not pass ({diagnostic})")
    return {**expected, "actual_pdf_bytes": int(fields["actual_pdf_bytes"])}


def parse_size_success(log: str) -> dict:
    pairs = re.findall(r"(?m)^INSTRUMENTATION_RESULT: ([a-z_]+)=(.*)$", log)
    fields = dict(pairs)
    expected = {
        "state": "volatile Folio size flow passed",
        "first_limit_accessible": "true",
        "cancel_preserved_draft": "true",
        "fractional_byte_rejected": "true",
        "entered_limit_bytes": "2000000",
    }
    if (len(pairs) != len(fields) or fields != expected or
            re.findall(r"(?m)^INSTRUMENTATION_CODE: (-?\d+)$", log) != ["-1"]):
        diagnostic = "/".join(re.sub(r"[^a-zA-Z0-9 _-]", "", fields.get(k, ""))[:100]
                              for k in ("stage", "failure_class"))
        raise AssertionError(f"Protected size sheet did not pass ({diagnostic})")
    return expected


def main() -> None:
    sha = os.environ.get("GITHUB_SHA", "")
    apk_hash = os.environ.get("MUSE_APK_SHA256", "")
    if (os.environ.get("GITHUB_ACTIONS") != "true" or os.environ.get("GITHUB_REF") != REF or
            os.environ.get("GITHUB_REPOSITORY", "").lower() != "cybium/scanwhirl" or
            not re.fullmatch(r"[a-f0-9]{40}", sha) or not re.fullmatch(r"[a-f0-9]{64}", apk_hash)):
        raise SystemExit("This probe requires the isolated hosted review lane")
    apk = Path(os.environ["MUSE_APK"])
    with apk.open("rb") as stream:
        if hashlib.file_digest(stream, "sha256").hexdigest() != apk_hash:
            raise SystemExit("The opt-in APK changed after the synthetic check")
    listed = [line.split() for line in adb("devices").decode().splitlines()[1:] if line.strip()]
    if (len(listed) != 1 or listed[0][1:] != ["device"] or
            not listed[0][0].startswith("emulator-") or
            adb("shell", "getprop", "ro.kernel.qemu").strip() != b"1" or
            adb("shell", "getprop", "ro.build.version.sdk").strip() != b"35"):
        raise SystemExit("Expected exactly one disposable API35 emulator, never a handset")
    require_no_app_faults()
    run = subprocess.run(["adb", "shell", "am", "instrument", "-w", "-e", "volatile_native_probe",
                          "true", INSTRUMENTATION], timeout=120, check=True,
                         capture_output=True, text=True)
    verification = parse_success(run.stdout)
    require_no_app_faults()
    report = {"sha": sha, "apk_sha256": apk_hash, "android_api": 35,
              "synthetic_input_only": True, "real_camera_exercised": False, **verification}
    folder = Path(os.environ["RUNNER_TEMP"]).resolve() / "scanwhirl-optical-folio"
    with (folder / "volatile-native-proof.json").open("x", encoding="utf-8") as output:
        json.dump(report, output, indent=2)
        output.write("\n")
    print("Volatile Folio native synthetic checks passed:", report["actual_pdf_bytes"], "PDF bytes")

    # Only the separate generated-page mode. The camera route is explicitly disabled there.
    size_run = subprocess.run(["adb", "shell", "am", "instrument", "-w", "-e", "volatile_size_probe",
                               "true", INSTRUMENTATION], timeout=120, check=True,
                              capture_output=True, text=True)
    size_verification = parse_size_success(size_run.stdout)
    require_no_app_faults()
    size_report = {"sha": sha, "apk_sha256": apk_hash, "android_api": 35,
                   "synthetic_input_only": True, "real_camera_exercised": False, **size_verification}
    with (folder / "volatile-size-flow.json").open("x", encoding="utf-8") as output:
        json.dump(size_report, output, indent=2)
        output.write("\n")
    print("Volatile Folio protected size controls passed with a 2,000,000-byte limit")


if __name__ == "__main__":
    main()
