"""Seal only the reviewed journey's original frames after a complete hosted pass."""
import hashlib
import json
import os
from pathlib import Path
import re
import struct
import sys
import xml.etree.ElementTree as ET

NAME = "document_actions_native"
PRODUCT = "47c488e831264663c6d41609902451c32ab2ee7f"
STOCK = int(os.environ.get('DOCUMENT_ACTIONS_STOCK', '0'))
LEG = os.environ.get("LEG")
ANCHORS = {"initial": "labelVault", "guidance": "swSheetMessage",
           "compress": "compressSourceName"}
CASE = re.compile(r"^\d+-document-actions-native-(initial|guidance|compress)$")
PROBE = os.environ.get("DOCUMENT_ACTIONS_PROBE_SHA256")
PINS = {
    "tools/e2e/atlas.py": "3c7dd36641ee2a6ae4d70759f32936e5b4ba94253e26a529234707713c8153e9",
    "tools/e2e/atlas.sh": "7334398a7073dcc577c015f8cafc112fcf3bc7304618361ad9e23cc7f58b2b2a",
    "tools/e2e/journeys/" + NAME + ".py": PROBE,
}
PKG = "com.scanwhirl.app.test"
EVENT = os.environ.get("GITHUB_SHA")
APK = os.environ.get("DOCUMENT_ACTIONS_APK_SHA256")


def need(ok, detail):
    if not ok:
        raise AssertionError(detail)


def member(folder, name, limit):
    path = folder / name
    need(re.fullmatch(r"[A-Za-z0-9_.-]+", name) and name not in (".", "..")
         and path.is_file() and not path.is_symlink()
         and path.resolve(strict=True).parent == folder
         and 0 < path.stat().st_size <= limit, "Incomplete or unsafe evidence member")
    return path.read_bytes()


def sha(payload):
    return hashlib.sha256(payload).hexdigest()


def confirm():
    need(sys.platform == "linux" and os.environ.get("GITHUB_ACTIONS") == "true"
         and os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted"
         and os.environ.get("GITHUB_REPOSITORY") == "cybium/ScanWhirl"
         and os.environ.get("GITHUB_REF") == "refs/heads/review/muse-document-actions-native-scrollbar-r3"
         and os.environ.get("GITHUB_EVENT_NAME") == "push"
         and re.fullmatch(r"[a-f0-9]{40}", EVENT or "")
         and re.fullmatch(r"[a-f0-9]{64}", APK or "")
         and re.fullmatch(r"[a-f0-9]{64}", PROBE or "")
         and LEG in ("light", "hindi"),
         "Not the approved hosted one-fixture proof")
    temp = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    raw = temp / "document-actions-raw"
    stage = temp / "document-actions-verified.pending"
    final = temp / "document-actions-verified"
    need(raw.is_dir() and raw.resolve(strict=True) == raw and not stage.exists()
         and not stage.is_symlink() and not final.exists() and not final.is_symlink(),
         "Invalid or preexisting artifact location")
    report = json.loads(member(raw, "report.json", 2_000_000))
    prov, mode = report["provenance"], report["mode"]
    need(report["sha"] == prov["commit"] == PRODUCT and prov["event_sha"] == EVENT
         and prov["apk_sha256"] == APK and report["leg"] == LEG
         and int(report["api"]) == 35 and report["screen_size"] == [1080, 2400]
         and report["density"] == 2.625 and abs(report["dp_width"] - 411.43) < 1
         and mode["name"] == "targeted" and mode["journeys"] == [NAME]
         and mode["merge_evidence"] is False and report["verdict"]["status"] == "PASS"
         and not report["navigation_errors"] and not report["crashes"]
         and report["totals"]["capture_failures"] == 0
         and all(a.get("app") == "Pixel Launcher" for a in report["anrs"])
         and all(prov["files"].get(path) == digest for path, digest in PINS.items()),
         "Exact app-only proof report not clean")
    console = member(raw, "atlas-console.log", 1_000_000).decode("utf-8")
    need(console.splitlines().count(f"journey ok: {NAME}") == 1, "No complete open-and-return journey")
    required = report["required"]
    need(not required["missing"] and not required["failed"], "An expected state is unproven")
    records = {item["name"]: item for item in required["results"]}
    evidence = {}
    content = {}
    for kind, anchor in ANCHORS.items():
        name = f"{NAME}-{kind}"
        result = records[name]
        screen, = (s for s in report["screens"] if s.get("state") == name)
        need(result["status"] == "captured" and result["activity"] == "ShellActivityCyan"
             and result["package"] == PKG and result["anchors_found"] == [anchor]
             and screen["capture_status"] == "ok" and screen["secure"] is False
             and [result[k] for k in ("png", "xml")] == [screen[k] for k in ("png", "xml")],
             "Frame is not the proven ordinary app view")
        png, xml = result["png"], result["xml"]
        png_stem, png_suffix = png.rsplit(".", 1)
        need(png_suffix == "png" and xml == png_stem + ".xml"
             and CASE.fullmatch(png_stem) and CASE.fullmatch(png_stem).group(1) == kind,
             "Unexpected native capture pair")
        img, dom = member(raw, png, 3_000_000), member(raw, xml, 2_000_000)
        need(sha(img) == result["sha256"] and sha(dom) == result["xml_sha256"]
             and img[:8] == b"\x89PNG\r\n\x1a\n" and img[12:16] == b"IHDR"
             and struct.unpack(">II", img[16:24]) == (1080, 2400), "Wrong native frame bytes")
        root = ET.fromstring(dom)
        need(root.tag == "hierarchy" and root.get("rotation") == "0"
             and any(n.get("package") == PKG and n.get("resource-id") == PKG + ":id/" + anchor
                     for n in root.iter("node")), "Wrong native control evidence")
        content.update({png: img, xml: dom})
        evidence.update({png: sha(img), xml: sha(dom)})
    stage.mkdir()
    for name, payload in content.items():
        with (stage / name).open("xb") as file:
            file.write(payload)
    manifest = dict(status="PASS", product_sha=PRODUCT, proof_sha=EVENT, native_leg=LEG,
                    api=35, dp_width=report["dp_width"], source_atlas=STOCK,
                    apk_sha256=APK, merge_evidence=False, sha256=evidence,
                    checks=["wholly visible first settled Vault info action without scroll",
                            "actual ordinary Vault info guidance opened and acknowledged",
                            "same fictional Library entry opened actual Compress setup and dismissed"],
                    exclusions=["private content", "Protect", "Vault entry", "Trash activation",
                                "Share", "compression submission", "file byte invariance"])
    (stage / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    need(all(sha(member(stage, name, 3_000_000)) == digest for name, digest in evidence.items()),
         "Staged original capture changed")
    stage.rename(final)


if __name__ == "__main__":
    confirm()
