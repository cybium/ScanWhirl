"""Overlay and seal one hosted synthetic Result Save witness. Never dispatches CI."""
import hashlib
import json
import os
from pathlib import Path
import re
import struct
import subprocess
import sys
import xml.etree.ElementTree as ET

REPO = "cybium/ScanWhirl"
REF = "refs/heads/review/muse-result-finish-save-native"
PRODUCT = "ff5a02d5e164e42670c6d6f2e78daac4e59ab125"
STOCK = 51172039608
PKG = "com.scanwhirl.app.test"
PDF = "atlas-qa-fixture - compressed.pdf"
WIDTH, HEIGHT = 1080, 2400
SHAS = {
    "result_save_witness.py": "9a3d365b506e42de28be686de6588a5061af4af133ce50c3885d59b3bcdf9111",
    "result_proof_controls.py": "14fcbd94734441dbf6b5de1193f93e8aad87f46a42a56bd6976fc70322c241c9",
}
ATLAS = {
    "atlas.py": "3c7dd36641ee2a6ae4d70759f32936e5b4ba94253e26a529234707713c8153e9",
    "atlas.sh": "7334398a7073dcc577c015f8cafc112fcf3bc7304618361ad9e23cc7f58b2b2a",
}
SLUGS = ("docs-before-swipe", "docs-after-swipe", "docs-save-actions", "docs-undone")
HEX = r"[a-f0-9]{64}"
ENTRY = '''"""Synthetic direct Result Save proof; unmodified Atlas performs the normal one-file import."""
import json
import os
from pathlib import Path

from result_save_witness import save_steps

LEGS = ("light",)
NEEDS_FIXTURE = True
REQUIRED = []

def walk(ctx):
    def exercise():
        env = os.environ
        runner = Path(env["RUNNER_TEMP"]).resolve(strict=True)
        private = runner / "result-save-private"
        out = runner / "result-save-raw"
        if private.resolve(strict=True) != private or out.resolve(strict=True) != out:
            raise AssertionError("Wrong save-witness placement")
        proof = save_steps(ctx, binding={
            "product": env["RESULT_SAVE_PRODUCT_SHA"], "stock": int(env["RESULT_SAVE_STOCK"]),
            "proof": env["GITHUB_SHA"], "review_ref": env["GITHUB_REF"],
            "apk_sha256": env["RESULT_SAVE_APK_SHA256"], "apk_bytes": int(env["RESULT_SAVE_APK_BYTES"]),
        }, evidence_dir=out)
        raw = json.dumps(proof, sort_keys=True, ensure_ascii=True).encode("ascii")
        if not 0 < len(raw) <= 16_000:
            raise AssertionError("Unexpected save-witness metadata size")
        sealed = private / "result-save-lane.json"
        if sealed.exists() or sealed.is_symlink():
            raise AssertionError("Existing save-witness seal")
        stage = private / "result-save-lane.pending"
        with stage.open("xb") as handle:
            handle.write(raw)
        stage.rename(sealed)
        return "Native fictional Result path completed; publication still requires exact Atlas verdict"
    ctx.step("result-save-proof", "direct-result-save-and-undo", ["Synthetic", "Documents Save and Undo"], exercise)
'''


def need(ok, reason):
    if not ok:
        raise AssertionError(reason)


def sha(data):
    return hashlib.sha256(data).hexdigest()


def read_exact(parent, name, maximum):
    need(re.fullmatch(r"[A-Za-z0-9_.-]+", name) and name not in (".", ".."), "Unsafe witness filename")
    path = parent / name
    need(path.is_file() and not path.is_symlink() and path.resolve(strict=True).parent == parent
         and 0 < path.stat().st_size <= maximum, "Required witness member absent, oversized or redirected")
    return path.read_bytes()


def bind():
    env = os.environ
    expected = {"GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted", "RUNNER_OS": "Linux",
                "GITHUB_REPOSITORY": REPO, "GITHUB_REF": REF, "GITHUB_EVENT_NAME": "push",
                "LEG": "light", "API_LEVEL": "35", "ATLAS_JOURNEYS": "result_save_native",
                "RESULT_SAVE_PRODUCT_SHA": PRODUCT, "RESULT_SAVE_STOCK": str(STOCK)}
    digest = env.get("RESULT_SAVE_APK_SHA256", "")
    size = env.get("RESULT_SAVE_APK_BYTES", "")
    event = env.get("GITHUB_SHA", "")
    need(sys.platform.startswith("linux") and all(env.get(k) == v for k, v in expected.items())
         and re.fullmatch(r"[a-f0-9]{40}", event) and re.fullmatch(HEX, digest)
         and digest != "0" * 64 and re.fullmatch(r"[1-9][0-9]{7}", size)
         and 50_000_000 < int(size) < 70_000_000, "Wrong hosted save-witness pins")
    runner = Path(env["RUNNER_TEMP"]).resolve(strict=True)
    workspace = Path(env["GITHUB_WORKSPACE"]).resolve(strict=True)
    need(runner.is_dir() and not runner.is_relative_to(workspace), "Runner temp must stay separate from workspace")
    return runner, workspace, digest, int(size), event


