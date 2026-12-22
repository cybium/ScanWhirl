"""Exact hosted profile and installed APK attestation inherited from the accepted run."""
from pathlib import Path
import hashlib
import os
import re
import sys

PRODUCT = "1b491ee405ee09a3bef4d51a6ea8175f1ddb0a83"
PKG = "com.scanwhirl.app.test"
SHA = r"[0-9a-f]{64}"
FIXTURE = r"atlas-qa-[A-Za-z0-9 ()_-]{1,45}"

def need(condition, code):
    if not condition:
        raise AssertionError(code)
    return condition

def digest(path):
    with path.open("rb") as reader:
        return hashlib.file_digest(reader, "sha256").hexdigest()

def sole(items, code):
    need(len(items) == 1, code)
    return items[0]


def verify_environment(ctx, pins, fixture_name):
    env = os.environ
    # Fail before any Android call. The workflow must ALSO verify fresh install and
    # bind product checkout/APK to its official run; this helper authenticates the
    # installed package content again rather than taking a variable on trust.
    need(sys.platform.startswith("linux") and env.get("GITHUB_ACTIONS") == "true"
         and env.get("RUNNER_ENVIRONMENT") == "github-hosted"
         and env.get("GITHUB_REPOSITORY") == "cybium/ScanWhirl"
         and env.get("GITHUB_EVENT_NAME") == "push"
         and env.get("GITHUB_REF") == pins["review_ref"]
         and re.fullmatch(r"refs/heads/review/[a-z0-9-]+", pins["review_ref"])
         and env.get("GITHUB_SHA") == pins["wrapper_sha"]
         and re.fullmatch(r"[a-f0-9]{40}", pins["wrapper_sha"])
         and type(pins["stock_run"]) is int and pins["stock_run"] > 0
         and pins["product_sha"] == env.get("MUSE_FEATURE_PRODUCT_SHA") == PRODUCT
         and pins["apk_sha256"] == env.get("MUSE_FEATURE_APK_SHA256")
         and re.fullmatch(SHA, pins["apk_sha256"])
         and re.fullmatch(FIXTURE, fixture_name), "appearance-host-pins")
    out = Path(env["OUT"]).resolve(strict=True)
    need(out.is_dir() and out.is_relative_to(Path(env["RUNNER_TEMP"]).resolve(strict=True)),
         "appearance-host-output")
    apk = Path(ctx.apk_path)
    need(apk.is_file() and digest(apk) == pins["apk_sha256"], "appearance-local-apk")
    serial = env.get("ANDROID_SERIAL", "")
    need(re.fullmatch(r"emulator-\d+", serial), "appearance-emulator-serial")
    devices = [line.split() for line in ctx.adb("devices", check=True, timeout=15).splitlines()
               if line.strip() and not line.startswith("List of devices")]
    need(devices == [[serial, "device"]], "appearance-single-device")
    def shell(*args):
        return ctx.adb("shell", *args, check=True, timeout=18)

    need(shell("getprop", "ro.kernel.qemu") == "1"
         and shell("getprop", "ro.build.version.sdk") == "35"
         and shell("settings", "get", "system", "font_scale") in ("1", "1.0"),
         "appearance-emulator-profile")
    for key, want in (("size", "1080x2400"), ("density", "420")):
        observed = re.findall(rf"(?m)^(?:Override|Physical) {key}:\s*(\S+)\s*$",
                              shell("wm", key))
        need(observed and observed[-1] == want, "appearance-display-profile")
    packages = shell("pm", "list", "packages", "com.scanwhirl.app").splitlines()
    need(packages == ["package:" + PKG], "appearance-only-test-package")
    installed = shell("pm", "path", PKG).splitlines()
    path = sole(installed, "appearance-one-installed-apk").removeprefix("package:")
    need(re.fullmatch(r"/data/app/[a-zA-Z0-9_./~=+-]+/base\.apk", path)
         and f"/{PKG}-" in path, "appearance-test-apk-path")
    payload = ctx.adb("exec-out", "cat", path, binary=True, check=True, timeout=30)
    need(len(payload) == apk.stat().st_size and
         hashlib.sha256(payload).hexdigest() == pins["apk_sha256"],
         "appearance-installed-apk")
    return out
