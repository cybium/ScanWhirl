"""One same-APK synthetic evidence run. Publish only authenticated successful lanes."""
from pathlib import Path
import hashlib
import json
import os
import re
import shutil
import sys

REPO = "cybium/ScanWhirl"
PRODUCT = "1b491ee405ee09a3bef4d51a6ea8175f1ddb0a83"
REF = "refs/heads/review/muse-custom-size-geometry-native"
PKG = "com.scanwhirl.app.test"


def need(ok, code):
    if not ok:
        raise AssertionError(code)


def sha(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def save(p, value):
    need(not p.exists(), "unexpected-existing-report")
    raw = json.dumps(value, indent=2, ensure_ascii=True).encode("ascii")
    need(len(raw) < 60000, "report-overflow")
    p.write_bytes(raw)


def checkpoint(lane, result, binding, expected):
    need(result["status"] == "PASS" and result["product_sha"] == PRODUCT
         and result["apk_sha256"] == binding["apk_sha256"]
         and result["stock_run"] == binding["stock"] and result["merge_evidence"] is False,
         "lane-binding-or-positive-result-missing")
    hashes = result["raw_png_xml_sha256"]
    found = set()
    for name, digest in hashes.items():
        m = re.fullmatch(r"\d{3}-([a-z0-9-]+)\.(png|xml)", name)
        need(m and re.fullmatch(r"[a-f0-9]{64}", digest), "invalid-frame-reference")
        found.add(m.groups())
    need(found == {(s, ext) for s in expected for ext in ("png", "xml")}
         and len(hashes) == 2 * len(expected), "exact-frame-set-incomplete")
    if lane == "Compress":
        need(result["output_created"] is False and result["external_share"] is False
             and result["opening_only_kept_filename_and_default_preset"] is True
             and result["only_original_library_record_after"] is True
             and result["invalid_rejected_without_run"] is True
             and result["valid_175_kb_enabled_continue"] is True
             and result["balanced_reset_same_field_and_filename"] is True
             and all(x["state"] == "visible" for x in result["ime_before_after"]),
             "missing-compress-action-witness")
    else:
        raise AssertionError("unsupported-lane")
    return hashes


def main():
    env = os.environ
    need(all(env.get(k) == v for k, v in {
        "RUNNER_ENVIRONMENT": "github-hosted", "GITHUB_ACTIONS": "true",
        "GITHUB_REPOSITORY": REPO, "GITHUB_REF": REF, "GITHUB_EVENT_NAME": "push",
        "RUNNER_OS": "Linux", "LEG": "light",
    }.items()) and re.fullmatch(r"emulator-\d+", env.get("ANDROID_SERIAL", "")),
         "must-be-disposable-hosted-emulator")
    job = Path(env["RUNNER_TEMP"]).resolve(strict=True) / "muse-custom"
    output = Path(env["OUT"]).resolve()
    product = Path(env["MUSE_PRODUCT_TREE"]).resolve(strict=True)
    binding = json.loads((job/"one-stock.json").read_text())
    need(product == job/"product" and output == job/"raw" and not output.exists()
         and binding["product"] == PRODUCT and binding["proof"] == env.get("GITHUB_SHA")
         and sha(Path(env["APK"])) == binding["apk_sha256"], "stale-proof-pins")
    output.mkdir()
    diag = job/"diagnostics"
    diag.mkdir()
    complete, failed, hashes = {}, {}, {}
    phase = "start-stock-app-and-import-one-fictional-pdf"
    try:
        sys.path.insert(0, str(product/"tools/e2e"))
        import atlas
        from host_device import verify_environment
        from compress_probe import diagnostic_geometry, settled, walk_compress
        ctx = atlas.JourneyContext("muse-custom-size-native")
        ctx.adb("logcat", "-c", check=True, timeout=15)
        atlas.device_size_and_density()
        need((atlas.WIDTH, atlas.HEIGHT, atlas.DENSITY) == (1080, 2400, 2.625), "not-411dp-modern-proxy")
        # Explicitly staged host setting on a new disposable runner. The theme
        # helper snapshots and later restores this independently checked state.
        ctx.adb("shell", "cmd", "uimode", "night", "no", check=True, timeout=15)
        atlas.declare_core_states()
        need(atlas.seed() and ctx.import_fixture(), "synthetic-source-import-did-not-finish")
        need(not atlas.CAPTURE_FAILURES, "stock-bootstrap-capture-failure")
        pins = {"product_sha": PRODUCT, "apk_sha256": binding["apk_sha256"],
                "stock_run": binding["stock"], "review_ref": REF, "wrapper_sha": env["GITHUB_SHA"]}

        last_stage = ["not-started"]
        def mark(phase):
            last_stage[0] = phase
            print("COMPRESS PHASE", phase, flush=True)

        def compress():
            verify_environment(ctx, pins, "atlas-qa-fixture")
            need(ctx.launch(), "compress-library-launch")
            result = walk_compress(ctx, evidence_dir=output, binding=binding, mark=mark)
            need(ctx.launch(), "compress-return-to-library")
            def only_original(root):
                rendered = [] if root is None else [n.get("text") for n in root.iter("node") if
                            n.get("resource-id") == PKG + ":id/swDocName" and n.get("package") == PKG]
                need(rendered == ["atlas-qa-fixture"], "expected-only-original-library-record")
            settled(ctx, only_original)
            result["only_original_library_record_after"] = True
            return result

        for lane, fn, expected in (
            ("Compress", compress, {"compress-first-paint-custom-size", "compress-custom-size-actual-keyboard"}),
        ):
            phase = lane
            try:
                before = len(atlas.CAPTURE_FAILURES)
                result = fn()
                need(len(atlas.CAPTURE_FAILURES) == before, "native-lane-capture-failure")
                found = checkpoint(lane, result, binding, expected)
                need(not set(found) & set(hashes), "colliding-capture-paths")
                hashes.update(found)
                complete[lane] = result
                print("EXACT VERIFIED LANE:", lane, flush=True)
            except Exception as ex:
                reason = str(ex) if isinstance(ex, AssertionError) else type(ex).__name__
                reason = re.sub(r"[^a-zA-Z0-9 :_-]", "", reason)[:180]
                failed[lane] = reason
                try:
                    save(diag/"compress-geometry.json", {"binding":binding,
                         "reason":reason, **diagnostic_geometry(ctx,last_stage[0])})
                except Exception as geometry_error:
                    save(diag/"compress-geometry-inaccessible.json", {"binding":binding,
                         "reason":type(geometry_error).__name__, "last_stage":last_stage[0]})
                print("EXACT LANE HELD:", lane, reason, flush=True)
        phase = "final-health-and-authenticated-publication"
        need(sha(Path(env["APK"])) == binding["apk_sha256"] and atlas.collect_crashes() == 0
             and not atlas.ERRORS and not any(x.get("app") != "Pixel Launcher" for x in atlas.ANRS),
             "changed-apk-or-app-crash-anr")
        if complete:
            need(0 < len(hashes) <= 18, "unexpected-frame-volume")
            pending = job/"verified-pending"
            verified = job/"verified"
            need(not pending.exists() and not verified.exists(), "unexpected-publish-path")
            pending.mkdir()
            for name, digest in hashes.items():
                p = output/name
                q = pending/name
                need(not p.is_symlink() and p.resolve().parent == output
                     and 0 < p.stat().st_size <= 3_000_000 and sha(p) == digest, "capture-rehash-mismatch")
                shutil.copyfile(p, q)
                need(sha(q) == digest, "copied-capture-rehash-mismatch")
            save(pending/"native-proof.json", {
                "scope": "fictional 411.4dp Android 15 emulator, exact unchanged stock APK",
                "status": "PARTIAL" if failed else "PASS", "merge_evidence": False,
                "binding": binding, "run": int(env["GITHUB_RUN_ID"]),
                "attempt": int(env["GITHUB_RUN_ATTEMPT"]), "verified_lanes": complete,
                "held_lanes": failed, "hashes": hashes,
            })
            pending.rename(verified)
        if failed:
            save(diag/"held-lanes.json", {"binding": binding, "failed": failed, "verified": sorted(complete)})
            return 3
        return 0
    except Exception as ex:
        save(diag/"stop.json", {"binding": binding, "phase": phase, "type": type(ex).__name__})
        print("EXACT WITNESS STOP:", phase, type(ex).__name__, flush=True)
        return 4


if __name__ == "__main__":
    raise SystemExit(main())