def apk_check(runner, digest, size):
    base = runner / "result-save-official-apk"
    need(base.is_dir() and base.resolve(strict=True) == base, "Invalid official APK directory")
    apk = base / "app-debug.apk"
    need(apk.is_file() and not apk.is_symlink() and apk.stat().st_size == size, "Invalid official APK member")
    with apk.open("rb") as raw:
        need(hashlib.file_digest(raw, "sha256").hexdigest() == digest, "Wrong official APK bytes")


def prepare(checkout):
    runner, workspace, digest, size, event = bind()
    private = runner / "result-save-private"
    source = Path(__file__).resolve(strict=True).parent
    need(checkout == runner / "result-save-exact" and checkout.resolve(strict=True) == checkout
         and checkout.is_dir() and not private.exists() and not private.is_symlink()
         and source == workspace / "tools/muse_result_save_native", "Unexpected overlay placement")
    apk_check(runner, digest, size)
    def git(cwd, *args):
        return subprocess.check_output(["git", "-C", str(cwd), *args], text=True, timeout=20).strip()
    need(git(workspace, "rev-parse", "HEAD") == event
         and git(workspace, "rev-list", "--parents", "-n", "1", "HEAD").split() == [event, PRODUCT]
         and git(checkout, "rev-parse", "HEAD") == PRODUCT
         and not git(checkout, "status", "--porcelain"), "Not the exact clean stock product and proof child")
    e2e = checkout / "tools/e2e"
    for name, expected in ATLAS.items():
        need(sha(read_exact(e2e, name, 1_000_000)) == expected, "Official Atlas harness changed")
    inputs = {}
    for name, expected in SHAS.items():
        payload = read_exact(source, name, 200_000)
        need(sha(payload) == expected, "Reviewed source witness changed")
        compile(payload, name, "exec")
        inputs[name] = payload
    plugin = e2e / "journeys/result_save_native.py"
    need(not plugin.exists() and not plugin.is_symlink()
         and all(not (e2e/name).exists() and not (e2e/name).is_symlink() for name in inputs),
         "Overlay would replace stock source")
    compile(ENTRY, "result_save_native.py", "exec")
    private.mkdir()
    for name, payload in inputs.items():
        with (e2e / name).open("xb") as out:
            out.write(payload)
    with plugin.open("x", encoding="utf-8", newline="\n") as out:
        out.write(ENTRY)


def rect(raw):
    need(isinstance(raw, list) and len(raw) == 4 and all(type(x) is int for x in raw),
         "Invalid receipt geometry shape")
    x, y, r, b = raw
    need(0 <= x < r <= WIDTH and 0 <= y < b <= HEIGHT, "Offscreen receipt geometry")
    return x, y, r, b


def contains(outer, inner):
    return outer[0] <= inner[0] < inner[2] <= outer[2] and outer[1] <= inner[1] < inner[3] <= outer[3]


def geometry(lane):
    g = lane["save_actions_geometry"]
    need(set(g) == {"snackbar_px", "message_px", "open_px", "undo_px", "footer_px", "share_px"},
         "Incomplete saved geometry evidence")
    snack, note, op, undo, dock, share = (rect(g[k]) for k in (
        "snackbar_px", "message_px", "open_px", "undo_px", "footer_px", "share_px"))
    need(all(contains(snack, box) for box in (note, op, undo)) and contains(dock, share)
         and snack[3] <= dock[1] and share[3]-share[1] >= 147 and note[2] <= op[0]
         and op[2] <= undo[0] and all(min(b[2]-b[0], b[3]-b[1]) >= 126 for b in (op, undo)),
         "Saved feedback clipped or overlaps Result actions")
    swipe = lane["swipe_px"]
    need(isinstance(swipe, list) and len(swipe) == 4 and all(type(x) is int for x in swipe)
         and swipe[0] == swipe[2] and 0 <= swipe[0] < WIDTH
         and dock[1] <= swipe[3] < swipe[1] <= dock[3] and swipe[1]-swipe[3] >= 72,
         "No actual vertical in-dock gesture")


def verify(raw, final):
    runner, _, digest, size, event = bind()
    private = runner / "result-save-private"
    need(raw == runner / "result-save-raw" and raw.resolve(strict=True) == raw and raw.is_dir()
         and private.is_dir() and private.resolve(strict=True) == private
         and final == runner / "result-save-verified" and not final.exists() and not final.is_symlink(),
         "Wrong raw/private/public proof paths")
    apk_check(runner, digest, size)
    report = json.loads(read_exact(raw, "report.json", 3_000_000))
    prov, mode = report["provenance"], report["mode"]
    need(report["sha"] == prov["commit"] == PRODUCT and prov["event_sha"] == event
         and prov["apk_sha256"] == digest and report["leg"] == "light"
         and int(report["api"]) == 35 and report["screen_size"] == [WIDTH, HEIGHT]
         and report["density"] == 2.625 and abs(report["dp_width"]-411.43) < 1
         and mode["name"] == "targeted" and mode["journeys"] == ["result_save_native"]
         and mode["merge_evidence"] is False and report["verdict"]["status"] == "PASS"
         and report["navigation_errors"] == [] and not report["crashes"]
         and report["totals"]["capture_failures"] == 0
         and all(a.get("app") == "Pixel Launcher" for a in report["anrs"]),
         "Nonmatching or failed exact native session")
    need({p.name for p in private.iterdir()} == {"result-save-lane.json"}, "Only one sealed lane is permitted")
    lane = json.loads(read_exact(private, "result-save-lane.json", 16_000))
    need(set(lane) == {"status", "product", "stock", "proof", "apk_sha256", "merge_evidence",
                       "scope", "name", "owner", "published_copy_counts", "public_copy_sha256",
                       "public_copy_bytes", "same_library_pdf_fingerprints", "swipe_px",
                       "save_actions_geometry", "raw_png_xml_sha256"}
         and lane["status"] == "PASS" and lane["product"] == PRODUCT and lane["stock"] == STOCK
         and lane["proof"] == event and lane["apk_sha256"] == digest and lane["merge_evidence"] is False
         and lane["scope"] == "fictional 411.4dp API35 .test emulator; no external Open or Share invocation"
         and lane["name"] == PDF and lane["owner"] == PKG
         and lane["published_copy_counts"] == [0, 0, 1, 0]
         and lane["same_library_pdf_fingerprints"] is True
         and re.fullmatch(HEX, lane["public_copy_sha256"])
         and type(lane["public_copy_bytes"]) is int and 0 < lane["public_copy_bytes"] <= 4_000_000,
         "No complete synthetic Save and Undo proof")
    geometry(lane)
    expected = {f"{slug}.{ext}" for slug in SLUGS for ext in ("png", "xml")}
    hashed = lane["raw_png_xml_sha256"]
    need(set(hashed) == expected and {p.name for p in raw.glob("docs-*")} == expected,
         "Incomplete or unexpected native capture set")
    captures = {}
    for name in sorted(expected):
        payload = read_exact(raw, name, 3_000_000 if name.endswith(".png") else 2_000_000)
        need(sha(payload) == hashed[name], "Native capture hash mismatch")
        if name.endswith(".png"):
            need(len(payload) > 24 and payload[:8] == b"\x89PNG\r\n\x1a\n" and payload[12:16] == b"IHDR"
                 and struct.unpack(">II", payload[16:24]) == (WIDTH, HEIGHT), "Wrong native PNG evidence")
        else:
            root = ET.fromstring(payload)
            need(root.tag == "hierarchy" and root.get("rotation") == "0"
                 and any(n.get("package") == PKG and n.get("resource-id") == PKG + ":id/rsBottomBar"
                         for n in root.iter("node")), "Wrong ordinary native XML evidence")
        captures[name] = payload
    pending = runner / "result-save-verified.stage"
    need(not pending.exists() and not pending.is_symlink(), "Existing publication stage")
    pending.mkdir()
    for name, payload in captures.items():
        with (pending / name).open("xb") as out:
            out.write(payload)
    lane.update({"official_stock_run": STOCK, "apk_bytes": size, "native_leg": "light",
                 "native_dp_width": report["dp_width"], "cold_review": "Required before sending raw files"})
    with (pending / "result-save-proof.json").open("x", encoding="utf-8", newline="\n") as out:
        json.dump(lane, out, indent=2, sort_keys=True)
        out.write("\n")
    need({p.name for p in pending.iterdir()} == expected | {"result-save-proof.json"}
         and all(sha(read_exact(pending, k, 3_000_000)) == v for k, v in hashed.items()),
         "Staged evidence changed")
    pending.rename(final)
    print("Exact synthetic Result Save and Undo verified; four original native pairs sealed.", flush=True)


if __name__ == "__main__":
    mode, *args = sys.argv[1:]
    if mode == "prepare" and len(args) == 1:
        prepare(Path(args[0]).absolute())
    elif mode == "verify" and len(args) == 2:
        verify(Path(args[0]).absolute(), Path(args[1]).absolute())
    else:
        raise SystemExit("Unsupported Result save witness mode")
